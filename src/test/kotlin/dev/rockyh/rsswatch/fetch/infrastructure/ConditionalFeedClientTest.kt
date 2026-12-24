package dev.rockyh.rsswatch.fetch.infrastructure

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.rockyh.rsswatch.fetch.domain.FeedThrottledException
import dev.rockyh.rsswatch.fetch.domain.ParsedEntry
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.GZIPOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class ConditionalFeedClientTest {

    private val now = Instant.parse("2026-12-24T12:00:00Z")
    private val client = ConditionalFeedClient(clock = Clock.fixed(now, ZoneOffset.UTC))

    private lateinit var server: HttpServer
    private val requests = CopyOnWriteArrayList<Map<String, String?>>()
    private var handler: (HttpExchange) -> Unit = { it.sendResponseHeaders(500, -1) }

    @BeforeEach
    fun startServer() {
        server = HttpServer.create(InetSocketAddress("localhost", 0), 0)
        server.createContext("/feed") { exchange ->
            requests +=
                listOf("If-None-Match", "If-Modified-Since", "Accept-Encoding")
                    .associateWith { exchange.requestHeaders.getFirst(it) }
            exchange.use { handler(it) }
        }
        server.start()
    }

    @AfterEach
    fun stopServer() = server.stop(0)

    private val url get() = "http://localhost:${server.address.port}/feed"

    private fun HttpExchange.respond(body: String, vararg headers: Pair<String, String>) =
        respond(body.toByteArray(), *headers)

    private fun HttpExchange.respond(body: ByteArray, vararg headers: Pair<String, String>) {
        headers.forEach { (name, value) -> responseHeaders.add(name, value) }
        sendResponseHeaders(200, body.size.toLong())
        responseBody.write(body)
    }

    /** 本文をそのままタイトルにするパーサで取得する。 */
    private fun fetch(): List<String> =
        client
            .fetch(url) { response ->
                val text = response.body.readAllBytes().decodeToString()
                listOf(ParsedEntry(guid = text, title = text, url = url, summary = "", publishedAt = null))
            }.map { it.title }

    @Test
    fun reuses_the_previous_entries_when_the_etag_is_not_modified() {
        handler = { exchange ->
            if (exchange.requestHeaders.getFirst("If-None-Match") == "\"v1\"") {
                exchange.sendResponseHeaders(304, -1)
            } else {
                exchange.respond("body-1", "ETag" to "\"v1\"")
            }
        }

        assertEquals(listOf("body-1"), fetch())
        assertEquals(listOf("body-1"), fetch())

        assertNull(requests[0]["If-None-Match"])
        assertEquals("\"v1\"", requests[1]["If-None-Match"])
    }

    @Test
    fun reuses_the_previous_entries_when_last_modified_is_unchanged() {
        val lastModified = "Tue, 22 Dec 2026 14:02:46 GMT"
        handler = { exchange ->
            if (exchange.requestHeaders.getFirst("If-Modified-Since") == lastModified) {
                exchange.sendResponseHeaders(304, -1)
            } else {
                exchange.respond("body-1", "Last-Modified" to lastModified)
            }
        }

        assertEquals(listOf("body-1"), fetch())
        assertEquals(listOf("body-1"), fetch())
    }

    @Test
    fun replaces_the_remembered_entries_when_the_content_changes() {
        var version = 1
        handler = { it.respond("body-$version", "ETag" to "\"v$version\"") }
        fetch()
        version = 2

        assertEquals(listOf("body-2"), fetch())
        fetch()

        assertEquals("\"v2\"", requests[2]["If-None-Match"])
    }

    @Test
    fun fetches_the_full_content_every_time_without_validators() {
        var count = 0
        handler = { it.respond("body-${++count}") }

        assertEquals(listOf("body-1"), fetch())
        assertEquals(listOf("body-2"), fetch())

        assertNull(requests[1]["If-None-Match"])
        assertNull(requests[1]["If-Modified-Since"])
    }

    @Test
    fun does_not_remember_a_response_that_failed_to_parse() {
        handler = { it.respond("broken", "ETag" to "\"v1\"") }

        assertFailsWith<IllegalStateException> { client.fetch(url) { error("parse error") } }
        fetch()

        // 覚えてしまうと、次から 304 が返り続けて壊れたまま気づけない
        assertNull(requests[1]["If-None-Match"])
    }

    @Test
    fun requests_gzip_and_decompresses_the_response() {
        val compressed = ByteArrayOutputStream()
        GZIPOutputStream(compressed).use { it.write("圧縮された本文".toByteArray()) }
        handler = { it.respond(compressed.toByteArray(), "Content-Encoding" to "gzip") }

        assertEquals(listOf("圧縮された本文"), fetch())
        assertEquals("gzip", requests.single()["Accept-Encoding"])
    }

    private fun throttledWith(status: Int, retryAfter: String?): FeedThrottledException {
        handler = { exchange ->
            retryAfter?.let { exchange.responseHeaders.add("Retry-After", it) }
            exchange.sendResponseHeaders(status, -1)
        }
        return assertFailsWith<FeedThrottledException> { fetch() }
    }

    @Test
    fun reports_429_and_403_as_throttled() {
        assertNull(throttledWith(429, retryAfter = null).retryAfter)
        assertNull(throttledWith(403, retryAfter = null).retryAfter)
    }

    @Test
    fun reads_retry_after_given_as_seconds_or_as_an_http_date() {
        assertEquals(Duration.ofSeconds(3600), throttledWith(429, "3600").retryAfter)
        assertEquals(Duration.ofMinutes(30), throttledWith(429, "Thu, 24 Dec 2026 12:30:00 GMT").retryAfter)
    }

    @Test
    fun ignores_retry_after_that_is_unreadable_or_in_the_past() {
        assertNull(throttledWith(429, "soon").retryAfter)
        assertNull(throttledWith(429, "-5").retryAfter)
        assertNull(throttledWith(429, "Thu, 24 Dec 2026 11:00:00 GMT").retryAfter)
    }

    @Test
    fun clamps_an_absurdly_long_retry_after() {
        // 桁あふれや、事実上の永久停止を防ぐ
        assertEquals(Duration.ofDays(1), throttledWith(429, Long.MAX_VALUE.toString()).retryAfter)
    }

    @Test
    fun reports_a_server_error_as_an_ordinary_failure() {
        handler = { it.sendResponseHeaders(500, -1) }

        val error = assertFailsWith<Exception> { fetch() }

        assertEquals(false, error is FeedThrottledException)
    }
}
