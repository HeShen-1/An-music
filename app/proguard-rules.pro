# Keep model classes and enums used for JSON persistence and rememberSaveable
-keep class com.anmusic.player.model.** { *; }
-keepclassmembers enum com.anmusic.player.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keep class com.anmusic.player.viewmodel.AnMusicViewModel {
    public <init>(android.app.Application);
}
