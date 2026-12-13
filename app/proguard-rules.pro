# AuraMusic TV Release ProGuard / R8 Keep Rules

# Kotlinx Serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.auramusic.tv.**$$serializer { *; }
-keepclassmembers class com.auramusic.tv.** {
    *** Companion;
}
-keepclasseswithmembers class com.auramusic.tv.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# SMBJ (SMB2/3 reflection & BouncyCastle/ASN.1)
-keep class com.hierynomus.** { *; }
-dontwarn com.hierynomus.**

# Ktor Embedded CIO Server
-keep class io.ktor.** { *; }
-dontwarn io.ktor.**

# Media3 ExoPlayer & AudioProcessor
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**

# Room Entities & DAOs
-keep class com.auramusic.tv.core.data.db.** { *; }

# ZXing QR
-keep class com.google.zxing.** { *; }

# SMBJ event bus (net.engio.mbassy) has optional Apache EL / javax.el integration that is not
# shipped on Android. R8 full-mode flags these as missing classes -> suppress explicitly.
-dontwarn javax.el.BeanELResolver
-dontwarn javax.el.ELContext
-dontwarn javax.el.ELResolver
-dontwarn javax.el.ExpressionFactory
-dontwarn javax.el.FunctionMapper
-dontwarn javax.el.ValueExpression
-dontwarn javax.el.VariableMapper
-dontwarn javax.el.**
-dontwarn javax.script.**
-dontwarn net.engio.mbassy.**

# BouncyCastle / ASN.1 optional JDK providers referenced by SMBJ at runtime via reflection.
-dontwarn org.bouncycastle.**
-dontwarn javax.naming.**

# Ktor CIO / coroutines optional SLF4J backends
-dontwarn org.slf4j.**
-dontwarn kotlinx.coroutines.debug.**
