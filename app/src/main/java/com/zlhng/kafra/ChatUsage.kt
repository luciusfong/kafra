package com.zlhng.kafra

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.IOException
import java.io.InputStream
import java.time.DateTimeException
import java.time.Instant
import java.time.OffsetDateTime
import java.time.YearMonth

private inline fun JsonReader.fields(read: (String) -> Unit) {
    if (peek() != JsonToken.BEGIN_OBJECT) {
        skipValue()
        return
    }
    beginObject()
    while (hasNext()) read(nextName())
    endObject()
}

private inline fun JsonReader.elements(read: () -> Unit) {
    if (peek() != JsonToken.BEGIN_ARRAY) {
        skipValue()
        return
    }
    beginArray()
    while (hasNext()) read()
    endArray()
}

private fun JsonReader.valueText(): String? = when (peek()) {
    JsonToken.STRING, JsonToken.NUMBER -> nextString()
    else -> { skipValue(); null }
}

private fun JsonReader.promptMonth(): String? {
    val raw = valueText() ?: return null
    val number = raw.toDoubleOrNull()
    val instant = try {
        when {
            number == null -> OffsetDateTime.parse(raw).toInstant()
            !number.isFinite() || number <= 0 -> return null
            number >= 10_000_000_000.0 -> Instant.ofEpochMilli(number.toLong())
            else -> Instant.ofEpochSecond(number.toLong())
        }
    } catch (_: DateTimeException) {
        return null
    }
    val month = YearMonth.from(instant.atZone(Malaysia))
    return month.takeIf { it.year in 1..9999 }?.toString()
}

private fun JsonReader.chatGptPrompt(): String? {
    var user = false
    var hidden = false
    var month: String? = null
    fields { key ->
        when (key) {
            "author" -> fields { if (it == "role") user = valueText() == "user" else skipValue() }
            "create_time" -> month = promptMonth()
            "metadata" -> fields {
                if (it == "is_visually_hidden_from_conversation" && peek() == JsonToken.BOOLEAN) {
                    hidden = nextBoolean()
                } else skipValue()
            }
            else -> skipValue()
        }
    }
    return month.takeIf { user && !hidden }
}

private fun JsonReader.claudePrompt(): String? {
    var human = false
    var month: String? = null
    fields { key ->
        when (key) {
            "sender" -> human = valueText() == "human"
            "created_at" -> month = promptMonth()
            else -> skipValue()
        }
    }
    return month.takeIf { human }
}

// Takeout places the activity type and message in the same title. Keep only its type.
private val prompted = Regex("""^\s*Prompted(?:\s|:|$)""", RegexOption.IGNORE_CASE)

private fun JsonReader.geminiPrompt(): String? {
    var prompt = false
    var month: String? = null
    fields { key ->
        when (key) {
            "title" -> prompt = valueText()?.let(prompted::containsMatchIn) == true
            "time" -> month = promptMonth()
            else -> skipValue()
        }
    }
    return month.takeIf { prompt }
}

/** Streams one exported JSON array. The caller owns the stream. Only month counts leave this function. */
fun parseChatUsage(provider: String, input: InputStream): Map<String, Int> {
    require(provider in setOf("ChatGPT", "Claude", "Gemini")) { "Unsupported chat export." }
    val counts = sortedMapOf<String, Int>()
    fun count(month: String?) {
        if (month != null) counts[month] = (counts[month] ?: 0) + 1
    }

    val reader = JsonReader(input.bufferedReader(Charsets.UTF_8)).apply { strictness = Strictness.STRICT }
    val invalid = "Choose a valid $provider JSON export."
    try {
        reader.elements {
            when (provider) {
                "ChatGPT" -> reader.fields { field ->
                    if (field == "mapping") reader.fields {
                        reader.fields { key ->
                            if (key == "message") count(reader.chatGptPrompt()) else reader.skipValue()
                        }
                    } else reader.skipValue()
                }
                "Claude" -> reader.fields { field ->
                    if (field == "chat_messages") reader.elements { count(reader.claudePrompt()) }
                    else reader.skipValue()
                }
                "Gemini" -> count(reader.geminiPrompt())
            }
        }
        require(reader.peek() == JsonToken.END_DOCUMENT) { invalid }
    } catch (_: IOException) {
        throw IllegalArgumentException(invalid)
    } catch (_: IllegalStateException) {
        throw IllegalArgumentException(invalid)
    }
    require(counts.isNotEmpty()) { "No dated user prompts found in this $provider export." }
    return counts
}
