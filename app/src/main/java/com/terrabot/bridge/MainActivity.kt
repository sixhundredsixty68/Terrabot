package com.terrabot.bridge

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private val captureRequest = 4102
    private val scanRequest = 4103
    private val main = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var preview: ImageView
    private lateinit var target: TextView
    private var tapCount = 0

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
        }

        val title = TextView(this).apply {
            text = "Terrabot Bridge"
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
        }
        status = TextView(this).apply { textSize = 14f; setPadding(0, dp(6), 0, dp(8)) }

        val capture = Button(this).apply {
            text = "1) Take a screenshot"
            setOnClickListener {
                val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                startActivityForResult(manager.createScreenCaptureIntent(), captureRequest)
            }
        }
        val accessibility = Button(this).apply {
            text = "2) Turn on touch access"
            setOnClickListener {
                Toast.makeText(this@MainActivity,
                    "Find \"Terrabot touch helper\" (under Installed services) and turn it on. If it is greyed out, use the Unlock button.",
                    Toast.LENGTH_LONG).show()
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }
        val unlock = Button(this).apply {
            text = "Unlock (if touch access is greyed out)"
            setOnClickListener {
                Toast.makeText(this@MainActivity,
                    "Tap ⋮ at the top right, choose \"Allow restricted settings\", then press button 2 again.",
                    Toast.LENGTH_LONG).show()
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        }
        val testTap = Button(this).apply {
            text = "3) Test tap on the target"
            setOnClickListener {
                if (!TerrabotAccessibilityService.isRunning()) {
                    Toast.makeText(this@MainActivity, "Turn on touch access first (button 2).", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                Toast.makeText(this@MainActivity, "Tapping in one second…", Toast.LENGTH_SHORT).show()
                main.postDelayed({
                    val loc = IntArray(2)
                    target.getLocationOnScreen(loc)
                    val x = loc[0] + target.width / 2f
                    val y = loc[1] + target.height / 2f
                    val ok = TerrabotAccessibilityService.tapAt(x, y)
                    if (!ok) Toast.makeText(this@MainActivity, "Failed to send the tap.", Toast.LENGTH_LONG).show()
                }, 1000)
            }
        }

        val builder = Button(this).apply {
            text = "4) 🏠 House builder panel"
            setOnClickListener {
                if (!TerrabotAccessibilityService.showOverlay()) {
                    Toast.makeText(this@MainActivity, "Turn on touch access first (button 2).", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this@MainActivity, "Panel is open. Now go to Terraria.", Toast.LENGTH_LONG).show()
                    moveTaskToBack(true)
                }
            }
        }

        val scan = Button(this).apply {
            text = "5) Scan Terraria screen (experimental)"
            setOnClickListener {
                Toast.makeText(this@MainActivity,
                    "Close the builder panel first so it doesn't cover the tiles. After you allow capture, switch to Terraria: it captures after 6 seconds.",
                    Toast.LENGTH_LONG).show()
                val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                startActivityForResult(manager.createScreenCaptureIntent(), scanRequest)
            }
        }
        val scanPreview = Button(this).apply {
            text = "6) Scanner preview"
            setOnClickListener { startActivity(Intent(this@MainActivity, ScanPreviewActivity::class.java)) }
        }

        val architect = Button(this).apply {
            text = "7) 🤖 AI Architect (needs your API key)"
            setOnClickListener { startActivity(Intent(this@MainActivity, ArchitectActivity::class.java)) }
        }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(8))
            addView(title); addView(status); addView(capture); addView(accessibility); addView(unlock); addView(testTap); addView(builder); addView(scan); addView(scanPreview); addView(architect)
        }

        target = TextView(this).apply {
            text = "🎯 Target\nTaps: 0"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#087E8B"))
            isClickable = true
            setOnClickListener {
                tapCount++
                text = "✅ Tapped!\nCount: $tapCount"
                setBackgroundColor(Color.parseColor("#2E7D32"))
            }
        }

        preview = ImageView(this).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.parseColor("#22000000"))
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(top)
            addView(target, LinearLayout.LayoutParams(dp(170), dp(110)).apply {
                gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(12)
            })
            addView(TextView(this@MainActivity).apply {
                text = "Last screenshot:"
                setPadding(dp(20), dp(14), dp(20), dp(4))
            })
            addView(preview, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(220)).apply {
                leftMargin = dp(20); rightMargin = dp(20)
            })
        }
        val scroll = android.widget.ScrollView(this).apply { addView(content) }
        setContentView(FrameLayout(this).apply { addView(scroll) })
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val on = TerrabotAccessibilityService.isRunning()
        status.text = if (on) "Touch access: ON ✅" else "Touch access: OFF ❌"
        val file = File(getExternalFilesDir(null), CaptureService.FILE_NAME)
        if (file.exists()) {
            BitmapFactory.decodeFile(file.absolutePath)?.let { preview.setImageBitmap(it) }
        }
    }

    @Deprecated("Starter project")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != captureRequest && requestCode != scanRequest) return
        val isScan = requestCode == scanRequest
        if (resultCode != Activity.RESULT_OK || data == null) {
            Toast.makeText(this, "Screen capture permission was denied.", Toast.LENGTH_LONG).show()
            return
        }
        val service = Intent(this, CaptureService::class.java).apply {
            putExtra(CaptureService.EXTRA_RESULT_CODE, resultCode)
            putExtra(CaptureService.EXTRA_RESULT_DATA, data)
            if (isScan) {
                putExtra(CaptureService.EXTRA_DELAY_MS, 6000L)
                putExtra(CaptureService.EXTRA_FILE_NAME, CaptureService.SCAN_FILE_NAME)
            }
        }
        try {
            startForegroundService(service)
        } catch (e: Exception) {
            Toast.makeText(this, "Error: ${e.message}", Toast.LENGTH_LONG).show()
            return
        }
        if (isScan) {
            Toast.makeText(this, "Switch to Terraria now. Capturing in 6 seconds…", Toast.LENGTH_LONG).show()
            moveTaskToBack(true)
        }
        CaptureService.onSaved = {
            main.post {
                if (isScan) {
                    Toast.makeText(this, "Terraria screenshot saved. Open Terrabot → 6) Scanner preview.", Toast.LENGTH_LONG).show()
                    return@post
                }
                refresh()
                val t = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
                Toast.makeText(this, "Screenshot taken ($t) ✅ See it at the bottom.", Toast.LENGTH_LONG).show()
            }
        }
        CaptureService.onError = { msg ->
            main.post { Toast.makeText(this, "Screenshot error: $msg", Toast.LENGTH_LONG).show() }
        }
    }
}
