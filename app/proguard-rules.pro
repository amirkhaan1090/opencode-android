# kotlinx.serialization models are looked up by generated serializers; keep the API model package intact
-keep class ir.opencodeapp.api.** { *; }
-keep class ir.opencodeapp.remote.ServerConfig { *; }
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
