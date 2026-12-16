# Project-specific R8 rules. Default Android and library consumer rules apply automatically.

# LiteRT-LM talks to its native runtime through JNI; do not rename or strip these classes.
-keep class com.google.ai.edge.litertlm.** { *; }

# kmp-ai calls back into Kotlin from llama.cpp through JNI.
-keep class io.github.fadizg.kmpai.llm.** { *; }

-keepclasseswithmembernames class * {
    native <methods>;
}

# PDFBox-Android loads fonts and PDF resources dynamically, and BouncyCastle registers
# security providers by name. Keep both intact in release builds.
-keep class com.tom_roush.** { *; }
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**
-dontwarn com.tom_roush.**
