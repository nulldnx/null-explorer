# App code
-keep class com.nulldnx.explorer.** { *; }

# Optimizations
-repackageclasses ''
-allowaccessmodification

# SMBJ & dependencies
-keep class com.hierynomus.smbj.** { *; }
-dontwarn com.hierynomus.smbj.**
-dontwarn org.bouncycastle.**
-dontwarn net.engio.mbassador.**
-dontwarn net.engio.mbassy.**
-dontwarn org.slf4j.**
-dontwarn javax.el.**
-dontwarn javax.**

# Commons Net rules
-keep class org.apache.commons.net.ftp.** { *; }
-dontwarn org.apache.commons.net.**

# AndroidX / Coroutines
-dontwarn kotlinx.coroutines.**

# Google Play Services Auth
-keep class com.google.android.gms.auth.** { *; }
-dontwarn com.google.android.gms.auth.**
