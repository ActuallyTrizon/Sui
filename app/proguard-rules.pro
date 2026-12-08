# Sui release rules.

# The native engine registers its methods from C++ in JNI_OnLoad, but keep the
# holder object and its members reachable so R8 never renames or strips them.
-keep class com.sui.recorder.core.nativebridge.NativeEngine { *; }
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# Shizuku talks to the provider via reflection and ContentProvider authorities.
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }

# Kotlin coroutines internals are safe to keep as-is.
-dontwarn kotlinx.coroutines.**
