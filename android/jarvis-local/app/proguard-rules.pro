# Jarvis: what R8 cannot see on its own. The Anthropic SDK, OkHttp and
# Kotlin bring their own rules inside their jars (META-INF/proguard).

# llama.cpp, through our JNI: the C++ symbols are named after this class and its methods.
-keep class com.openjarvis.jarvis.llm.LlamaNative { *; }

# Vosk calls its native library through JNA, which finds classes, methods and
# fields by name with reflection.
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class org.vosk.** { *; }
-dontwarn java.awt.**

# ONNX Runtime (the "Ei, Jarvis" detector): its native code creates these Java objects by name.
-keep class ai.onnxruntime.** { *; }

# Stack traces stay readable in the activity log.
-keepattributes SourceFile,LineNumberTable

# Compile-time annotation in OpenTelemetry (pulled in by the SDK; a no-op without an OpenTelemetry SDK).
-dontwarn com.google.auto.value.**
