package com.aistra.hail.app

import android.content.pm.ApplicationInfo
import com.aistra.hail.HailApp.Companion.app
import com.aistra.hail.R
import com.aistra.hail.utils.HPackages

class AppInfo(
    val packageName: String,
    var pinned: Boolean = false,
    var whitelisted: Boolean = false,
    val tagIdList: MutableList<Int> = mutableListOf(0),
    val cloneUserId: Int? = null
) {
    enum class State { NOT_FOUND, UNFROZEN, FROZEN }

    val applicationInfo: ApplicationInfo? get() = HPackages.getApplicationInfoOrNull(packageName)
    var cloneState: State = State.UNFROZEN
    val name: CharSequence
        get() {
            val label = applicationInfo?.loadLabel(app.packageManager) ?: packageName
            return cloneUserId?.let { app.getString(R.string.clone_home_name, label, it) } ?: label
        }
    val state
        get() = if (cloneUserId != null) cloneState else when {
            applicationInfo == null -> State.NOT_FOUND
            AppManager.isAppFrozen(packageName) -> State.FROZEN
            else -> State.UNFROZEN
        }

    override fun equals(other: Any?): Boolean = other is AppInfo && other.packageName == packageName && other.cloneUserId == cloneUserId
    override fun hashCode(): Int = 31 * packageName.hashCode() + (cloneUserId ?: -1)
}