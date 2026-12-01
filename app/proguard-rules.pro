# R8 rules for PdfBox-Android, ML Kit Text Recognition, DataStore, and Compose
-dontwarn java.awt.**
-dontwarn javax.imageio.**
-dontwarn javax.xml.**
-dontwarn org.bouncycastle.**
-dontwarn org.apache.commons.logging.**
-dontwarn sun.misc.**

-keep class com.tom_roush.pdfbox.pdmodel.font.** { *; }
-keep class com.tom_roush.fontbox.** { *; }
-keep class com.google.mlkit.vision.text.** { *; }
