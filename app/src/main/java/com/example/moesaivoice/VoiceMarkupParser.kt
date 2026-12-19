package com.example.moesaivoice

/**
 * Parses optional German voice-control tags from the Japanese text.
 *
 * Supported tags:
 *   <Emotion=Traurig> ... </Emotion>
 *   <Tempo=0.70> ... </Tempo>
 *   <Länge=2> ... </Länge>
 *   <Pause=500>
 *
 * An opening tag without a closing tag remains active until replaced or until
 * the end of the input. Pause tags apply to the preceding segment.
 */
internal data class VoiceMarkupSegment(
    val text: String,
    val emotion: String?,
    val tempo: Float?,
    val lengthMultiplier: Float,
    val pauseBeforeMs: Int,
    var pauseAfterMs: Int
)

internal object VoiceMarkupParser {
    private val tagPattern = Regex(
        """<\s*(/?)\s*(Emotion|Tempo|Länge|Pause)\s*(?:=\s*([^>]+))?\s*>""",
        RegexOption.IGNORE_CASE
    )

    fun parse(input: String): List<VoiceMarkupSegment> {
        val result = ArrayList<VoiceMarkupSegment>()
        val buffer = StringBuilder()
        var emotion: String? = null
        var tempo: Float? = null
        var length = 1f
        var pendingPauseBefore = 0
        var cursor = 0

        fun flushText() {
            val value = buffer.toString()
            if (value.isNotBlank()) {
                result.add(
                    VoiceMarkupSegment(
                        text = value,
                        emotion = emotion,
                        tempo = tempo,
                        lengthMultiplier = length,
                        pauseBeforeMs = pendingPauseBefore,
                        pauseAfterMs = 0
                    )
                )
                pendingPauseBefore = 0
            }
            buffer.setLength(0)
        }

        tagPattern.findAll(input).forEach { match ->
            buffer.append(input.substring(cursor, match.range.first))
            flushText()

            val closing = match.groupValues[1] == "/"
            val name = match.groupValues[2].lowercase()
            val rawValue = match.groupValues.getOrNull(3)?.trim().orEmpty()

            when (name) {
                "pause" -> {
                    if (!closing) {
                        val pause = (rawValue.toIntOrNull() ?: 0).coerceIn(0, 3000)
                        if (result.isNotEmpty()) {
                            result.last().pauseAfterMs =
                                (result.last().pauseAfterMs + pause).coerceAtMost(3000)
                        } else {
                            pendingPauseBefore = (pendingPauseBefore + pause).coerceAtMost(3000)
                        }
                    }
                }
                "emotion" -> emotion = if (closing) null else rawValue.takeIf { it.isNotBlank() }
                "tempo" -> tempo = if (closing) null else
                    rawValue.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(0.5f, 1.3f)
                "länge" -> length = if (closing) 1f else
                    (rawValue.toFloatOrNull()?.takeIf { it.isFinite() } ?: 1f).coerceIn(1f, 2f)
            }
            cursor = match.range.last + 1
        }

        buffer.append(input.substring(cursor))
        flushText()
        return result
    }
}
