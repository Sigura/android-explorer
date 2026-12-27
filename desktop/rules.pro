# okio (under DataStore) uses JDK 21 virtual threads when they exist and falls back otherwise;
# the classes aren't in the JDK 17 runtime this app ships.
-dontwarn java.lang.Thread$Builder
-dontwarn java.lang.Thread$Builder$*

# ProGuard's optimiser turns okio's Source returns into ones the JVM rejects (VerifyError: Bad return type).
-keep class okio.** { *; }

# sqlite-jdbc (meta.db): its native library calls back into these classes by name, and
# DriverManager finds the driver through META-INF/services.
-keep class org.sqlite.** { *; }
-dontwarn org.slf4j.**
-dontwarn org.graalvm.nativeimage.**
# gst1-java-core (LGPL-3.0) ships unchanged, so it can be swapped for another build; JNA and it find
# their classes by reflection.
-keep class org.freedesktop.gstreamer.** { *; }
-keep class com.sun.jna.** { *; }
-dontwarn org.freedesktop.gstreamer.**
-dontwarn com.sun.jna.**
# PDFBox (PDF pages): it finds fonts, filters and its resources (glyph lists, CMaps, AFM metrics) by
# name, and commons-logging finds its logger by reflection.
-keep class org.apache.pdfbox.** { *; }
-keep class org.apache.fontbox.** { *; }
-keep class org.apache.commons.logging.** { *; }
-dontwarn org.apache.pdfbox.**
-dontwarn org.apache.fontbox.**
-dontwarn org.apache.commons.logging.**
