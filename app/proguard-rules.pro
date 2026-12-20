# SQLCipher uses JNI and must keep its classes.
-keep class net.zetetic.database.** { *; }
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**
