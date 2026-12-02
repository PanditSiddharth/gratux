package com.gratux.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration

/**
 * Converts text containing ANSI SGR escape sequences into an AnnotatedString
 * with colour and style spans. Cursor movement and erase sequences are
 * stripped; full VT emulation is a separate component.
 */
object AnsiText {
    private val basic = arrayOf(
        Color(0xFF000000), Color(0xFFCD3131), Color(0xFF0DBC79), Color(0xFFE5E510),
        Color(0xFF2472C8), Color(0xFFBC3FBC), Color(0xFF11A8CD), Color(0xFFE5E5E5),
    )
    private val bright = arrayOf(
        Color(0xFF666666), Color(0xFFF14C4C), Color(0xFF23D18B), Color(0xFFF5F543),
        Color(0xFF3B8EEA), Color(0xFFD670D6), Color(0xFF29B8DB), Color(0xFFE5E5E5),
    )

    private fun color256(n: Int): Color {
        if (n < 8) return basic[n]
        if (n < 16) return bright[n - 8]
        if (n < 232) {
            val v = n - 16
            val r = v / 36; val g = (v % 36) / 6; val b = v % 6
            fun c(x: Int) = if (x == 0) 0 else 55 + x * 40
            return Color(c(r), c(g), c(b))
        }
        val g = 8 + (n - 232) * 10
        return Color(g, g, g)
    }

    fun parse(input: String): AnnotatedString {
        val builder = buildAnnotatedString {}
        val out = AnnotatedString.Builder()
        val buf = StringBuilder()
        var style = SpanStyle(color = Color(0xFFD4D4D4))
        var i = 0
        fun flush() {
            if (buf.isNotEmpty()) {
                out.pushStyle(style)
                out.append(buf.toString())
                out.pop()
                buf.setLength(0)
            }
        }
        while (i < input.length) {
            val c = input[i]
            if (c == '\u001B') {
                // CSI
                if (i + 1 < input.length && input[i + 1] == '[') {
                    var j = i + 2
                    while (j < input.length && (input[j].isDigit() || input[j] == ';' || input[j] == '?')) j++
                    if (j < input.length && input[j] == 'm') {
                        flush()
                        val params = input.substring(i + 2, j)
                            .split(';')
                            .filter { it.isNotEmpty() }
                            .mapNotNull { it.toIntOrNull() }
                        style = applySgr(style, params)
                        i = j + 1
                        continue
                    } else if (j < input.length) {
                        // skip other CSI
                        i = j + 1
                        continue
                    }
                }
                // skip OSC / other escape
                i++
                while (i < input.length && !input[i].isLetter()) i++
                if (i < input.length) i++
                continue
            }
            if (c == '\u0007') { i++; continue }
            buf.append(c)
            i++
        }
        flush()
        return out.toAnnotatedString()
    }

    private fun applySgr(style: SpanStyle, params: List<Int>): SpanStyle {
        if (params.isEmpty()) return SpanStyle(color = Color(0xFFD4D4D4))
        var s = style
        var idx = 0
        while (idx < params.size) {
            when (val p = params[idx]) {
                0 -> s = SpanStyle(color = Color(0xFFD4D4D4))
                1 -> s = s.copy(fontWeight = FontWeight.Bold)
                3 -> s = s.copy(fontStyle = FontStyle.Italic)
                4 -> s = s.copy(textDecoration = TextDecoration.Underline)
                22 -> s = s.copy(fontWeight = FontWeight.Normal)
                23 -> s = s.copy(fontStyle = FontStyle.Normal)
                24 -> s = s.copy(textDecoration = TextDecoration.None)
                in 30..37 -> s = s.copy(color = basic[p - 30])
                in 40..47 -> s = s.copy(background = basic[p - 40])
                in 90..97 -> s = s.copy(color = bright[p - 90])
                in 100..107 -> s = s.copy(background = bright[p - 100])
                38 -> if (idx + 2 < params.size && params[idx + 1] == 5) {
                    s = s.copy(color = color256(params[idx + 2])); idx += 2
                } else if (idx + 4 < params.size && params[idx + 1] == 2) {
                    s = s.copy(color = Color(params[idx + 2], params[idx + 3], params[idx + 4])); idx += 4
                }
                48 -> if (idx + 2 < params.size && params[idx + 1] == 5) {
                    s = s.copy(background = color256(params[idx + 2])); idx += 2
                } else if (idx + 4 < params.size && params[idx + 1] == 2) {
                    s = s.copy(background = Color(params[idx + 2], params[idx + 3], params[idx + 4])); idx += 4
                }
                39 -> s = s.copy(color = Color(0xFFD4D4D4))
                49 -> s = s.copy(background = Color.Transparent)
            }
            idx++
        }
        return s
    }
}
