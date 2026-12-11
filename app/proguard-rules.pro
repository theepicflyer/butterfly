# The manifest keeps the IME service and settings activity.
# The model runtime's JNI functions are named after NativeLm's class and methods.
-keep class io.github.theepicflyer.butterfly.lm.NativeLm { native <methods>; }
