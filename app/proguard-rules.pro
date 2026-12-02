# Media3 and Compose supply their reflection keep rules as AAR consumer rules.
# libmpv resolves its Java bridge and observers through JNI.
-keep class dev.jdtech.mpv.** { *; }
