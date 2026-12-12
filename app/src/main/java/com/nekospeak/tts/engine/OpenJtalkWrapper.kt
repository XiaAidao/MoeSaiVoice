package com.nekospeak.tts.engine

import android.content.Context
import java.io.File
import java.util.zip.ZipInputStream

/**
 * Small JNI bridge for the Open JTalk frontend used by the original VITS model.
 * The JNI symbol names intentionally match the upstream wrapper class.
 */
class OpenJtalkWrapper {
    companion object {
        private const val LIBRARY = "openjtalkjni"
        @Volatile private var loaded = false

        init {
            try {
                System.loadLibrary(LIBRARY)
                loaded = true
            } catch (_: Throwable) {
                loaded = false
            }
        }
    }

    private external fun initialize(dictionaryPath: String): Int
    private external fun g2pFullcontext(text: String): Array<String>?

    @Volatile private var ready = false

    @Synchronized
    fun initializeWithDictionary(context: Context): Boolean {
        if (ready) return true
        if (!loaded) return false

        return try {
            val dictionaryDir = File(context.filesDir, "open_jtalk_dic")
            val required = listOf("sys.dic", "matrix.bin", "char.bin", "unk.dic")
            if (required.any { !File(dictionaryDir, it).isFile }) {
                dictionaryDir.deleteRecursively()
                dictionaryDir.mkdirs()
                ZipInputStream(context.assets.open("open_jtalk_dic.zip")).use { zip ->
                    var entry = zip.nextEntry
                    while (entry != null) {
                        val name = entry.name.replace("\\\\", "/")
                        if (name.startsWith("/") || name.split('/').any { it == ".." }) {
                            error("字典压缩包包含不安全路径")
                        }
                        val target = File(context.filesDir, name)
                        if (!target.canonicalPath.startsWith(context.filesDir.canonicalPath + File.separator)) {
                            error("字典路径越界")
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
            if (required.any { !File(dictionaryDir, it).isFile }) {
                error("Open JTalk 字典文件不完整")
            }
            ready = initialize(dictionaryDir.absolutePath) >= 0
            ready
        } catch (_: Throwable) {
            false
        }
    }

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
