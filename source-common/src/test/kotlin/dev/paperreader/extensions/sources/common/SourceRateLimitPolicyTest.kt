package dev.paperreader.extensions.sources.common

import dev.paperreader.extensions.api.ExtensionFailureCode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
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
    fun `gate spaces requests by the minimum interval`() = runTest {
        val gate = SourceRequestGate(minimumIntervalMillis = 3_000, backoffBaseMillis = 15_000) { testScheduler.currentTime }
        val starts = mutableListOf<Long>()

        repeat(3) { gate.withTurn { starts += testScheduler.currentTime } }

        assertEquals(listOf(0L, 3_000L, 6_000L), starts)
    }

    @Test
    fun `a first rate limit cooldown is waited out`() = runTest {
        val gate = SourceRequestGate(minimumIntervalMillis = 3_000, backoffBaseMillis = 15_000) { testScheduler.currentTime }

        val cooldown = gate.withTurn { gate.rateLimited(retryAfterMillis = null) }
        var nextStart = -1L
        gate.withTurn { nextStart = testScheduler.currentTime }

        assertEquals(15_000, cooldown)
        assertEquals(15_000, nextStart)
    }

    @Test
    fun `a longer cooldown fails the next request at once and keeps the schedule`() = runTest {
        val gate = SourceRequestGate(minimumIntervalMillis = 3_000, backoffBaseMillis = 15_000) { testScheduler.currentTime }
        gate.withTurn { gate.rateLimited(retryAfterMillis = 15_001) }
        var called = false

        val rejected = runCatching { gate.withTurn { called = true } }.exceptionOrNull()
        testScheduler.advanceTimeBy(1_000)
        val nextStart = gate.withTurn { testScheduler.currentTime }

        assertEquals(15_001L, (rejected as SourceCooldownException).remainingMillis)
        assertEquals(false, called)
        assertEquals(15_001L, nextStart)
    }

    @Test
    fun `service failures map rate limits and cooldowns to rate limited with their wait`() {
        val limited = PaperSourceService.SourceRateLimitedException(retryAfterMillis = 4_000).toFailure("a")
        val cooling = SourceCooldownException(remainingMillis = 12_000).toFailure("b")
        val unavailable = PaperSourceService.SourceUnavailableException("offline").toFailure("c")

        assertEquals(ExtensionFailureCode.RATE_LIMITED to 4_000L, limited.code to limited.retryAfterMillis)
        assertEquals(ExtensionFailureCode.RATE_LIMITED to 12_000L, cooling.code to cooling.retryAfterMillis)
        assertEquals(ExtensionFailureCode.UNAVAILABLE, unavailable.code)
    }

    @Test
    fun `service instances of one provider share a gate`() {
        val first = sourceRequestGate("gate-test", minimumIntervalMillis = 3_000, backoffBaseMillis = 15_000)
        val second = sourceRequestGate("gate-test", minimumIntervalMillis = 3_000, backoffBaseMillis = 15_000)

        assertSame(first, second)
    }
}
