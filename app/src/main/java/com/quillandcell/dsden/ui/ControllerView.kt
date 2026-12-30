package com.quillandcell.dsden.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import com.quillandcell.dsden.emu.NativeCore
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * On-screen DS controls plus the stylus. Multitouch, slide-between-buttons, 8-way D-pad, a
 * thumb between two face buttons presses both, themable colors, and an edit mode where the
 * player drags buttons around and resizes them. Touches on the bottom screen that aren't on a
 * button act as the stylus.
 */
class ControllerView(context: Context) : View(context) {
    var onKeysChanged: ((Int) -> Unit)? = null
    /** Stylus position in DS bottom-screen pixels (0-255, 0-191); down=false when lifted. */
    var onStylus: ((x: Int, y: Int, down: Boolean) -> Unit)? = null
    var onMenu: (() -> Unit)? = null
    var onFastForward: (() -> Unit)? = null
    var onFastForwardLongPress: (() -> Unit)? = null
    var onSwapScreens: (() -> Unit)? = null
    /** Holding the swap button opens the layout picker. */
    var onSwapLongPress: (() -> Unit)? = null
    /** Hold rewind: true when continuous rewind starts, false when the finger lifts. */
    var onRewind: ((Boolean) -> Unit)? = null
    /** Tap rewind: a quick press jumps back a set amount. */
    var onRewindTap: (() -> Unit)? = null
    /** Hold the mic button: true while held (the DS hears someone blowing into the mic). */
    var onMic: ((Boolean) -> Unit)? = null
    private var micPointer = -1
    private var rewindHolding = false
    private val rewindHoldStart = Runnable {
        rewindHolding = true
        onRewind?.invoke(true)
    }
    /** Edit mode: called with the selected button's name, or null when nothing is selected. */
    var onEditSelection: ((String?) -> Unit)? = null

    /** Shown on the fast-forward button while it's active, e.g. "3×". */
    var fastForwardLabel = "»"
        set(v) { field = v; invalidate() }
    var haptics = true
    var fastForwardActive = false
        set(v) { field = v; invalidate() }
    var rewindActive = false
        set(v) { field = v; invalidate() }

    /** DS Den Lite: a small lock on the fast-forward and rewind buttons (they open the upgrade sheet). */
    var lockFastForward = false
        set(v) { field = v; invalidate() }
    var lockRewind = false
        set(v) { field = v; invalidate() }

    /** False when rewind is turned off in Settings. */
    var showRewind = true
        set(v) { field = v; invalidate() }

    /** False when the MIC button is turned off in Settings. */
    var showMic = true
        set(v) { field = v; if (!v) stopMic(); invalidate() }

    /** False while a physical controller is in use: buttons are hidden, the stylus still works. */
    var buttonsActive = true
        set(v) {
            field = v
            if (!v) releaseButtons()
            invalidate()
        }

    /** 0..1 */
    var opacity = 0.7f
        set(v) { field = v; invalidate() }

    var skin: ControlSkin = ControlSkins.ALL[0]
        set(v) { field = v; invalidate() }

    /** Where the DS screens are; touches on the bottom screen are the stylus. */
    var screens = ScreenRects(null, null)
        set(v) { field = v; requestLayoutButtons() }

    var editMode = false
        set(v) {
            field = v
            releaseAll()
            selected = null
            onEditSelection?.invoke(null)
            invalidate()
        }

    private enum class Kind(val title: String) {
        DPAD("D-pad"), A("A button"), B("B button"), X("X button"), Y("Y button"),
        L("L button"), R("R button"), START("Start"), SELECT("Select"),
        MENU("Menu button"), FF("Fast-forward"), REWIND("Rewind"), SWAP("Swap screens"),
        MIC("Microphone (hold to blow)")
    }

    private class Button(val kind: Kind, val label: String) {
        val rect = RectF()
        var round = true
        fun contains(x: Float, y: Float, slop: Float): Boolean {
            return if (round) {
                hypot(x - rect.centerX(), y - rect.centerY()) <= rect.width() / 2 + slop
            } else {
                x >= rect.left - slop && x <= rect.right + slop && y >= rect.top - slop && y <= rect.bottom + slop
            }
        }
    }

