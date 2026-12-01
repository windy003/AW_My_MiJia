# Keep kotlinx.serialization generated serializers.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** { *; }
-keep,includedescriptorclasses class miwu.**$$serializer { *; }
-keepclassmembers class miwu.** { *** Companion; }
-keepclasseswithmembers class miwu.** { kotlinx.serialization.KSerializer serializer(...); }
-keep class miwu.miot.model.** { *; }

# OkHttp / Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
