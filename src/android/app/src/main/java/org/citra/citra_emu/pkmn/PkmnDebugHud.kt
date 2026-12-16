package org.citra.citra_emu.pkmn

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.citra.citra_emu.NativeLibrary

class PkmnDebugHud(private val context: Context) {
    private val handler = Handler(Looper.getMainLooper())
    private var parentGroup: ViewGroup? = null
    private var container: FrameLayout? = null
    private var pillView: TextView? = null
    private var panelView: LinearLayout? = null
    private var telemetryText: TextView? = null
    private var isExpanded = false
    private var isAttached = false

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!isAttached || !isExpanded) return
            updateTelemetry()
            handler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    fun attach(parent: ViewGroup) {
        if (isAttached) return
        parentGroup = parent

        val root = FrameLayout(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            isClickable = false
            isFocusable = false
        }

        // Top-center pill: clear of virtual D-pad, ABXY, L/R, Start/Select on touch devices
        val pill = TextView(context).apply {
            text = "PKMN DBG"
            setTextColor(Color.parseColor("#E0E6ED"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.MONOSPACE
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = makeRoundedBg(0xAA14161C.toInt(), 0x44FFFFFF, 12)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = dp(8)
            }
            setOnClickListener { togglePanel() }
        }

        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = makeRoundedBg(0xE6101216.toInt(), 0x55FFFFFF, 10)
            layoutParams = FrameLayout.LayoutParams(
                dp(360),
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = dp(38)
            }
        }

        val tv = TextView(context).apply {
            setTextColor(Color.parseColor("#D5E1EC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.MONOSPACE
            text = "Waiting for Pokémon Y..."
        }

        val guide = TextView(context).apply {
            setTextColor(Color.parseColor("#90A4AE"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
            setPadding(0, dp(6), 0, dp(6))
            text = "Phase 1 Verify: Overworld -> Door Fade -> X-Menu -> Wild Single/Double -> Mega -> Bag. Capture 320x240 bottom screenshot at ActionSelect & WazaSelect."
        }

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }

        val copyBtn = TextView(context).apply {
            text = "Copy Debug"
            setTextColor(Color.parseColor("#80CBC4"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.MONOSPACE
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = makeRoundedBg(0xFF1E262C.toInt(), 0x6680CBC4, 6)
            setOnClickListener { copyDebugToClipboard() }
        }

        val hideBtn = TextView(context).apply {
            text = "Hide"
            setTextColor(Color.parseColor("#CFD8DC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.MONOSPACE
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = makeRoundedBg(0xFF1E2228.toInt(), 0x44FFFFFF, 6)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(8)
            }
            setOnClickListener { togglePanel() }
        }

        btnRow.addView(copyBtn)
        btnRow.addView(hideBtn)
        panel.addView(tv)
        panel.addView(guide)
        panel.addView(btnRow)

        root.addView(pill)
        root.addView(panel)
        parent.addView(root)

        container = root
        pillView = pill
        panelView = panel
        telemetryText = tv
        isAttached = true
    }

    fun detach() {
        isAttached = false
        isExpanded = false
        handler.removeCallbacks(pollRunnable)
        container?.let { view ->
            parentGroup?.removeView(view)
        }
        container = null
        pillView = null
        panelView = null
        telemetryText = null
        parentGroup = null
    }

    private fun togglePanel() {
        isExpanded = !isExpanded
        panelView?.visibility = if (isExpanded) View.VISIBLE else View.GONE
        handler.removeCallbacks(pollRunnable)
        if (isExpanded) {
            updateTelemetry()
            handler.postDelayed(pollRunnable, POLL_INTERVAL_MS)
        }
    }

    private fun updateTelemetry() {
        val state = NativeLibrary.getPkmnState()
        val moves = NativeLibrary.getPkmnMovesPacked()
        val debug = NativeLibrary.getPkmnDebugText()

        val scene = (state and 0xFL).toInt()
        val rule = ((state ushr 4) and 0x7L).toInt()
        val isWild = ((state ushr 7) and 1L) != 0L
        val canMega = ((state ushr 8) and 1L) != 0L
        val megaToggled = ((state ushr 9) and 1L) != 0L
        val alreadyMega = ((state ushr 10) and 1L) != 0L
        val activePos = ((state ushr 11) and 0x3L).toInt()
        val moveCnt = ((state ushr 13) and 0x7L).toInt()
        val hpPct = ((state ushr 16) and 0xFFL).toInt()
        val pp0 = ((state ushr 24) and 0xFFL).toInt()
        val pp1 = ((state ushr 32) and 0xFFL).toInt()
        val pp2 = ((state ushr 40) and 0xFFL).toInt()
        val pp3 = ((state ushr 48) and 0xFFL).toInt()
        val isFading = ((state ushr 56) and 1L) != 0L
        val isPokey = ((state ushr 57) and 1L) != 0L

        val m0 = (moves and 0xFFFFL).toInt()
        val m1 = ((moves ushr 16) and 0xFFFFL).toInt()
        val m2 = ((moves ushr 32) and 0xFFFFL).toInt()
        val m3 = ((moves ushr 48) and 0xFFFFL).toInt()

        val header = buildString {
            append("pokey=").append(if (isPokey) 1 else 0)
            append(" scene=").append(sceneName(scene)).append("(").append(scene).append(")")
            append(" fade=").append(if (isFading) 1 else 0)
            append("\nrule=").append(rule)
            append(" wild=").append(if (isWild) 1 else 0)
            append(" pos=").append(activePos)
            append(" hp=").append(hpPct).append("%")
            append(" mega=").append(if (canMega) 1 else 0).append("/")
                .append(if (megaToggled) 1 else 0).append("/")
                .append(if (alreadyMega) 1 else 0)
            append("\nmoves(").append(moveCnt).append("): ")
            append("$m0($pp0) $m1($pp1) $m2($pp2) $m3($pp3)")
        }

        telemetryText?.text = if (debug.isNotBlank()) "$header\n$debug" else header
    }

    private fun copyDebugToClipboard() {
        val text = telemetryText?.text?.toString() ?: return
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("pkmn_debug", text))
        Toast.makeText(context, "Debug copied", Toast.LENGTH_SHORT).show()
    }

    private fun sceneName(scene: Int): String = when (scene) {
        0 -> "Unknown"
        1 -> "Title"
        2 -> "OW_Free"
        3 -> "OW_Busy"
        4 -> "OW_XMenu"
        5 -> "OW_SubTouch"
        6 -> "Btl_Cmd"
        7 -> "Btl_Move"
        8 -> "Btl_Target"
        9 -> "Btl_Sub"
        10 -> "Btl_Anim"
        11 -> "App_Touch"
        12 -> "Cutscene"
        else -> "S$scene"
    }

    private fun makeRoundedBg(fillColor: Int, strokeColor: Int, radiusDp: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(fillColor)
            setStroke(dp(1), strokeColor)
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()
    }

    companion object {
        private const val POLL_INTERVAL_MS = 200L
    }
}
