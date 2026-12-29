# Open source app: keep readable names so crash reports make sense.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable

# Called from native code.
-keep class org.opencv.** { *; }
-keep class com.google.ai.edge.litert.** { *; }
-keep class org.tensorflow.lite.** { *; }
-dontwarn com.google.ai.edge.litert.**
-dontwarn org.opencv.**
