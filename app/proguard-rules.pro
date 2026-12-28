# Compose, Coil and Media3 ship their own consumer rules.
# Commons Compress (archives, todo §14.1): pack200, Brotli and Zstandard need libraries the app doesn't
# ship; it reads only ZIP, 7z, tar, gzip, xz and bzip2.
-dontwarn org.apache.commons.compress.harmony.pack200.**
-dontwarn org.objectweb.asm.**
-dontwarn org.brotli.dec.**
-dontwarn com.github.luben.zstd.**
