/**
 * Rajma native core: a minimal PTY bridge.
 *
 * The terminal and the PRoot sandbox need a real pseudo-terminal (line discipline, echo,
 * window size, job control). This file is deliberately dependency-free so it always builds;
 * the optional libgit2 bridge lives in git_jni.cpp and is compiled only with
 * -DBUILD_LIBGIT2=ON.
 */
#include <jni.h>
#include <android/log.h>

#include <cerrno>
#include <csignal>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

#include <fcntl.h>
#include <pty.h>
#include <sys/ioctl.h>
#include <sys/select.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

#define LOG_TAG "rajma-core"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

struct PtySession {
    int master;
    pid_t child;
};

inline PtySession *asSession(jlong handle) {
    return reinterpret_cast<PtySession *>(static_cast<intptr_t>(handle));
}

std::string toStdString(JNIEnv *env, jstring value) {
    if (value == nullptr) return std::string();
    const char *chars = env->GetStringUTFChars(value, nullptr);
    std::string out(chars ? chars : "");
    if (chars) env->ReleaseStringUTFChars(value, chars);
    return out;
}

} // namespace

extern "C" JNIEXPORT jint JNICALL
Java_com_rajma_agent_terminal_PtyBridge_nativeAvailable(JNIEnv *, jobject) {
    return 1; // this translation unit is the PTY bridge
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_rajma_agent_terminal_PtyBridge_nativeCreate(
    JNIEnv *env, jobject, jobjectArray command, jstring cwd,
    jobjectArray /*envVars*/, jint cols, jint rows) {
    const jsize argc = env->GetArrayLength(command);
    if (argc <= 0) {
        LOGE("nativeCreate: empty command");
        return -1;
    }

    std::string cwdStr = toStdString(env, cwd);

    std::vector<std::string> argv;
    argv.reserve(static_cast<size_t>(argc));
    std::vector<char *> argvPtrs;
    argvPtrs.reserve(static_cast<size_t>(argc) + 1);
    for (jsize i = 0; i < argc; ++i) {
        jstring item = static_cast<jstring>(env->GetObjectArrayElement(command, i));
        argv.push_back(toStdString(env, item));
        env->DeleteLocalRef(item);
    }
    for (auto &arg : argv) argvPtrs.push_back(arg.data());
    argvPtrs.push_back(nullptr);

    // Credential scrubbing is enforced in Kotlin (EnvScrubber) before this call; the child
    // inherits the environment unchanged.
    int master = -1;
    pid_t pid = forkpty(&master, nullptr, nullptr, nullptr);
    if (pid < 0) {
        LOGE("forkpty failed: %s", strerror(errno));
        return -2;
    }
    if (pid == 0) {
        // child
        if (!cwdStr.empty() && chdir(cwdStr.c_str()) != 0) {
            _exit(126);
        }
        if (cols > 0 && rows > 0) {
            winsize ws{};
            ws.ws_col = static_cast<unsigned short>(cols);
            ws.ws_row = static_cast<unsigned short>(rows);
            ioctl(STDOUT_FILENO, TIOCSWINSZ, &ws);
        }
        signal(SIGPIPE, SIG_DFL);
        execvp(argvPtrs[0], argvPtrs.data());
        _exit(127);
    }

    // parent
    if (cols > 0 && rows > 0) {
        winsize ws{};
        ws.ws_col = static_cast<unsigned short>(cols);
        ws.ws_row = static_cast<unsigned short>(rows);
        ioctl(master, TIOCSWINSZ, &ws);
    }
    int flags = fcntl(master, F_GETFL, 0);
    if (flags >= 0) fcntl(master, F_SETFL, flags & ~O_NONBLOCK);

    auto *session = new PtySession{master, pid};
    return static_cast<jlong>(reinterpret_cast<intptr_t>(session));
}

extern "C" JNIEXPORT jint JNICALL
Java_com_rajma_agent_terminal_PtyBridge_nativeReadFd(JNIEnv *env, jobject, jlong handle,
                                                     jbyteArray buffer) {
    auto *session = asSession(handle);
    if (session == nullptr || session->master < 0) return -1;
    jsize capacity = env->GetArrayLength(buffer);
    if (capacity <= 0) return 0;

    fd_set fds;
    FD_ZERO(&fds);
    FD_SET(session->master, &fds);
    timeval timeout{0, 250 * 1000}; // 250 ms so the caller can poll for cancellation
    int ready = select(session->master + 1, &fds, nullptr, nullptr, &timeout);
    if (ready <= 0) return 0;

    std::vector<char> scratch(static_cast<size_t>(capacity));
    ssize_t n = ::read(session->master, scratch.data(), scratch.size());
    if (n < 0) return (errno == EINTR || errno == EAGAIN) ? 0 : -1;
    if (n == 0) return -1;
    env->SetByteArrayRegion(buffer, 0, static_cast<jsize>(n),
                            reinterpret_cast<const jbyte *>(scratch.data()));
    return static_cast<jint>(n);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_rajma_agent_terminal_PtyBridge_nativeWrite(JNIEnv *env, jobject, jlong handle,
                                                    jbyteArray input) {
    auto *session = asSession(handle);
    if (session == nullptr || session->master < 0) return -1;
    jsize length = env->GetArrayLength(input);
    jbyte *bytes = env->GetByteArrayElements(input, nullptr);
    ssize_t written = ::write(session->master, bytes, static_cast<size_t>(length));
    env->ReleaseByteArrayElements(input, bytes, JNI_ABORT);
    return static_cast<jint>(written);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_rajma_agent_terminal_PtyBridge_nativeResize(JNIEnv *, jobject, jlong handle,
                                                     jint cols, jint rows) {
    auto *session = asSession(handle);
    if (session == nullptr || session->master < 0) return -1;
    winsize ws{};
    ws.ws_col = static_cast<unsigned short>(cols);
    ws.ws_row = static_cast<unsigned short>(rows);
    if (ioctl(session->master, TIOCSWINSZ, &ws) != 0) return -1;
    kill(session->child, SIGWINCH);
    return 0;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_rajma_agent_terminal_PtyBridge_nativeClose(JNIEnv *, jobject, jlong handle) {
    auto *session = asSession(handle);
    if (session == nullptr) return -1;
    if (session->master >= 0) close(session->master);
    session->master = -1;
    delete session;
    return 0;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_rajma_agent_terminal_PtyBridge_nativeWait(JNIEnv *, jobject, jlong handle) {
    auto *session = asSession(handle);
    if (session == nullptr) return -1;
    int status = 0;
    if (waitpid(session->child, &status, 0) < 0) return -1;
    if (WIFEXITED(status)) return WEXITSTATUS(status);
    if (WIFSIGNALED(status)) return 128 + WTERMSIG(status);
    return -1;
}