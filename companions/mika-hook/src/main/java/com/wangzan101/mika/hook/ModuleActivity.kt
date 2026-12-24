package com.wangzan101.mika.hook

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 模块自己的只读状态页:看清它有没有生效、根证书配没配、最近写了什么。
 * 桌面不放图标,从 LSPosed 的模块页点「打开模块」进来即可。
 *
 * 不做开关:Mika 抓包时自己推配置,用户不需要在这里手动点。
 */
class ModuleActivity : Activity() {

    private lateinit var body: LinearLayout
    private var dark = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(if (dark) 0xFF0F1116.toInt() else 0xFFF4F5F8.toInt())
        }
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply {
            addView(body, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        scroll.layoutParams = LinearLayout.LayoutParams(MATCH, 0, 1f)
        page.addView(scroll)
        setContentView(page)
        render()
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        body.removeAllViews()
        val pad = dp(20)
        val bg = if (dark) 0xFF1A1D24.toInt() else 0xFFFFFFFF.toInt()
        val stroke = if (dark) 0xFF2C303B.toInt() else 0xFFE4E7EE.toInt()
        val textPrimary = if (dark) 0xFFF2F4F8.toInt() else 0xFF171A21.toInt()
        val textSecondary = if (dark) 0xFF9BA3B4.toInt() else 0xFF667085.toInt()

        body.addView(header(pad, textPrimary, textSecondary))

        val active = ModuleState.loaded
        body.addView(card(pad, bg, stroke) {
            addView(section(getString(R.string.status_title), textPrimary, textSecondary))
            addView(statusBadge(active, getString(if (active) R.string.status_active else R.string.status_inactive)))
            if (!active) addView(paragraph(getString(R.string.status_not_loaded), textSecondary))
        })

        val caOk = ModuleState.caConfigured
        body.addView(card(pad, bg, stroke) {
            addView(section(getString(R.string.ca_title), textPrimary, textSecondary))
            addView(statusBadge(caOk, getString(if (caOk) R.string.ca_ok else R.string.ca_missing)))
            addView(paragraph(getString(R.string.ca_desc), textSecondary))
        })

        body.addView(card(pad, bg, stroke) {
            addView(section(getString(R.string.log_title), textPrimary, textSecondary))
            val logs = recentLogs()
            addView(logBox(logs, textSecondary))
            if (logs.isEmpty()) addView(paragraph(getString(R.string.log_empty), textSecondary))
        })

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(4), 0, dp(24))
        }
        actions.addView(actionButton(getString(R.string.log_clear), bg, stroke, textSecondary) {
            runCatching { Runtime.getRuntime().exec(arrayOf("logcat", "-c", "-s", "MikaHook")) }
            render()
        })
        actions.addView(actionButton(getString(R.string.refresh), bg, stroke, textPrimary) { render() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(10) })
        body.addView(actions)
    }

    private fun header(pad: Int, primary: Int, secondary: Int): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(pad, dp(40), pad, dp(20))
        addView(TextView(this@ModuleActivity).apply {
            text = getString(R.string.module_name)
            setTextColor(primary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        })
        addView(TextView(this@ModuleActivity).apply {
            text = getString(R.string.module_description)
            setTextColor(secondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(6), 0, 0)
        })
    }

    private fun card(pad: Int, bg: Int, stroke: Int, build: LinearLayout.() -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = rounded(bg, stroke, dp(20))
            val lp = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) }
            layoutParams = lp
            build()
        }

    private fun section(title: String, primary: Int, secondary: Int): TextView = TextView(this).apply {
        text = title
        setTextColor(primary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        setPadding(0, 0, 0, dp(10))
    }

    private fun statusBadge(ok: Boolean, label: String): LinearLayout {
        val tint = if (ok) 0xFF2ED3A0.toInt() else 0xFFF2A93B.toInt()
        val pillBg = if (ok) 0x182ED3A0 else 0x18F2A93B
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(pillBg, Color.TRANSPARENT, dp(12))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            addView(TextView(this@ModuleActivity).apply {
                text = "●"
                setTextColor(tint)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(0, 0, dp(7), 0)
            })
            addView(TextView(this@ModuleActivity).apply {
                text = label
                setTextColor(tint)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            })
        }
    }

    private fun paragraph(text: String, color: Int): TextView = TextView(this).apply {
        this.text = text
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setPadding(0, dp(10), 0, 0)
        setLineSpacing(dp(3).toFloat(), 1f)
    }

    private fun logBox(logs: List<String>, secondary: Int): TextView = TextView(this).apply {
        val box = if (dark) 0xFF11141A.toInt() else 0xFFF7F8FA.toInt()
        val border = if (dark) 0xFF262B35.toInt() else 0xFFE4E7EE.toInt()
        background = rounded(box, border, dp(14))
        text = logs.joinToString("\n").ifEmpty { "—" }
        setTextColor(secondary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        typeface = android.graphics.Typeface.MONOSPACE
        setPadding(dp(12), dp(10), dp(12), dp(10))
        setLineSpacing(dp(2).toFloat(), 1f)
        layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) }
    }

    private fun actionButton(label: String, bg: Int, stroke: Int, color: Int, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            setTextColor(color)
            textSize = 13f
            background = rounded(bg, stroke, dp(12))
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setOnClickListener { onClick() }
        }

    private fun rounded(fill: Int, stroke: Int, radius: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(fill)
            cornerRadius = radius.toFloat()
            if (stroke != Color.TRANSPARENT) setStroke(1, stroke)
        }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    /**
     * 读最近的模块日志。模块写在 logcat 里(前缀 MikaHook),这里用 logcat 命令读回来。
     * 没有权限或读不到时返回空,不报错——这只是给人看的状态,不是功能。
     */
    private fun recentLogs(): List<String> = runCatching {
        val p = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-t", "40", "-s", "MikaHook"))
        val out = p.inputStream.bufferedReader().readLines()
        p.waitFor()
        out.takeLast(12)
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
