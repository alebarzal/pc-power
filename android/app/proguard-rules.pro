# kotlinx.serialization: conserva los serializadores generados.
-keepattributes *Annotation*, InnerClasses
-keepclassmembers class com.pcpower.app.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.pcpower.app.**$$serializer { *; }
