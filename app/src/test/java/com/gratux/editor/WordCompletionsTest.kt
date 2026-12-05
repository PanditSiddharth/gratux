package com.gratux.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WordCompletionsTest {

    private val expressDoc = """
        const app = express();
        app.use(express.static('public'));
        app.get('/', handler);
        app.
    """.trimIndent()

    @Test
    fun afterDotSuggestsDocumentWordsAndSkipsQualifier() {
        val lines = expressDoc.lines()
        val line = lines.lastIndex
        val suggestions = WordCompletions.suggest(expressDoc, line, lines.last().length)

        val labels = suggestions.map { it.label }
        assertTrue("expected express in $labels", "express" in labels)
        assertTrue("expected use in $labels", "use" in labels)
        assertTrue("expected get in $labels", "get" in labels)
        assertFalse("app must not be suggested again", "app" in labels)
        assertTrue(suggestions.all { it.editStart == expressDoc.length && it.editEnd == expressDoc.length })
    }

    @Test
    fun typedPrefixFiltersAndReplacesOnlyThePrefix() {
        val doc = "const app = express();\napp.get('/', handler);\napp.g"
        val line = 2
        val character = doc.lines()[line].length
        val suggestions = WordCompletions.suggest(doc, line, character)

        assertEquals(listOf("get"), suggestions.map { it.label })
        assertEquals(doc.length - 1, suggestions.single().editStart)
        assertEquals(doc.length, suggestions.single().editEnd)
    }

    @Test
    fun dollarSignsAreEscapedForTheEditorSnippetParser() {
        val doc = "const \$scope = 1;\nconst \$s"
        val suggestions = WordCompletions.suggest(doc, 1, doc.lines()[1].length)

        assertEquals(listOf("\$scope"), suggestions.map { it.label })
        assertEquals("\\\$scope", suggestions.single().insertText)
    }
}
