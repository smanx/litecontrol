# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile
# 注意：不要用 -keep class top.saymzx.easycontrol.* 整包保留——
# 应用内不存在对自身类的反射调用（仅反射 Android framework 类），Manifest 组件由 AAPT 规则自动保留。
# 整包保留会让 R8 无法裁剪/缩短类名，导致 classes.dex 膨胀数倍；仅保留必要的 Parcelable 协议。
-keep class * implements android.os.Parcelable {
  public static final android.os.Parcelable$Creator *;
}

# 缩小 dex：允许跨包访问以增强内联/裁剪优化（实测 -repackageclasses 反而让压缩后 dex 略增，故不启用）
-allowaccessmodification