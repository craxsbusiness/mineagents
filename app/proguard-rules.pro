# LiteRT-LM ships JNI glue that R8 cannot see through.
-keep class com.google.ai.edge.litertlm.** { *; }
-keepclassmembers class com.google.ai.edge.litertlm.** { *; }

# Keep our JNI entry points (com.rajma.agent.terminal.PtyBridge / git.GitNative).
-keep class com.rajma.agent.terminal.PtyBridge { *; }
-keep class com.rajma.agent.git.GitNative { *; }

# OkHttp ships optional Okio/Conscrypt integrations referenced reflectively.
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Kotlinx serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class com.rajma.agent.** {
    *** Companion;
}
-keepclasseswithmembers class com.rajma.agent.** {
    kotlinx.serialization.KSerializer serializer(...);
}