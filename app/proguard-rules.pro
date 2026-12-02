# sherpa-onnx JNI 呼叫會透過反射讀取 Kotlin 設定類別欄位與建構子，必須完整保留。
-keep class com.k2fsa.sherpa.onnx.** { *; }
-dontwarn com.k2fsa.sherpa.onnx.**

# kotlinx.serialization 編解碼器與本 App 的 @Serializable 資料類別。
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keep @kotlinx.serialization.Serializable class com.va.voiceassistant.** { *; }
-keep,includedescriptorclasses class com.va.voiceassistant.**$$serializer { *; }
-keepclassmembers @kotlinx.serialization.Serializable class com.va.voiceassistant.** {
    *** Companion;
}

# 保留堆疊追蹤檔名與行號以便診斷。
-keepattributes SourceFile,LineNumberTable
