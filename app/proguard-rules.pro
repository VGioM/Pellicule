# ONNX Runtime : classes appelées depuis le code natif (JNI)
-keep class ai.onnxruntime.** { *; }
-keepclasseswithmembernames class * { native <methods>; }

# Messages d'erreur lisibles en cas de plantage
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
