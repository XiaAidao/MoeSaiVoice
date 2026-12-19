package com.example.moesaivoice

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipFile

/**
 * Translation package catalog/importer.
 *
 * Package contract:
 *   manifest.json at ZIP root
 *   format = "moesai-translation-pack"
 *   version = 1
 *   id, name, backend ("hymt.cpp" for Hy-MT GGUF, or "onnxruntime" for ONNX), model, languages[]
 *   ONNX packages must also declare tokenizer (file or directory prefix).
 *   Hy-MT3 GGUF packages use hymt.cpp, not llama.cpp.
 *
 * Importing is deliberately separate from inference: a recognized package is
 * not advertised as runnable until a matching translation adapter is present.
 */
class TranslationPackManager(private val context: Context) {
    data class Pack(
        val id: String,
        val name: String,
        val format: String,
        val backend: String,
        val languages: List<String>,
        val license: String,
        val source: String,
        val fileName: String,
        val runnable: Boolean,
        val note: String
    )

    data class ImportResult(val pack: Pack, val autoDetected: Boolean)

    private val root = File(context.filesDir, "translation-packs")

    fun installed(): List<Pack> {
        if (!root.isDirectory) return emptyList()
        return root.listFiles()?.filter { it.isDirectory }?.mapNotNull { dir ->
            val meta = File(dir, "pack.json")
            if (!meta.isFile) null else try { fromJson(JSONObject(meta.readText()), dir.name) }
            catch (_: Exception) { null }
        }?.sortedBy { it.name } ?: emptyList()
    }

    fun remove(id: String) {
        require(id.matches(Regex("[A-Za-z0-9._-]{1,80}"))) { "翻译包 ID 无效" }
        val target = File(root, id)
        require(target.canonicalPath.startsWith(root.canonicalPath + File.separator)) { "路径无效" }
        target.deleteRecursively()
    }

