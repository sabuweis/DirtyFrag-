# Keep native method names — exp.c binds to them via JNI.
-keepclasseswithmembernames class * {
    native <methods>;
}

# Keep the app package: exp.c does FindClass("com/li/df/IReporter") and
# view binding generates com.li.df.databinding.* referenced reflectively.
-keep class com.li.df.** { *; }
-keep class com.li.df.databinding.** { *; }

# Keep click-handler wiring used by Material components.
-keepclassmembers class * {
    void *Click(...);
}

-dontwarn com.li.df.**