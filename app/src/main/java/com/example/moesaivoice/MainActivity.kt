package com.example.moesaivoice

import ai.onnxruntime.NodeInfo
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.TensorInfo
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import com.nekospeak.tts.engine.OpenJtalkWrapper
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipInputStream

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 32, 28, 24)
            layoutParams = ViewGroup.LayoutParams(-1, -1)
        }
        root.addView(TextView(this).apply {
            text = "MoeSai Voice"
            textSize = 27f
            gravity = Gravity.CENTER
        }, matchWidth())
        root.addView(TextView(this).apply {
            text = "魔裁 15 角色日语语音 · 本地模型"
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

        root.addView(Button(this).apply {
            text = "检查所选角色 ONNX 结构"
            setOnClickListener { inspectSelectedModel() }
        }, matchWidth())

        root.addView(TextView(this).apply {
            text = "日语测试文本（先验证模型前端）"
            textSize = 14f
            setPadding(0, 14, 0, 4)
        }, matchWidth())
        japaneseInput = EditText(this).apply {
            setText("シェリーちゃんをいじめないで")
            minLines = 2
            maxLines = 3
            gravity = Gravity.TOP
        }
        root.addView(japaneseInput, matchWidth())

        root.addView(Button(this).apply {
            text = "测试 OpenJTalk 日语前端"
            setOnClickListener { testJapaneseFrontend() }
        }, matchWidth())

        status = TextView(this).apply {
            text = "模型尚未导入。请导入模型 ZIP。"
            textSize = 13f
            setPadding(0, 14, 0, 14)
        }
        val scroll = ScrollView(this).apply { addView(status) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        root.addView(TextView(this).apply {
            text = "当前阶段：验证日语音素、音调和符号序列；尚未开始 ONNX 语音合成。"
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

    private fun inspectSelectedModel() {
        val role = roleSpinner.selectedItem?.toString() ?: "anan"
        val model = File(filesDir, "models/$role/model.onnx")
        val config = File(filesDir, "models/$role/config.json")
        if (!model.isFile) {
            status.text = "找不到模型文件：models/$role/model.onnx\n请先导入模型 ZIP。"
            return
        }
        status.text = "正在检查 $role 模型……"
        Thread {
            val report = try {
                val env = OrtEnvironment.getEnvironment()
                env.createSession(model.absolutePath).use { session ->
                    buildString {
                        appendLine("角色：$role")
                        appendLine("模型大小：${model.length() / 1024 / 1024} MB")
                        appendLine()
                        appendLine("=== 输入张量 ===")
                        session.inputInfo.forEach { (name, node) -> appendLine(describeNode(name, node)) }
                        appendLine()
                        appendLine("=== 输出张量 ===")
                        session.outputInfo.forEach { (name, node) -> appendLine(describeNode(name, node)) }
                        appendLine()
                        appendLine("配置文件：${if (config.isFile) "存在" else "缺失"}")
                    }
                }
            } catch (e: Exception) {
                "检查失败：${e.javaClass.simpleName}: ${e.message}"
            }
            runOnUiThread { status.text = report }
        }.start()
    }

    private fun testJapaneseFrontend() {
        val role = roleSpinner.selectedItem?.toString() ?: "anan"
        val configFile = File(filesDir, "models/$role/config.json")
        if (!configFile.isFile) {
            status.text = "找不到 models/$role/config.json，请先导入模型 ZIP。"
            return
        }
        val text = japaneseInput.text?.toString().orEmpty()
        status.text = "正在初始化 OpenJTalk 日语前端和字典……首次运行需要一点时间。"
        Thread {
            val report = try {
                val openJtalk = OpenJtalkWrapper()
                if (!openJtalk.initializeWithDictionary(this)) {
                    error("OpenJTalk 初始化失败（native 库或字典未就绪）")
                }
                val config = JSONObject(configFile.readText())
                val frontend = JapaneseVitsFrontend(config, openJtalk)
                val cleaned = frontend.cleanedTextForJapanese(text)
                val ids = frontend.sequenceForJapanese(text)
                buildString {
                    appendLine("OpenJTalk：初始化成功")
                    appendLine("角色：$role")
                    appendLine("原文：$text")
                    appendLine("清理后文本：$cleaned")
                    appendLine("符号序列长度：${ids.size}")
                    appendLine("符号 ID：${ids.joinToString(" ")}")
                    appendLine()
                    append("这一步只验证文本前端，尚未生成音频。")
                }
            } catch (e: Exception) {
                "日语前端测试失败：${e.javaClass.simpleName}\n${e.message}"
            }
            runOnUiThread { status.text = report }
        }.start()
    }

    private fun describeNode(name: String, node: NodeInfo): String {
        val info = node.info
        return if (info is TensorInfo) {
            "$name | type=${info.type} | shape=${info.shape.contentToString()}"
        } else "$name | $info"
    }

    private fun refreshModels() {
        val modelsDir = File(filesDir, "models")
        val found = roles.filter { role ->
            File(modelsDir, "$role/model.onnx").isFile && File(modelsDir, "$role/config.json").isFile
        }
        status.text = if (found.isEmpty()) {
            "模型尚未导入。请导入 MoeSai 模型 ZIP。"
        } else {
            "已识别 ${found.size}/15 个角色模型：\n${found.joinToString("、")}\n\n先选 anan 测试日语前端。"
        }
    }
}
