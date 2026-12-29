package com.terrabot.bridge

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.max

class OverlayController(private val service: AccessibilityService) {
    private val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val prefs = service.getSharedPreferences("terrabot", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private fun dp(v: Int) = (v * service.resources.displayMetrics.density).toInt()

    // Calibration (screen pixels)
    private var anchorX = prefs.getFloat("ax", 300f)   // centre of bottom-left tile of the house
    private var anchorY = prefs.getFloat("ay", 500f)
    private var tile = prefs.getFloat("tile", 32f)
    private var slot1X = prefs.getFloat("s1x", 60f)
    private var slot1Y = prefs.getFloat("s1y", 60f)
    private var slotDX = prefs.getFloat("sdx", 70f)
    private var slotDY = prefs.getFloat("sdy", 0f)
    private var bpIndex = prefs.getInt("bp", 0)
    private var showGrid = true

    private var ghost: GhostView? = null
    private var panel: LinearLayout? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var catcher: View? = null
    private lateinit var status: TextView
    private lateinit var bpButton: Button
    private lateinit var controls: LinearLayout

    @Volatile private var building = false
    private var queue: List<Step> = emptyList()
    private var stepIndex = 0

    private sealed class Step {
        data class Select(val slot: Int, val label: String) : Step()
        data class Tap(val x: Float, val y: Float) : Step()
    }

    val isShowing get() = panel != null
    private val blueprint get() = Blueprints.all[bpIndex % Blueprints.all.size]

    private fun overlayParams(w: Int, h: Int, touchable: Boolean) = WindowManager.LayoutParams(
        w, h, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            (if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE),
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START }

    fun show() {
        if (panel != null) return
        ghost = GhostView(service).also {
            wm.addView(it, overlayParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, false))
        }
        buildPanel()
        say("Line up the blueprint on the ground with the arrows, then press Build.")
    }

    fun hide() {
        stopBuild()
        listOf<View?>(ghost, panel, catcher).forEach { v -> v?.let { runCatching { wm.removeView(it) } } }
        ghost = null; panel = null; catcher = null
    }

    private fun save() {
        prefs.edit().putFloat("ax", anchorX).putFloat("ay", anchorY).putFloat("tile", tile)
            .putFloat("s1x", slot1X).putFloat("s1y", slot1Y).putFloat("sdx", slotDX).putFloat("sdy", slotDY)
            .putInt("bp", bpIndex).apply()
        ghost?.invalidate()
    }

    private fun say(msg: String) { if (::status.isInitialized) status.text = msg }

    private fun btn(label: String, onClick: () -> Unit) = Button(service).apply {
        text = label; textSize = 12f; isAllCaps = false
        minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
        setPadding(dp(8), dp(4), dp(8), dp(4))
        setOnClickListener { onClick() }
    }

