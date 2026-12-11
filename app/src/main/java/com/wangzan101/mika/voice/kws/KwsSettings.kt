package com.wangzan101.mika.voice.kws

import android.content.Context

/** 唤醒词开关。默认关:常驻听麦耗电,必须用户主动开。 */
object KwsSettings {
    private const val PREFS = "mika_kws"
    private const val KEY_ENABLED = "enabled"

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, on).apply()
    }
}
