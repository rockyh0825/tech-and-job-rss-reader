package dev.rockyh.rsswatch.live.application

import dev.rockyh.rsswatch.shared.contract.RssItem
import java.util.concurrent.CopyOnWriteArrayList
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter

/**
 * 接続中の SSE クライアントを管理し、新着 item(JSON)を全クライアントへ配信する。
 * 切断・タイムアウト・送信失敗したクライアントはリストから除去する(要件 4.3)。
 *
 * 同じ記事は巡回のたびに再 publish されるため、一度流した guid は送らない(表示が再配信で埋まるのを防ぐ)。
 * 代わりに直近の記事を覚えておき、接続時にまとめて送る(画面を開いた直後や、再接続までの間の抜けを埋める)。
 */
@Service
class SseBroadcaster {

    private val log = LoggerFactory.getLogger(javaClass)

    private val emitters = CopyOnWriteArrayList<SseEmitter>()

    private val recentGuids = RecentGuids(MAX_RECENT_GUIDS)

    /** 直近に配信した item(古い順)。 */
    private val latestItems = ArrayDeque<String>()

    /**
     * クライアントを配信対象に登録し、切断時に自動で除去されるよう結線する。
     * 直近の item を送る間に [broadcast] が割り込むと抜けや順序の乱れが起きるため、排他する。
     */
    @Synchronized
    fun register(emitter: SseEmitter): SseEmitter {
        emitters += emitter
        emitter.onCompletion { emitters.remove(emitter) }
        emitter.onTimeout { emitters.remove(emitter) }
        emitter.onError { emitters.remove(emitter) }
        // 初期コメントを送ってレスポンスヘッダを即時 flush する
        // (これがないと最初の item まで EventSource の open が発火しない)
        try {
            emitter.send(SseEmitter.event().comment("connected"))
            latestItems.forEach { emitter.send(itemEvent(it)) }
        } catch (e: Exception) {
            log.debug("removing SSE client that failed the initial send", e)
            emitters.remove(emitter)
        }
        return emitter
    }

    /** 初めて見る item を全クライアントへ配信する。送信に失敗したクライアントは除去して続行する。 */
    @Synchronized
    fun broadcast(json: String) {
        if (isAlreadyBroadcast(json)) return
        latestItems.addLast(json)
        if (latestItems.size > MAX_LATEST_ITEMS) latestItems.removeFirst()
        for (emitter in emitters) {
            try {
                emitter.send(itemEvent(json))
            } catch (e: Exception) {
                log.debug("removing disconnected SSE client", e)
                emitters.remove(emitter)
            }
        }
    }

    fun clientCount(): Int = emitters.size

    private fun itemEvent(json: String): SseEmitter.SseEventBuilder = SseEmitter.event().name("item").data(json)

    /** guid を読み取れないメッセージは判定できないので、従来どおり配信する。 */
    private fun isAlreadyBroadcast(json: String): Boolean {
        val guid = runCatching { RssItem.fromJson(json).guid }.getOrNull() ?: return false
        return !recentGuids.addIfNew(guid)
    }

    companion object {
        /** 巡回で繰り返し流れてくる記事の総数(数百件)より十分大きくとる。 */
        private const val MAX_RECENT_GUIDS = 5_000

        /** 画面(index.html)に並べる件数と揃える。 */
        private const val MAX_LATEST_ITEMS = 20
    }
}
