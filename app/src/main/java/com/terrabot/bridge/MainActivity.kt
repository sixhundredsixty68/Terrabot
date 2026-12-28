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
            text = "۱) گرفتن عکس از صفحه"
            setOnClickListener {
                val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                startActivityForResult(manager.createScreenCaptureIntent(), captureRequest)
            }
        }
        val accessibility = Button(this).apply {
            text = "۲) روشن کردن دسترسی لمس"
            setOnClickListener {
                Toast.makeText(this@MainActivity,
                    "در لیست، «Terrabot touch helper» را پیدا کن و روشنش کن. اگر خاکستری بود، دکمهٔ «باز کردن قفل» را بزن.",
                    Toast.LENGTH_LONG).show()
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }
        val unlock = Button(this).apply {
            text = "باز کردن قفل (اگر دسترسی خاکستری بود)"
            setOnClickListener {
                Toast.makeText(this@MainActivity,
                    "بالا سمت راست ⋮ را بزن و «Allow restricted settings / اجازهٔ تنظیمات محدود» را انتخاب کن، بعد دوباره دکمهٔ ۲.",
                    Toast.LENGTH_LONG).show()
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        }
        val testTap = Button(this).apply {
            text = "۳) لمس آزمایشی روی هدف وسط صفحه"
            setOnClickListener {
                if (!TerrabotAccessibilityService.isRunning()) {
                    Toast.makeText(this@MainActivity, "اول دسترسی لمس (دکمهٔ ۲) را روشن کن.", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                Toast.makeText(this@MainActivity, "یک ثانیه دیگر لمس می‌شود…", Toast.LENGTH_SHORT).show()
                main.postDelayed({
                    val loc = IntArray(2)
                    target.getLocationOnScreen(loc)
                    val x = loc[0] + target.width / 2f
                    val y = loc[1] + target.height / 2f
                    val ok = TerrabotAccessibilityService.tapAt(x, y)
                    if (!ok) Toast.makeText(this@MainActivity, "ارسال لمس ناموفق بود.", Toast.LENGTH_LONG).show()
                }, 1000)
            }
        }

        val builder = Button(this).apply {
            text = "۴) 🏠 پنل ساخت خانه روی بازی"
            setOnClickListener {
                if (!TerrabotAccessibilityService.showOverlay()) {
                    Toast.makeText(this@MainActivity, "اول دسترسی لمس (دکمهٔ ۲) را روشن کن.", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this@MainActivity, "پنل باز شد. حالا برو تو تراریا.", Toast.LENGTH_LONG).show()
                    moveTaskToBack(true)
                }
            }
        }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(8))
            addView(title); addView(status); addView(capture); addView(accessibility); addView(unlock); addView(testTap); addView(builder)
        }

        target = TextView(this).apply {
            text = "🎯 هدف\nلمس: ۰"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#087E8B"))
            isClickable = true
            setOnClickListener {
                tapCount++
                text = "✅ لمس شد!\nتعداد: $tapCount"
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
                text = "آخرین عکس گرفته‌شده:"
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
        status.text = if (on) "دسترسی لمس: روشن ✅" else "دسترسی لمس: خاموش ❌"
        val file = File(getExternalFilesDir(null), CaptureService.FILE_NAME)
        if (file.exists()) {
            BitmapFactory.decodeFile(file.absolutePath)?.let { preview.setImageBitmap(it) }
        }
    }

    @Deprecated("Starter project")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != captureRequest) return
        if (resultCode != Activity.RESULT_OK || data == null) {
            Toast.makeText(this, "اجازهٔ ضبط داده نشد.", Toast.LENGTH_LONG).show()
            return
        }
        val service = Intent(this, CaptureService::class.java).apply {
            putExtra(CaptureService.EXTRA_RESULT_CODE, resultCode)
            putExtra(CaptureService.EXTRA_RESULT_DATA, data)
        }
        try {
            startForegroundService(service)
        } catch (e: Exception) {
            Toast.makeText(this, "خطا: ${e.message}", Toast.LENGTH_LONG).show()
            return
        }
        CaptureService.onSaved = {
            main.post {
                refresh()
                val t = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
                Toast.makeText(this, "عکس گرفته شد ($t) ✅ پایین صفحه را ببین.", Toast.LENGTH_LONG).show()
            }
        }
        CaptureService.onError = { msg ->
            main.post { Toast.makeText(this, "خطای عکس: $msg", Toast.LENGTH_LONG).show() }
        }
    }
}
