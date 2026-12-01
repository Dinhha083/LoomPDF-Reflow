# R8 rules for PdfBox-Android, Room, DataStore, and Compose
-dontwarn java.awt.**
-dontwarn javax.imageio.**
-dontwarn javax.xml.**
-dontwarn org.bouncycastle.**
-dontwarn org.apache.commons.logging.**
-dontwarn sun.misc.**
-dontwarn com.gemalto.jp2.**

-keep class com.tom_roush.pdfbox.pdmodel.font.** { *; }
-keep class com.tom_roush.fontbox.** { *; }
