-keepattributes *Annotation*, InnerClasses
-keepclassmembers class dev.mediacenter.jf.data.** { *** Companion; }
-keepclasseswithmembers class dev.mediacenter.jf.data.** { kotlinx.serialization.KSerializer serializer(...); }
-dontwarn org.slf4j.**
# Screens keep their names, so the log says which one was slow to open.
-keepnames class dev.mediacenter.jf.ui.*Dest
