package com.wangzan101.mika.hook

import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 模块自己的界面:让用户看清它有没有生效、两项能力开没开、Mika 的证书配没配。
 *
 * 不做开关:Mika 抓包时自己推配置,用户不需要在这里手动点。这里只负责"看一眼状态"。
 */
class ModuleActivity : Activity() {

    private lateinit var body: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 96, 48, 48) }
        body = TextView(this).apply { textSize = 15f }
        root.addView(ScrollView(this).apply { addView(body) })
        setContentView(root)
        render()
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        val sb = StringBuilder()
        sb.appendLine(getString(R.string.status_title))
        sb.appendLine(if (ModuleState.loaded) getString(R.string.status_active) else getString(R.string.status_inactive))
        if (!ModuleState.loaded) {
            sb.appendLine()
            sb.appendLine(getString(R.string.status_not_loaded))
        }
        sb.appendLine()
        sb.appendLine(getString(R.string.trust_title))
        sb.appendLine(getString(R.string.trust_desc))
        sb.appendLine()
        sb.appendLine(getString(R.string.crypto_title))
        sb.appendLine(getString(R.string.crypto_desc))
        sb.appendLine()
        sb.appendLine(getString(R.string.ca_title))
        sb.appendLine(if (ModuleState.caConfigured) getString(R.string.ca_ok) else getString(R.string.ca_missing))
        sb.appendLine()
        sb.appendLine(getString(R.string.log_title))
        val logs = recentLogs()
        if (logs.isEmpty()) sb.appendLine(getString(R.string.log_empty)) else logs.forEach { sb.appendLine(it) }
        body.text = sb.toString()
    }

    /**
     * 读最近的模块日志。模块写在 logcat 里(前缀 MikaHook),这里用 logcat 命令读回来。
     * 没有权限或读不到时返回空,不报错——这只是给人看的状态,不是功能。
     */
    private fun recentLogs(): List<String> = runCatching {
        val p = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-t", "40", "-s", "MikaHook"))
        val out = p.inputStream.bufferedReader().readLines()
        p.waitFor()
        out.takeLast(20)
    }.getOrElse {
        Log.w("MikaHook", "cannot read logcat: ${it.message}")
        emptyList()
    }
}

/** 模块在这台手机上有没有被加载过、证书配没配。只读状态,进程内共享。 */
object ModuleState {
    /** 有没有任何进程加载过这个模块。 */
    @Volatile var loaded: Boolean = false

    /** Mika 有没有把根证书推过来。 */
    @Volatile var caConfigured: Boolean = false
}
