# Keep JNA and UniFFI generated bindings in minified qa / release builds
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.Structure {
    public <fields>;
}
-keep class app.shuno.voice.ffi.** { *; }
-dontwarn com.sun.jna.**
-dontwarn java.awt.**
