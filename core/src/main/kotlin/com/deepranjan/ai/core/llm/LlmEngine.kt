package com.deepranjan.ai.core.llm

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

data class LlmMessage(val role: String, val content: String) {
    companion object {
        fun system(text: String) = LlmMessage("system", text)
        fun user(text: String) = LlmMessage("user", text)
        fun assistant(text: String) = LlmMessage("assistant", text)
    }
}

data class LlmRequest(
    val messages: List<LlmMessage>,
    val maxTokens: Int = 512,
    val temperature: Float = 0.3f,
    /** JSON schema the output must follow. The engine turns it into a grammar, so the result always parses. */
    val jsonSchema: String? = null
)

data class LlmResult(
    val text: String,
    val promptTokens: Int = 0,
    val generatedTokens: Int = 0,
    val tokensPerSecond: Double = 0.0,
    /** True when generation stopped because it ran out of tokens or context rather than finishing. */
    val truncated: Boolean = false
)

/** A loaded local language model. Implementations run fully on the device. */
interface LlmEngine {
    val contextSize: Int
    fun countTokens(text: String): Int
    suspend fun generate(request: LlmRequest, onToken: ((String) -> Unit)? = null): LlmResult
    fun cancel()
}

/** A loaded local embedding model. */
interface EmbeddingEngine {
    val dimension: Int
    /** [isQuery] selects the query-side or document-side instruction prefix the model was trained with. */
    suspend fun embed(text: String, isQuery: Boolean): FloatArray
}

class LlmUnavailableException(message: String) : Exception(message)

/** Tolerant JSON reading for model output: handles code fences, leading chatter and reasoning blocks. */
object JsonTools {
    val json = Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false }

    private val think = Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL)

    fun stripReasoning(text: String): String {
        var t = think.replace(text, "")
        val open = t.indexOf("<think>")
        if (open >= 0) t = t.substring(0, open)          // unterminated reasoning block
        return t.trim()
    }

    /** First complete top-level JSON object found in [text], or null. */
    fun firstObject(text: String): JsonObject? {
        val t = stripReasoning(text)
        var start = t.indexOf('{')
        while (start >= 0) {
            val end = matchingBrace(t, start)
            if (end > start) {
                try {
                    return json.parseToJsonElement(t.substring(start, end + 1)).jsonObject
                } catch (_: Exception) {
                    // keep looking
                }
            }
            start = t.indexOf('{', start + 1)
        }
        return null
    }

    private fun matchingBrace(t: String, start: Int): Int {
        var depth = 0
        var inString = false
        var escape = false
        for (i in start until t.length) {
            val c = t[i]
            if (inString) {
                when {
                    escape -> escape = false
                    c == '\\' -> escape = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) return i }
            }
        }
        return -1
    }

    /**
     * Value of a string field in JSON that is still being generated, for showing text while the
     * model is writing. Returns what has arrived so far, unescaped.
     */
    fun partialString(partial: String, field: String): String? {
        val key = "\"$field\""
        val k = partial.indexOf(key)
        if (k < 0) return null
        var i = partial.indexOf(':', k + key.length)
        if (i < 0) return null
        i = partial.indexOf('"', i + 1)
        if (i < 0) return null
        val sb = StringBuilder()
        var j = i + 1
        while (j < partial.length) {
            val c = partial[j]
            if (c == '\\') {
                if (j + 1 >= partial.length) break
                when (val n = partial[j + 1]) {
                    'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> {}
                    'u' -> {
                        if (j + 5 >= partial.length) break
                        partial.substring(j + 2, j + 6).toIntOrNull(16)?.let { sb.append(it.toChar()) }
                        j += 4
                    }
                    else -> sb.append(n)
                }
                j += 2
                continue
            }
            if (c == '"') break
            sb.append(c)
            j++
        }
        return sb.toString()
    }

    fun JsonObject.str(key: String): String = (this[key] as? JsonPrimitive)?.takeIf { it.isString || it.content != "null" }?.content?.trim().orEmpty()

    fun JsonObject.strList(key: String): List<String> = when (val e: JsonElement? = this[key]) {
        is JsonArray -> e.mapNotNull { (it as? JsonPrimitive)?.content?.trim() }.filter { it.isNotEmpty() && !isPlaceholder(it) }
        is JsonPrimitive -> listOf(e.content.trim()).filter { it.isNotEmpty() && !isPlaceholder(it) }
        else -> emptyList()
    }

    fun JsonObject.objList(key: String): List<JsonObject> =
        (this[key] as? JsonArray)?.jsonArray?.mapNotNull { it as? JsonObject }.orEmpty()

    /** Models sometimes fill empty lists with "None" / "N/A". Those are not content. */
    fun isPlaceholder(s: String): Boolean =
        s.trim().trimEnd('.').lowercase() in setOf("none", "n/a", "na", "nil", "nothing", "not stated", "not mentioned", "no risks", "no risks mentioned", "-", "none mentioned", "none stated")
}
