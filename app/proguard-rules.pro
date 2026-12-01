# The JNI functions in dsden_jni.cpp are looked up by class and method name.
-keep class com.quillandcell.dsden.emu.NativeCore { *; }

# Archive libraries reference optional pieces we don't ship (desktop APIs, extra codecs).
-dontwarn org.brotli.**
-dontwarn com.github.luben.zstd.**
-dontwarn org.objectweb.asm.**
-dontwarn org.osgi.**
-dontwarn org.slf4j.**
-dontwarn java.awt.**
-dontwarn javax.**
-dontwarn java.lang.management.**
