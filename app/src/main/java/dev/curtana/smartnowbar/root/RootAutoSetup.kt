package dev.curtana.smartnowbar.root

import android.content.Context

object RootAutoSetup {
    private val safeComponentRegex = Regex("""^[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+$""")
    private val safePackageRegex = Regex("""^[a-zA-Z][a-zA-Z0-9_]*(?:\.[a-zA-Z0-9_]+)+$""")
    private val safePermRegex = Regex("""^android\.permission\.[A-Z0-9_]+$""")
    private val safeSettingKeyRegex = Regex("""^[a-z0-9_]{3,80}$""")
    private const val PREFS = "smart_now_bar_root_backup"
    private const val KEY_ORIG_MEDIA_LOCK = "orig_media_lock_value"

    suspend fun grantRuntimePermission(packageName: String, permission: String): Result<Unit> {
        if (!safePackageRegex.matches(packageName) || !safePermRegex.matches(permission)) {
            return Result.failure(IllegalArgumentException("Invalid package or permission"))
        }
        val first = RootShell.exec("pm grant --user 0 '$packageName' '$permission'")
        if (first.isSuccess) return first.map { }
        return RootShell.exec("pm grant '$packageName' '$permission'").map { }
    }

    suspend fun inspectPermissionFlags(packageName: String, permission: String): String {
        if (!safePackageRegex.matches(packageName) || !safePermRegex.matches(permission)) return "invalid"
        return RootShell.exec("dumpsys package '$packageName' | grep -m1 '$permission'").getOrDefault("unavailable")
    }

    suspend fun enableNotificationListener(component: String): Result<Unit> {
        if (!safeComponentRegex.matches(component)) {
            return Result.failure(IllegalArgumentException("Invalid listener component"))
        }
        return RootShell.exec("cmd notification allow_listener '$component'").map { }
    }

    suspend fun enableAccessibilityService(component: String): Result<Unit> {
        if (!safeComponentRegex.matches(component)) {
            return Result.failure(IllegalArgumentException("Invalid accessibility component"))
        }
        val current = RootShell.exec("settings get secure enabled_accessibility_services")
            .getOrDefault("")
            .trim()
        val entries = current
            .takeIf { it.isNotBlank() && it != "null" }
            ?.split(':')
            ?.filter { it.isNotBlank() && safeComponentRegex.matches(it) }
            ?.toMutableList()
            ?: mutableListOf()

        if (component !in entries) {
            entries.add(component)
        }
        val joined = entries.joinToString(":")
        return RootShell.exec(
            "settings put secure enabled_accessibility_services '$joined' && " +
                "settings put secure accessibility_enabled 1"
        ).map { }
    }

    suspend fun setNativeLockScreenMediaHidden(
        context: Context,
        secureKey: String,
        hideNative: Boolean
    ): Result<Unit> {
        val key = secureKey.trim()
        if (!safeSettingKeyRegex.matches(key)) {
            return Result.failure(IllegalArgumentException("Enter a valid lowercase setting key first"))
        }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val backupKey = "${KEY_ORIG_MEDIA_LOCK}_$key"
        return if (hideNative) {
            if (!prefs.contains(backupKey)) {
                val original = RootShell.exec("settings get secure '$key'").getOrDefault("1").trim()
                val safeOrig = if (original in setOf("0", "1")) original else "1"
                prefs.edit().putString(backupKey, safeOrig).apply()
            }
            RootShell.exec("settings put secure '$key' 0").map { }
        } else {
            val restore = prefs.getString(backupKey, "1")?.takeIf { it in setOf("0", "1") } ?: "1"
            prefs.edit().remove(backupKey).apply()
            RootShell.exec("settings put secure '$key' '$restore'").map { }
        }
    }
}
