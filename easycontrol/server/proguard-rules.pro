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
# 仅保留当前 app 实际调用的 4 个 app_process 独立入口（投屏流已迁移至 scrcpy-server）
-keep class top.saymzx.easycontrol.server.helper.AppListHelper {
    main(java.lang.String[]);
}
-keep class top.saymzx.easycontrol.server.helper.ImePolicyHelper {
    main(java.lang.String[]);
}
-keep class top.saymzx.easycontrol.server.helper.ScreenOffControlHelper {
    main(java.lang.String[]);
}
-keep class top.saymzx.easycontrol.server.helper.LauncherHostHelper {
    main(java.lang.String[]);
}
-keep class top.saymzx.easycontrol.server.ScrcpyLauncher {
    main(java.lang.String[]);
}