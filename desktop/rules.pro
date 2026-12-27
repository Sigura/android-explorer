# okio (under DataStore) uses JDK 21 virtual threads when they exist and falls back otherwise;
# the classes aren't in the JDK 17 runtime this app ships.
-dontwarn java.lang.Thread$Builder
-dontwarn java.lang.Thread$Builder$*

# ProGuard's optimiser turns okio's Source returns into ones the JVM rejects (VerifyError: Bad return type).
-keep class okio.** { *; }
