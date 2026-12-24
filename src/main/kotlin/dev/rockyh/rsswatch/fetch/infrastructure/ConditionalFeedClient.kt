package dev.rockyh.rsswatch.fetch.infrastructure

import dev.rockyh.rsswatch.fetch.domain.FeedThrottledException
import dev.rockyh.rsswatch.fetch.domain.ParsedEntry
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLConnection
import java.time.Clock
import java.time.Duration
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component

/**
 * 条件付き GET で情報源を取得するクライアント(パーサ共用)。
 *
 * 配信元が `ETag` / `Last-Modified` を返したら、その値とパース結果をメモリに覚え、次回は変更の有無だけを
 * 問い合わせる。変更なし(304)なら**前回のパース結果をそのまま返す**。空を返さないのは、Kafka への送信や
 * Discord への投稿の失敗を「次の巡回で同じ記事がもう一度流れてくる」ことで補っているため。
 *
 * 接続・読み取りタイムアウトを設定し、応答しない配信元で巡回全体が止まらないようにする
 * (design.md Error Scenario 1: タイムアウトはフィード単位でスキップ)。
 */
@Component
class ConditionalFeedClient(
    @Value("\${rss-watch.fetch.connect-timeout-ms:10000}") private val connectTimeoutMs: Int = 10_000,
    @Value("\${rss-watch.fetch.read-timeout-ms:10000}") private val readTimeoutMs: Int = 10_000,
    private val clock: Clock = Clock.systemUTC(),
) {

    class Response(val body: InputStream, val contentType: String?)

    private class Remembered(val etag: String?, val lastModified: String?, val entries: List<ParsedEntry>)

    private val remembered = ConcurrentHashMap<String, Remembered>()

    fun fetch(url: String, parse: (Response) -> List<ParsedEntry>): List<ParsedEntry> {
        val previous = remembered[url]
        val connection = open(url, previous)
        if (connection is HttpURLConnection) {
            val status = connection.responseCode
            if (status == HttpURLConnection.HTTP_NOT_MODIFIED && previous != null) return previous.entries
            if (status == TOO_MANY_REQUESTS || status == HttpURLConnection.HTTP_FORBIDDEN) {
                connection.errorStream?.close()
                throw FeedThrottledException(status, retryAfter(connection))
            }
        }

        val entries = decodedBody(connection).use { parse(Response(it, connection.contentType)) }
        remember(url, connection, entries)
        return entries
    }

    private fun open(url: String, previous: Remembered?): URLConnection =
        URI(url).toURL().openConnection().apply {
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept-Encoding", "gzip")
            previous?.etag?.let { setRequestProperty("If-None-Match", it) }
            previous?.lastModified?.let { setRequestProperty("If-Modified-Since", it) }
        }

    private fun decodedBody(connection: URLConnection): InputStream {
        val body = connection.getInputStream()
        if (!connection.contentEncoding.equals("gzip", ignoreCase = true)) return body
        return try {
            GZIPInputStream(body)
        } catch (e: Exception) {
            body.close()
            throw e
        }
    }

    /** パースに成功した応答だけを覚える(壊れた応答を覚えると、304 が続く間ずっと直らない)。 */
    private fun remember(url: String, connection: URLConnection, entries: List<ParsedEntry>) {
        val etag = connection.getHeaderField("ETag")
        val lastModified = connection.getHeaderField("Last-Modified")
        if (etag == null && lastModified == null) {
            remembered.remove(url)
        } else {
            remembered[url] = Remembered(etag, lastModified, entries)
        }
    }

    /** `Retry-After`(秒数または HTTP-date)を読み取る。読み取れない・過去の場合は null。 */
    private fun retryAfter(connection: URLConnection): Duration? {
        val value = connection.getHeaderField("Retry-After")?.trim() ?: return null
        val wait =
            value.toLongOrNull()?.let { Duration.ofSeconds(it) }
                ?: runCatching { ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME) }
                    .getOrNull()
                    ?.let { Duration.between(clock.instant(), it.toInstant()) }
        return wait?.takeIf { it > Duration.ZERO }?.coerceAtMost(MAX_RETRY_AFTER)
    }

    companion object {
        /** Java デフォルト UA は Cloudflare 系フィードで 403 になりやすいため明示する。 */
        private const val USER_AGENT = "rss-watch/0.1 (+https://github.com/rockyh0825/tech-and-job-rss-reader)"

        private const val TOO_MANY_REQUESTS = 429

        /** 異常に長い指定で巡回が事実上止まるのを防ぐ上限。 */
        private val MAX_RETRY_AFTER: Duration = Duration.ofDays(1)
    }
}
