package com.nekospeak.tts.engine

import android.content.Context
import java.io.File
import java.util.zip.ZipInputStream

/**
 * JNI bridge for Open JTalk. The wrapper library is built by the app's CMake target;
 * libopenjtalk.so is supplied by the pinned NekoSpeak build workflow.
 */
class OpenJtalkWrapper {
    companion object {
        private const val LIBRARY = "openjtalkjni"
        @Volatile private var loaded = false
        @Volatile private var libraryError: String? = null

        init {
            try {
                System.loadLibrary(LIBRARY)
                loaded = true
            } catch (t: Throwable) {
                loaded = false
                libraryError = "${t.javaClass.simpleName}: ${t.message ?: "无法加载 $LIBRARY"}"
            }
        }
    }

    private external fun initialize(dictionaryPath: String): Int
    private external fun g2pFullcontext(text: String): Array<String>?

    @Volatile private var ready = false
    @Volatile private var initError: String? = null

    @Synchronized
    fun initializeWithDictionary(context: Context): Boolean {
        if (ready) return true
        if (!loaded) {
            initError = "原生库加载失败：${libraryError ?: "libopenjtalkjni.so 不在 APK 中"}"
            return false
        }

        return try {
            val dictionaryDir = File(context.filesDir, "open_jtalk_dic")
            val required = listOf("sys.dic", "matrix.bin", "char.bin", "unk.dic")
            if (required.any { !File(dictionaryDir, it).isFile }) {
                dictionaryDir.deleteRecursively()
                dictionaryDir.mkdirs()
                ZipInputStream(context.assets.open("open_jtalk_dic.zip")).use { zip ->
                    var entry = zip.nextEntry
                    while (entry != null) {
                        val name = entry.name.replace('\\\\', '/')
                        require(!name.startsWith("/") && name.split('/').none { it == ".." }) {
                            "字典压缩包包含不安全路径"
                        }
                        val target = File(context.filesDir, name)
                        require(target.canonicalPath.startsWith(context.filesDir.canonicalPath + File.separator)) {
                            "字典路径越界"
                        }
                        if (entry.isDirectory) {
                            target.mkdirs()
                        } else {
                            target.parentFile?.mkdirs()
                            target.outputStream().use { output -> zip.copyTo(output) }
                        }
                        zip.closeEntry()
                        entry = zip.nextEntry
                    }
                }
            }
            val missing = required.filterNot { File(dictionaryDir, it).isFile }
            check(missing.isEmpty()) {
                "Open JTalk 字典不完整，缺少：${missing.joinToString()}"
            }
            val result = initialize(dictionaryDir.absolutePath)
            check(result >= 0) { "MeCab 字典加载失败，原生初始化返回码：$result" }
            ready = true
            initError = null
            true
        } catch (t: Throwable) {
            initError = "${t.javaClass.simpleName}: ${t.message ?: "未知初始化错误"}"
            ready = false
            false
        }
    }

    fun initializationError(): String =
        initError ?: libraryError ?: "Open JTalk 尚未初始化"

    fun fullContextLabels(text: String): Array<String> {
        if (!ready) return emptyArray()
        return try {
            g2pFullcontext(text) ?: emptyArray()
        } catch (_: Throwable) {
            emptyArray()
        }
    }

    fun isLibraryLoaded(): Boolean = loaded
    fun isReady(): Boolean = ready
}
