package com.gratux.ai

import android.util.Log
import com.gratux.editor.LspCompletion
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicInteger

/**
 * AI inline autocomplete. Results are returned as extra completion items through the
 * same channel the editor uses for language servers, so they appear in the normal
 * completion popup (marked with a sparkle) alongside LSP suggestions.
 */
class AiCompletion(val settings: AiSettings) {

    private val counter = AtomicInteger(0)

    val active: Boolean get() = settings.completionActive

    suspend fun suggest(
        language: String,
        uri: String,
        doc: String,
        line: Int,
        character: Int,
    ): List<LspCompletion> {
        if (!active) return emptyList()
        val mine = counter.incrementAndGet()
        // Debounce: wait for the user to pause typing; newer requests supersede this one.
        delay(DEBOUNCE_MS)
        if (counter.get() != mine) return emptyList()

        val offset = offsetOf(doc, line, character)
        val prefix = doc.substring((offset - MAX_PREFIX).coerceAtLeast(0), offset)
        val suffix = doc.substring(offset, (offset + MAX_SUFFIX).coerceAtMost(doc.length))
        if (prefix.substringAfterLast('\n').trim().length < 2) return emptyList()

        val provider = settings.completionProvider
        val model = settings.completionModel
        val fileName = uri.substringAfterLast('/')
        val user = "Language: ${language.ifBlank { "text" }}\nFile: $fileName\n" +
            "<PREFIX>$prefix</PREFIX><SUFFIX>$suffix</SUFFIX>"

        val reply = try {
            AiClient.complete(
                settings, provider, model, SYSTEM,
                listOf(AiMessage("user", user)),
                maxTokens = 300, temperature = 0.1, timeoutMs = 8_000,
            )
        } catch (e: Exception) {
            Log.w("GratuxAI", "completion failed: ${e.message}")
            return emptyList()
        }
        if (counter.get() != mine) return emptyList()

        val completion = clean(reply)
        if (completion.isBlank()) return emptyList()

        // The editor replaces the word being typed, so include it in the inserted text.
        val word = prefix.takeLastWhile { it.isLetterOrDigit() || it == '_' || it == '$' }
        val insert = word + completion
        val label = insert.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(80) ?: return emptyList()
        return listOf(
            LspCompletion(
                label = if (label.startsWith(word)) label else word + label,
                insertText = insert,
                detail = "AI · $model",
                kind = 15,
            ),
        )
    }

    private fun clean(raw: String): String {
        var text = raw.replace("\r\n", "\n")
        if (text.trimStart().startsWith("```")) {
            text = text.trimStart().removePrefix("```").substringAfter('\n', "")
        }
        val fenceEnd = text.lastIndexOf("```")
        if (fenceEnd >= 0) text = text.substring(0, fenceEnd)
        return text.trimEnd('\n', ' ', '\t')
    }

    private fun offsetOf(text: String, line: Int, character: Int): Int {
        var start = 0
        var seen = 0
        while (seen < line) {
            val nl = text.indexOf('\n', start)
            if (nl < 0) break
            start = nl + 1
            seen++
        }
        return (start + character).coerceIn(0, text.length)
    }

    private companion object {
        const val DEBOUNCE_MS = 500L
        const val MAX_PREFIX = 4000
        const val MAX_SUFFIX = 1500
        const val SYSTEM =
            "You are an inline code completion engine inside a code editor. " +
                "The user message gives the file split at the cursor as <PREFIX>...</PREFIX><SUFFIX>...</SUFFIX>. " +
                "Reply with ONLY the text to insert at the cursor, continuing exactly where the prefix ends " +
                "and without repeating it. No markdown fences, no explanations, no commentary. " +
                "Keep it short: usually the rest of the line, at most one small logical block (about 8 lines). " +
                "Match the file's indentation and style. If nothing sensible fits, reply with an empty string."
    }
}
