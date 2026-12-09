# Keep the tinyasr JNI bridge: it is loaded by name via System.loadLibrary.
-keepclasseswithmembernames class com.stbot.** {
    native <methods>;
}
-keep class com.stbot.stt.TinyAsrNative { *; }
