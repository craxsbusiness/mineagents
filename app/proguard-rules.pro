# ---------------------------------------------------------------------------
# Rajma release rules. Kept minimal but complete: every component that is
# reached reflectively (JNI, kotlinx.serialization, WorkManager, ViewModels,
# reflection-based tool description in LiteRT-LM) survives shrinking.
# ---------------------------------------------------------------------------

# LiteRT-LM ships JNI glue that R8 cannot see through. The tool bridge uses
# Kotlin reflection to build JSON schema descriptions from annotated classes,
# so the whole package is kept verbatim.
-keep class com.google.ai.edge.litertlm.** { *; }
-keepclassmembers class com.google.ai.edge.litertlm.** { *; }
-keep class com.google.ai.edge.litert.** { *; }
-keepclassmembers class com.google.ai.edge.litert.** { *; }
-dontwarn com.google.ai.edge.litertlm.**
-dontwarn com.google.ai.edge.litert.**

# Our JNI entry points (com.rajma.agent.terminal.PtyBridge / git.GitNative).
-keep class com.rajma.agent.terminal.PtyBridge { *; }
-keep class com.rajma.agent.git.GitNative { *; }

# Gson / kotlin-reflect are pulled in by LiteRT-LM's tool schema machinery.
-keep class com.google.gson.** { *; }
-keepclassmembers class com.google.gson.** { *; }
-dontwarn com.google.gson.**
-dontwarn sun.misc.Unsafe
-dontwarn java.lang.management.**
-keep class kotlin.reflect.** { *; }
-dontwarn kotlin.reflect.**

# JGit: optional slf4j + JavaEWAH integrations referenced reflectively.
-dontwarn org.slf4j.**
-dontwarn org.eclipse.jgit.internal.storage.file.**
-dontwarn com.googlecode.javaewah.**
# JGit's JVM-only integrations that are absent on the Android runtime. R8 sees
# the references statically but the code paths are guarded at runtime:
#   javax.management.*  -> org.eclipse.jgit.util.Monitoring (JMX MBean server)
#   org.ietf.jgss.*     -> org.eclipse.jgit.transport.HttpAuthMethod$Negotiate
#                          (Kerberos/SPNEGO HTTP auth)
# Neither is available on Android, so R8 must not fail the release build over them.
-dontwarn javax.management.**
-dontwarn org.ietf.jgss.**

# OkHttp ships optional Okio/Conscrypt integrations referenced reflectively.
-dontwarn okhttp3.internal.platform.**
-dontwarn okhttp3.internal.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# WorkManager + AndroidX Startup resolve their classes by name.
-keep class * extends androidx.work.ListenableWorker { *; }
-keep class androidx.work.impl.** { *; }
-dontwarn androidx.work.impl.**

# ViewModels are instantiated reflectively by androidx.lifecycle.
-keep class com.rajma.agent.ui.**.*ViewModel { *; }

# Kotlinx serialization: keep generated serializers and their companions,
# plus the @Serializable properties themselves.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclasseswithmembers class com.rajma.agent.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers class com.rajma.agent.** {
    *** Companion;
}
-keep,includedescriptorclasses class com.rajma.agent.**$$serializer { *; }