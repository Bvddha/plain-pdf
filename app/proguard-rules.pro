# PdfBox is only touched when saving. Keep it whole: it uses reflection in a few
# places and the save path can't be exercised by the shrinker.
-keep class com.tom_roush.** { *; }
-dontwarn com.tom_roush.**
-dontwarn org.bouncycastle.**
-dontwarn com.gemalto.jp2.**
