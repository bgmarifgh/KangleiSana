package com.kanglei.sana.core.security

import android.app.Activity
import android.view.WindowManager

object SecureFlagController {

    fun enable(activity: Activity) {
        activity.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    fun disable(activity: Activity) {
        activity.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    fun isActive(activity: Activity): Boolean {
        val flags = activity.window?.attributes?.flags ?: 0
        return (flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
    }
}
