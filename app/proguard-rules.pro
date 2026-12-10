# Release shrinking rules for Zigs.
# The Rust bridges register JNI symbols by class and method name (Java_app_zigs_android_<Class>_dispatch),
# so keep every class that declares native methods together with those method names.
-keepclasseswithmembernames,includedescriptorclasses class app.zigs.android.** {
    native <methods>;
}

# libtor.so reads and writes these TorService fields by name via JNI.
-keepclassmembers class org.torproject.jni.TorService {
    long torConfiguration;
    int torControlFd;
}
