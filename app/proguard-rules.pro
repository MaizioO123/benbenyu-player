# R8 规则（beta 起启用 isMinifyEnabled / isShrinkResources）
#
# 原则：只保留"通过 JNI / 反射被访问、R8 看不到"的东西；其余交给 R8 正常收缩，
# 别整包 keep（那等于没开 R8）。

# ---------- libVLC ----------
# JNI 层按类名/方法名反射调用，R8 改了名字 native 侧就找不到。
-keep class org.videolan.libvlc.** { *; }
-keep class org.videolan.libvlc.util.** { *; }
-keepclassmembers class org.videolan.libvlc.** {
    native <methods>;
    *** onNative***(...);
}
# libVLC 的事件监听器/接口由 native 回调
-keep interface org.videolan.libvlc.MediaPlayer$EventListener { *; }
-keep class org.videolan.libvlc.interfaces.** { *; }
-dontwarn org.videolan.**

# ---------- jcifs-ng（列目录用，反射 + 配置属性） ----------
-keep class jcifs.** { *; }
-keep class org.bouncycastle.** { *; }
-dontwarn jcifs.**
-dontwarn org.bouncycastle.**

# ---------- SLF4J（jcifs-ng 的日志门面，运行期找不到实现会 warn） ----------
-dontwarn org.slf4j.**
-keep class org.slf4j.** { *; }

# ---------- AndroidX MediaSession / 通知 ----------
# MediaSessionCompat 的回调通过 binder 反射实例化
-keep class android.support.v4.media.session.** { *; }
-keep class androidx.media.** { *; }

# ---------- 我们的 Composable / 数据类 ----------
# Compose 不需要额外规则；SettingsScreen 通过枚举名字符串恢复设置，保留枚举成员名
-keepclassmembers enum com.mxlike.player.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
    <fields>;
}

# ---------- 调试信息 ----------
# 崩溃栈要能看出是哪个文件哪一行（体积增加有限，排查收益大）
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
