package org.citra.citra_emu.pkmn

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.max
import kotlin.math.min
import org.citra.citra_emu.NativeLibrary

class PkmnOverlayController(
    private val context: Context,
    private val inputOverlay: View
) {
    private val handler = Handler(Looper.getMainLooper())
    private var parentGroup: ViewGroup? = null
    private var rootLayout: FrameLayout? = null

    private var topBar: LinearLayout? = null
    private var quickPeekPill: TextView? = null
    private var padTogglePill: TextView? = null

    private var debugPanel: LinearLayout? = null
    private var debugText: TextView? = null

    private var battleMainGroup: FrameLayout? = null
    private var battleMoveGroup: FrameLayout? = null
    private val moveCardViews = arrayOfNulls<MoveCardView>(4)
    private var megaButton: TextView? = null

    private var isAttached = false
    private var isDebugExpanded = false
    private var manualMode = MANUAL_AUTO // 0=Auto, 2=ForceSplit(C1)
    private var padOverrideInSplit = false
    private var lastLayoutMode = -1
    private var lastSceneIsTitle = false
    private var lastDebugPollMs = 0L

    private var splitTopRect = intArrayOf(0, 108, 1440, 864)
    private var splitBotRect = intArrayOf(1440, 180, 960, 720)
    private var gutterWidthPx = 300
    private var leftSafeInset = 0
    private var rightSafeInset = 0

    private val layoutListener = View.OnLayoutChangeListener { v, left, top, right, bottom, oldL, oldT, oldR, oldB ->
        val w = right - left
        val h = bottom - top
        val oldW = oldR - oldL
        val oldH = oldB - oldT
        if (w > 0 && h > 0 && (w != oldW || h != oldH)) {
            recomputeGeometry(v, w, h)
        }
    }

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!isAttached) return
            pollNativeState()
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

        buildTopPills(root)
        buildDebugPanel(root)
        buildBattleMainOverlay(root)
        buildBattleMoveOverlay(root)

        parent.addView(root)
        parent.addOnLayoutChangeListener(layoutListener)
        if (parent.width > 0 && parent.height > 0) {
            recomputeGeometry(parent, parent.width, parent.height)
        }

        rootLayout = root
        isAttached = true
        handler.post(pollRunnable)
    }

    fun detach() {
        isAttached = false
        isDebugExpanded = false
        handler.removeCallbacksAndMessages(null)
        parentGroup?.removeOnLayoutChangeListener(layoutListener)
        rootLayout?.let { parentGroup?.removeView(it) }
        inputOverlay.visibility = View.VISIBLE

        rootLayout = null
        topBar = null
        quickPeekPill = null
        padTogglePill = null
        debugPanel = null
        debugText = null
        battleMainGroup = null
        battleMoveGroup = null
        for (i in 0..3) moveCardViews[i] = null
        megaButton = null
        parentGroup = null
        lastLayoutMode = -1
    }

    private fun recomputeGeometry(view: View, w: Int, h: Int) {
        if (w <= h) return // Landscape only

        val cutout = ViewCompat.getRootWindowInsets(view)
            ?.getInsets(WindowInsetsCompat.Type.displayCutout())
        leftSafeInset = cutout?.left ?: 0
        rightSafeInset = cutout?.right ?: 0

        if (w == 2400 && h == 1080) {
            splitTopRect = intArrayOf(0, 108, 1440, 864)
            splitBotRect = intArrayOf(1440, 180, 960, 720)
            gutterWidthPx = 300
        } else {
            var topW = (w * 0.60f).toInt()
            var topH = (topW * 3) / 5
            if (topH > h) {
                topH = h
                topW = (topH * 5) / 3
            }
            val topY = (h - topH) / 2
            splitTopRect = intArrayOf(0, topY, topW, topH)

            val remW = max(1, w - topW)
            var botW = remW
            var botH = (botW * 3) / 4
            if (botH > h) {
                botH = h
                botW = (botH * 4) / 3
            }
            val botX = topW + (remW - botW) / 2
            val botY = (h - botH) / 2
            splitBotRect = intArrayOf(botX, botY, botW, botH)

            val fullTopW = min(w, (h * 5) / 3)
            gutterWidthPx = max(dp(120), (w - fullTopW) / 2)
        }

        layoutGutterContainers()
        pushLayoutConfig()
    }

    private fun pushLayoutConfig() {
        NativeLibrary.setPkmnLayoutConfig(
            true,
            manualMode,
            splitTopRect[0], splitTopRect[1], splitTopRect[2], splitTopRect[3],
            splitBotRect[0], splitBotRect[1], splitBotRect[2], splitBotRect[3]
        )
    }

    private fun buildTopPills(root: FrameLayout) {
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = dp(8)
            }
        }

        val peek = TextView(context).apply {
            text = "AUTO"
            setTextColor(Color.parseColor("#E0E6ED"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.MONOSPACE
            setPadding(dp(12), dp(5), dp(12), dp(5))
            background = makeRoundedBg(0xAA14161C.toInt(), 0x44FFFFFF, 12)
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                manualMode = if (manualMode == MANUAL_AUTO) MANUAL_SPLIT else MANUAL_AUTO
                text = if (manualMode == MANUAL_AUTO) "AUTO" else "SPLIT"
                background = if (manualMode == MANUAL_AUTO) {
                    makeRoundedBg(0xAA14161C.toInt(), 0x44FFFFFF, 12)
                } else {
                    makeRoundedBg(0xCC1B2B34.toInt(), 0x994DD0E1.toInt(), 12)
                }
                pushLayoutConfig()
            }
            setOnLongClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                toggleDebugPanel()
                true
            }
        }

        val pad = TextView(context).apply {
            text = "PAD"
            visibility = View.GONE
            setTextColor(Color.parseColor("#B0BEC5"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.MONOSPACE
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = makeRoundedBg(0xAA14161C.toInt(), 0x44FFFFFF, 12)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(8)
            }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                padOverrideInSplit = !padOverrideInSplit
                background = if (padOverrideInSplit) {
                    makeRoundedBg(0xCC1B2B34.toInt(), 0x9980CBC4.toInt(), 12)
                } else {
                    makeRoundedBg(0xAA14161C.toInt(), 0x44FFFFFF, 12)
                }
                if (lastLayoutMode == MODE_SPLIT_BOTTOM) {
                    inputOverlay.visibility = if (padOverrideInSplit) View.VISIBLE else View.INVISIBLE
                }
            }
        }

        bar.addView(peek)
        bar.addView(pad)
        root.addView(bar)
        topBar = bar
        quickPeekPill = peek
        padTogglePill = pad
    }

    private fun buildDebugPanel(root: FrameLayout) {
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
                topMargin = dp(40)
            }
        }

        val tv = TextView(context).apply {
            setTextColor(Color.parseColor("#D5E1EC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.MONOSPACE
            text = "Waiting for Pokémon Y..."
        }

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(6), 0, 0)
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
            setOnClickListener { toggleDebugPanel() }
        }

        btnRow.addView(copyBtn)
        btnRow.addView(hideBtn)
        panel.addView(tv)
        panel.addView(btnRow)
        root.addView(panel)
        debugPanel = panel
        debugText = tv
    }

    private fun buildBattleMainOverlay(root: FrameLayout) {
        val group = FrameLayout(context).apply {
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val leftCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            tag = "left_gutter"
        }
        leftCol.addView(makeActionButton("POKÉMON", 0xFF2E7D32.toInt(), 0.5000f, 0.8833f, dp(72)))
        leftCol.addView(makeActionButton("BAG", 0xFFC67C00.toInt(), 0.1500f, 0.8875f, dp(72), topGapPx = dp(18)))

        val rightCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            tag = "right_gutter"
        }
        rightCol.addView(makeActionButton("FIGHT", 0xFFC62828.toInt(), 0.5008f, 0.4083f, dp(96)))
        rightCol.addView(makeActionButton("RUN", 0xFF546E7A.toInt(), 0.8500f, 0.8875f, dp(64), topGapPx = dp(24)))

        group.addView(leftCol)
        group.addView(rightCol)
        root.addView(group)
        battleMainGroup = group
    }

    private fun buildBattleMoveOverlay(root: FrameLayout) {
        val group = FrameLayout(context).apply {
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val leftCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            tag = "left_gutter"
        }
        val m1 = MoveCardView(context).apply {
            setOnClickListener { sendTouchTap(it, 0.2031f, 0.2917f) }
        }
        val m3 = MoveCardView(context).apply {
            setOnClickListener { sendTouchTap(it, 0.2031f, 0.5417f) }
        }
        val backBtn = makeActionButton("BACK", 0xFF607D8B.toInt(), 0.9375f, 0.9167f, dp(52), topGapPx = dp(18))

        moveCardViews[0] = m1
        moveCardViews[2] = m3
        leftCol.addView(m1, makeCardLp(0))
        leftCol.addView(m3, makeCardLp(dp(12)))
        leftCol.addView(backBtn)

        val rightCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            tag = "right_gutter"
        }
        val m2 = MoveCardView(context).apply {
            setOnClickListener { sendTouchTap(it, 0.7969f, 0.2917f) }
        }
        val m4 = MoveCardView(context).apply {
            setOnClickListener { sendTouchTap(it, 0.7969f, 0.5417f) }
        }
        val mega = makeActionButton("MEGA EVO", 0xFF00ACC1.toInt(), 0.5000f, 0.8125f, dp(52), topGapPx = dp(18)).apply {
            visibility = View.INVISIBLE
        }

        moveCardViews[1] = m2
        moveCardViews[3] = m4
        megaButton = mega
        rightCol.addView(m2, makeCardLp(0))
        rightCol.addView(m4, makeCardLp(dp(12)))
        rightCol.addView(mega)

        group.addView(leftCol)
        group.addView(rightCol)
        root.addView(group)
        battleMoveGroup = group
    }

    private fun layoutGutterContainers() {
        val padH = dp(8)
        val leftW = max(dp(96), gutterWidthPx - leftSafeInset - padH * 2)
        val rightW = max(dp(96), gutterWidthPx - rightSafeInset - padH * 2)

        listOfNotNull(battleMainGroup, battleMoveGroup).forEach { group ->
            for (i in 0 until group.childCount) {
                val child = group.getChildAt(i)
                when (child.tag) {
                    "left_gutter" -> {
                        child.layoutParams = FrameLayout.LayoutParams(
                            leftW,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            Gravity.START
                        ).apply {
                            marginStart = leftSafeInset + padH
                        }
                    }
                    "right_gutter" -> {
                        child.layoutParams = FrameLayout.LayoutParams(
                            rightW,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            Gravity.END
                        ).apply {
                            marginEnd = rightSafeInset + padH
                        }
                    }
                }
            }
        }
    }

    private fun makeActionButton(
        label: String,
        accentColor: Int,
        nx: Float,
        ny: Float,
        heightPx: Int,
        topGapPx: Int = 0
    ): TextView {
        return TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#ECEFF1"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            background = makeRoundedBg(0xCC14161C.toInt(), accentColor, 10)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                heightPx
            ).apply {
                topMargin = topGapPx
            }
            setOnClickListener { sendTouchTap(it, nx, ny) }
        }
    }

    private fun makeCardLp(topGapPx: Int): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(76)
        ).apply {
            topMargin = topGapPx
        }
    }

    private fun sendTouchTap(view: View, nx: Float, ny: Float) {
        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        NativeLibrary.injectTouchNormalized(nx, ny, true)
        handler.postDelayed({
            NativeLibrary.injectTouchNormalized(0f, 0f, false)
        }, TAP_HOLD_MS)
    }

    private fun pollNativeState() {
        val state = NativeLibrary.getPkmnState()
        val isPokey = ((state ushr 57) and 1L) != 0L
        val scene = (state and 0xFL).toInt()
        val isTitle = isPokey && scene == 1
        val layoutMode = if (isPokey) ((state ushr 58) and 0x3L).toInt() else MODE_TOP_ONLY

        if (layoutMode != lastLayoutMode || isTitle != lastSceneIsTitle) {
            lastLayoutMode = layoutMode
            lastSceneIsTitle = isTitle
            applyUiMode(layoutMode)
        }

        if (layoutMode == MODE_BATTLE_MOVE) {
            updateMoveCards(state, NativeLibrary.getPkmnMovesPacked())
        }

        if (isDebugExpanded) {
            val now = System.currentTimeMillis()
            if (now - lastDebugPollMs >= DEBUG_POLL_MS) {
                lastDebugPollMs = now
                updateDebugText(state, NativeLibrary.getPkmnMovesPacked())
            }
        }
    }

    private fun applyUiMode(mode: Int) {
        when (mode) {
            MODE_BATTLE_MAIN -> {
                inputOverlay.visibility = View.INVISIBLE
                battleMainGroup?.visibility = View.VISIBLE
                battleMoveGroup?.visibility = View.GONE
                padTogglePill?.visibility = View.GONE
            }
            MODE_BATTLE_MOVE -> {
                inputOverlay.visibility = View.INVISIBLE
                battleMainGroup?.visibility = View.GONE
                battleMoveGroup?.visibility = View.VISIBLE
                padTogglePill?.visibility = View.GONE
            }
            MODE_SPLIT_BOTTOM -> {
                inputOverlay.visibility = if (padOverrideInSplit || lastSceneIsTitle) View.VISIBLE else View.INVISIBLE
                battleMainGroup?.visibility = View.GONE
                battleMoveGroup?.visibility = View.GONE
                padTogglePill?.visibility = View.VISIBLE
            }
            else -> { // MODE_TOP_ONLY
                inputOverlay.visibility = View.VISIBLE
                battleMainGroup?.visibility = View.GONE
                battleMoveGroup?.visibility = View.GONE
                padTogglePill?.visibility = View.GONE
            }
        }
    }

    private fun updateMoveCards(state: Long, movesPacked: Long) {
        val moveCnt = ((state ushr 13) and 0x7L).toInt().coerceIn(0, 4)
        val canMega = ((state ushr 8) and 1L) != 0L
        val megaToggled = ((state ushr 9) and 1L) != 0L
        val alreadyMega = ((state ushr 10) and 1L) != 0L

        for (i in 0..3) {
            val moveId = ((movesPacked ushr (i * 16)) and 0xFFFFL).toInt()
            val pp = ((state ushr (24 + i * 8)) and 0xFFL).toInt()
            moveCardViews[i]?.bind(i < moveCnt && moveId > 0, moveId, pp)
        }

        megaButton?.let { btn ->
            if (canMega && !alreadyMega) {
                btn.visibility = View.VISIBLE
                btn.background = if (megaToggled) {
                    makeRoundedBg(0xDD004D61.toInt(), 0xFF26E6FF.toInt(), 10)
                } else {
                    makeRoundedBg(0xCC14161C.toInt(), 0xFF00ACC1.toInt(), 10)
                }
            } else {
                btn.visibility = View.INVISIBLE
            }
        }
    }

    private fun toggleDebugPanel() {
        isDebugExpanded = !isDebugExpanded
        debugPanel?.visibility = if (isDebugExpanded) View.VISIBLE else View.GONE
        if (isDebugExpanded) {
            lastDebugPollMs = 0L
            updateDebugText(NativeLibrary.getPkmnState(), NativeLibrary.getPkmnMovesPacked())
        }
    }

    private fun updateDebugText(state: Long, moves: Long) {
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
        val isPokey = ((state ushr 57) and 1L) != 0L
        val mode = ((state ushr 58) and 0x3L).toInt()

        val m0 = (moves and 0xFFFFL).toInt()
        val m1 = ((moves ushr 16) and 0xFFFFL).toInt()
        val m2 = ((moves ushr 32) and 0xFFFFL).toInt()
        val m3 = ((moves ushr 48) and 0xFFFFL).toInt()
        val pp0 = ((state ushr 24) and 0xFFL).toInt()
        val pp1 = ((state ushr 32) and 0xFFL).toInt()
        val pp2 = ((state ushr 40) and 0xFFL).toInt()
        val pp3 = ((state ushr 48) and 0xFFL).toInt()

        val header = "pokey=${if (isPokey) 1 else 0} mode=$mode scene=$scene rule=$rule wild=${if (isWild) 1 else 0}\n" +
            "pos=$activePos hp=$hpPct% mega=${if (canMega) 1 else 0}/${if (megaToggled) 1 else 0}/${if (alreadyMega) 1 else 0}\n" +
            "moves($moveCnt): $m0($pp0) $m1($pp1) $m2($pp2) $m3($pp3)"

        debugText?.text = if (debug.isNotBlank()) "$header\n$debug" else header
    }

    private fun copyDebugToClipboard() {
        val text = debugText?.text?.toString() ?: return
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("pkmn_debug", text))
        Toast.makeText(context, "Debug copied", Toast.LENGTH_SHORT).show()
    }

    private inner class MoveCardView(ctx: Context) : LinearLayout(ctx) {
        private val titleTv: TextView
        private val metaTv: TextView

        init {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = makeRoundedBg(0xCC14161C.toInt(), 0x55FFFFFF, 10)

            titleTv = TextView(ctx).apply {
                setTextColor(Color.parseColor("#ECEFF1"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            metaTv = TextView(ctx).apply {
                setTextColor(Color.parseColor("#B0BEC5"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                typeface = Typeface.MONOSPACE
                maxLines = 1
            }
            addView(titleTv)
            addView(metaTv)
        }

        fun bind(present: Boolean, moveId: Int, pp: Int) {
            if (!present) {
                visibility = INVISIBLE
                isEnabled = false
                return
            }
            visibility = VISIBLE
            isEnabled = true

            val info = PkmnMoveTable.get(moveId)
            val typeColor = PkmnMoveTable.typeColor(info.type)
            val typeStr = PkmnMoveTable.typeName(info.type)
            val catStr = PkmnMoveTable.categoryLabel(info.category)

            titleTv.text = info.name
            metaTv.text = "$typeStr $catStr  PP $pp"
            if (pp == 0) {
                alpha = 0.45f
                metaTv.setTextColor(Color.parseColor("#EF5350"))
            } else {
                alpha = 1.0f
                metaTv.setTextColor(
                    if (info.basePp > 0 && pp * 4 <= info.basePp) {
                        Color.parseColor("#FFCA28")
                    } else {
                        Color.parseColor("#B0BEC5")
                    }
                )
            }
            background = makeRoundedBg(0xCC14161C.toInt(), typeColor, 10)
        }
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
        private const val POLL_INTERVAL_MS = 33L
        private const val DEBUG_POLL_MS = 200L
        private const val TAP_HOLD_MS = 50L

        private const val MANUAL_AUTO = 0
        private const val MANUAL_SPLIT = 2

        private const val MODE_TOP_ONLY = 0
        private const val MODE_BATTLE_MAIN = 1
        private const val MODE_BATTLE_MOVE = 2
        private const val MODE_SPLIT_BOTTOM = 3
    }
}
