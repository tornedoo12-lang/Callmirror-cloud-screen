package com.example.callmirror

/**
 * Pure Kotlin notification filter supporting optional per-app allowlist/blocklist and quiet hours.
 * Default state allows all apps and disables quiet hours so existing behavior is unchanged.
 */
object NotificationFilter {

    fun shouldMirror(
        packageName: String,
        allowlist: Set<String> = emptySet(),
        blocklist: Set<String> = emptySet(),
        quietHoursEnabled: Boolean = false,
        quietStartHour: Int = 23,
        quietEndHour: Int = 7,
        currentHour: Int = 12
    ): Boolean {
        if (packageName in blocklist) return false
        if (allowlist.isNotEmpty() && packageName !in allowlist) return false
        if (quietHoursEnabled && isInQuietHours(currentHour, quietStartHour, quietEndHour)) return false
        return true
    }

    fun isInQuietHours(currentHour: Int, startHour: Int, endHour: Int): Boolean {
        val h = currentHour.coerceIn(0, 23)
        val s = startHour.coerceIn(0, 23)
        val e = endHour.coerceIn(0, 23)
        return if (s <= e) h in s until e else (h >= s || h < e)
    }
}
