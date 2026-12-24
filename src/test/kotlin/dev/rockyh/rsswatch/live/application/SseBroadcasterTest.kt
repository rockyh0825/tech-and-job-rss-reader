package dev.rockyh.rsswatch.live.application

import dev.rockyh.rsswatch.shared.contract.RssItem
import java.io.IOException
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter

class SseBroadcasterTest {

    /** send された SSE イベントのデータを記録する emitter。 */
    private open class RecordingEmitter : SseEmitter(0L) {
        val sentData = mutableListOf<String>()

        override fun send(builder: SseEventBuilder) {
            sentData +=
                builder
                    .build()
                    .map { it.data }
                    .filterIsInstance<String>()
                    .joinToString("")
        }
    }

    /** register 時の初期送信(1 回目)は成功し、以降の send で失敗する emitter。 */
    private class FailingAfterRegisterEmitter : SseEmitter(0L) {
        private var sends = 0

        override fun send(builder: SseEventBuilder) {
            if (sends++ > 0) throw IOException("client disconnected")
        }
    }

    private class AlwaysFailingEmitter : SseEmitter(0L) {
        override fun send(builder: SseEventBuilder) {
            throw IOException("client disconnected")
        }
    }

    @Test
    fun register_sends_an_initial_comment_to_flush_response_headers() {
        val broadcaster = SseBroadcaster()
        val emitter = RecordingEmitter()

        broadcaster.register(emitter)

        assertEquals(1, emitter.sentData.size)
        assertTrue(emitter.sentData.single().contains("connected"))
    }

    @Test
    fun register_removes_client_whose_initial_send_fails() {
        val broadcaster = SseBroadcaster()

        broadcaster.register(AlwaysFailingEmitter())

        assertEquals(0, broadcaster.clientCount())
    }

    @Test
    fun broadcast_delivers_event_to_all_registered_clients() {
        val broadcaster = SseBroadcaster()
        val first = RecordingEmitter()
        val second = RecordingEmitter()
        broadcaster.register(first)
        broadcaster.register(second)

        broadcaster.broadcast("""{"guid":"a"}""")

        assertTrue(first.sentData.last().contains("""{"guid":"a"}"""))
        assertTrue(second.sentData.last().contains("""{"guid":"a"}"""))
    }

    @Test
    fun register_increases_client_count() {
        val broadcaster = SseBroadcaster()

        broadcaster.register(RecordingEmitter())

        assertEquals(1, broadcaster.clientCount())
    }

    @Test
    fun broadcast_removes_clients_that_fail_to_receive_and_keeps_delivering_to_others() {
        val broadcaster = SseBroadcaster()
        val failing = FailingAfterRegisterEmitter()
        val healthy = RecordingEmitter()
        broadcaster.register(failing)
        broadcaster.register(healthy)

        broadcaster.broadcast("first")
        broadcaster.broadcast("second")

        assertEquals(1, broadcaster.clientCount())
        // 初期コメント + first + second
        assertEquals(3, healthy.sentData.size)
    }

    @Test
    fun broadcast_to_no_clients_does_not_fail() {
        val broadcaster = SseBroadcaster()

        broadcaster.broadcast("event")

        assertEquals(0, broadcaster.clientCount())
    }

    private fun json(guid: String, title: String = "t") =
        RssItem(guid, "feed", "ai", title, "https://example.com", "", null, Instant.EPOCH, emptyList()).toJson()

    /** 初期コメントを除いた、item イベントの受信数。 */
    private fun RecordingEmitter.itemCount() = sentData.size - 1

    @Test
    fun broadcasts_each_guid_only_once() {
        val broadcaster = SseBroadcaster()
        val emitter = RecordingEmitter()
        broadcaster.register(emitter)

        broadcaster.broadcast(json("a"))
        broadcaster.broadcast(json("a", title = "再 publish された同じ記事"))
        broadcaster.broadcast(json("b"))

        assertEquals(2, emitter.itemCount())
    }

    @Test
    fun sends_the_latest_items_in_order_to_a_client_that_connects_later() {
        val broadcaster = SseBroadcaster()
        (1..25).forEach { broadcaster.broadcast(json("g$it")) }
        val emitter = RecordingEmitter()

        broadcaster.register(emitter)

        // 画面に並ぶ件数(20 件)だけを、古い順に送る
        assertEquals(
            (6..25).map { "g$it" },
            emitter.sentData.drop(1).map { Regex("\"guid\":\"(g\\d+)\"").find(it)!!.groupValues[1] },
        )
    }

    @Test
    fun does_not_send_an_item_again_after_replaying_it() {
        val broadcaster = SseBroadcaster()
        broadcaster.broadcast(json("a"))
        val emitter = RecordingEmitter()
        broadcaster.register(emitter)

        broadcaster.broadcast(json("a"))

        assertEquals(1, emitter.itemCount())
    }

    @Test
    fun forgets_the_oldest_guid_beyond_the_limit_but_keeps_recently_seen_ones() {
        val broadcaster = SseBroadcaster()
        val emitter = RecordingEmitter()
        broadcaster.register(emitter)
        (1..5_000).forEach { broadcaster.broadcast(json("g$it")) }
        // まだフィードに載っている記事は、再 publish されるたびに新しい扱いになる
        broadcaster.broadcast(json("g1"))
        assertEquals(5_000, emitter.itemCount())

        broadcaster.broadcast(json("g5001"))
        broadcaster.broadcast(json("g1"))
        assertEquals(5_001, emitter.itemCount())

        broadcaster.broadcast(json("g2"))
        assertEquals(5_002, emitter.itemCount())
    }
}
