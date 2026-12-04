/**
 * Optional libgit2 JNI bridge (compiled only with -DBUILD_LIBGIT2=ON).
 *
 * Structured Git operations without shell-outs: no parsing of `git status` text, no injection
 * surface. JGit provides the default engine; this bridge is the spec's native path for devices
 * where a prebuilt libgit2 is vendored (scripts/fetch-libgit2.sh).
 */
#include <jni.h>
#include <android/log.h>

#include <git2.h>

#include <string>

#define LOG_TAG "rajma-core"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

std::string toStdString(JNIEnv *env, jstring value) {
    if (value == nullptr) return std::string();
    const char *chars = env->GetStringUTFChars(value, nullptr);
    std::string out(chars ? chars : "");
    if (chars) env->ReleaseStringUTFChars(value, chars);
    return out;
}

jstring toJString(JNIEnv *env, const std::string &value) {
    return env->NewStringUTF(value.c_str());
}

} // namespace

extern "C" JNIEXPORT jint JNICALL
Java_com_rajma_agent_git_GitNative_gitAvailable(JNIEnv *, jobject) {
    git_libgit2_init();
    int result = 0;
    git_buf path{};
    if (git_libgit2_version(nullptr, nullptr, nullptr) == 0) result = 1;
    git_buf_dispose(&path);
    return result;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_rajma_agent_git_GitNative_nativeStatus(JNIEnv *env, jobject, jstring repoPath) {
    std::string repo = toStdString(env, repoPath);
    git_libgit2_init();
    git_repository *repository = nullptr;
    if (git_repository_open(&repository, repo.c_str()) != 0) {
        return toJString(env, "error: cannot open repository");
    }
    git_status_list *statuses = nullptr;
    git_status_options options{};
    git_status_options_init(&options, GIT_STATUS_OPTIONS_VERSION);
    options.show = GIT_STATUS_SHOW_INDEX_AND_WORKDIR;
    options.flags = GIT_STATUS_OPT_RENAMES_HEAD_TO_INDEX | GIT_STATUS_OPT_SORT_CASE_SENSITIVELY;
    std::string out;
    if (git_status_list_new(&statuses, repository, &options) == 0 && statuses != nullptr) {
        size_t count = git_status_list_entrycount(statuses);
        out += "changes: " + std::to_string(count) + "\n";
        for (size_t i = 0; i < count; ++i) {
            const git_status_entry *entry = git_status_byindex(statuses, i);
            if (entry == nullptr || entry->head_to_index == nullptr) continue;
            const char *path = entry->head_to_index->new_file.path;
            if (path == nullptr) path = entry->head_to_index->old_file.path;
            out += std::string("  ") + (path ? path : "?") + "\n";
        }
        git_status_list_free(statuses);
    } else {
        out = "error: status failed";
    }
    git_repository_free(repository);
    return toJString(env, out);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_rajma_agent_git_GitNative_nativeDiff(JNIEnv *env, jobject, jstring repoPath) {
    std::string repo = toStdString(env, repoPath);
    git_libgit2_init();
    git_repository *repository = nullptr;
    if (git_repository_open(&repository, repo.c_str()) != 0) {
        return toJString(env, "error: cannot open repository");
    }
    git_diff *diff = nullptr;
    git_diff_options options{};
    git_diff_options_init(&options, GIT_DIFF_OPTIONS_VERSION);
    std::string out;
    if (git_diff_index_to_workdir(&diff, repository, nullptr, &options) == 0 && diff != nullptr) {
        git_diff_stats *stats = nullptr;
        if (git_diff_get_stats(&stats, diff) == 0 && stats != nullptr) {
            out += "files: " + std::to_string(git_diff_stats_files_changed(stats));
            out += " additions: " + std::to_string(git_diff_stats_insertions(stats));
            out += " deletions: " + std::to_string(git_diff_stats_deletions(stats)) + "\n";
            git_diff_stats_free(stats);
        }
        git_diff_free(diff);
    } else {
        out = "error: diff failed";
    }
    git_repository_free(repository);
    return toJString(env, out);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_rajma_agent_git_GitNative_nativeLog(JNIEnv *env, jobject, jstring repoPath, jint limit) {
    std::string repo = toStdString(env, repoPath);
    git_libgit2_init();
    git_repository *repository = nullptr;
    if (git_repository_open(&repository, repo.c_str()) != 0) {
        return toJString(env, "error: cannot open repository");
    }
    git_revwalk *walker = nullptr;
    std::string out;
    if (git_revwalk_new(&walker, repository) == 0 && walker != nullptr) {
        git_revwalk_sorting(walker, GIT_SORT_TIME);
        git_revwalk_push_head(walker);
        git_oid oid{};
        int printed = 0;
        while (printed < limit && git_revwalk_next(&oid, walker) == 0) {
            git_commit *commit = nullptr;
            if (git_commit_lookup(&commit, repository, &oid) != 0) break;
            const char *message = git_commit_message(commit);
            char shortId[GIT_OID_SHA1_HEXSIZE + 1] = {0};
            git_oid_tostr(shortId, sizeof(shortId), &oid);
            out += std::string(shortId).substr(0, 7);
            out += " ";
            out += message ? message : "";
            out += "\n";
            git_commit_free(commit);
            ++printed;
        }
        git_revwalk_free(walker);
    }
    git_repository_free(repository);
    return toJString(env, out);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_rajma_agent_git_GitNative_nativeCommit(JNIEnv *env, jobject, jstring repoPath,
                                                jstring message) {
    std::string repo = toStdString(env, repoPath);
    std::string msg = toStdString(env, message);
    git_libgit2_init();
    git_repository *repository = nullptr;
    if (git_repository_open(&repository, repo.c_str()) != 0) {
        return toJString(env, "error: cannot open repository");
    }
    git_index *index = nullptr;
    git_signature *signature = nullptr;
    git_oid treeId{}, commitId{}, parentId{};
    std::string out;
    git_tree *tree = nullptr;
    git_commit *parent = nullptr;
    do {
        if (git_repository_index(&index, repository) != 0 ||
            git_index_write_tree(&treeId, index) != 0 ||
            git_tree_lookup(&tree, repository, &treeId) != 0) {
            out = "error: index";
            break;
        }
        if (git_signature_now(&signature, "Rajma Agent", "agent@rajma.local") != 0) {
            out = "error: signature";
            break;
        }
        int hasParent = git_revparse_single(reinterpret_cast<git_object **>(&parent),
                                            repository, "HEAD");
        if (hasParent == 0 && parent != nullptr) {
            parentId = *git_commit_id(parent);
            if (git_commit_create(&commitId, repository, "HEAD", signature, signature,
                                  nullptr, msg.c_str(), tree, 1, &parentId) != 0) {
                out = "error: commit create";
            }
        } else {
            if (git_commit_create(&commitId, repository, "HEAD", signature, signature,
                                  nullptr, msg.c_str(), tree, 0, nullptr) != 0) {
                out = "error: initial commit create";
            }
        }
        if (out.empty()) {
            char id[GIT_OID_SHA1_HEXSIZE + 1] = {0};
            git_oid_tostr(id, sizeof(id), &commitId);
            out = std::string("Committed ") + std::string(id).substr(0, 7) + ": " + msg;
        }
    } while (false);
    if (parent) git_commit_free(parent);
    if (tree) git_tree_free(tree);
    if (signature) git_signature_free(signature);
    if (index) git_index_free(index);
    git_repository_free(repository);
    return toJString(env, out);
}