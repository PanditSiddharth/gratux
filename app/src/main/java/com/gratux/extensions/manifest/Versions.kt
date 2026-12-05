package com.gratux.extensions

/** Minimal semver handling: comparison plus `^`, `~`, `>=`, `>`, `<=`, `<`, `x.y.z`, `*`. */
object Versions {

    private val PATTERN = Regex("^(\\d+)\\.(\\d+)\\.(\\d+)(-[0-9A-Za-z.-]+)?$")

    fun isValid(version: String): Boolean = PATTERN.matches(version.trim())

    fun parse(version: String): List<Int>? {
        val m = PATTERN.matchEntire(version.trim().removePrefix("v")) ?: return null
        return listOf(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
    }

    fun compare(a: String, b: String): Int {
        val pa = parse(a) ?: return 0
        val pb = parse(b) ?: return 0
        for (i in 0..2) {
            if (pa[i] != pb[i]) return pa[i].compareTo(pb[i])
        }
        return 0
    }

    /** Supports a comma-free set of ranges such as ">=1.0.0" or "^1.2.0". */
    fun satisfies(version: String, range: String): Boolean {
        val r = range.trim()
        if (r.isEmpty() || r == "*" || r == "x") return true
        val alternatives = r.split("||").map { it.trim() }
        return alternatives.any { satisfiesSingle(version, it) }
    }

    private fun satisfiesSingle(version: String, range: String): Boolean {
        val parts = range.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (parts.isEmpty()) return true
        return parts.all { part ->
            when {
                part.startsWith(">=") -> compare(version, part.drop(2)) >= 0
                part.startsWith("<=") -> compare(version, part.drop(2)) <= 0
                part.startsWith(">") -> compare(version, part.drop(1)) > 0
                part.startsWith("<") -> compare(version, part.drop(1)) < 0
                part.startsWith("^") -> {
                    val base = parse(part.drop(1)) ?: return@all false
                    val min = base.joinToString(".")
                    val upper = if (base[0] > 0) "${base[0] + 1}.0.0" else "0.${base[1] + 1}.0"
                    compare(version, min) >= 0 && compare(version, upper) < 0
                }
                part.startsWith("~") -> {
                    val base = parse(part.drop(1)) ?: return@all false
                    val min = base.joinToString(".")
                    val upper = "${base[0]}.${base[1] + 1}.0"
                    compare(version, min) >= 0 && compare(version, upper) < 0
                }
                else -> compare(version, part) == 0
            }
        }
    }
}
