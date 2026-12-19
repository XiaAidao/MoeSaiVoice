package com.example.moesaivoice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import android.app.Dialog
import android.view.WindowManager
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.nekospeak.tts.engine.OpenJtalkWrapper
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.LongBuffer
import java.nio.FloatBuffer
import java.util.zip.ZipInputStream
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {
    private data class Role(val key: String, val label: String)
    private val roles = listOf(
        Role("anan", "安安"), Role("arisa", "亚里沙"), Role("ema", "艾玛"),
        Role("gokucho", "典狱长"), Role("hanna", "汉娜"), Role("hiro", "希罗"),
        Role("koko", "可可"), Role("mago", "玛格"), Role("meruru", "梅露露"),
        Role("miria", "米莉亚"), Role("nanoka", "奈叶香"), Role("noa", "诺亚"),
        Role("reia", "蕾雅"), Role("sheri", "雪莉"), Role("yuki", "雪")
    )
    private val prefs by lazy { getSharedPreferences("majo_stimme", Context.MODE_PRIVATE) }
    private lateinit var page: LinearLayout
    private lateinit var headerTitle: TextView
    private lateinit var headerActions: LinearLayout
    private lateinit var bottomNav: LinearLayout
    private lateinit var status: TextView
    private lateinit var chineseInput: EditText
    private lateinit var japaneseInput: EditText
    private var generateButton: Button? = null
    private var speedLabel: TextView? = null
    private var selectedRole = "anan"
    private val requestZip = 4102
    private val requestSave = 4103
    private val requestBackground = 4104
    private val requestTranslationPack = 4105
    private val requestHyMtModel = 4106
    @Volatile private var hyMtHandle: Long = 0L
    private val hyMtLock = Any()
    @Volatile private var lastWav: ByteArray? = null
    @Volatile private var lastPcm: ShortArray? = null
    @Volatile private var lastSampleRate = 22050

    private val dark: Boolean get() = prefs.getString("theme", "system") == "dark" ||
        (prefs.getString("theme", "system") == "system" &&
            (resources.configuration.uiMode and 0x30) == 0x20)
    private val bg: Int get() = if (dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
    private val panel: Int get() = if (dark) 0xFF17151B.toInt() else 0xFFF4F1F6.toInt()
    private val fg: Int get() = if (dark) 0xFFF5F1F8.toInt() else 0xFF211D25.toInt()
    private val muted: Int get() = if (dark) 0xFFB8AFBE.toInt() else 0xFF716A76.toInt()
    private val accent: Int get() = if (dark) 0xFFE5A8C8.toInt() else 0xFF8D426B.toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selectedRole = prefs.getString("default_role", "anan") ?: "anan"
        migrateDefaultSpeechSpeed()
        buildShell()
        if (prefs.getInt("startup_disclaimer_version", 0) < 3) showStartupDisclaimer()
        else checkModelIntegrity()
    }

    override fun onDestroy() {
        // Release the native HY-MT engine when this Activity is permanently destroyed.
        // Keep the lock shared with translation/model replacement to avoid racing JNI calls.
        synchronized(hyMtLock) {
            if (hyMtHandle != 0L) {
                try {
                    HyMtNative().nativeRelease(hyMtHandle)
                } catch (_: Exception) {
                    // Native cleanup must not prevent Activity teardown.
                } finally {
                    hyMtHandle = 0L
                }
            }
        }
        super.onDestroy()
    }

    private fun migrateDefaultSpeechSpeed() {
        if (prefs.getInt("speech_speed_profile_version", 0) >= 2) return
        val editor = prefs.edit()
        roles.forEach { role ->
            val key = "speech_speed_${role.key}"
            if (prefs.contains(key) && kotlin.math.abs(prefs.getFloat(key, 0.8f) - 0.8f) < 0.001f) {
                editor.putFloat(key, 0.7f)
            }
        }
        editor.putInt("speech_speed_profile_version", 2)
        editor.apply()
    }

    private fun buildShell() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            layoutParams = ViewGroup.LayoutParams(-1, -1)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(14), dp(16), dp(12))
        }
        headerTitle = TextView(this).apply {
            text = "首页"
            textSize = 23f
            setTextColor(fg)
            typeface = Typeface.DEFAULT_BOLD
        }
        headerActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(headerTitle, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(headerActions)
        root.addView(header, LinearLayout.LayoutParams(-1, -2))

        page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(12))
        }
        root.addView(ScrollView(this).apply {
            isFillViewport = true
            addView(page)
        }, LinearLayout.LayoutParams(-1, 0, 1f))

        bottomNav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(8), dp(4), dp(8))
            setBackgroundColor(panel)
        }
        root.addView(bottomNav, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
        showHome()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()
    private fun resetPage(title: String, showShare: Boolean = false, showBack: Boolean = false, backAction: (() -> Unit)? = null) {
        headerTitle.text = title
        headerActions.removeAllViews()
        if (showBack) {
            headerActions.addView(actionButton("‹") { (backAction ?: { showUser() })() })
        }
        if (showShare) headerActions.addView(actionButton("分享") { showAudioActions() })
        page.removeAllViews()
        page.setBackgroundColor(bg)
        bottomNav.visibility = if (showBack || showShare) View.GONE else View.VISIBLE
    }

    private fun actionButton(label: String, action: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = 19f
            setTextColor(accent)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(6), dp(8), dp(6))
            setOnClickListener { action() }
        }

    private fun makeText(value: String, size: Float = 15f, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(fg)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(5), 0, dp(5))
        }

    private fun addText(value: String, size: Float = 15f, bold: Boolean = false) {
        page.addView(makeText(value, size, bold), LinearLayout.LayoutParams(-1, -2))
    }

    private fun addGap(height: Int = 10) {
        page.addView(View(this), LinearLayout.LayoutParams(1, dp(height)))
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(15), dp(12), dp(15), dp(12))
        background = rounded(panel, 16)
    }

    private fun rounded(color: Int, radius: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }

    private fun addButton(label: String, enabled: Boolean = true, action: () -> Unit) {
        val button = Button(this).apply {
            text = label
            isEnabled = enabled
            setOnClickListener { action() }
        }
        page.addView(button, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(5)
            bottomMargin = dp(5)
        })
    }

    private fun buildBottomNav(active: String) {
        bottomNav.removeAllViews()
        listOf("首页", "角色", "广场", "用户").forEach { label ->
            val item = TextView(this).apply {
                text = label
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(if (label == active) accent else muted)
                setPadding(dp(5), dp(8), dp(5), dp(8))
                setOnClickListener {
                    when (label) {
                        "首页" -> showHome()
                        "角色" -> showRoles()
                        "广场" -> showSquare()
                        "用户" -> showUser()
                    }
                }
            }
            bottomNav.addView(item, LinearLayout.LayoutParams(0, -2, 1f))
        }
        bottomNav.visibility = View.VISIBLE
    }

    private fun showHome() {
        resetPage("首页")
        buildBottomNav("首页")
        addGap(20)
        addText("MajoStimme", 27f, true)
        addText("The Voice of the Witch", 14f)
        addGap(12)
        val box = card()
        box.addView(makeText("本地角色语音合成", 18f, true))
        box.addView(makeText("选择角色、输入日语文本，即可在设备本地生成语音。", 14f))
        page.addView(box, LinearLayout.LayoutParams(-1, -2))
        addGap(16)
        val defaultKey = prefs.getString("default_role", null)
        val defaultRole = installedRoles().firstOrNull { it.key == defaultKey }
        if (defaultRole != null) {
            addButton("使用默认角色：${defaultRole.label}") { openVoicePage(defaultRole) }
        }
        addButton("进入角色列表") { showRoles() }
        addText("当前版本：1.1.0（开发中）", 12f)
    }

    private fun installedRoles(): List<Role> {
        val detected = roles.filter {
            File(filesDir, "models/${it.key}/model.onnx").isFile &&
                File(filesDir, "models/${it.key}/config.json").isFile
        }
        val saved = prefs.getStringSet("installed_roles", null)
        if (saved == null) {
            prefs.edit().putStringSet("installed_roles", detected.map { it.key }.toMutableSet()).apply()
            return detected
        }
        return detected.filter { it.key in saved }
    }

    private fun showRoles() {
        resetPage("角色")
        buildBottomNav("角色")
        addButton("＋ 导入其他 ZIP") { chooseZip() }
        addGap(8)
        val installed = installedRoles()
        if (installed.isEmpty()) {
            val empty = card()
            empty.addView(makeText("还没有安装角色模型", 17f, true))
            empty.addView(makeText("导入模型 ZIP 后，这里会显示已识别的角色。", 13f))
            page.addView(empty, LinearLayout.LayoutParams(-1, -2))
        }
        installed.forEach { role ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(7), dp(6), dp(7))
                background = rounded(panel, 14)
            }
            val name = TextView(this).apply {
                text = role.label
                textSize = 17f
                setTextColor(fg)
                typeface = Typeface.DEFAULT_BOLD
            }
            row.addView(name, LinearLayout.LayoutParams(0, -2, 1f))
            val use = Button(this).apply {
                text = "使用该模型"
                setOnClickListener { openVoicePage(role) }
            }
            row.addView(use)
            val menu = TextView(this).apply {
                text = "⋮"
                textSize = 30f
                typeface = Typeface.DEFAULT_BOLD
                includeFontPadding = false
                gravity = Gravity.CENTER
                contentDescription = "角色菜单"
                setTextColor(fg)
                setPadding(dp(12), dp(4), dp(8), dp(4))
                setOnClickListener { showRoleMenu(role) }
            }
            row.addView(menu)
            page.addView(row, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(8)
            })
        }
    }

    private fun showRoleMenu(role: Role) {
        AlertDialog.Builder(this)
            .setTitle(role.label)
            .setItems(arrayOf("使用该模型", "收藏 / 取消收藏", "删除模型")) { _, which ->
                when (which) {
                    0 -> openVoicePage(role)
                    1 -> {
                        val set = prefs.getStringSet("favorites", emptySet())?.toMutableSet() ?: mutableSetOf()
                        if (!set.add(role.key)) set.remove(role.key)
                        prefs.edit().putStringSet("favorites", set).apply()
                        Toast.makeText(this, if (role.key in set) "已收藏" else "已取消收藏", Toast.LENGTH_SHORT).show()
                    }
                    2 -> confirmDelete(role)
                }
            }.show()
    }

    private fun confirmDelete(role: Role) {
        val check = CheckBox(this).apply { text = "删除本地文件"; setTextColor(fg) }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
            addView(makeText("将从角色列表中移除「${role.label}」。", 14f))
            addView(check)
        }
        AlertDialog.Builder(this)
            .setTitle("删除模型")
            .setView(container)
            .setNegativeButton("取消", null)
            .setPositiveButton("确认") { _, _ ->
                val favorites = prefs.getStringSet("favorites", emptySet())?.toMutableSet() ?: mutableSetOf()
                favorites.remove(role.key)
                val installed = prefs.getStringSet("installed_roles", emptySet())?.toMutableSet() ?: mutableSetOf()
                installed.remove(role.key)
                prefs.edit().putStringSet("favorites", favorites).putStringSet("installed_roles", installed).apply()
                if (prefs.getString("default_role", "") == role.key) {
                    prefs.edit().remove("default_role").apply()
                }
                if (check.isChecked) File(filesDir, "models/${role.key}").deleteRecursively()
                showRoles()
            }.show()
    }

    private fun openVoicePage(role: Role) {
        selectedRole = role.key
        val history = prefs.getStringSet("history", emptySet())?.toMutableSet() ?: mutableSetOf()
        history.remove(role.key)
        history.add(role.key)
        prefs.edit().putStringSet("history", history).apply()
        resetPage(role.label, showShare = true, showBack = true, backAction = { showRoles() })
        val info = card()
        info.addView(makeText(role.label, 21f, true))
        info.addView(makeText("本地角色模型 · 日语语音合成", 13f))
        page.addView(info, LinearLayout.LayoutParams(-1, -2))
        addGap(10)
        addText("中文原文", 14f, true)
        chineseInput = EditText(this).apply {
            hint = "输入中文内容"
            minLines = 3
            maxLines = 6
            gravity = Gravity.TOP
            textSize = 16f
            setTextColor(fg)
            setHintTextColor(muted)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = rounded(panel, 14)
        }
        page.addView(chineseInput, LinearLayout.LayoutParams(-1, dp(112)))
        addButton("翻译为日语") { translateChineseToJapanese() }
        addGap(4)
        addText("日语译文", 14f, true)
        japaneseInput = EditText(this).apply {
            setText("")
            hint = "翻译结果会显示在这里，也可以直接输入日语"
            minLines = 5
            maxLines = 10
            gravity = Gravity.TOP
            textSize = 17f
            setTextColor(fg)
            setHintTextColor(muted)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = rounded(panel, 14)
        }
        page.addView(japaneseInput, LinearLayout.LayoutParams(-1, dp(170)))
        addText("代码示例：<Tempo=0.70>待って…… <Pause=500>", 11f)
        addText("语气代码：<Emotion=Happy>うれしい！ <Emotion=Sad>さみしい……", 11f)
        val autoDeliverySwitch = CheckBox(this).apply {
            text = "启用语气建议"
            setTextColor(fg)
            isChecked = prefs.getBoolean("auto_delivery_enabled", false)
        }
        page.addView(autoDeliverySwitch, LinearLayout.LayoutParams(-1, -2))
        val autoDeliveryButton = Button(this).apply {
            text = "生成语气建议"
            visibility = if (autoDeliverySwitch.isChecked) View.VISIBLE else View.GONE
            setOnClickListener { suggestDeliveryMarkup() }
        }
        page.addView(autoDeliveryButton, LinearLayout.LayoutParams(-1, -2))
        autoDeliverySwitch.setOnCheckedChangeListener { _, enabled ->
            prefs.edit().putBoolean("auto_delivery_enabled", enabled).apply()
            autoDeliveryButton.visibility = if (enabled) View.VISIBLE else View.GONE
            status.text = if (enabled) "自动建议已开启；只有点击按钮时才会生成建议。" else "自动建议已关闭；语气完全由你手动控制。"
        }
        addText("语气标签通过语速和停顿表现节奏差异，不改变角色音色。支持 Happy、Sad、Angry、Nervous、Shy、Surprised、Neutral。", 11f)
        val speedKey = "speech_speed_$selectedRole"
        if (!prefs.getBoolean("speed_default_080_migrated_$selectedRole", false)) {
            val oldSpeed = prefs.getFloat(speedKey, 0.7f)
            if (!prefs.contains(speedKey) || kotlin.math.abs(oldSpeed - 0.7f) < 0.001f) {
                prefs.edit().putFloat(speedKey, 0.8f).apply()
            }
            prefs.edit().putBoolean("speed_default_080_migrated_$selectedRole", true).apply()
        }
        val savedSpeed = prefs.getFloat(speedKey, 0.8f).coerceIn(0.5f, 1.3f)
        val speedRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        speedRow.addView(makeText("语速", 14f, true), LinearLayout.LayoutParams(dp(54), -2))
        speedLabel = makeText(String.format(java.util.Locale.US, "%.2f×", savedSpeed), 14f, true)
        speedRow.addView(speedLabel, LinearLayout.LayoutParams(dp(64), -2))
        val speedSeek = SeekBar(this).apply {
            max = 16
            progress = ((savedSpeed - 0.5f) / 0.05f).roundToInt().coerceIn(0, 16)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val value = 0.5f + progress * 0.05f
                    speedLabel?.text = String.format(java.util.Locale.US, "%.2f×", value)
                    prefs.edit().putFloat(speedKey, value).apply()
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        speedRow.addView(speedSeek, LinearLayout.LayoutParams(0, -2, 1f))
        page.addView(speedRow, LinearLayout.LayoutParams(-1, -2))
        addText("0.50× 更慢　　0.80× 推荐　　1.00× 原速　　1.30× 更快", 11f)
        status = makeText("输入中文后可翻译，或直接编辑日语译文。", 12f)
        page.addView(status)
        japaneseInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val hasText = !s.isNullOrBlank()
                generateButton?.isEnabled = hasText
                status.text = if (hasText) "日语文本已就绪，可以生成语音。" else "请输入中文或日语文本"
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        addGap(8)
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        val menu = TextView(this).apply {
            text = "⋮"
            textSize = 30f
            typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
            gravity = Gravity.CENTER
            minWidth = dp(58)
            minHeight = dp(48)
            setTextColor(fg)
            contentDescription = "语音参数"
            setOnClickListener { showVoiceParameters() }
        }
        val generate = Button(this).apply {
            text = "生成语音"
            isEnabled = !japaneseInput.text.isNullOrBlank()
            setOnClickListener { synthesizeSelectedRole() }
        }
        generateButton = generate
        val play = Button(this).apply {
            text = "试听"
            setOnClickListener { playGeneratedAudio() }
        }
        toolbar.addView(menu, LinearLayout.LayoutParams(dp(58), -2))
        toolbar.addView(generate, LinearLayout.LayoutParams(0, -2, 1f).apply {
            leftMargin = dp(8); rightMargin = dp(8)
        })
        toolbar.addView(play, LinearLayout.LayoutParams(dp(78), -2))
        page.addView(toolbar, LinearLayout.LayoutParams(-1, -2))
    }

    private fun showVoiceParameters() {
        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        info.addView(makeText("测试短句", 14f, true))
        info.addView(makeText("シェリーちゃんをいじめないで", 16f))
        info.addView(makeText("当前模型推理接口尚未确认暴露速度、音高等控制输入，因此这里暂不提供无效的调节滑块，避免显示已调节但实际声音不变。", 13f))
        AlertDialog.Builder(this).setTitle("语音参数").setView(info)
            .setPositiveButton("知道了", null).show()
    }

    private fun showSquare() {
        resetPage("广场")
        buildBottomNav("广场")
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(-1, -1)
        }
        wrap.addView(makeText("开发中", 20f, true))
        page.addView(wrap, LinearLayout.LayoutParams(-1, dp(360)))
    }

    private fun showUser() {
        resetPage("用户")
        buildBottomNav("用户")
        listOf(
            "使用记录" to { showHistory() },
            "我的收藏" to { showFavorites() },
            "设置" to { showSettings() },
            "反馈与建议" to { showFeedback() },
            "关于 MajoStimme" to { showAbout() },
            "免责声明" to { showDisclaimerPage() }
        ).forEach { (label, action) ->
            val item = TextView(this).apply {
                text = "$label    ›"
                textSize = 16f
                setTextColor(fg)
                setPadding(dp(14), dp(16), dp(14), dp(16))
                background = rounded(panel, 12)
                setOnClickListener { action() }
            }
            page.addView(item, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(9)
            })
        }
    }

    private fun subPage(title: String, back: () -> Unit = { showUser() }) {
        resetPage(title, showBack = true, backAction = back)
    }

    private fun showHistory() {
        subPage("使用记录")
        val keys = prefs.getStringSet("history", emptySet())?.toList()?.asReversed() ?: emptyList()
        if (keys.isEmpty()) addText("暂无使用记录。", 14f)
        keys.forEach { key ->
            val role = roles.firstOrNull { it.key == key } ?: return@forEach
            addButton(role.label) { openVoicePage(role) }
        }
    }

    private fun showFavorites() {
        subPage("我的收藏")
        val keys = prefs.getStringSet("favorites", emptySet()) ?: emptySet()
        val installed = installedRoles()
        val favorites = installed.filter { it.key in keys }
        if (favorites.isEmpty()) addText("暂无收藏角色。可在角色页的模型菜单中管理收藏。", 14f)
        favorites.forEach { role ->
            addText(role.label, 16f, true)
            addButton("使用该模型") { openVoicePage(role) }
            addButton(if (prefs.getString("default_role", "") == role.key) "当前默认模型" else "设为默认模型") {
                prefs.edit().putString("default_role", role.key).apply()
                showFavorites()
            }
        }
    }

    private fun showSettings() {
        subPage("设置")
        listOf(
            "语音合成" to { showVoiceSettings() },
            "主题外观" to { showThemeSettings() },
            "应用语言" to { showLanguageSettings() },
            "模型管理" to { showModelSettings() },
            "本地翻译包" to { showTranslationPacks() },
            "存储管理" to { showStorageSettings() }
        ).forEach { (label, action) ->
            addButton(label) { action() }
        }
    }

    private fun showVoiceSettings() {
        subPage("语音合成", back = { showSettings() })
        addText("高质量合成模式", 16f, true)
        addText("当前模型使用本地 ONNX 推理。高质量模式是否可切换，需要先确认模型导出参数和设备兼容性。", 13f)
        addText("输出格式：WAV", 14f)
        addText("播放音量由系统媒体音量控制。", 13f)
    }

    private fun showThemeSettings() {
        subPage("主题外观", back = { showSettings() })
        addText("选择应用主题", 15f, true)
        listOf("system" to "跟随系统主题", "dark" to "深色模式", "light" to "浅色模式").forEach { (key, label) ->
            addButton(if (prefs.getString("theme", "system") == key) "✓ $label" else label) {
                prefs.edit().putString("theme", key).apply()
                recreate()
            }
        }
        addText("背景图片导入入口将在主题图片资源接入时完善。", 12f)
    }

    private fun showLanguageSettings() {
        subPage("应用语言", back = { showSettings() })
        addText("当前界面语言：简体中文", 14f)
        addText("其他语言选项将在后续版本接入。", 12f)
    }

    private fun showModelSettings() {
        subPage("模型管理", back = { showSettings() })
        addButton("检查模型完整性") { checkModelIntegrity(true) }
        addButton("重新扫描已安装模型") { showRoles() }
        addText("模型目录：应用私有存储 / models/角色ID/", 12f)
    }

    private fun showTranslationPacks() {
        subPage("本地翻译包", back = { showSettings() })
        val intro = card()
        intro.addView(makeText("自动识别格式并导入兼容模型", 17f, true))
        intro.addView(makeText("从手机文件中选择翻译包。应用会检查包清单、模型格式、推理引擎声明、语言和必要资源；不会仅凭扩展名就把模型标记为可用。", 13f))
        page.addView(intro, LinearLayout.LayoutParams(-1, -2))
        addGap(10)
        addButton("＋ 导入 HY-MT GGUF 模型（本地翻译）") { chooseHyMtModel() }
        val activeHyMt = File(filesDir, "translation/Hy-MT.gguf")
        addText(if (activeHyMt.isFile) "本地模型：已导入（${activeHyMt.length() / (1024 * 1024)} MB）" else "本地模型：尚未导入", 12f)
        addButton("＋ 导入翻译包（自动识别）") { chooseTranslationPack() }
        addGap(8)
        addText("已导入的翻译包", 16f, true)
        val packs = TranslationPackManager(this).installed()
        if (packs.isEmpty()) {
            addText("暂无本地翻译包。", 13f)
        } else {
            packs.forEach { pack ->
                val item = card()
                item.addView(makeText(pack.name, 16f, true))
                item.addView(makeText("格式：${pack.format}  ·  引擎：${pack.backend}", 12f))
                item.addView(makeText("语言：${pack.languages.joinToString("、")}", 12f))
                item.addView(makeText("许可：${pack.license}  ·  来源：${pack.source}", 11f))
                val state = if (pack.runnable) "可用" else "已识别并保存 · 当前版本尚未接入推理适配器"
                item.addView(makeText(state, 12f, true))
                item.addView(makeText(pack.note, 11f))
                val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                val remove = Button(this).apply {
                    text = "删除"
                    setOnClickListener {
                        AlertDialog.Builder(this@MainActivity)
                            .setTitle("删除翻译包")
                            .setMessage("确定删除「${pack.name}」吗？")
                            .setNegativeButton("取消", null)
                            .setPositiveButton("删除") { _, _ ->
                                TranslationPackManager(this@MainActivity).remove(pack.id)
                                showTranslationPacks()
                            }.show()
                    }
                }
                actions.addView(remove)
                item.addView(actions)
                page.addView(item, LinearLayout.LayoutParams(-1, -2).apply {
                    bottomMargin = dp(8)
                })
            }
        }
        addGap(8)
        addText("当前导入器接受 ZIP 格式的 MoeSaiVoice 翻译包。包内需包含 manifest.json、模型文件及相应 tokenizer 资源。GGUF / ONNX 会自动识别；模型架构与运行引擎仍需匹配。", 11f)
        addText("注意：识别并保存不等于已经可以翻译。只有对应推理引擎和翻译适配器完成接入后，模型才会显示为可运行。", 11f)
    }

    private fun chooseHyMtModel() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_TITLE, "选择 Hy-MT GGUF 模型")
        }
        startActivityForResult(intent, requestHyMtModel)
    }

    private fun chooseTranslationPack() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/x-zip-compressed"))
        }
        startActivityForResult(intent, requestTranslationPack)
    }

    private fun showStorageSettings() {
        subPage("存储管理", back = { showSettings() })
        val modelRoot = File(filesDir, "models")
        val size = modelRoot.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        addText("模型文件占用：${size / (1024 * 1024)} MB", 15f, true)
        addText("模型文件保存在应用私有目录，卸载应用会清除这些文件。", 13f)
    }

    private fun showFeedback() {
        subPage("反馈与建议")
        addText("反馈邮箱或在线反馈入口尚未配置。", 14f)
        addText("你可以先记录问题现象、设备型号和复现步骤，后续接入正式反馈渠道。", 13f)
    }

    private fun showAbout() {
        subPage("关于 MajoStimme")
        addText("MajoStimme", 24f, true)
        addText("The Voice of the Witch", 14f)
        addText("版本：1.1.0（开发中）", 14f)
        addText("Android 本地角色语音合成工具。", 13f)
    }

    private fun showDisclaimerPage() {
        subPage("免责声明")
        val banner = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(panel, 16)
            val custom = prefs.getString("custom_disclaimer_background", null)
            val fallbackBackground = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                if (dark) intArrayOf(0xFF302536.toInt(), 0xFF17121B.toInt())
                else intArrayOf(0xFFF0DCE9.toInt(), 0xFFD9DDF0.toInt())
            ).apply { cornerRadius = dp(16).toFloat() }
            try {
                if (custom != null) setImageURI(Uri.parse(custom))
                else setImageDrawable(null)
                if (custom == null) background = fallbackBackground
            } catch (_: Exception) {
                setImageDrawable(null)
                background = fallbackBackground
            }
            contentDescription = "MajoStimme 免责声明横幅"
            setOnClickListener { showDisclaimerBannerFullscreen(this) }
            setOnLongClickListener { showDisclaimerBackgroundMenu(); true }
        }
        page.addView(banner, LinearLayout.LayoutParams(-1, dp(160)))
        addButton("导入自定义背景图片") { chooseDisclaimerBackground() }
        addText("轻触横幅可放大查看，长按横幅可更换或恢复默认背景。", 12f)
        addGap(12)
        addText("关于本工具", 17f, true)
        addText("1. 本工具为独立第三方工具，与游戏开发者、发行商及相关权利方没有官方关联。", 14f)
        addText("2. 原创角色、名称及相关素材归各自权利人所有；模型和第三方组件受其各自许可约束。", 14f)
        addText("3. 用户应自行确保使用行为合法、适当，不得用于侵权、欺诈或冒充他人等用途。", 14f)
        addText("4. 未经授权，本工具不代表任何官方或商业合作关系。", 14f)
    }

    private fun chooseDisclaimerBackground() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }
        startActivityForResult(intent, requestBackground)
    }

    private fun showDisclaimerBackgroundMenu() {
        AlertDialog.Builder(this).setTitle("背景设置")
            .setItems(arrayOf("导入自定义图片", "恢复默认免责声明横幅")) { _, which ->
                if (which == 0) chooseDisclaimerBackground()
                else {
                    prefs.edit().remove("custom_disclaimer_background").apply()
                    showDisclaimerPage()
                }
            }.show()
    }

    private fun showDisclaimerBannerFullscreen(source: ImageView) {
        val image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(0xFF000000.toInt())
            setImageDrawable(source.drawable)
        }
        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        image.setOnClickListener { dialog.dismiss() }
        dialog.setContentView(image)
        dialog.show()
        dialog.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
    }

    private fun showStartupDisclaimer() {
        val check = CheckBox(this).apply {
            text = "此后不再提示"
            setTextColor(fg)
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
            addView(makeText("本工具为独立第三方工具，与游戏开发者、发行商及相关权利方没有官方关联。", 14f))
            addView(makeText("角色、名称及相关素材归各自权利人所有；模型和第三方组件受其各自许可约束。", 14f))
            addView(makeText("请确保使用行为合法、适当，不得用于侵权、欺诈或冒充他人等用途。", 14f))
            addView(check)
        }
        AlertDialog.Builder(this)
            .setTitle("使用须知")
            .setView(body)
            .setCancelable(false)
            .setPositiveButton("我已阅读并同意") { _, _ ->
                if (check.isChecked) prefs.edit().putInt("startup_disclaimer_version", 3).apply()
                checkModelIntegrity()
            }
            .show()
    }

    private fun checkModelIntegrity(showHealthy: Boolean = false) {
        val installed = roles.filter { role ->
            File(filesDir, "models/${role.key}/model.onnx").exists() ||
                File(filesDir, "models/${role.key}/config.json").exists()
        }
        val broken = installed.filter { role ->
            val dir = File(filesDir, "models/${role.key}")
            val model = File(dir, "model.onnx")
            val config = File(dir, "config.json")
            !model.isFile || model.length() <= 0L || !config.isFile || config.length() <= 0L ||
                runCatching { JSONObject(config.readText()).has("symbols") }.getOrDefault(false).not()
        }
        if (broken.isNotEmpty()) {
            AlertDialog.Builder(this).setTitle("模型完整性检查")
                .setMessage("发现以下模型文件缺失或配置异常：${broken.joinToString("、") { it.label }}\\n请重新导入对应模型包。")
                .setPositiveButton("知道了", null).show()
        } else if (showHealthy) {
            AlertDialog.Builder(this).setTitle("检查完成")
                .setMessage("已检查 ${installed.size} 个模型，未发现文件缺失或配置异常。")
                .setPositiveButton("确定", null).show()
        }
        val defaultKey = prefs.getString("default_role", null)
        if (defaultKey != null && installedRoles().none { it.key == defaultKey }) {
            AlertDialog.Builder(this).setTitle("默认模型不可用")
                .setMessage("之前设置的默认角色已不存在，请到「我的收藏」重新选择默认模型。")
                .setPositiveButton("前往收藏") { _, _ -> showFavorites() }
                .setNegativeButton("稍后", null).show()
        }
    }

    private fun chooseZip() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/zip"
        }
        startActivityForResult(intent, requestZip)
    }

    @Deprecated("Deprecated in Android")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == requestHyMtModel && resultCode == Activity.RESULT_OK) {
            val uri = data?.data ?: return
            Thread {
                try {
                    val dir = File(filesDir, "translation").apply { mkdirs() }
                    val temp = File(dir, "Hy-MT.gguf.importing")
                    val target = File(dir, "Hy-MT.gguf")
                    contentResolver.openInputStream(uri)?.use { input ->
                        temp.outputStream().buffered().use { output ->
                            val buffer = ByteArray(1024 * 1024)
                            var total = 0L
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count
                                require(total <= 6L * 1024 * 1024 * 1024) { "模型文件超过 6 GB" }
                                output.write(buffer, 0, count)
                            }
                        }
                    } ?: error("无法读取所选模型")
                    require(temp.length() > 1024L * 1024) { "模型文件过小，可能不是有效 GGUF" }
                    java.io.RandomAccessFile(temp, "r").use { file ->
                        val magic = ByteArray(4)
                        file.readFully(magic)
                        require(String(magic, Charsets.US_ASCII) == "GGUF") { "文件头不是 GGUF，无法作为 HY-MT 模型加载" }
                    }
                    synchronized(hyMtLock) {
                        if (hyMtHandle != 0L) {
                            try { HyMtNative().nativeRelease(hyMtHandle) } catch (_: Exception) {}
                            hyMtHandle = 0L
                        }
                        check(temp.renameTo(target)) { "无法保存模型文件" }
                    }
                    runOnUiThread {
                        Toast.makeText(this, "HY-MT GGUF 已导入。首次翻译时会加载模型。", Toast.LENGTH_LONG).show()
                        showTranslationPacks()
                    }
                } catch (e: Exception) {
                    File(filesDir, "translation/Hy-MT.gguf.importing").delete()
                    runOnUiThread {
                        AlertDialog.Builder(this).setTitle("本地模型导入失败")
                            .setMessage(e.message ?: "无法导入 GGUF 模型")
                            .setPositiveButton("确定", null).show()
                    }
                }
            }.start()
        } else if (requestCode == requestTranslationPack && resultCode == Activity.RESULT_OK) {
            val uri = data?.data ?: return
            try {
                val result = TranslationPackManager(this).importZip(uri)
                val pack = result.pack
                AlertDialog.Builder(this)
                    .setTitle("翻译包已识别并导入")
                    .setMessage("名称：${pack.name}\n格式：${pack.format}\n推理引擎：${pack.backend}\n语言：${pack.languages.joinToString("、")}\n\n${pack.note}")
                    .setPositiveButton("查看翻译包") { _, _ -> showTranslationPacks() }
                    .setNegativeButton("关闭", null)
                    .show()
            } catch (e: Exception) {
                AlertDialog.Builder(this).setTitle("翻译包导入失败")
                    .setMessage(e.message ?: "无法识别该翻译包")
                    .setPositiveButton("确定", null).show()
            }
        } else if (requestCode == requestZip && resultCode == Activity.RESULT_OK) {
            val uri = data?.data ?: return
            try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            catch (_: Exception) {}
            try {
                importModelZip(uri)
                val detected = roles.filter {
                    File(filesDir, "models/${it.key}/model.onnx").isFile &&
                        File(filesDir, "models/${it.key}/config.json").isFile
                }.map { it.key }.toSet()
                val installed = prefs.getStringSet("installed_roles", emptySet())?.toMutableSet() ?: mutableSetOf()
                installed.addAll(detected)
                prefs.edit().putStringSet("installed_roles", installed).apply()
                Toast.makeText(this, "模型 ZIP 导入完成", Toast.LENGTH_LONG).show()
                showRoles()
            } catch (e: Exception) {
                AlertDialog.Builder(this).setTitle("导入失败")
                    .setMessage(e.message ?: "无法读取模型 ZIP")
                    .setPositiveButton("确定", null).show()
            }
        } else if (requestCode == requestBackground && resultCode == Activity.RESULT_OK) {
            val uri = data?.data ?: return
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                prefs.edit().putString("custom_disclaimer_background", uri.toString()).apply()
                showDisclaimerPage()
                Toast.makeText(this, "自定义背景已应用", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this, "无法读取图片：${e.message}", Toast.LENGTH_LONG).show()
            }
        } else if (requestCode == requestSave && resultCode == Activity.RESULT_OK) {
            val uri = data?.data ?: return
            val bytes = lastWav ?: return
            try {
                contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("无法写入目标文件")
                Toast.makeText(this, "WAV 已导出", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this, "导出失败：${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun importModelZip(uri: Uri) {
        val modelsDir = File(filesDir, "models").apply { mkdirs() }
        val input = contentResolver.openInputStream(uri) ?: error("无法读取 ZIP")
        input.use { raw ->
            ZipInputStream(raw).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    val name = entry.name.replace("\\\\", "/")
                    require(!name.startsWith("/") && name.split("/").none { it == ".." }) { "ZIP 中包含不安全路径" }
                    val marker = "models/"
                    val idx = name.indexOf(marker)
                    if (idx >= 0) {
                        val relative = name.substring(idx + marker.length)
                        if (relative.isNotBlank()) {
                            val out = File(modelsDir, relative)
                            require(out.canonicalPath.startsWith(modelsDir.canonicalPath + File.separator)) { "ZIP 路径越界" }
                            if (entry.isDirectory) out.mkdirs() else {
                                out.parentFile?.mkdirs()
                                out.outputStream().use { output -> zip.copyTo(output) }
                            }
                        }
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
        }
    }

    private fun suggestDeliveryMarkup() {
        val raw = japaneseInput.text?.toString().orEmpty().trim()
        if (raw.isBlank()) {
            status.text = "请先输入或翻译日语文本。"
            return
        }
        if (Regex("""<\s*(Tempo|Emotion|Länge|Pause)\s*=""", RegexOption.IGNORE_CASE).containsMatchIn(raw)) {
            status.text = "检测到已有控制代码；为避免覆盖你的设置，本次没有自动添加。"
            return
        }
        val (label, speed, pause) = when {
            raw.contains("…") || raw.contains("...") -> Triple("迟疑", "0.78", 320)
            raw.any { it == '！' || it == '!' } -> Triple("强调", "1.08", 180)
            raw.any { it == '？' || it == '?' } -> Triple("疑问", "0.90", 180)
            listOf("お願いします", "ください", "です", "ます").any { raw.contains(it) } -> Triple("礼貌", "0.88", 140)
            else -> Triple("自然", "0.95", 80)
        }
        val pauseTag = if (pause > 0) "<Pause=$pause>" else ""
        japaneseInput.setText("<Tempo=$speed>$raw</Tempo>$pauseTag")
        japaneseInput.setSelection(japaneseInput.text.length)
        status.text = "已添加「$label」节奏建议：语速 $speed×，句尾停顿 \${pause}ms。它会改变节奏，但不能让模型产生真实情绪音色。你可以继续修改或删除控制代码。"
    }

    private fun translateChineseToJapanese() {
        val source = chineseInput.text?.toString().orEmpty().trim()
        if (source.isBlank()) {
            status.text = "请先输入中文原文。"
            return
        }
        status.text = "正在尝试本地 HY-MT 翻译……"
        Thread {
            try {
                val model = File(filesDir, "translation/Hy-MT.gguf")
                require(model.isFile) { "尚未导入本地 HY-MT GGUF 模型" }
                val translated = synchronized(hyMtLock) {
                    if (hyMtHandle == 0L) {
                        hyMtHandle = HyMtNative().nativeLoad(model.absolutePath, 4)
                    }
                    HyMtNative().nativeTranslate(hyMtHandle, source, "Japanese")
                }
                require(translated.isNotBlank()) { "本地模型没有返回译文" }
                runOnUiThread {
                    japaneseInput.setText(translated)
                    status.text = "本地 HY-MT 翻译完成（文本未发送到网络）。请检查译文。"
                }
            } catch (localError: Exception) {
                runOnUiThread {
                    status.text = "本地翻译不可用：${localError.message ?: localError.javaClass.simpleName}"
                    askOnlineTranslation(source)
                }
            }
        }.start()
    }

    private fun askOnlineTranslation(source: String) {
        AlertDialog.Builder(this)
            .setTitle("使用在线翻译作为备用？")
            .setMessage("本地 HY-MT 模型未导入或加载失败。若继续，中文原文会发送给 MyMemory 在线服务处理；取消则保持本地，不会发送文本。")
            .setNegativeButton("取消", null)
            .setPositiveButton("在线翻译") { _, _ ->
                if (!prefs.getBoolean("translation_privacy_consent", false)) {
                    AlertDialog.Builder(this)
                        .setTitle("在线翻译隐私说明")
                        .setMessage("只有你明确同意后，应用才会把输入内容发送给 MyMemory。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("同意并翻译") { _, _ ->
                            prefs.edit().putBoolean("translation_privacy_consent", true).apply()
                            runOnlineTranslation(source)
                        }.show()
                } else runOnlineTranslation(source)
            }.show()
    }

    private fun runOnlineTranslation(source: String) {
        status.text = "正在使用 MyMemory 在线翻译……"
        Thread {
            try {
                val translated = translateWithMyMemory(source)
                runOnUiThread {
                    japaneseInput.setText(translated)
                    status.text = "MyMemory 在线翻译完成，请检查译文。"
                }
            } catch (e: Exception) {
                runOnUiThread {
                    status.text = "在线翻译失败：${e.message ?: e.javaClass.simpleName}。你仍可手动输入日语。"
                }
            }
        }.start()
    }

    private fun translateWithMyMemory(source: String): String {
        val chunks = splitUtf8Chunks(source, 430)
        val output = StringBuilder()
        chunks.forEachIndexed { index, chunk ->
            if (index > 0) Thread.sleep(350)
            val query = java.net.URLEncoder.encode(chunk, "UTF-8")
            val url = java.net.URL("https://api.mymemory.translated.net/get?q=$query&langpair=zh-CN%7Cja&mt=1")
            val connection = (url.openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15000
                readTimeout = 15000
                setRequestProperty("Accept", "application/json")
            }
            try {
                val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val json = JSONObject(body)
                if (json.optInt("responseStatus") != 200 || json.optBoolean("quotaFinished", false)) {
                    error(json.optString("responseDetails").ifBlank { "翻译服务暂不可用或已达到每日额度" })
                }
                val translated = json.optJSONObject("responseData")?.optString("translatedText").orEmpty()
                if (translated.isBlank() || translated.contains("MYMEMORY WARNING", true)) {
                    error("翻译服务没有返回有效译文")
                }
                output.append(translated)
            } finally {
                connection.disconnect()
            }
        }
        return output.toString().trim().also { require(it.isNotBlank()) { "没有获得日语译文" } }
    }

    private fun splitUtf8Chunks(text: String, maxBytes: Int): List<String> {
        val chunks = ArrayList<String>()
        val current = StringBuilder()
        var currentBytes = 0
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            val piece = String(Character.toChars(codePoint))
            val bytes = piece.toByteArray(Charsets.UTF_8).size
            if (currentBytes + bytes > maxBytes && current.isNotEmpty()) {
                chunks.add(current.toString())
                current.setLength(0)
                currentBytes = 0
            }
            current.append(piece)
            currentBytes += bytes
            index += Character.charCount(codePoint)
        }
        if (current.isNotEmpty()) chunks.add(current.toString())
        return chunks
    }

    private data class EmotionRhythm(val speedMultiplier: Float, val pauseAfterMs: Int)

    private fun emotionRhythm(label: String?): EmotionRhythm? {
        val key = label?.trim()?.lowercase() ?: return null
        return when (key) {
            "happy", "joy", "开心", "高兴", "愉快" -> EmotionRhythm(1.10f, 100)
            "sad", "悲伤", "难过", "伤心" -> EmotionRhythm(0.90f, 260)
            "angry", "anger", "生气", "愤怒" -> EmotionRhythm(1.12f, 120)
            "nervous", "紧张", "慌张" -> EmotionRhythm(0.95f, 190)
            "shy", "害羞", "腼腆" -> EmotionRhythm(0.90f, 220)
            "surprised", "surprise", "惊讶", "吃惊" -> EmotionRhythm(1.20f, 150)
            "neutral", "normal", "平静", "自然" -> EmotionRhythm(1.00f, 0)
            else -> null
        }
    }

    private fun synthesizeSelectedRole() {
        val role = selectedRole
        val model = File(filesDir, "models/$role/model.onnx")
        val configFile = File(filesDir, "models/$role/config.json")
        val text = japaneseInput.text?.toString().orEmpty().trim()
        if (!model.isFile || !configFile.isFile) {
            status.text = "找不到模型或 config.json，请先导入模型 ZIP。"
            return
        }
        if (text.isBlank()) {
            status.text = "请输入中文并翻译，或直接输入日语文本。"
            return
        }
        status.text = "正在准备 OpenJTalk 和 ONNX……首次运行请稍候。"
        Thread {
            try {
                val segments = VoiceMarkupParser.parse(text)
                require(segments.isNotEmpty()) { "控制代码之外没有可合成的日语文本" }
                val openJtalk = OpenJtalkWrapper()
                if (!openJtalk.initializeWithDictionary(this)) error("OpenJTalk 初始化失败：${openJtalk.initializationError()}")
                val config = JSONObject(configFile.readText())
                val frontend = JapaneseVitsFrontend(config, openJtalk)
                val sampleRate = config.optJSONObject("data")?.optInt("sampling_rate", 22050) ?: 22050
                val baseSpeed = prefs.getFloat("speech_speed_$role", 0.8f).coerceIn(0.5f, 1.3f)
                val combined = ArrayList<Short>()
                val emotions = linkedSetOf<String>()

                fun appendSilence(milliseconds: Int) {
                    val count = (sampleRate.toLong() * milliseconds.coerceIn(0, 3000) / 1000L)
                        .coerceAtMost(sampleRate.toLong() * 3L).toInt()
                    repeat(count) { combined.add(0) }
                }

                segments.forEach { segment ->
                    appendSilence(segment.pauseBeforeMs)
                    val ids = frontend.sequenceForJapanese(segment.text)
                    val audio = runVitsOnnx(model, ids)
                    require(audio.isNotEmpty()) { "模型返回了空音频" }
                    val rawPcm = ShortArray(audio.size) { i ->
                        (audio[i].coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
                    }

                    // Emotion tags affect rhythm only. WSOLA preserves pitch; no model
                    // weights, pitch controls, or timbre processing are changed.
                    val rhythm = emotionRhythm(segment.emotion)
                    val selectedTempo = segment.tempo ?: (baseSpeed * (rhythm?.speedMultiplier ?: 1.0f))
                    val effectiveSpeed = (selectedTempo / segment.lengthMultiplier)
                        .coerceIn(0.5f, 1.3f)
                    val stretched = if (kotlin.math.abs(effectiveSpeed - 1.0f) < 0.01f) rawPcm
                        else timeStretchWsola(rawPcm, effectiveSpeed, sampleRate)
                    stretched.forEach { combined.add(it) }
                    appendSilence((segment.pauseAfterMs + (rhythm?.pauseAfterMs ?: 0)).coerceAtMost(3000))
                    if (rhythm != null) segment.emotion?.let { emotions.add(it) }
                }

                val pcm = ShortArray(combined.size) { combined[it] }
                require(pcm.isNotEmpty()) { "合成结果为空" }
                val wav = encodeWav(pcm, sampleRate)
                lastPcm = pcm
                lastSampleRate = sampleRate
                lastWav = wav
                runOnUiThread {
                    status.text = "合成成功 · ${"%.2f".format(pcm.size.toDouble() / sampleRate)} 秒" +
                        if (emotions.isNotEmpty()) " · 已应用语气节奏" else ""
                }
            } catch (e: Throwable) {
                runOnUiThread { status.text = "合成失败：${e.javaClass.simpleName}\n${e.message ?: "无详细错误"}" }
            }
        }.start()
    }

    private fun runVitsOnnx(model: File, ids: LongArray): FloatArray {
        val env = OrtEnvironment.getEnvironment()
        env.createSession(model.absolutePath).use { session ->
            val inputs = LinkedHashMap<String, OnnxTensor>()
            try {
                val inputNames = session.inputNames
                require("x" in inputNames) {
                    "ONNX 输入不兼容：需要 x，实际输入为 ${inputNames.joinToString()}"
                }

                inputs["x"] = OnnxTensor.createTensor(
                    env, LongBuffer.wrap(ids), longArrayOf(1, ids.size.toLong())
                )

                val lengthName = when {
                    "x_length" in inputNames -> "x_length"
                    "x_lengths" in inputNames -> "x_lengths"
                    else -> error("ONNX 模型缺少 x_length/x_lengths 输入")
                }
                inputs[lengthName] = OnnxTensor.createTensor(
                    env, LongBuffer.wrap(longArrayOf(ids.size.toLong())), longArrayOf(1)
                )

                if ("sid" in inputNames) {
                    inputs["sid"] = OnnxTensor.createTensor(
                        env, LongBuffer.wrap(longArrayOf(0L)), longArrayOf(1)
                    )
                }

                // Exported VITS models expose these inference controls as separate inputs.
                listOf("noise_scale", "length_scale", "noise_scale_w").forEach { name ->
                    if (name in inputNames) {
                        inputs[name] = OnnxTensor.createTensor(
                            env, FloatBuffer.wrap(floatArrayOf(1.0f)), longArrayOf(1)
                        )
                    }
                }

                val unsupported = inputNames - inputs.keys
                require(unsupported.isEmpty()) {
                    "ONNX 模型包含暂不支持的输入：${unsupported.joinToString()}"
                }

                session.run(inputs).use { result ->
                    val outputName = session.outputNames.firstOrNull()
                        ?: error("ONNX 模型没有输出节点")
                    val value = result.get(outputName).orElseThrow {
                        IllegalStateException("ONNX 输出缺失：$outputName")
                    }.value

                    val samples = ArrayList<Float>()
                    fun collectFloats(item: Any?) {
                        when (item) {
                            is FloatArray -> item.forEach { samples.add(it) }
                            is Array<*> -> item.forEach { collectFloats(it) }
                            is Number -> samples.add(item.toFloat())
                            else -> error("ONNX 音频输出类型不支持：${item?.javaClass?.name ?: "null"}")
                        }
                    }
                    collectFloats(value)
                    require(samples.isNotEmpty()) { "ONNX 音频输出为空" }
                    return samples.toFloatArray()
                }
            } finally {
                inputs.values.forEach { tensor ->
                    try { tensor.close() } catch (_: Throwable) {}
                }
            }
        }
    }

    // WSOLA time stretching: adjust duration while approximately preserving pitch.
    private fun timeStretchWsola(input: ShortArray, speed: Float, sampleRate: Int): ShortArray {
        val rate = speed.coerceIn(0.5f, 1.3f)
        if (input.size <= 0 || kotlin.math.abs(rate - 1.0f) < 0.01f) return input

        val window = (sampleRate * 0.032).roundToInt().coerceAtLeast(256)
        if (input.size <= window) return input
        val overlap = window / 2
        val synthesisHop = window - overlap
        val search = (sampleRate * 0.008).roundToInt()
        val lastStart = input.size - window
        val estimatedFrames = (lastStart / (synthesisHop * rate)).toInt() + 2
        val output = ArrayList<Float>(window + estimatedFrames * synthesisHop)
        var analysis = 0.0

        while (true) {
            val expected = analysis.roundToInt().coerceIn(0, lastStart)
            val finalFrame = expected >= lastStart
            var best = expected

            if (output.size >= overlap) {
                var bestScore = Double.NEGATIVE_INFINITY
                val start = (expected - search).coerceAtLeast(0)
                val end = (expected + search).coerceAtMost(lastStart)
                val stride = (sampleRate / 4000).coerceAtLeast(1)
                var candidate = start
                while (candidate <= end) {
                    var dot = 0.0
                    var aa = 1.0
                    var bb = 1.0
                    for (i in 0 until overlap step 4) {
                        val x = output[output.size - overlap + i].toDouble()
                        val y = input[candidate + i].toDouble()
                        dot += x * y
                        aa += x * x
                        bb += y * y
                    }
                    val score = dot / kotlin.math.sqrt(aa * bb)
                    if (score > bestScore) {
                        bestScore = score
                        best = candidate
                    }
                    candidate += stride
                }
                if (finalFrame) best = lastStart
            }

            val base = output.size - overlap
            if (output.isEmpty()) {
                for (i in 0 until window) output.add(input[best + i].toFloat())
            } else {
                for (i in 0 until overlap) {
                    val t = i.toFloat() / (overlap - 1).coerceAtLeast(1)
                    val oldSample = output[base + i]
                    val newSample = input[best + i].toFloat()
                    output[base + i] = oldSample * (1f - t) + newSample * t
                }
                for (i in overlap until window) output.add(input[best + i].toFloat())
            }

            if (finalFrame) break
            analysis += synthesisHop * rate
        }

        return ShortArray(output.size) {
            output[it].roundToInt().coerceIn(-32768, 32767).toShort()
        }
    }

    private fun encodeWav(pcm: ShortArray, sampleRate: Int): ByteArray {
        val dataSize = pcm.size * 2
        val buffer = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray(Charsets.US_ASCII)); buffer.putInt(36 + dataSize)
        buffer.put("WAVE".toByteArray(Charsets.US_ASCII)); buffer.put("fmt ".toByteArray(Charsets.US_ASCII))
        buffer.putInt(16); buffer.putShort(1); buffer.putShort(1); buffer.putInt(sampleRate)
        buffer.putInt(sampleRate * 2); buffer.putShort(2); buffer.putShort(16)
        buffer.put("data".toByteArray(Charsets.US_ASCII)); buffer.putInt(dataSize)
        pcm.forEach { buffer.putShort(it) }
        return buffer.array()
    }

    private fun playGeneratedAudio() {
        val pcm = lastPcm
        if (pcm == null || pcm.isEmpty()) {
            status.text = "请先生成语音。"
            return
        }
        Thread {
            try {
                val track = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(lastSampleRate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(pcm.size * 2).setTransferMode(AudioTrack.MODE_STATIC).build()
                track.write(pcm, 0, pcm.size); track.play()
                Thread.sleep(pcm.size.toLong() * 1000L / lastSampleRate + 300L)
                track.stop(); track.release()
            } catch (e: Exception) {
                runOnUiThread { status.text = "播放失败：${e.message}" }
            }
        }.start()
    }

    private fun showAudioActions() {
        AlertDialog.Builder(this).setTitle("语音文件")
            .setItems(arrayOf("分享音频", "导出 WAV")) { _, which ->
                if (which == 0) shareAudio() else exportWav()
            }.show()
    }

    private fun exportWav() {
        if (lastWav == null) {
            Toast.makeText(this, "请先生成语音", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/wav"
            putExtra(Intent.EXTRA_TITLE, "${selectedRole}_tts.wav")
        }
        startActivityForResult(intent, requestSave)
    }

    private fun shareAudio() {
        val bytes = lastWav
        if (bytes == null) {
            Toast.makeText(this, "请先生成语音", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val file = File(cacheDir, "${selectedRole}_tts.wav")
            file.writeBytes(bytes)
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "audio/wav"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, "分享语音文件"))
        } catch (e: Exception) {
            Toast.makeText(this, "分享失败：${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}
