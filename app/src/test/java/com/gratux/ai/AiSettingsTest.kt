package com.gratux.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AiSettingsTest {

    @Test
    fun trailingNewlineFromCopyPasteIsAccepted() {
        val key = AiSettings.cleanSingleLine("  sk-ant-api03-abc123\n")
        assertEquals("sk-ant-api03-abc123", key)
        assertNull(AiSettings.keyProblem(key))
    }

    @Test
    fun bearerPrefixIsRemoved() {
        assertEquals("sk-abc123", AiSettings.stripBearer(" Bearer sk-abc123 "))
    }

    @Test
    fun pastedChatExportIsRejected() {
        val pasted = buildString {
            append("sk-ant-api03-")
            repeat(40) { append("x") }
            append("\n[03/12, 20:42] User: somebody@example.com")
        }
        val cleaned = AiSettings.cleanSingleLine(pasted)
        // The CR/LF itself can never enter an HTTP header any more.
        assertEquals(cleaned, cleaned.filterNot { it == '\n' || it == '\r' })
        val problem = AiSettings.keyProblem(cleaned)
        assertNotNull(problem)
        assertEquals(true, problem!!.contains("API key"))
    }

    @Test
    fun longSingleLineTextIsRejected() {
        val blob = "x".repeat(AiSettings.MAX_KEY_LENGTH + 1)
        assertEquals(true, AiSettings.keyProblem(blob)!!.contains("too long"))
    }

    @Test
    fun normalKeyHasNoProblem() {
        assertNull(AiSettings.keyProblem("sk-proj-1234567890abcdefghijklmnopqrstuvwxyz"))
        assertNull(AiSettings.fieldProblem("claude-sonnet-5-5", "Model", AiSettings.MAX_MODEL_LENGTH))
        assertNull(AiSettings.fieldProblem("https://api.anthropic.com/v1", "Base URL", AiSettings.MAX_URL_LENGTH))
    }

    @Test
    fun whitespaceInSingleLineSettingIsRejected() {
        assertNotNull(AiSettings.fieldProblem("claude haiku 5.5", "Model", AiSettings.MAX_MODEL_LENGTH))
        assertNotNull(AiSettings.fieldProblem("https://api.example.com/v1 path", "Base URL", AiSettings.MAX_URL_LENGTH))
    }
}
