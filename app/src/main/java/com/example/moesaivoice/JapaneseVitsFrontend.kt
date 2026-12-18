package com.example.moesaivoice

import com.nekospeak.tts.engine.OpenJtalkWrapper
import org.json.JSONObject

/**
 * Kotlin port of the Japanese portion of Plachtaa/CjangCjengh's
 * zh_ja_mixture_cleaners + japanese_to_romaji_with_accent pipeline.
 */
class JapaneseVitsFrontend(
    private val config: JSONObject,
    private val openJtalk: OpenJtalkWrapper
) {
    private val symbols = config.getJSONArray("symbols").let { array ->
        (0 until array.length()).map { array.getString(it) }
    }
    private val symbolIds = symbols.withIndex().associate { it.value to it.index }
    private val addBlank = config.optJSONObject("data")?.optBoolean("add_blank", false) ?: false
    private val cleanerNames = config.optJSONObject("data")?.optJSONArray("text_cleaners")
    private val japaneseChars = Regex("[A-Za-z\\d\\u3005\\u3040-\\u30ff\\u4e00-\\u9fff\\uff11-\\uff19\\uff21-\\uff3a\\uff41-\\uff5a\\uff66-\\uff9d]")
    private val japaneseMarks = Regex("[^A-Za-z\\d\\u3005\\u3040-\\u30ff\\u4e00-\\u9fff\\uff11-\\uff19\\uff21-\\uff3a\\uff41-\\uff5a\\uff66-\\uff9d]")

    fun sequenceForJapanese(text: String): LongArray {
        require(text.isNotBlank()) { "请输入日语文本" }
        val normalizedText = text.replace("\\r\\n", "\\n").replace('\\r', '\\n')
        val marked = "[JA]$normalizedText[JA]"
        val cleaned = cleanMixtureText(marked)
        val rawIds = ArrayList<Long>()
        val pauseId = symbolIds["pau"]?.toLong()
        cleaned.forEach { ch ->
            val token = ch.toString()
            symbolIds[token]?.let { rawIds.add(it.toLong()) }
            // The model's learned "pau" token gives punctuation a real pause.
            // Keep the existing full-stop behavior unchanged.
            if (pauseId != null && (ch == ',' || ch == '?' || ch == '!' ||
                    ch == ';' || ch == ':' || ch == '\\n')) {
                rawIds.add(pauseId)
            }
        }
        require(rawIds.isNotEmpty()) { "文本没有转换成模型可识别的符号，请检查模型 config.json" }

        if (!addBlank) return rawIds.toLongArray()
        val withBlank = ArrayList<Long>(rawIds.size * 2 + 1)
        withBlank.add(0L)
        rawIds.forEach {
            withBlank.add(it)
            withBlank.add(0L)
        }
        return withBlank.toLongArray()
    }

    fun cleanedTextForJapanese(text: String): String = cleanMixtureText("[JA]$text[JA]")

    private fun cleanMixtureText(input: String): String {
        val cleaner = (0 until (cleanerNames?.length() ?: 0))
            .joinToString { cleanerNames!!.optString(it) }
        // Some exported configs used the singular spelling; the upstream function is plural.
        if (cleaner.isNotEmpty() && cleaner != "zh_ja_mixture_cleaners" &&
            cleaner != "zh_ja_mixture_cleaner") {
            error("当前模型使用的文本清理器暂不支持：$cleaner")
        }

        val jaPattern = Regex("\\[JA\\](.*?)\\[JA\\]")
        var result = jaPattern.replace(input) { match ->
            japaneseToRomajiWithAccent(match.groupValues[1])
                .replace("ts", "ʦ")
                .replace("u", "ɯ")
                .replace("...", "…") + " "
        }
        result = result.trimEnd()
        if (result.isNotEmpty() && Regex("[^\\.,!\\?\\-…~]$").containsMatchIn(result)) {
            result += "."
        }
        return result
    }

    private fun japaneseToRomajiWithAccent(input: String): String {
        val text = input.replace("％", "パーセント")
        val out = StringBuilder()
        val segment = StringBuilder()
        var segmentIsJapanese: Boolean? = null

        fun flush() {
            if (segment.isEmpty()) return
            val value = segment.toString()
            if (segmentIsJapanese == true) {
                val labels = openJtalk.fullContextLabels(value)
                for (i in labels.indices) {
                    val label = labels[i]
                    val phoneme = Regex("-([^+]*)\\+").find(label)?.groupValues?.getOrNull(1) ?: continue
                    if (phoneme == "sil" || phoneme == "pau") continue
                    out.append(phoneme.replace("ch", "ʧ").replace("sh", "ʃ").replace("cl", "Q"))
                    val a1 = Regex("/A:(-?[0-9]+)\\+").find(label)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: continue
                    val a2 = Regex("\\+([0-9]+)\\+").find(label)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: continue
                    val a3 = Regex("\\+([0-9]+)/").find(label)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: continue
                    val next = labels.getOrNull(i + 1)
                    val nextPhoneme = next?.let { Regex("-([^+]*)\\+").find(it)?.groupValues?.getOrNull(1) }
                    val a2Next = if (nextPhoneme == null || nextPhoneme == "sil" || nextPhoneme == "pau") -1
                        else Regex("\\+([0-9]+)\\+").find(next)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: -1
                    if (a3 == 1 && a2Next == 1) out.append(' ')
                    else if (a1 == 0 && a2Next == a2 + 1) out.append('↓')
                    else if (a2 == 1 && a2Next == 2) out.append('↑')
                }
            } else {
                out.append(unidecodePunctuation(value))
            }
            segment.setLength(0)
        }

        text.forEach { ch ->
            val isJapanese = japaneseChars.containsMatchIn(ch.toString())
            if (segmentIsJapanese != null && segmentIsJapanese != isJapanese) flush()
            segmentIsJapanese = isJapanese
            segment.append(ch)
        }
        flush()
        return out.toString()
    }

    private fun unidecodePunctuation(value: String): String {
        val map = mapOf(
            "。" to ".", "、" to ",", "，" to ",", "！" to "!", "？" to "?", "；" to ";",
            "：" to ":", "（" to "(", "）" to ")", "「" to "", "」" to "",
            "『" to "", "』" to "", "〜" to "~", "～" to "~", "—" to "-",
            "－" to "-", "… " to "...", "　" to ""
        )
        return buildString {
            value.forEach { ch ->
                val s = ch.toString()
                append(map[s] ?: if (ch.code < 128) s else "")
            }
        }
    }
}
