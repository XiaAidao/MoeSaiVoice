package com.example.moesaivoice

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class SplashActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val isDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val background = if (isDark) 0xFF151018.toInt() else 0xFFF7F1F5.toInt()
        val foreground = if (isDark) 0xFFF7EAF2.toInt() else 0xFF352431.toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(32, 32, 32, 32)
            setBackgroundColor(background)
        }
        val emblem = TextView(this).apply {
            text = "M"
            textSize = 64f
            gravity = Gravity.CENTER
            setTextColor(foreground)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        root.addView(emblem, LinearLayout.LayoutParams(180, 180))
        val name = TextView(this).apply {
            text = "MajoStimme"
            textSize = 28f
            setTextColor(foreground)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, 22, 0, 0)
        }
        root.addView(name)
        val tagline = TextView(this).apply {
            text = "The Voice of the Witch"
            textSize = 14f
            setTextColor(foreground)
            gravity = Gravity.CENTER
            setPadding(0, 8, 0, 0)
        }
        root.addView(tagline)
        setContentView(root)
        Handler(Looper.getMainLooper()).postDelayed({
            startActivity(Intent(this, MainActivity::class.java))
            finish()
        }, 1100)
    }
}
