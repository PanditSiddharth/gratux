package com.gratux.editor

/**
 * Word-based completion fallback used when the language server (and AI autocomplete) return
 * nothing. A plain JavaScript project using express without `@types/express` has no type
 * information for `app`, so `textDocument/completion` after `app.` returns an empty list.
 * Suggesting identifiers that already occur in the document keeps the popup useful without
 * pretending to know the real member types.
 */
object WordCompletions {

    fun suggest(doc: String, line: Int, character: Int): List<LspCompletion> {
        // Scanning a huge document on every keystroke is not worth it; the server still runs.
        if (doc.length > 400_000) return emptyList()

        var lineStart = 0
        var seen = 0
        while (seen < line && lineStart < doc.length) {
            val nl = doc.indexOf('\n', lineStart)
            if (nl < 0) break
            lineStart = nl + 1
            seen++
        }
        val cursor = (lineStart + character).coerceIn(0, doc.length)
        var start = cursor
        while (start > lineStart && isWordChar(doc[start - 1])) start--
        val prefix = doc.substring(start, cursor)

        // `app.` has no prefix: exclude the qualifier itself so `app` is not suggested again.
        val qualifier = if (cursor > 0 && doc[cursor - 1] == '.') {
            var q = cursor - 1
            while (q > 0 && isWordChar(doc[q - 1])) q--
            doc.substring(q, cursor - 1)
        } else {
            ""
        }

        val words = LinkedHashSet<String>()
        var i = 0
        while (i < doc.length && words.size < 80) {
            if (isWordChar(doc[i]) && (i == 0 || !isWordChar(doc[i - 1]))) {
                var j = i + 1
                while (j < doc.length && isWordChar(doc[j])) j++
                val word = doc.substring(i, j)
                if (word.length >= 2 && word != qualifier && word != prefix &&
                    (prefix.isEmpty() || word.startsWith(prefix, ignoreCase = true))
                ) {
                    words.add(word)
                }
                i = j
            } else {
                i++
            }
        }
        return words.map { word ->
            LspCompletion(
                label = word,
                // The editor treats a `$` as a snippet placeholder; escape it for insertion.
                insertText = word.replace("$", "\\$"),
                detail = "word",
                kind = 0,
                editStart = start,
                editEnd = cursor,
            )
        }
    }

    private fun isWordChar(c: Char): Boolean = c.isLetterOrDigit() || c == '_' || c == '$'
}
