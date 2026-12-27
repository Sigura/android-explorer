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
