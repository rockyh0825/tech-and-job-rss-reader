package dev.rockyh.rsswatch.fetch.domain

import java.time.Duration
import java.time.Instant

/**
 * フィード 1 本の次回巡回時刻と、拒否されたときに間隔を延ばす計算(不変)。
 *
 * 拒否(429 / 403)されるたびに間隔を 2 倍にし、[MAX_INTERVAL] で頭打ちにする。成功したら元の間隔に戻す。
 * タイムアウト等の通常の失敗では、延長中かどうかを変えずに次の巡回を待つ。
 */
data class FetchBackoff(
    val nextFetchAt: Instant = Instant.EPOCH,
    private val throttledCount: Int = 0,
) {

    fun isDue(now: Instant): Boolean = !now.isBefore(nextFetchAt)

    fun afterSuccess(now: Instant, interval: Duration): FetchBackoff = FetchBackoff(now.plus(interval))

    fun afterFailure(now: Instant, interval: Duration): FetchBackoff =
        copy(nextFetchAt = now.plus(extended(interval, throttledCount)))

    /** [retryAfter] が延長後の間隔より長ければ、そちらに従う。 */
    fun afterThrottled(now: Instant, interval: Duration, retryAfter: Duration?): FetchBackoff {
        val count = throttledCount + 1
        return FetchBackoff(now.plus(maxOf(extended(interval, count), retryAfter ?: Duration.ZERO)), count)
    }

    /** 設定された間隔が [MAX_INTERVAL] より長いときは、縮めずにそのまま使う。 */
    private fun extended(interval: Duration, count: Int): Duration {
        val doubled = interval.multipliedBy(1L shl count.coerceAtMost(MAX_DOUBLINGS))
        return maxOf(interval, minOf(doubled, MAX_INTERVAL))
    }

    companion object {
        private val MAX_INTERVAL: Duration = Duration.ofHours(2)

        /** 桁あふれを防ぐ上限。最短の間隔(1 分)でも、この回数までに [MAX_INTERVAL] へ達する。 */
        private const val MAX_DOUBLINGS = 7
    }
}
