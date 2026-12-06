# Keep native method names — exp.c binds to them via JNI.
-keepclasseswithmembernames class * {
    native <methods>;
}

# Keep the app package: custom views are inflated by name from XML,
# FragmentManager instantiates the license dialog reflectively, and view
# binding generates com.li.CoreSU.databinding.* referenced reflectively.
-keep class com.li.CoreSU.** { *; }
-keep class com.li.CoreSU.databinding.** { *; }

# Keep click-handler wiring used by Material components.
-keepclassmembers class * {
    void *Click(...);
}

-dontwarn com.li.CoreSU.**
