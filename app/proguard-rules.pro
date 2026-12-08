# The manifest keeps the IME service and settings activity.
# ONNX Runtime's native code calls back into its Java classes by name.
-keep class ai.onnxruntime.** { *; }
