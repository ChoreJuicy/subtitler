# 保留 sherpa-onnx JNI 类与方法
-keep class com.k2fsa.sherpa.onnx.** { *; }
-dontwarn com.k2fsa.sherpa.onnx.**

# 保留字幕君 llama.cpp JNI 封装
-keep class com.zimujun.app.pipeline.LlamaMtEngine {
    native <methods>;
}
