package com.example.moesaivoice

import ai.onnxruntime.NodeInfo
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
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
            text = "魔裁 15 角色日语语音 · 本地模型管理"
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(0, 10, 0, 24)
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

        status = TextView(this).apply {
            text = "模型尚未导入。\n请导入 MoeSai_Android_Package.zip。"
            textSize = 14f
            setPadding(0, 18, 0, 18)
        }
        val scroll = ScrollView(this).apply { addView(status) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        val note = TextView(this).apply {
            text = "诊断版本：检查本机模型的输入/输出张量信息，不会上传模型文件。"
            textSize = 12f
        }
        root.addView(note, matchWidth())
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
                val options = OrtSession.SessionOptions()
                try {
                    env.createSession(model.absolutePath, options).use { session ->
                        buildString {
                            appendLine("角色：$role")
                            appendLine("模型大小：${model.length() / 1024 / 1024} MB")
                            appendLine()
                            appendLine("=== 输入张量 ===")
                            session.inputInfo.forEach { (name, node) ->
                                appendLine(describeNode(name, node))
                            }
                            appendLine()
                            appendLine("=== 输出张量 ===")
                            session.outputInfo.forEach { (name, node) ->
                                appendLine(describeNode(name, node))
                            }
                            appendLine()
                            appendLine("=== config.json ===")
                            if (config.isFile) {
                                append(config.readText().take(7000))
                            } else {
                                append("未找到 config.json")
                            }
                        }
                    }
                } finally {
                    options.close()
                }
            } catch (e: Exception) {
                "检查失败：${e.javaClass.simpleName}: ${e.message}"
            }
            runOnUiThread { status.text = report }
        }.start()
    }

    private fun describeNode(name: String, node: NodeInfo): String {
        val info = node.info
        return if (info is TensorInfo) {
            "$name | type=${info.type} | shape=${info.shape.contentToString()}"
        } else {
            "$name | $info"
        }
    }

    private fun refreshModels() {
        val modelsDir = File(filesDir, "models")
        val found = roles.filter { role ->
            File(modelsDir, "$role/model.onnx").isFile &&
            File(modelsDir, "$role/config.json").isFile
        }
        status.text = if (found.isEmpty()) {
            "模型尚未导入。\n请导入 MoeSai_Android_Package.zip。"
        } else {
            "已识别 ${found.size}/15 个角色模型：\n${found.joinToString("、")}\n\n选择角色后，点击“检查所选角色 ONNX 结构”。"
        }
    }
}
