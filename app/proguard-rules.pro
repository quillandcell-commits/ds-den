# The JNI functions in dsden_jni.cpp are looked up by class and method name.
-keep class com.quillandcell.dsden.emu.NativeCore { *; }

# .7z support: keep the archive reader and every compression codec it may pick at runtime,
# so the shrunk release build opens .7z files exactly like the debug build.
-keep class org.apache.commons.compress.archivers.sevenz.** { *; }
-keep class org.apache.commons.compress.compressors.** { *; }
-keep class org.tukaani.xz.** { *; }

# Archive libraries reference optional pieces we don't ship (desktop APIs, extra codecs).
-dontwarn org.brotli.**
-dontwarn com.github.luben.zstd.**
-dontwarn org.objectweb.asm.**
-dontwarn org.osgi.**
-dontwarn org.slf4j.**
-dontwarn java.awt.**
-dontwarn javax.**
-dontwarn java.lang.management.**
