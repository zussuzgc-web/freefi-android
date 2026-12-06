package com.freeturn.app.domain.support

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.InputStream
import java.io.OutputStream
import java.util.Arrays

class SupportAttachmentStoreTest {

    private class ChunkedStream(private val total: Int, private val chunk: Int) : InputStream() {
        private var pos = 0

        override fun read(): Int = if (pos < total) {
            pos++
            'x'.code
        } else -1

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= total) return -1
            val n = minOf(len, chunk, total - pos)
            Arrays.fill(b, off, off + n, 'x'.code.toByte())
            pos += n
            return n
        }
    }

    private class CountingOutput : OutputStream() {
        var count = 0L
            private set

        override fun write(b: Int) {
            count++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            count += len
        }
    }

    @Test
    fun `boundedCopy accepts exactly the limit`() {
        val limit = SupportAttachmentStore.MAX_BYTES
        val out = CountingOutput()
        assertEquals(
            limit,
            SupportAttachmentStore.boundedCopy(ChunkedStream(limit.toInt(), 64 * 1024), out, limit)
        )
        assertEquals(limit, out.count)
    }

    @Test
    fun `boundedCopy rejects one byte over the limit`() {
        val limit = SupportAttachmentStore.MAX_BYTES
        val out = CountingOutput()
        assertNull(
            SupportAttachmentStore.boundedCopy(ChunkedStream(limit.toInt() + 1, 64 * 1024), out, limit)
        )
        assertEquals(limit, out.count)
    }

    @Test
    fun `boundedCopy handles partial reads`() {
        val out = CountingOutput()
        assertEquals(1000L, SupportAttachmentStore.boundedCopy(ChunkedStream(1000, 7), out, 1000L))
        assertEquals(1000L, out.count)
    }

    @Test
    fun `boundedCopy accepts empty stream`() {
        val out = CountingOutput()
        assertEquals(0L, SupportAttachmentStore.boundedCopy(ChunkedStream(0, 7), out, 10L))
        assertEquals(0L, out.count)
    }
}
