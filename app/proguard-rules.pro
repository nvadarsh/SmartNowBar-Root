# Keep Android components declared in AndroidManifest.xml
-keep public class dev.curtana.smartnowbar.ui.MainActivity
-keep public class dev.curtana.smartnowbar.service.NowBarNotificationService
-keep public class dev.curtana.smartnowbar.overlay.NowBarAccessibilityService

# Strip verbose debug logs in release builds
-assumenosideeffects class android.util.Log {
    public static int d(...);
    public static int v(...);
}