    fun importZip(uri: Uri): ImportResult {
        root.mkdirs()
        val staging = File(root, ".import-${System.nanoTime()}.zip")
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                staging.outputStream().buffered().use { output ->
                    val buffer = ByteArray(1024 * 1024)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= MAX_ARCHIVE_BYTES) { "压缩包超过 8 GB，已停止导入" }
                        output.write(buffer, 0, count)
                    }
                }
            } ?: error("无法读取所选文件")

            ZipFile(staging).use { zip ->
                val entries = zip.entries().asSequence().toList()
                require(entries.size <= MAX_ENTRIES) { "压缩包文件数量过多" }
                entries.forEach { entry ->
                    val name = entry.name.replace('\\', '/')
                    require(!name.startsWith("/") && name.split('/').none { it == ".." }) {
                        "压缩包包含不安全路径"
                    }
                }

                val manifestEntry = entries.firstOrNull { it.name == "manifest.json" }
                if (manifestEntry == null) {
                    val candidate = entries.firstOrNull { !it.isDirectory &&
                        (it.name.endsWith(".gguf", true) || it.name.endsWith(".onnx", true) ||
                         it.name.endsWith(".safetensors", true)) }
                    val detected = candidate?.name?.substringAfterLast('.')?.uppercase() ?: "未知"
                    error("已自动扫描压缩包：检测到 $detected 模型文件，但缺少 manifest.json。为避免把不兼容模型误当成可用翻译包，请使用包含模型说明、分词器和来源信息的翻译包。")
                }
                require(manifestEntry.size in 1..MAX_MANIFEST_BYTES) { "manifest.json 为空或过大" }
                val manifest = zip.getInputStream(manifestEntry).bufferedReader(Charsets.UTF_8).use { it.readText() }
                val json = JSONObject(manifest)
                require(json.optString("format") == FORMAT) { "不是 MoeSaiVoice 翻译包（format 不匹配）" }
                require(json.optInt("version", -1) == 1) { "暂不支持此翻译包版本" }

                val id = json.optString("id").trim()
                require(id.matches(Regex("[A-Za-z0-9._-]{1,80}"))) { "翻译包 ID 缺失或格式不正确" }
                val name = json.optString("name").trim()
                require(name.isNotBlank()) { "翻译包缺少模型名称" }
                val modelPath = json.optString("model").trim()
                require(modelPath.isNotBlank()) { "翻译包没有指定模型文件" }
                val modelEntry = entries.firstOrNull { it.name == modelPath && !it.isDirectory }
                    ?: error("找不到模型文件：$modelPath")
                require(modelEntry.size > 0) { "模型文件为空" }

                val extension = modelPath.substringAfterLast('.', "").lowercase()
                val inferredBackend = when (extension) {
                    "gguf" -> "hymt.cpp"
                    "onnx" -> "onnxruntime"
                    else -> error("暂不识别 .$extension 模型格式。当前自动识别规则支持 Hy-MT GGUF 与 ONNX 容器；模型结构仍需匹配对应推理适配器。")
                }
                val backend = json.optString("backend", inferredBackend).trim()
                require(backend == inferredBackend) {
                    "模型文件格式与声明的推理引擎不匹配：$extension / $backend"
                }
                if (backend == "onnxruntime") {
                    val tokenizer = json.optString("tokenizer").trim()
                    require(tokenizer.isNotBlank()) { "ONNX 翻译包必须声明 tokenizer 文件或目录" }
                    require(entries.any { it.name == tokenizer || it.name.startsWith(tokenizer.trimEnd('/') + "/") }) {
                        "找不到 tokenizer 资源：$tokenizer"
                    }
                }

                val languagesArray = json.optJSONArray("languages") ?: JSONArray()
                val languages = (0 until languagesArray.length()).map { languagesArray.optString(it) }
                    .filter { it.isNotBlank() }
                require(languages.isNotEmpty()) { "翻译包没有声明支持的语言" }
                val license = json.optString("license", "未声明").ifBlank { "未声明" }
                val source = json.optString("source", "未提供").ifBlank { "未提供" }

                val targetDir = File(root, id)
                val tempDir = File(root, ".$id.tmp")
                tempDir.deleteRecursively()
                tempDir.mkdirs()
                val stored = File(tempDir, "package.zip")
                staging.copyTo(stored, overwrite = true)
                val pack = Pack(
                    id, name, extension.uppercase(), backend, languages, license, source,
                    stored.name, false,
                    "模型包已识别并保存；只有完成对应推理适配器和端到端验证后才会启用本地翻译。"
                )
                File(tempDir, "pack.json").writeText(toJson(pack).toString(), Charsets.UTF_8)
                if (targetDir.exists()) targetDir.deleteRecursively()
                check(tempDir.renameTo(targetDir)) { "无法保存翻译包到应用私有目录" }
                return ImportResult(pack, true)
            }
        } finally {
            staging.delete()
        }
    }

    private fun toJson(pack: Pack) = JSONObject().apply {
        put("id", pack.id); put("name", pack.name); put("format", pack.format)
        put("backend", pack.backend); put("languages", JSONArray(pack.languages))
        put("license", pack.license); put("source", pack.source)
        put("fileName", pack.fileName); put("runnable", pack.runnable); put("note", pack.note)
    }

    private fun fromJson(json: JSONObject, fallbackId: String) = Pack(
        json.optString("id", fallbackId), json.optString("name", "未命名模型"),
        json.optString("format", "未知"), json.optString("backend", "未知"),
        (json.optJSONArray("languages") ?: JSONArray()).let { array ->
            (0 until array.length()).map { array.optString(it) }
        }, json.optString("license", "未声明"), json.optString("source", "未提供"),
        json.optString("fileName", "package.zip"), json.optBoolean("runnable", false),
        json.optString("note", "当前没有可用的本地翻译推理适配器。")
    )

    companion object {
        private const val FORMAT = "moesai-translation-pack"
        private const val MAX_ARCHIVE_BYTES = 8L * 1024 * 1024 * 1024
        private const val MAX_MANIFEST_BYTES = 256L * 1024
        private const val MAX_ENTRIES = 100_000
    }
}
