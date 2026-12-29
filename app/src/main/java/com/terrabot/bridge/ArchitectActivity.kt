package com.terrabot.bridge

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import kotlin.math.min

/**
 * AI Architect screen: configure a model provider with your own API key, declare your
 * materials, type a request, and inspect the generated design and its validation.
 * Read-only with respect to the game: it never taps the screen or builds anything.
 */
class ArchitectActivity : AppCompatActivity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var keys: SecureKeyStore
    private val prefs by lazy { getSharedPreferences("terrabot_ai", Context.MODE_PRIVATE) }

    private lateinit var rbOpenAi: RadioButton
    private lateinit var rbGemini: RadioButton
    private lateinit var baseUrl: EditText
    private lateinit var model: EditText
    private lateinit var apiKey: EditText
    private lateinit var keyStatus: TextView
    private val materialFields = LinkedHashMap<MaterialRole, EditText>()
    private lateinit var materialsKnown: CheckBox
    private lateinit var useScan: CheckBox
    private lateinit var request: EditText
    private lateinit var generate: Button
    private lateinit var progress: TextView
    private lateinit var designView: DesignView
    private lateinit var output: TextView
    @Volatile private var running = false

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun header(t: String) = TextView(this).apply {
        text = t; textSize = 16f; setTypeface(typeface, Typeface.BOLD); setPadding(0, dp(14), 0, dp(4))
    }
    private fun label(t: String) = TextView(this).apply { text = t; textSize = 12f }
    private fun field(hint: String, type: Int = InputType.TYPE_CLASS_TEXT) = EditText(this).apply {
        this.hint = hint; inputType = type; textSize = 14f
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        keys = SecureKeyStore(this)

        rbOpenAi = RadioButton(this).apply { text = ProviderKind.OPENAI_COMPATIBLE.label; id = View.generateViewId() }
        rbGemini = RadioButton(this).apply { text = ProviderKind.GEMINI.label; id = View.generateViewId() }
        val group = RadioGroup(this).apply { addView(rbOpenAi); addView(rbGemini) }
        baseUrl = field("Base URL, e.g. ${ProviderConfig.DEFAULT_OPENAI_BASE}", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        model = field("Model name (e.g. the model id your provider lists)")
        apiKey = field("API key (stored encrypted on this phone)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        keyStatus = label("")
        group.setOnCheckedChangeListener { _, id ->
            if (id == rbGemini.id && baseUrl.text.isBlank()) baseUrl.setText(ProviderConfig.DEFAULT_GEMINI_BASE)
            if (id == rbOpenAi.id && baseUrl.text.isBlank()) baseUrl.setText(ProviderConfig.DEFAULT_OPENAI_BASE)
        }
        val freeBtn = Button(this).apply {
            text = "Use free AI (Pollinations, no key, slow)"; isAllCaps = false
            setOnClickListener {
                rbOpenAi.isChecked = true
                baseUrl.setText(ProviderConfig.FREE_POLLINATIONS_BASE)
                model.setText(ProviderConfig.FREE_POLLINATIONS_MODEL)
                saveSettings()
                toast("Free AI selected. No key needed, but it allows about 1 reply every 45 seconds, so a design can take a few minutes.")
            }
        }
        val saveBtn = Button(this).apply { text = "Save provider settings"; isAllCaps = false; setOnClickListener { saveSettings() } }
        val clearBtn = Button(this).apply { text = "Delete saved API key"; isAllCaps = false
            setOnClickListener { keys.clear(); refreshKeyStatus(); toast("API key deleted.") } }

        val matGrid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        MaterialRole.values().forEach { role ->
            val f = field("0", InputType.TYPE_CLASS_NUMBER).apply { setText(prefs.getInt("mat_${role.name}", 0).takeIf { it > 0 }?.toString() ?: "") }
            materialFields[role] = f
            matGrid.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(label("${ArchitectAgent.legendFor(role)} ${role.name.lowercase().replace('_', ' ')} (slot ${role.defaultSlot})"),
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 2f))
                addView(f, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            })
        }
        materialsKnown = CheckBox(this).apply {
            text = "These counts are what's in my hotbar slots (I typed them myself)"
            isChecked = prefs.getBoolean("mat_known", false)
        }
        useScan = CheckBox(this).apply {
            text = "Use the last Terraria scan (experimental, screenshot-based)"
            isChecked = prefs.getBoolean("use_scan", false)
        }
        request = field("e.g. a cozy two-floor wooden house with a red roof, big windows and stairs",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE).apply { minLines = 3; setText(prefs.getString("request", "")) }
        generate = Button(this).apply { text = "Generate design with AI"; isAllCaps = false; setOnClickListener { runAgent() } }
        progress = label("")
        designView = DesignView(this)
        output = TextView(this).apply { textSize = 12f; setTypeface(Typeface.MONOSPACE); setTextIsSelectable(true) }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(16), dp(14), dp(32))
            addView(TextView(this@ArchitectActivity).apply { text = "AI Architect"; textSize = 22f; setTypeface(typeface, Typeface.BOLD) })
            addView(label("Designs only. Nothing is built automatically. Uses your own AI provider account; requests go straight from this phone to that provider."))
            addView(header("1. AI provider"))
            addView(freeBtn); addView(group); addView(baseUrl); addView(model); addView(apiKey); addView(keyStatus)
            addView(saveBtn); addView(clearBtn)
            addView(header("2. Materials you have"))
            addView(matGrid); addView(materialsKnown)
            addView(header("3. World"))
            addView(useScan)
            addView(label("Without a scan the design is only checked for structure and Terraria housing rules."))
            addView(header("4. Request"))
            addView(request); addView(generate); addView(progress)
            addView(designView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(output)
        }
        setContentView(ScrollView(this).apply { addView(content) })
        loadSettings()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun loadSettings() {
        val kind = runCatching { ProviderKind.valueOf(prefs.getString("kind", ProviderKind.OPENAI_COMPATIBLE.name)!!) }
            .getOrDefault(ProviderKind.OPENAI_COMPATIBLE)
        (if (kind == ProviderKind.GEMINI) rbGemini else rbOpenAi).isChecked = true
        baseUrl.setText(prefs.getString("base", if (kind == ProviderKind.GEMINI) ProviderConfig.DEFAULT_GEMINI_BASE else ProviderConfig.DEFAULT_OPENAI_BASE))
        model.setText(prefs.getString("model", ""))
        refreshKeyStatus()
    }

    private fun refreshKeyStatus() {
        keyStatus.text = if (keys.hasKey()) "API key: saved (encrypted). Leave the field empty to keep it." else "API key: none saved."
    }

    private fun currentConfig() = ProviderConfig(
        if (rbGemini.isChecked) ProviderKind.GEMINI else ProviderKind.OPENAI_COMPATIBLE,
        baseUrl.text.toString().trim(), model.text.toString().trim())

    private fun saveSettings() {
        val c = currentConfig()
        prefs.edit().putString("kind", c.kind.name).putString("base", c.baseUrl).putString("model", c.model).apply()
        val k = apiKey.text.toString().trim()
        if (k.isNotEmpty()) { keys.save(k); apiKey.setText("") }
        refreshKeyStatus()
        toast("Provider settings saved.")
    }

    private fun materials(): Map<MaterialRole, Int>? {
        val m = materialFields.mapValues { it.value.text.toString().trim().toIntOrNull()?.coerceAtLeast(0) ?: 0 }
        val e = prefs.edit()
        m.forEach { (r, v) -> e.putInt("mat_${r.name}", v) }
        e.putBoolean("mat_known", materialsKnown.isChecked).apply()
        return if (materialsKnown.isChecked) m else null
    }

    private fun runAgent() {
        if (running) return
        val config = currentConfig()
        if (!config.isComplete()) { toast("Set the provider, base URL and model first."); return }
        if (apiKey.text.isNotBlank()) saveSettings()
        val key = keys.load() ?: ""
        if (key.isBlank() && config.kind == ProviderKind.GEMINI) { toast("Gemini needs an API key."); return }
        val req = request.text.toString()
        if (req.isBlank()) { toast("Type what you want to build."); return }
        val mats = materials()
        prefs.edit().putString("request", req).putBoolean("use_scan", useScan.isChecked).apply()
        val withScan = useScan.isChecked
        running = true; generate.isEnabled = false; output.text = ""; designView.show(null)
        Thread {
            var snapshot: WorldSnapshot? = null
            val notes = StringBuilder()
            if (withScan) {
                val scan = LastScan.scan(this)
                if (scan == null) notes.append("No scan used: take a scan and calibrate the builder first.\n")
                else {
                    val hotbar = mats?.let { ArchitectAgent.declaredHotbar(it) }
                        ?: List(HousePlanner.HOTBAR_SIZE) { HotbarSlot.Unknown }
                    snapshot = scan.toSnapshot(hotbar)
                    notes.append("Scan: ${scan.width}x${scan.height} tiles, ${scan.count(TileKind.UNKNOWN)} unknown, ")
                        .append(if (scan.complete) "complete" else "INCOMPLETE").append(".\n")
                }
            }
            val agent = ArchitectAgent(clientFor(config, key))
            val result = agent.design(req, snapshot, mats) { msg -> main.post { progress.text = msg } }
            main.post {
                running = false; generate.isEnabled = true
                progress.text = result.message
                designView.show(result.design)
                output.text = notes.toString() + report(result)
            }
        }.start()
    }

    private fun report(r: AgentResult): String = buildString {
        r.design?.let { d ->
            append("${if (r.success) "✅" else "⚠️"} ${d.name} (${d.width}x${d.height})\n")
            if (d.description.isNotBlank()) append(d.description).append('\n')
            d.rooms.forEach { append("• Room ${it.name}: x=${it.x} y=${it.y} ${it.width}x${it.height}\n") }
            append("Blocks #:${d.count('#')} roof R:${d.count('R')} walls W:${d.count('W')} windows G:${d.count('G')} ")
            append("doors D:${d.count('D')} platforms P:${d.count('P')} torches T:${d.count('T')} chairs c:${d.count('c')} tables t:${d.count('t')}\n")
            append("\nGrid:\n"); d.rows.forEach { append(it).append('\n') }
        }
        r.validation?.let { v ->
            if (v.errors.isNotEmpty()) { append("\nErrors:\n"); v.errors.forEach { append("- $it\n") } }
            if (v.warnings.isNotEmpty()) { append("\nWarnings:\n"); v.warnings.forEach { append("- $it\n") } }
            when (val p = v.plan) {
                is PlanResult.Ready -> append("\nWorld plan: anchor (${p.plan.anchor.x}, ${p.plan.anchor.y}), ${p.plan.operations.size} operations (not executed).\n")
                is PlanResult.Refused -> append("\nWorld plan refused.\n")
                null -> Unit
            }
        }
        if (r.success && r.design != null) {
            val ops = DesignValidator().relativeOperations(r.design)
            append("\nTile-by-tile plan (design coordinates, ${ops.count { it.startsWith("  ") }} placements):\n")
            ops.take(400).forEach { append(it).append('\n') }
        }
        append("\nAttempts:\n")
        r.attempts.forEach { a ->
            append("#${a.number}: ")
            append(when {
                a.requestError != null -> "request failed: ${a.requestError}"
                a.parseError != null -> "unparseable: ${a.parseError}"
                a.validation?.ok == true -> "valid"
                else -> "${a.validation?.errors?.size ?: 0} error(s)"
            }).append('\n')
        }
    }

    /** Draws a design grid with one colour per legend character. */
    private class DesignView(ctx: Context) : View(ctx) {
        private var design: ArchitectDesign? = null
        private val p = Paint()
        private val grid = Paint().apply { style = Paint.Style.STROKE; color = Color.argb(60, 0, 0, 0); strokeWidth = 1f }
        private val text = Paint().apply { color = Color.BLACK; textAlign = Paint.Align.CENTER; isAntiAlias = true }

        fun show(d: ArchitectDesign?) { design = d; requestLayout(); invalidate() }

        override fun onMeasure(w: Int, h: Int) {
            val width = MeasureSpec.getSize(w)
            val d = design
            setMeasuredDimension(width, if (d == null || d.width == 0) 0 else min(width, (width.toFloat() / d.width * d.height).toInt() + 8))
        }

        override fun onDraw(canvas: Canvas) {
            val d = design ?: return
            val cell = min(width.toFloat() / d.width, height.toFloat() / d.height)
            text.textSize = cell * 0.6f
            for (r in 0 until d.height) for (c in 0 until d.width) {
                val ch = d.at(r, c)
                p.color = when (ch) {
                    '#' -> Color.rgb(192, 128, 64); 'R' -> Color.rgb(176, 58, 46); 'W' -> Color.rgb(122, 82, 48)
                    'G' -> Color.rgb(127, 211, 240); 'D' -> Color.rgb(224, 176, 96); 'P' -> Color.rgb(215, 168, 110)
                    'T' -> Color.rgb(255, 213, 79); 'c' -> Color.rgb(161, 136, 127); 't' -> Color.rgb(141, 110, 99)
                    else -> Color.rgb(235, 240, 245)
                }
                val l = c * cell; val t = r * cell
                canvas.drawRect(l, t, l + cell, t + cell, p)
                canvas.drawRect(l, t, l + cell, t + cell, grid)
                if (ch in "DTct P") canvas.drawText(ch.toString(), l + cell / 2, t + cell * 0.75f, text)
            }
        }
    }
}
