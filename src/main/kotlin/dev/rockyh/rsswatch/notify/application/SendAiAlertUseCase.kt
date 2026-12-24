package dev.rockyh.rsswatch.notify.application

import dev.rockyh.rsswatch.notify.ConditionalOnAiNotifyEnabled
import dev.rockyh.rsswatch.notify.domain.AiAlertPolicy
import dev.rockyh.rsswatch.notify.domain.AiAlertPublisher
import dev.rockyh.rsswatch.notify.domain.DigestMessageStore
import dev.rockyh.rsswatch.notify.domain.PostedGuidStore
import dev.rockyh.rsswatch.shared.contract.RssItem
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import org.slf4j.LoggerFactory
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.stereotype.Service

/**
 * 流れてきた AI 記事のうち、重要なもの([AiAlertPolicy])だけを即座に投稿する。
 *
 * 同じ記事は巡回のたびに流れてくるため、投稿済みかどうかを毎回照会する。投稿に失敗した記事は記録せず、
 * 次に流れてきたときに再試行する。
 */
@Service
@ConditionalOnAiNotifyEnabled
@EnableConfigurationProperties(AiAlertProperties::class)
class SendAiAlertUseCase(
    properties: AiAlertProperties,
    private val publisher: AiAlertPublisher,
    private val postedGuidStore: PostedGuidStore,
    private val digestMessageStore: DigestMessageStore,
    private val clock: Clock = Clock.systemUTC(),
) {

    private val log = LoggerFactory.getLogger(javaClass)

    private val policy =
        AiAlertPolicy(
            keywords = properties.alertKeywords,
            excludeUrlParts = properties.excludeUrlParts,
            maxAge = Duration.ofHours(properties.maxAgeHours),
        )

    /** 投稿はできたが投稿済みの記録に失敗した guid。DB が直るまで同じ記事を投稿し続けないために覚えておく。 */
    private val unrecorded = ConcurrentHashMap.newKeySet<String>()

    fun handle(item: RssItem) {
        if (!policy.shouldAlert(item, clock.instant())) return
        if (item.guid in unrecorded) {
            markPosted(item.guid)
            return
        }
        if (item.guid in postedGuidStore.postedGuids(Instant.EPOCH)) return

        val outcome = publisher.post(item)
        if (item.guid !in outcome.postedGuids) {
            log.warn("failed to post AI alert; will retry on the next delivery: {}", item.url, outcome.failure)
            return
        }
        log.info("posted AI alert: {}", item.url)
        markPosted(item.guid)
        // フィードバック回収のための付随情報。記録に失敗しても重複防止(markPosted)は壊さない
        runCatching { digestMessageStore.record(outcome.postedMessages) }
            .onFailure { log.warn("failed to record posted message refs; feedback for them will not be collected", it) }
    }

    /** 例外を投げると Kafka の再試行で同じ記事を何度も投稿してしまうため、失敗は覚えておいて次の機会に回す。 */
    private fun markPosted(guid: String) {
        runCatching { postedGuidStore.markPosted(listOf(guid)) }
            .onSuccess { unrecorded -= guid }
            .onFailure {
                unrecorded += guid
                log.warn("failed to mark the AI alert as posted; will retry on the next delivery: {}", guid, it)
            }
    }
}
