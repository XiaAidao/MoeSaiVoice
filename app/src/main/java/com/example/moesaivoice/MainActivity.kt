package com.example.moesaivoice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import android.app.Activity
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import com.nekospeak.tts.engine.OpenJtalkWrapper
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.LongBuffer
import java.util.zip.ZipInputStream
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {
    private val roles = listOf(
        "anan", "arisa", "ema", "gokucho", "hanna",
        "hiro", "koko", "mago", "meruru", "miria",
        "nanoka", "noa", "reia", "sheri", "yuki"
    )
    private lateinit var roleSpinner: Spinner
    private lateinit var status: TextView
    private lateinit var japaneseInput: EditText
    private val requestZip = 4102
    private val requestSave = 4103
    @Volatile private var lastWav: ByteArray? = null
    @Volatile private var lastPcm: ShortArray? = null
    @Volatile private var lastSampleRate = 22050

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 32, 28, 24)
            layoutParams = ViewGroup.LayoutParams(-1, -1)
        }
        root.addView(TextView(this).apply {
            text = "MajoStimme"
            textSize = 27f
            gravity = Gravity.CENTER
        }, matchWidth())
        root.addView(TextView(this).apply {
            text = "The Voice of the Witch"
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(0, 10, 0, 16)
        }, matchWidth())

        root.addView(TextView(this).apply { text = "选择角色"; textSize = 16f }, matchWidth())
        roleSpinner = Spinner(this)
        roleSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, roles)
        root.addView(roleSpinner, matchWidth())

        root.addView(Button(this).apply {
            text = "导入模型 ZIP"
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/zip"
                }
                startActivityForResult(intent, requestZip)
            }
        }, matchWidth())

        root.addView(TextView(this).apply {
            text = "日语文本"
            textSize = 14f
            setPadding(0, 14, 0, 4)
        }, matchWidth())
        japaneseInput = EditText(this).apply {
            setText("シェリーちゃんをいじめないで！")
            minLines = 2
            maxLines = 4
            gravity = Gravity.TOP
        }
        root.addView(japaneseInput, matchWidth())

        root.addView(Button(this).apply {
            text = "合成语音（本地 ONNX）"
            setOnClickListener { synthesizeSelectedRole() }
        }, matchWidth())
        root.addView(Button(this).apply {
            text = "播放生成的语音"
            setOnClickListener { playGeneratedAudio() }
        }, matchWidth())
        root.addView(Button(this).apply {
            text = "导出 WAV 音频"
            setOnClickListener { exportWav() }
        }, matchWidth())

        status = TextView(this).apply {
            text = "模型尚未导入。请导入模型 ZIP。"
            textSize = 13f
            setPadding(0, 14, 0, 14)
        }
        val scroll = ScrollView(this).apply { addView(status) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        root.addView(TextView(this).apply {
            text = "本地日语前端 + ONNX 推理；首次运行需解压 OpenJTalk 字典。"
            textSize = 11f
        }, matchWidth())

        setContentView(root)
        refreshModels()
    }

    private fun matchWidth() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    )

    @Deprecated("Deprecated in Android")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == requestZip && resultCode == Activity.RESULT_OK) {
            val uri = data?.data ?: return
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) { }
            try {
                importModelZip(uri)
                refreshModels()
            } catch (e: Exception) {
                status.text = "导入失败：${e.message ?: "未知错误"}"
            }
        } else if (requestCode == requestSave && resultCode == Activity.RESULT_OK) {
            val uri = data?.data ?: return
            val bytes = lastWav ?: run { status.text = "没有可导出的 WAV"; return }
            try {
                contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    ?: error("无法打开导出位置")
                status.text = "WAV 已导出。采样率：${lastSampleRate} Hz"
            } catch (e: Exception) {
                status.text = "导出失败：${e.message}"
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
                    if (name.startsWith("/") || name.split("/").any { it == ".." }) {
                        error("ZIP 中包含不安全路径")
                    }
                    val marker = "models/"
                    val idx = name.indexOf(marker)
                    if (idx >= 0) {
                        val relative = name.substring(idx + marker.length)
                        if (relative.isNotBlank()) {
                            val out = File(modelsDir, relative)
                            if (!out.canonicalPath.startsWith(modelsDir.canonicalPath + File.separator)) {
                                error("ZIP 路径越界")
                            }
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

    private fun synthesizeSelectedRole() {
        val role = roleSpinner.selectedItem?.toString() ?: "anan"
        val model = File(filesDir, "models/$role/model.onnx")
        val configFile = File(filesDir, "models/$role/config.json")
        val text = japaneseInput.text?.toString().orEmpty().trim()
        if (!model.isFile || !configFile.isFile) {
            status.text = "找不到 $role 模型或 config.json，请先导入模型 ZIP。"
            return
        }
        if (text.isBlank()) {
            status.text = "请先输入日语文本。"
            return
        }
        status.text = "正在准备 OpenJTalk 和 ONNX……首次运行会解压日语字典，请稍候。"
        Thread {
            try {
                val openJtalk = OpenJtalkWrapper()
                if (!openJtalk.initializeWithDictionary(this)) {
                    error("OpenJTalk 初始化失败：请检查 APK 内的原生库和字典")
                }
                val config = JSONObject(configFile.readText())
                val frontend = JapaneseVitsFrontend(config, openJtalk)
                val ids = frontend.sequenceForJapanese(text)
                val sampleRate = config.optJSONObject("data")?.optInt("sampling_rate", 22050) ?: 22050
                val audio = runVitsOnnx(model, ids)
                require(audio.isNotEmpty()) { "模型返回了空音频" }
                val pcm = ShortArray(audio.size) { i ->
                    (audio[i].coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
                }
                val wav = encodeWav(pcm, sampleRate)
                lastPcm = pcm
                lastSampleRate = sampleRate
                lastWav = wav
                runOnUiThread {
                    status.text = "合成成功！\n角色：$role\n采样率：$sampleRate Hz\n音频时长：${"%.2f".format(pcm.size.toDouble() / sampleRate)} 秒\nWAV 大小：${wav.size / 1024} KB\n现在可以播放或导出。"
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    status.text = "合成失败：${e.javaClass.simpleName}\n${e.message ?: "无详细错误"}"
                }
            }
        }.start()
    }

    private fun runVitsOnnx(model: File, ids: LongArray): FloatArray {
        val env = OrtEnvironment.getEnvironment()
        env.createSession(model.absolutePath).use { session ->
            val x = OnnxTensor.createTensor(env, LongBuffer.wrap(ids), longArrayOf(1, ids.size.toLong()))
            val lengths = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(ids.size.toLong())), longArrayOf(1))
            // The anan export exposes speaker IDs 0..2; the original MoeGoe test uses 0 for anan.
            val sid = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(0L)), longArrayOf(1))
            x.use { inputX ->
                lengths.use { inputLengths ->
                    sid.use { speaker ->
                        session.run(mapOf("x" to inputX, "x_lengths" to inputLengths, "sid" to speaker)).use { result ->
                            val value = result.get("audio").orElseThrow { IllegalStateException("ONNX 输出缺少 audio") }.value
                            @Suppress("UNCHECKED_CAST")
                            val tensor = value as? Array<Array<FloatArray>>
                                ?: error("ONNX audio 输出形状不是 [batch, channel, samples]")
                            require(tensor.isNotEmpty() && tensor[0].isNotEmpty()) { "ONNX audio 输出为空" }
                            return tensor[0][0]
                        }
                    }
                }
            }
        }
    }

    private fun encodeWav(pcm: ShortArray, sampleRate: Int): ByteArray {
        val dataSize = pcm.size * 2
        val buffer = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray(Charsets.US_ASCII))
        buffer.putInt(36 + dataSize)
        buffer.put("WAVE".toByteArray(Charsets.US_ASCII))
        buffer.put("fmt ".toByteArray(Charsets.US_ASCII))
        buffer.putInt(16)
        buffer.putShort(1.toShort())
        buffer.putShort(1.toShort())
        buffer.putInt(sampleRate)
        buffer.putInt(sampleRate * 2)
        buffer.putShort(2.toShort())
        buffer.putShort(16.toShort())
        buffer.put("data".toByteArray(Charsets.US_ASCII))
        buffer.putInt(dataSize)
        pcm.forEach { buffer.putShort(it) }
        return buffer.array()
    }

    private fun playGeneratedAudio() {
        val pcm = lastPcm
        if (pcm == null || pcm.isEmpty()) {
            status.text = "请先成功合成一段语音。"
            return
        }
        Thread {
            try {
                val track = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build())
                    .setAudioFormat(AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(lastSampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build())
                    .setBufferSizeInBytes(pcm.size * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                track.write(pcm, 0, pcm.size)
                track.play()
                Thread.sleep((pcm.size.toLong() * 1000L / lastSampleRate) + 300L)
                track.stop()
                track.release()
            } catch (e: Exception) {
                runOnUiThread { status.text = "播放失败：${e.message}" }
            }
        }.start()
    }

    private fun exportWav() {
        if (lastWav == null) {
            status.text = "请先成功合成一段语音。"
            return
        }
        val role = roleSpinner.selectedItem?.toString() ?: "anan"
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/wav"
            putExtra(Intent.EXTRA_TITLE, "${role}_tts.wav")
        }
        startActivityForResult(intent, requestSave)
    }

    private fun refreshModels() {
        val modelsDir = File(filesDir, "models")
        val found = roles.filter { role ->
            File(modelsDir, "$role/model.onnx").isFile && File(modelsDir, "$role/config.json").isFile
        }
        status.text = if (found.isEmpty()) {
            "模型尚未导入。请导入 MoeSai 模型 ZIP。"
        } else {
            "已识别 ${found.size}/15 个角色模型：\n${found.joinToString("、")}\n\n选择角色后输入日语即可尝试本地合成。"
        }
    }
}
