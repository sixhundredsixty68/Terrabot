package com.terrabot.bridge

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
    private val captureRequest = 4102

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val title = TextView(this).apply {
            text = "Terrabot Bridge — نمونهٔ اتصال"
            textSize = 21f
            setPadding(0, 0, 0, 18)
        }
        val info = TextView(this).apply {
            text = "این نسخه فقط دو آزمایش دستی دارد: گرفتن یک تصویر از صفحه و یک لمس آزمایشی در مرکز صفحه. هیچ ساخت خودکاری انجام نمی‌دهد."
            textSize = 15f
            setPadding(0, 0, 0, 18)
        }
        val capture = Button(this).apply {
            text = "۱) اجازهٔ گرفتن تصویر صفحه"
            setOnClickListener {
                val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                startActivityForResult(manager.createScreenCaptureIntent(), captureRequest)
            }
        }
        val accessibility = Button(this).apply {
            text = "۲) فعال‌کردن دسترسی لمس"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        val testTap = Button(this).apply {
            text = "۳) لمس آزمایشی مرکز صفحه"
            setOnClickListener {
                val ok = TerrabotAccessibilityService.tapCenter()
                Toast.makeText(this@MainActivity,
                    if (ok) "فرمان لمس ارسال شد" else "اول سرویس دسترس‌پذیری را فعال کن",
                    Toast.LENGTH_LONG).show()
            }
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 36, 28, 28)
            addView(title); addView(info); addView(capture); addView(accessibility); addView(testTap)
        }
        setContentView(layout)
    }

    @Deprecated("Use Activity Result API in a production app")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == captureRequest && resultCode == Activity.RESULT_OK && data != null) {
            val service = Intent(this, CaptureService::class.java).apply {
                putExtra(CaptureService.EXTRA_RESULT_CODE, resultCode)
                putExtra(CaptureService.EXTRA_RESULT_DATA, data)
            }
            startForegroundService(service)
            Toast.makeText(this, "درخواست ثبت تصویر ارسال شد؛ مجوز فقط برای همین نشست است.", Toast.LENGTH_LONG).show()
        }
    }
}