    private val buttons = listOf(
        Button(Kind.DPAD, ""), Button(Kind.A, "A"), Button(Kind.B, "B"), Button(Kind.X, "X"), Button(Kind.Y, "Y"),
        Button(Kind.L, "L"), Button(Kind.R, "R"), Button(Kind.START, "START"), Button(Kind.SELECT, "SELECT"),
        Button(Kind.MENU, "☰"), Button(Kind.FF, "»"), Button(Kind.REWIND, "⟲"), Button(Kind.SWAP, "⇅"),
        Button(Kind.MIC, "MIC")
    )
    private fun btn(k: Kind) = buttons.first { it.kind == k }
    private fun visible(b: Button) = when (b.kind) {
        Kind.REWIND -> showRewind
        Kind.MIC -> showMic
        else -> true
    }

    /** Face buttons that sit next to each other: a thumb between a pair presses both. */
    private val facePairs = listOf(Kind.A to Kind.B, Kind.A to Kind.X, Kind.B to Kind.Y, Kind.X to Kind.Y)

    // ----- custom layout: per orientation, center as a fraction of the view + size multiplier -----
    private val portraitLayout = HashMap<Kind, FloatArray>()
    private val landscapeLayout = HashMap<Kind, FloatArray>()
    private val currentLayout get() = if (height >= width) portraitLayout else landscapeLayout
    private var selected: Kind? = null
    private var dragDx = 0f
    private var dragDy = 0f

