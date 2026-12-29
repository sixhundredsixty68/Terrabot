package com.terrabot.bridge

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

/**
 * Scanner preview: shows the last scan screenshot with the classified tile grid on top,
 * the calibration, counts per TileKind, and lets you run HousePlanner on the result.
 * Read-only: nothing here taps the screen or starts building.
 */
class ScanPreviewActivity : AppCompatActivity() {
    private val main = Handler(Looper.getMainLooper())
    private val scanner = WorldScanner()
    private var bitmap: Bitmap? = null
    private var baseCal: GridCalibration? = null
    private var dx = 0f
    private var dy = 0f
    private var dTile = 0f
    private var result: ScanResult? = null

    private lateinit var view: ScanView
    private lateinit var info: TextView
    private lateinit var planText: TextView

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun btn(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; textSize = 12f; setOnClickListener { onClick() }
    }

    private fun row(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        views.forEach { addView(it, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        view = ScanView(this)
        info = TextView(this).apply { textSize = 12f; setPadding(0, dp(6), 0, dp(6)) }
        planText = TextView(this).apply { textSize = 12f; setTypeface(Typeface.MONOSPACE); setPadding(0, dp(6), 0, dp(24)) }

        val legend = TextView(this).apply {
            textSize = 11f
            text = "Legend: no fill = EMPTY (sky)   brown = SOLID   purple = WALL   blue = LIQUID   " +
                "grey with ✕ = UNKNOWN   red frame = scan boundary   yellow = UI / player masks"
        }
        val step = { max(1f, (baseCal?.tilePx ?: 16f) / 4f) }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(16), dp(12), dp(12))
            addView(TextView(this@ScanPreviewActivity).apply {
                text = "Scanner preview (experimental)"; textSize = 20f; setTypeface(typeface, Typeface.BOLD)
            })
            addView(view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(legend)
            addView(row(btn("←") { dx -= step(); rescan() }, btn("↑") { dy -= step(); rescan() },
                btn("↓") { dy += step(); rescan() }, btn("→") { dx += step(); rescan() }))
            addView(row(btn("Tile −") { dTile -= 1f; rescan() }, btn("Tile +") { dTile += 1f; rescan() },
                btn("Reset") { dx = 0f; dy = 0f; dTile = 0f; rescan() }))
            addView(info)
            addView(btn("Run HousePlanner on this scan") { runPlanner() })
            addView(planText)
        }
        setContentView(ScrollView(this).apply { addView(content) })
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    private fun load() {
        val file = File(getExternalFilesDir(null), CaptureService.SCAN_FILE_NAME)
        bitmap = if (file.exists()) BitmapFactory.decodeFile(file.absolutePath) else null
        val prefs = getSharedPreferences("terrabot", Context.MODE_PRIVATE)
        // Reuse the builder overlay's calibration: centre of its bottom-left tile + tile size.
        baseCal = if (prefs.contains("tile"))
            GridCalibration(prefs.getFloat("ax", 0f), prefs.getFloat("ay", 0f), prefs.getFloat("tile", 0f)) else null
        val missing = when {
            bitmap == null -> "No scan screenshot yet. Use \"5) Scan Terraria screen\" on the main screen."
            baseCal == null -> "Not calibrated. Open the builder panel in Terraria and press Calibrate first."
            else -> null
        }
        if (missing != null) { info.text = missing; result = null; view.update(bitmap, null); return }
        val taken = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(file.lastModified()))
        info.text = "Screenshot from $taken. Scanning…"
        rescan()
    }

    private fun currentCal(): GridCalibration? = baseCal?.let {
        GridCalibration(it.refCenterX + dx, it.refCenterY + dy, it.tilePx + dTile)
    }

    private fun rescan() {
        val bmp = bitmap ?: return
        val cal = currentCal() ?: return
        planText.text = ""
        Thread {
            val px = IntArray(bmp.width * bmp.height)
            bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
            val r = scanner.scan(PixelImage(bmp.width, bmp.height, px), cal)
            main.post { result = r; view.update(bmp, r); info.text = describe(r) }
        }.start()
    }

    private fun describe(r: ScanResult): String {
        val c = r.calibration
        val unknownBy = r.readings.filter { it.kind == TileKind.UNKNOWN }
            .groupingBy { it.reason?.name ?: "?" }.eachCount()
        return buildString {
            append("Calibration: tile (0,0) centre at (%.0f, %.0f) px, tile %.1f px".format(c.refCenterX, c.refCenterY, c.tilePx))
            append(if (dx != 0f || dy != 0f || dTile != 0f) " (adjusted here only, builder unchanged)\n" else "\n")
            append("Screenshot: ${r.imageWidth}×${r.imageHeight} px\n")
            append("Scan: origin (${r.originX}, ${r.originY}), ${r.width}×${r.height} tiles, ")
            append(if (r.complete) "complete\n" else "INCOMPLETE\n")
            append("EMPTY ${r.count(TileKind.EMPTY)}  SOLID ${r.count(TileKind.SOLID)}  WALL ${r.count(TileKind.WALL)}  ")
            append("LIQUID ${r.count(TileKind.LIQUID)}  UNKNOWN ${r.count(TileKind.UNKNOWN)}\n")
            if (unknownBy.isNotEmpty()) append("Unknown because: $unknownBy\n")
            append("Coordinates are relative to this screenshot, not Terraria world coordinates.\n")
            r.issues.forEach { append("• $it\n") }
        }
    }

    private fun runPlanner() {
        val r = result ?: run { planText.text = "Nothing scanned yet."; return }
        val planner = HousePlanner()
        val snap = r.toSnapshot()
        val sb = StringBuilder()
        when (val p = planner.plan(snap)) {
            is PlanResult.Ready -> {
                val plan = p.plan
                sb.append("PLAN READY (preview only, nothing will be built)\n")
                sb.append("Blueprint: ${plan.blueprint.name}\nAnchor: (${plan.anchor.x}, ${plan.anchor.y})\n")
                sb.append("Operations: ${plan.operations.size}\n")
            }
            is PlanResult.Refused -> {
                sb.append("REFUSED\n")
                p.refusals.forEach { sb.append("• ${it.reason}: ${it.detail}\n") }
            }
        }
        // Site check only (ignores materials), so you can see whether the terrain part works.
        if (snap.complete) {
            sb.append("\nTerrain check per blueprint (materials ignored):\n")
            for (bp in Blueprints.all) {
                val sites = planner.findSites(snap, bp)
                val ok = sites.count { it.ok }
                sb.append("• ${bp.name}: $ok clear site(s) of ${sites.size} checked")
                if (ok == 0 && sites.isNotEmpty()) {
                    val why = sites.flatMap { it.problems }.groupingBy { it }.eachCount()
                    sb.append(" ${why}")
                }
                sb.append('\n')
            }
        }
        planText.text = sb.toString()
    }

    /** Draws the screenshot scaled to the view width, with the scan overlay. */
    private class ScanView(ctx: Context) : View(ctx) {
        private var bmp: Bitmap? = null
        private var scan: ScanResult? = null
        private val fill = Paint().apply { style = Paint.Style.FILL }
        private val stroke = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 1f; color = Color.argb(90, 255, 255, 255) }
        private val cross = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 1.5f; color = Color.argb(200, 230, 230, 230) }
        private val bound = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 3f; color = Color.RED }
        private val mask = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 2f; color = Color.YELLOW }
        private val origin = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 3f; color = Color.GREEN }

        fun update(b: Bitmap?, r: ScanResult?) { bmp = b; scan = r; requestLayout(); invalidate() }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val b = bmp
            val h = if (b == null || b.width == 0) 0 else (w.toFloat() * b.height / b.width).toInt()
            setMeasuredDimension(w, h)
        }

        override fun onDraw(canvas: Canvas) {
            val b = bmp ?: return
            val s = width.toFloat() / b.width
            canvas.drawBitmap(b, null, RectF(0f, 0f, width.toFloat(), b.height * s), null)
            val r = scan ?: return
            for (t in r.readings) {
                val rect = r.calibration.tileRect(t.pos)
                val l = rect.left * s; val tp = rect.top * s; val rt = rect.right * s; val bt = rect.bottom * s
                val color = when (t.kind) {
                    TileKind.EMPTY -> null
                    TileKind.SOLID -> Color.argb(120, 150, 90, 40)
                    TileKind.WALL -> Color.argb(120, 140, 60, 170)
                    TileKind.LIQUID -> Color.argb(130, 30, 110, 230)
                    TileKind.UNKNOWN -> Color.argb(110, 90, 90, 90)
                }
                if (color != null) { fill.color = color; canvas.drawRect(l, tp, rt, bt, fill) }
                if (t.kind == TileKind.UNKNOWN) { canvas.drawLine(l, tp, rt, bt, cross); canvas.drawLine(rt, tp, l, bt, cross) }
                canvas.drawRect(l, tp, rt, bt, stroke)
            }
            if (r.width > 0) {
                val a = r.calibration.tileRect(TilePos(r.originX, r.originY))
                val z = r.calibration.tileRect(TilePos(r.originX + r.width - 1, r.originY + r.height - 1))
                canvas.drawRect(a.left * s, a.top * s, z.right * s, z.bottom * s, bound)
                val o = r.calibration.tileRect(TilePos(0, 0))
                canvas.drawRect(o.left * s, o.top * s, o.right * s, o.bottom * s, origin)
            }
            r.masks.forEach { m -> canvas.drawRect(m.left * s, m.top * s, m.right * s, m.bottom * s, mask) }
        }
    }
}
