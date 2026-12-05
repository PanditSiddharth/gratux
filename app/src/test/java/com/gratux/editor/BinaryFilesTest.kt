package com.gratux.editor

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BinaryFilesTest {

    @Test
    fun `recognizes known media and document extensions`() {
        assertTrue(BinaryFiles.isKnownBinaryName("movie.MP4"))
        assertTrue(BinaryFiles.isKnownBinaryName("document.pdf"))
        assertFalse(BinaryFiles.isKnownBinaryName("index.html"))
    }

    @Test
    fun `detects nul bytes in unknown file types`() {
        val file = File.createTempFile("gratux-binary", ".dat")
        try {
            file.writeBytes(byteArrayOf(65, 66, 0, 67))
            assertTrue(BinaryFiles.looksBinary(file))
            file.writeText("ordinary text")
            assertFalse(BinaryFiles.looksBinary(file))
        } finally {
            file.delete()
        }
    }
}