    /** pointerId -> key bits held by that finger */
    private val pointerKeys = HashMap<Int, Int>()
    private var currentMask = 0
    private var ffPointer = -1
    private var ffLongFired = false
    private var rewindPointer = -1
    private var stylusPointer = -1
    private var swapPointer = -1
    private var swapLongFired = false
    private val swapLongPress = Runnable {
        swapLongFired = true
        buzz()
        onSwapLongPress?.invoke()
    }
    private val ffLongPress = Runnable {
        ffLongFired = true
        buzz()
        onFastForwardLongPress?.invoke()
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val highlight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#F28C38")
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(14f, 10f), 0f)
    }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val path = Path()
    private val tmp = RectF()
    private var density = resources.displayMetrics.density

    init {
        isHapticFeedbackEnabled = true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        layoutButtons()
    }

    private fun requestLayoutButtons() {
        layoutButtons()
        invalidate()
    }

    private fun place(b: Button, cx: Float, cy: Float, w: Float, h: Float = w, round: Boolean = true) {
        val o = currentLayout[b.kind]
        val scale = o?.get(2) ?: 1f
        val x = if (o != null) o[0] * width else cx
        val y = if (o != null) o[1] * height else cy
        val bw = w * scale
        val bh = h * scale
        b.rect.set(x - bw / 2, y - bh / 2, x + bw / 2, y + bh / 2)
        b.round = round
    }

    /** The four face buttons in a diamond: X top, A right, B bottom, Y left. */
    private fun placeFace(cx: Float, cy: Float, size: Float) {
        val off = size * 0.92f
        place(btn(Kind.X), cx, cy - off, size)
        place(btn(Kind.A), cx + off, cy, size)
        place(btn(Kind.B), cx, cy + off, size)
        place(btn(Kind.Y), cx - off, cy, size)
    }

    private fun layoutButtons() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        val d = density
        val portrait = h >= w
        stroke.strokeWidth = 2f * d
        highlight.strokeWidth = 3f * d

        if (portrait) {
            val top = max(screens.bottomEdge.toFloat() + 10 * d, h * ScreenLayout.PORTRAIT_SHARE)
            val bottom = h - 14 * d
            val areaH = bottom - top
            val pillW = 80 * d
            val pillH = 32 * d
            val rowY = top + pillH / 2 + 2 * d
            place(btn(Kind.L), 14 * d + pillW / 2, rowY, pillW, pillH, round = false)
            place(btn(Kind.R), w - 14 * d - pillW / 2, rowY, pillW, pillH, round = false)
            // Four round buttons between L and R; shrink them on narrow phones so nothing overlaps.
            val between = w - 2 * (14 * d + pillW) - 8 * d
            val gap = min(46 * d, between / 4f)
            val small = min(38 * d, gap - 6 * d)
            place(btn(Kind.REWIND), w / 2 - gap * 1.5f, rowY, small)
            place(btn(Kind.MENU), w / 2 - gap * 0.5f, rowY, small)
            place(btn(Kind.FF), w / 2 + gap * 0.5f, rowY, small)
            place(btn(Kind.SWAP), w / 2 + gap * 1.5f, rowY, small)

            val clusterTop = rowY + pillH / 2 + 6 * d
            val clusterBottom = bottom - 34 * d
            val cy = (clusterTop + clusterBottom) / 2
            val pad = min(w * 0.38f, (clusterBottom - clusterTop) * 0.95f)
            place(btn(Kind.DPAD), w * 0.25f, cy, pad)
            val face = min(w * 0.13f, (clusterBottom - clusterTop) * 0.33f)
            placeFace(w * 0.75f, cy, face)

            val smallW = 72 * d
            val smallH = 26 * d
            val sy = bottom - smallH / 2
            place(btn(Kind.SELECT), w / 2 - smallW * 0.65f, sy, smallW, smallH, round = false)
            place(btn(Kind.START), w / 2 + smallW * 0.65f, sy, smallW, smallH, round = false)
            place(btn(Kind.MIC), w - 14 * d - 20 * d, sy, 40 * d)
        } else {
            val pad = min(h * 0.40f, w * 0.19f)
            val cy = h * 0.62f
            place(btn(Kind.DPAD), 22 * d + pad / 2, cy, pad)
            val face = min(h * 0.13f, w * 0.06f)
            placeFace(w - 22 * d - face * 1.45f, cy, face)
            val pillW = 88 * d
            val pillH = 34 * d
            place(btn(Kind.L), 14 * d + pillW / 2, 14 * d + pillH / 2, pillW, pillH, round = false)
            place(btn(Kind.R), w - 14 * d - pillW / 2, 14 * d + pillH / 2, pillW, pillH, round = false)
            val smallW = 68 * d
            val smallH = 26 * d
            val sy = h - 12 * d - smallH / 2
            place(btn(Kind.SELECT), 22 * d + smallW / 2, sy, smallW, smallH, round = false)
            place(btn(Kind.START), w - 22 * d - smallW / 2, sy, smallW, smallH, round = false)
            // App buttons sit in the side columns (under L and R) so nothing covers the screens.
            val small = 36 * d
            val gap = 44 * d
            val ty = 14 * d + pillH + 34 * d
            val leftX = 14 * d + pillW / 2
            val rightX = w - 14 * d - pillW / 2
            place(btn(Kind.REWIND), leftX - gap / 2, ty, small)
            place(btn(Kind.MENU), leftX + gap / 2, ty, small)
            place(btn(Kind.FF), rightX - gap / 2, ty, small)
            place(btn(Kind.SWAP), rightX + gap / 2, ty, small)
            place(btn(Kind.MIC), rightX, ty + gap, small)
        }
    }

    companion object {
        /**
         * Pixels each side column needs in landscape (D-pad on the left, face buttons on the
         * right), so the screens can be placed between them without being covered.
         */
        fun landscapeSideReserve(viewW: Int, viewH: Int, density: Float): Int =
            (min(viewH * 0.40f, viewW * 0.19f) + 34 * density).toInt()
    }

    // ---------------- layout editing ----------------

    /** Makes the selected button (or every button when none is selected) bigger or smaller. */
    fun adjustSize(factor: Float) {
        val targets = selected?.let { listOf(btn(it)) } ?: buttons
        for (b in targets) {
            val o = currentLayout.getOrPut(b.kind) {
                floatArrayOf(b.rect.centerX() / width, b.rect.centerY() / height, 1f)
            }
            o[2] = (o[2] * factor).coerceIn(0.5f, 2.2f)
        }
        requestLayoutButtons()
    }

    /** Puts the current orientation's buttons back where they started. */
    fun resetLayout() {
        currentLayout.clear()
        selected = null
        onEditSelection?.invoke(null)
        requestLayoutButtons()
    }

    fun exportLayout(portrait: Boolean): String {
        val o = org.json.JSONObject()
        for ((k, v) in if (portrait) portraitLayout else landscapeLayout) {
            o.put(k.name, org.json.JSONArray().put(v[0].toDouble()).put(v[1].toDouble()).put(v[2].toDouble()))
        }
        return o.toString()
    }

    fun importLayout(portrait: Boolean, json: String?) {
        val map = if (portrait) portraitLayout else landscapeLayout
        map.clear()
        if (json.isNullOrBlank()) {
            requestLayoutButtons() // back to the default positions right away
            return
        }
        try {
            val o = org.json.JSONObject(json)
            for (k in Kind.values()) {
                val a = o.optJSONArray(k.name) ?: continue
                map[k] = floatArrayOf(a.getDouble(0).toFloat(), a.getDouble(1).toFloat(), a.getDouble(2).toFloat())
            }
        } catch (_: Exception) {
            map.clear()
        }
        requestLayoutButtons()
    }

    private fun editTouch(event: MotionEvent) {
        val x = event.x
        val y = event.y
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val hit = buttons.lastOrNull { visible(it) && it.contains(x, y, 8 * density) }
                selected = hit?.kind
                if (hit != null) {
                    dragDx = hit.rect.centerX() - x
                    dragDy = hit.rect.centerY() - y
                    buzz()
                }
                onEditSelection?.invoke(hit?.kind?.title)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                val k = selected ?: return
                val b = btn(k)
                // A button scaled up past the view's size still needs a valid range.
                val hw = min(b.rect.width() / 2, width / 2f)
                val hh = min(b.rect.height() / 2, height / 2f)
                val cx = (x + dragDx).coerceIn(hw, width - hw)
                val cy = (y + dragDy).coerceIn(hh, height - hh)
                val o = currentLayout.getOrPut(k) { floatArrayOf(0f, 0f, 1f) }
                o[0] = cx / width
                o[1] = cy / height
                requestLayoutButtons()
            }
        }
    }

    // ---------------- touch ----------------

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (editMode) {
            editTouch(event)
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = event.actionIndex
                val id = event.getPointerId(i)
                val x = event.getX(i)
                val y = event.getY(i)
                val slop = 6 * density
                if (buttonsActive) {
                    if (btn(Kind.MENU).contains(x, y, slop)) {
                        buzz(); onMenu?.invoke(); return true
                    }
                    if (btn(Kind.SWAP).contains(x, y, slop)) {
                        // Tap swaps the screens; hold picks a layout.
                        swapPointer = id
                        swapLongFired = false
                        postDelayed(swapLongPress, 450)
                        return true
                    }
                    if (btn(Kind.FF).contains(x, y, slop)) {
                        // Tap toggles speed; hold opens the speed slider.
                        ffPointer = id
                        ffLongFired = false
                        postDelayed(ffLongPress, 450)
                        return true
                    }
                    if (showMic && micPointer < 0 && btn(Kind.MIC).contains(x, y, slop)) {
                        micPointer = id
                        buzz()
                        onMic?.invoke(true)
                        invalidate()
                        return true
                    }
                    if (showRewind && btn(Kind.REWIND).contains(x, y, slop)) {
                        // Tap = jump back a set amount; hold = rewind continuously until released.
                        rewindPointer = id
                        rewindHolding = false
                        buzz()
                        rewindActive = true
                        postDelayed(rewindHoldStart, 300)
                        return true
                    }
                }
                val k = if (buttonsActive) keysAt(x, y) else 0
                val bottom = screens.bottom
                if (k == 0 && stylusPointer < 0 && bottom != null && bottom.contains(x.toInt(), y.toInt())) {
                    stylusPointer = id
                    sendStylus(x, y, true)
                    return true
                }
                if (buttonsActive) pointerKeys[id] = k
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    val id = event.getPointerId(i)
                    if (id == stylusPointer) sendStylus(event.getX(i), event.getY(i), true)
                    else if (pointerKeys.containsKey(id)) pointerKeys[id] = keysAt(event.getX(i), event.getY(i))
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val id = event.getPointerId(event.actionIndex)
                if (id == ffPointer) finishFastForwardTouch(cancelled = false)
                if (id == swapPointer) finishSwapTouch(cancelled = false)
                if (id == rewindPointer) stopRewind()
                if (id == micPointer) stopMic()
                if (id == stylusPointer) liftStylus()
                pointerKeys.remove(id)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                // The last finger is up, or the system took the touch away: end every press.
                val cancelled = event.actionMasked == MotionEvent.ACTION_CANCEL
                if (ffPointer >= 0) finishFastForwardTouch(cancelled)
                if (swapPointer >= 0) finishSwapTouch(cancelled)
                if (rewindPointer >= 0) stopRewind(tapAllowed = !cancelled)
                stopMic()
                liftStylus()
                pointerKeys.clear()
            }
        }
        updateMask()
        return true
    }

    private fun sendStylus(x: Float, y: Float, down: Boolean) {
        val r = screens.bottom ?: return
        if (r.width() <= 0 || r.height() <= 0) return
        val sx = ((x - r.left) / r.width() * NativeCore.SCREEN_W).toInt().coerceIn(0, NativeCore.SCREEN_W - 1)
        val sy = ((y - r.top) / r.height() * NativeCore.SCREEN_H).toInt().coerceIn(0, NativeCore.SCREEN_H - 1)
        onStylus?.invoke(sx, sy, down)
    }

    private fun liftStylus() {
        if (stylusPointer < 0) return
        stylusPointer = -1
        onStylus?.invoke(0, 0, false)
    }

    private fun stopRewind(tapAllowed: Boolean = true) {
        if (rewindPointer < 0) return
        removeCallbacks(rewindHoldStart)
        rewindPointer = -1
        rewindActive = false
        if (rewindHolding) {
            rewindHolding = false
            onRewind?.invoke(false)
        } else if (tapAllowed) {
            onRewindTap?.invoke()
        }
    }

    private fun stopMic() {
        if (micPointer < 0) return
        micPointer = -1
        onMic?.invoke(false)
        invalidate()
    }

    private fun finishFastForwardTouch(cancelled: Boolean) {
        removeCallbacks(ffLongPress)
        if (!ffLongFired && !cancelled) {
            buzz()
            onFastForward?.invoke()
        }
        ffPointer = -1
    }

    private fun finishSwapTouch(cancelled: Boolean) {
        removeCallbacks(swapLongPress)
        if (!swapLongFired && !cancelled) {
            buzz()
            onSwapScreens?.invoke()
        }
        swapPointer = -1
    }

    private fun releaseButtons() {
        removeCallbacks(ffLongPress)
        ffPointer = -1
        removeCallbacks(swapLongPress)
        swapPointer = -1
        stopRewind(tapAllowed = false)
        stopMic()
        pointerKeys.clear()
        updateMask()
    }

    /** Releases everything, e.g. when a menu opens mid-press. */
    fun releaseAll() {
        releaseButtons()
        liftStylus()
    }

    private fun updateMask() {
        var mask = 0
        for (v in pointerKeys.values) mask = mask or v
        if (mask != currentMask) {
            val newlyPressed = mask and currentMask.inv()
            currentMask = mask
            if (newlyPressed != 0) buzz()
            onKeysChanged?.invoke(mask)
            invalidate()
        }
    }

    private fun buzz() {
        if (haptics) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }

    private fun keyBit(k: Kind) = when (k) {
        Kind.A -> NativeCore.KEY_A
        Kind.B -> NativeCore.KEY_B
        Kind.X -> NativeCore.KEY_X
        Kind.Y -> NativeCore.KEY_Y
        Kind.L -> NativeCore.KEY_L
        Kind.R -> NativeCore.KEY_R
        Kind.START -> NativeCore.KEY_START
        Kind.SELECT -> NativeCore.KEY_SELECT
        else -> 0
    }

    private fun keysAt(x: Float, y: Float): Int {
        val slop = 8 * density
        val dpad = btn(Kind.DPAD)
        if (dpad.contains(x, y, dpad.rect.width() * 0.25f)) return dpadKeys(dpad, x, y)
        var mask = 0
        var onFace = false
        for (k in listOf(Kind.A, Kind.B, Kind.X, Kind.Y)) {
            if (btn(k).contains(x, y, slop)) {
                mask = mask or keyBit(k)
                onFace = true
            }
        }
        // A thumb resting between two neighboring face buttons presses both, like on real hardware.
        if (!onFace) {
            for ((p, q) in facePairs) {
                val a = btn(p)
                val b = btn(q)
                val mx = (a.rect.centerX() + b.rect.centerX()) / 2
                val my = (a.rect.centerY() + b.rect.centerY()) / 2
                val gap = hypot(a.rect.centerX() - b.rect.centerX(), a.rect.centerY() - b.rect.centerY())
                if (gap < a.rect.width() * 1.8f && hypot(x - mx, y - my) < a.rect.width() * 0.32f) {
                    mask = mask or keyBit(p) or keyBit(q)
                    break
                }
            }
        }
        for (k in listOf(Kind.L, Kind.R, Kind.START, Kind.SELECT)) {
            if (btn(k).contains(x, y, slop)) mask = mask or keyBit(k)
        }
        return mask
    }

    private fun dpadKeys(dpad: Button, x: Float, y: Float): Int {
        val dx = x - dpad.rect.centerX()
        val dy = y - dpad.rect.centerY()
        if (hypot(dx, dy) < dpad.rect.width() * 0.1f) return 0
        val angle = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())) // 0 = right, 90 = down
        val sector = (((angle + 360 + 22.5) % 360) / 45).toInt()
        return when (sector) {
            0 -> NativeCore.KEY_RIGHT
            1 -> NativeCore.KEY_RIGHT or NativeCore.KEY_DOWN
            2 -> NativeCore.KEY_DOWN
            3 -> NativeCore.KEY_DOWN or NativeCore.KEY_LEFT
            4 -> NativeCore.KEY_LEFT
            5 -> NativeCore.KEY_LEFT or NativeCore.KEY_UP
            6 -> NativeCore.KEY_UP
            else -> NativeCore.KEY_UP or NativeCore.KEY_RIGHT
        }
    }

    // ---------------- drawing ----------------

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(Color.alpha(color) * alpha / 255, Color.red(color), Color.green(color), Color.blue(color))

    override fun onDraw(canvas: Canvas) {
        if (!buttonsActive && !editMode) return
        val a = if (editMode) 255 else (opacity * 255).toInt()
        if (editMode) canvas.drawColor(Color.argb(90, 0, 0, 0))
        for (b in buttons) {
            if (!visible(b)) continue
            when (b.kind) {
                Kind.DPAD -> drawDpad(canvas, b, a)
                else -> drawButton(canvas, b, a)
            }
            if (editMode && b.kind == selected) {
                tmp.set(b.rect)
                tmp.inset(-6 * density, -6 * density)
                canvas.drawRoundRect(tmp, 12 * density, 12 * density, highlight)
            }
        }
    }

    private fun pressed(kind: Kind): Boolean = when (kind) {
        Kind.FF -> fastForwardActive
        Kind.REWIND -> rewindActive
        Kind.MIC -> micPointer >= 0
        else -> keyBit(kind).let { it != 0 && currentMask and it != 0 }
    }

    private fun setFill(down: Boolean, accent: Boolean, alpha: Int): Boolean {
        val s = skin
        if (down) {
            fill.color = withAlpha(s.pressed, alpha)
            return true
        }
        if (s.outlineOnly) return false
        val base = if (accent) s.accentFill else s.fill
        fill.color = withAlpha(base, (alpha * 0.8f).toInt())
        return true
    }

    private fun drawButton(canvas: Canvas, b: Button, alpha: Int) {
        val down = pressed(b.kind)
        val accent = b.kind == Kind.A || b.kind == Kind.B || b.kind == Kind.X || b.kind == Kind.Y
        val doFill = setFill(down, accent, alpha)
        stroke.color = withAlpha(skin.stroke, alpha)
        label.color = withAlpha(skin.label, alpha)
        val r = b.rect
        if (b.round) {
            if (doFill) canvas.drawCircle(r.centerX(), r.centerY(), r.width() / 2, fill)
            canvas.drawCircle(r.centerX(), r.centerY(), r.width() / 2, stroke)
            label.textSize = when (b.kind) {
                Kind.MENU, Kind.FF, Kind.REWIND, Kind.SWAP -> r.width() * 0.5f
                Kind.MIC -> r.width() * 0.3f
                else -> r.width() * 0.42f
            }
        } else {
            val rad = r.height() / 2
            if (doFill) canvas.drawRoundRect(r, rad, rad, fill)
            canvas.drawRoundRect(r, rad, rad, stroke)
            label.textSize = r.height() * 0.42f
        }
        val text = if (b.kind == Kind.FF && fastForwardActive) fastForwardLabel else b.label
        if (b.kind == Kind.FF && fastForwardActive) label.textSize = r.width() * 0.34f
        val ty = r.centerY() - (label.descent() + label.ascent()) / 2
        canvas.drawText(text, r.centerX(), ty, label)
        if ((b.kind == Kind.FF && lockFastForward) || (b.kind == Kind.REWIND && lockRewind)) {
            label.textSize = r.width() * 0.3f
            canvas.drawText("🔒", r.right - r.width() * 0.1f, r.top + r.height() * 0.3f, label)
        }
    }

    private fun drawDpad(canvas: Canvas, b: Button, alpha: Int) {
        val r = b.rect
        val cx = r.centerX()
        val cy = r.centerY()
        val arm = r.width() / 2
        val t = arm * 0.36f
        path.reset()
        path.moveTo(cx - t, cy - arm); path.lineTo(cx + t, cy - arm); path.lineTo(cx + t, cy - t)
        path.lineTo(cx + arm, cy - t); path.lineTo(cx + arm, cy + t); path.lineTo(cx + t, cy + t)
        path.lineTo(cx + t, cy + arm); path.lineTo(cx - t, cy + arm); path.lineTo(cx - t, cy + t)
        path.lineTo(cx - arm, cy + t); path.lineTo(cx - arm, cy - t); path.lineTo(cx - t, cy - t)
        path.close()
        if (setFill(false, false, alpha)) canvas.drawPath(path, fill)
        stroke.color = withAlpha(skin.stroke, alpha)
        canvas.drawPath(path, stroke)

        fill.color = withAlpha(skin.pressed, alpha)
        val m = currentMask
        if (m and NativeCore.KEY_UP != 0) { tmp.set(cx - t, cy - arm, cx + t, cy - t); canvas.drawRect(tmp, fill) }
        if (m and NativeCore.KEY_DOWN != 0) { tmp.set(cx - t, cy + t, cx + t, cy + arm); canvas.drawRect(tmp, fill) }
        if (m and NativeCore.KEY_LEFT != 0) { tmp.set(cx - arm, cy - t, cx - t, cy + t); canvas.drawRect(tmp, fill) }
        if (m and NativeCore.KEY_RIGHT != 0) { tmp.set(cx + t, cy - t, cx + arm, cy + t); canvas.drawRect(tmp, fill) }

        label.color = withAlpha(skin.label, alpha)
        label.textSize = t * 0.9f
        val off = (arm + t) / 2
        val adj = -(label.descent() + label.ascent()) / 2
        canvas.drawText("▲", cx, cy - off + adj, label)
        canvas.drawText("▼", cx, cy + off + adj, label)
        canvas.drawText("◀", cx - off, cy + adj, label)
        canvas.drawText("▶", cx + off, cy + adj, label)
    }
}
