package dev.rockyh.rsswatch.fetch.domain

import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class FetchBackoffTest {

    private val now = Instant.parse("2026-12-24T12:00:00Z")
    private val fiveMinutes = Duration.ofMinutes(5)

    private fun throttledTimes(times: Int, interval: Duration = fiveMinutes): FetchBackoff =
        (1..times).fold(FetchBackoff()) { backoff, _ -> backoff.afterThrottled(now, interval, retryAfter = null) }

    @Test
    fun a_feed_never_fetched_is_due_immediately() {
        assertTrue(FetchBackoff().isDue(now))
    }

    @Test
    fun is_due_again_exactly_when_the_interval_has_elapsed() {
        val backoff = FetchBackoff().afterSuccess(now, fiveMinutes)

        assertFalse(backoff.isDue(now.plus(fiveMinutes).minusMillis(1)))
        assertTrue(backoff.isDue(now.plus(fiveMinutes)))
    }

    @Test
    fun doubles_the_interval_each_time_the_feed_is_throttled() {
        assertEquals(now.plus(Duration.ofMinutes(10)), throttledTimes(1).nextFetchAt)
        assertEquals(now.plus(Duration.ofMinutes(20)), throttledTimes(2).nextFetchAt)
        assertEquals(now.plus(Duration.ofMinutes(40)), throttledTimes(3).nextFetchAt)
    }

    @Test
    fun caps_the_extended_interval_at_two_hours() {
        assertEquals(now.plus(Duration.ofHours(2)), throttledTimes(5).nextFetchAt)
        // 長期間ブロックされ続けても桁あふれしない
        assertEquals(now.plus(Duration.ofHours(2)), throttledTimes(1_000).nextFetchAt)
    }

    @Test
    fun never_shortens_an_interval_configured_longer_than_the_cap() {
        val threeHours = Duration.ofHours(3)

        assertEquals(now.plus(threeHours), throttledTimes(1, threeHours).nextFetchAt)
    }

    @Test
    fun returns_to_the_base_interval_after_a_success() {
        val recovered = throttledTimes(3).afterSuccess(now, fiveMinutes)

        assertEquals(now.plus(fiveMinutes), recovered.nextFetchAt)
        assertEquals(now.plus(Duration.ofMinutes(10)), recovered.afterThrottled(now, fiveMinutes, null).nextFetchAt)
    }

    @Test
    fun keeps_the_current_interval_after_an_ordinary_failure() {
        assertEquals(now.plus(fiveMinutes), FetchBackoff().afterFailure(now, fiveMinutes).nextFetchAt)
        assertEquals(now.plus(Duration.ofMinutes(20)), throttledTimes(2).afterFailure(now, fiveMinutes).nextFetchAt)
    }

    @Test
    fun follows_retry_after_only_when_it_is_longer_than_the_extended_interval() {
        val longer = FetchBackoff().afterThrottled(now, fiveMinutes, retryAfter = Duration.ofHours(5))
        val shorter = FetchBackoff().afterThrottled(now, fiveMinutes, retryAfter = Duration.ofMinutes(1))

        assertEquals(now.plus(Duration.ofHours(5)), longer.nextFetchAt)
        assertEquals(now.plus(Duration.ofMinutes(10)), shorter.nextFetchAt)
    }
}
