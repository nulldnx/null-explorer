# App code
-keep class com.nulldnx.explorer.** { *; }

# Keep reflection attributes needed by SMBJ and MBassador
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# SMBJ & all Hierynomus modules (smbj, mssmb, mssmb2, msfscc, msdtyp, protocol, ntlm, asn1)
-keep class com.hierynomus.** { *; }
-dontwarn com.hierynomus.**

# MBassador event bus (critical for SMBJ connection & async handlers)
-keep class net.engio.mbassy.** { *; }
-dontwarn net.engio.mbassy.**
-keep class net.engio.mbassador.** { *; }
-dontwarn net.engio.mbassador.**
-keepclassmembers class * {
    @net.engio.mbassy.listener.Handler <methods>;
    @net.engio.mbassy.listener.Listener <methods>;
    public <init>(net.engio.mbassy.subscription.SubscriptionContext);
}

# BouncyCastle (crypto for SMB2/SMB3)
-dontwarn org.bouncycastle.**

# Logging & other dependencies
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
