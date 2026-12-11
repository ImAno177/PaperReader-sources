package dev.paperreader.extensions.sources.common

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class SourceRateLimitPolicyTest {
    @Test
    fun `user agent identifies the provider and installed version`() {
        assertEquals(
            "PaperReader-arxiv/0.1.3 (Android; +https://github.com/ImAno177/PaperReader-sources)",
            buildSourceUserAgent("arxiv", "0.1.3"),
        )
    }

    @Test
    fun `user agent remains a valid product token when version metadata is missing`() {
        assertEquals(
            "PaperReader-community_source/unknown (Android; +https://github.com/ImAno177/PaperReader-sources)",
            buildSourceUserAgent("community source", null),
        )
    }

    @Test
    fun `missing retry after uses bounded exponential cooldown`() {
        val policy = SourceRateLimitPolicy(baseMillis = 60_000, maximumMillis = 240_000)

        assertEquals(60_000, policy.nextBackoffMillis())
        assertEquals(120_000, policy.nextBackoffMillis())
        assertEquals(240_000, policy.nextBackoffMillis())
        assertEquals(240_000, policy.nextBackoffMillis())
    }

    @Test
    fun `successful request resets the cooldown strike`() {
        val policy = SourceRateLimitPolicy(baseMillis = 15_000, maximumMillis = 60_000)

        assertEquals(15_000, policy.nextBackoffMillis())
        assertEquals(30_000, policy.nextBackoffMillis())
        policy.reset()
        assertEquals(15_000, policy.nextBackoffMillis())
    }

    @Test
    fun `sliceReadableDocumentChunks splits single boundary and remainder chunks preserving exact bytes`() {
        assertEquals(emptyList<ByteArray>(), sliceReadableDocumentChunks(ByteArray(0), chunkSize = 4))

        val single = byteArrayOf(1, 2, 3)
        val singleChunks = sliceReadableDocumentChunks(single, chunkSize = 4)
        assertEquals(1, singleChunks.size)
        assertArrayEquals(single, singleChunks.single())

        val exact = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val exactChunks = sliceReadableDocumentChunks(exact, chunkSize = 4)
        assertEquals(2, exactChunks.size)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), exactChunks[0])
        assertArrayEquals(byteArrayOf(5, 6, 7, 8), exactChunks[1])

        val remainder = ByteArray(10) { it.toByte() }
        val remainderChunks = sliceReadableDocumentChunks(remainder, chunkSize = 4)
        assertEquals(3, remainderChunks.size)
        assertArrayEquals(byteArrayOf(0, 1, 2, 3), remainderChunks[0])
        assertArrayEquals(byteArrayOf(4, 5, 6, 7), remainderChunks[1])
        assertArrayEquals(byteArrayOf(8, 9), remainderChunks[2])
    }
}