    private fun row(vararg views: View) = LinearLayout(service).apply {
        orientation = LinearLayout.HORIZONTAL
        views.forEach { addView(it, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)) }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildPanel() {
        val handle = TextView(service).apply {
            text = "⠿ Terrabot (drag)"; setTextColor(Color.WHITE); textSize = 13f
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        status = TextView(service).apply { setTextColor(Color.WHITE); textSize = 11f; setPadding(dp(6), dp(2), dp(6), dp(4)) }
        bpButton = btn("Blueprint: ${blueprint.name}") {
            bpIndex = (bpIndex + 1) % Blueprints.all.size; bpButton.text = "Blueprint: ${blueprint.name}"; save()
        }
        val step = { max(1f, tile / 4f) }
        controls = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            addView(row(bpButton))
            addView(row(btn("Calibrate") { calibrate() }, btn("Grid") { showGrid = !showGrid; ghost?.invalidate() }))
            addView(row(
                btn("←") { anchorX -= step(); save() }, btn("↑") { anchorY -= step(); save() },
                btn("↓") { anchorY += step(); save() }, btn("→") { anchorX += step(); save() }))
            addView(row(btn("Tile −") { tile = max(8f, tile - 1f); save() }, btn("Tile +") { tile += 1f; save() }))
            addView(TextView(service).apply {
                text = "Hotbar: 1 main block, 2 roof block, 3 wall, 4 glass wall, 5 door, 6 torch, 7 chair, 8 table"
                setTextColor(Color.parseColor("#DDDDDD")); textSize = 10f; setPadding(dp(6), dp(2), dp(6), dp(2))
            })
        }
        val buildRow = row(btn("▶ Build") { startBuild() }, btn("■ Stop") { stopBuild() }, btn("✕") { hide() })
        panel = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#CC102A30"))
            addView(handle); addView(controls); addView(buildRow); addView(status)
        }
        val params = overlayParams(dp(250), WindowManager.LayoutParams.WRAP_CONTENT, true).apply { x = dp(8); y = dp(80) }
        panelParams = params
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
        handle.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; startX = params.x; startY = params.y }
                MotionEvent.ACTION_MOVE -> {
                    params.x = startX + (e.rawX - downX).toInt(); params.y = startY + (e.rawY - downY).toInt()
                    runCatching { wm.updateViewLayout(panel, params) }
                }
            }
            true
        }
        wm.addView(panel, params)
    }

    // ---- Calibration: capture 4 taps with a temporary full-screen catcher ----
    @SuppressLint("ClickableViewAccessibility")
    private fun calibrate() {
        if (building) return
        val prompts = listOf(
            "Tap hotbar slot 1",
            "Now tap hotbar slot 2",
            "Tap the ground tile for the house's bottom-left corner",
            "Tap the ground tile exactly 5 tiles to its right"
        )
        val pts = ArrayList<Pair<Float, Float>>()
        say(prompts[0]); toast(prompts[0])
        val v = View(service).apply { setBackgroundColor(Color.parseColor("#22FFFFFF")) }
        v.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_DOWN) {
                pts += e.rawX to e.rawY
                if (pts.size < prompts.size) { say(prompts[pts.size]); toast(prompts[pts.size]) }
                else {
                    runCatching { wm.removeView(v) }; catcher = null
                    slot1X = pts[0].first; slot1Y = pts[0].second
                    slotDX = pts[1].first - pts[0].first; slotDY = pts[1].second - pts[0].second
                    anchorX = pts[2].first; anchorY = pts[2].second
                    tile = max(8f, kotlin.math.abs(pts[3].first - pts[2].first) / 5f)
                    save()
                    say("Calibrated. If the grid is off, fix it with the arrows and Tile ±.")
                }
            }
            true
        }
        catcher = v
        wm.addView(v, overlayParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, true))
    }

    private fun toast(s: String) = Toast.makeText(service, s, Toast.LENGTH_SHORT).show()

    // ---- Building ----
    private fun cellX(c: Int) = anchorX + c * tile
    private fun cellY(r: Int) = anchorY - (blueprint.height - 1 - r) * tile

    private fun startBuild() {
        if (building) return
        val steps = ArrayList<Step>()
        for (layer in Blueprints.layers(blueprint)) {
            steps += Step.Select(layer.slot, layer.name)
            layer.cells.forEach { (r, c) -> steps += Step.Tap(cellX(c), cellY(r)) }
        }
        queue = steps; stepIndex = 0; building = true
        controls.visibility = View.GONE
        ghost?.visibility = View.GONE
        say("Building… don't touch the screen.")
        main.postDelayed({ next() }, 600)
    }

    private fun stopBuild() {
        val was = building
        building = false
        main.removeCallbacksAndMessages(null)
        if (::controls.isInitialized) controls.visibility = View.VISIBLE
        ghost?.visibility = View.VISIBLE
        if (was) say("Stopped.")
    }

    private fun next() {
        if (!building) return
        if (stepIndex >= queue.size) {
            building = false
            controls.visibility = View.VISIBLE; ghost?.visibility = View.VISIBLE
            say("Done! 🏠"); toast("House built 🏠")
            return
        }
        val s = queue[stepIndex++]
        when (s) {
            is Step.Select -> {
                say("Layer: ${s.label} (slot ${s.slot})")
                tap(slot1X + (s.slot - 1) * slotDX, slot1Y + (s.slot - 1) * slotDY, 450)
            }
            is Step.Tap -> tap(s.x, s.y, 170)
        }
    }


    private fun tap(x: Float, y: Float, after: Long) {
        val path = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 60)).build()
        val ok = service.dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { main.postDelayed({ next() }, after) }
            override fun onCancelled(d: GestureDescription?) { main.postDelayed({ next() }, after) }
        }, null)
        if (!ok) { stopBuild(); say("Tap could not be sent.") }
    }

    // ---- Ghost preview ----
    private inner class GhostView(ctx: Context) : View(ctx) {
        private val fill = Paint().apply { style = Paint.Style.FILL }
        private val line = Paint().apply { style = Paint.Style.STROKE; color = Color.WHITE; strokeWidth = 1.5f; alpha = 160 }
        private val slotPaint = Paint().apply { style = Paint.Style.STROKE; color = Color.YELLOW; strokeWidth = 3f }
        private val loc = IntArray(2)

        override fun onDraw(canvas: Canvas) {
            if (!showGrid) return
            getLocationOnScreen(loc)
            val ox = -loc[0].toFloat(); val oy = -loc[1].toFloat()
            val bp = blueprint
            val colorOf = HashMap<Pair<Int, Int>, Int>()
            Blueprints.layers(bp).forEach { l -> l.cells.forEach { colorOf.putIfAbsent(it, l.color) } }
            val half = tile / 2f
            for (r in 0 until bp.height) for (c in 0 until bp.width) {
                val cx = cellX(c) + ox; val cy = cellY(r) + oy
                colorOf[r to c]?.let { fill.color = it; fill.alpha = 110; canvas.drawRect(cx - half, cy - half, cx + half, cy + half, fill) }
                canvas.drawRect(cx - half, cy - half, cx + half, cy + half, line)
            }
            for (i in 0 until 8) {
                val sx = slot1X + i * slotDX + ox; val sy = slot1Y + i * slotDY + oy
                canvas.drawCircle(sx, sy, tile * 0.35f + 6f, slotPaint)
            }
        }
    }
}
