package com.gratux.linux

/**
 * Removes ANSI/VT control sequences so output can be shown in a plain text
 * view. Full cursor-addressed terminal emulation is a separate component.
 */
object Ansi {
    private val osc = Regex("\u001B\\][^\u0007\u001B]*(?:\u0007|\u001B\\\\)")
    private val csi = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]")
    private val charset = Regex("\u001B[()][0-9A-Za-z]")
    private val single = Regex("\u001B[@-_]")

    fun strip(input: String): String {
        if (input.indexOf('\u001B') < 0 && input.indexOf('\u0007') < 0) return input
        return input
            .replace(osc, "")
            .replace(csi, "")
            .replace(charset, "")
            .replace(single, "")
            .replace("\u0007", "")
    }
}
