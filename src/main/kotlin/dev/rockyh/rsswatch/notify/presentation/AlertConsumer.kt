package dev.rockyh.rsswatch.notify.presentation

import dev.rockyh.rsswatch.notify.ConditionalOnAiNotifyEnabled
import dev.rockyh.rsswatch.notify.application.SendAiAlertUseCase
import dev.rockyh.rsswatch.shared.contract.RssItem
import org.slf4j.LoggerFactory
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.stereotype.Component

/**
 * topic `rss.items` を 1 件ずつ消費し、AI 記事の即時通知へ渡す(groupId = "alert")。
 *
 * 過去分の通知は不要なため、live と同じファクトリ(`latest`)を使う。
 * パースできないメッセージは再配信しても直らないため、警告ログを出して捨てる。
 */
@Component
@ConditionalOnAiNotifyEnabled
class AlertConsumer(private val sendAiAlertUseCase: SendAiAlertUseCase) {

    private val log = LoggerFactory.getLogger(javaClass)

    @KafkaListener(
        id = "alert",
        topics = ["\${rss-watch.topic}"],
        containerFactory = "liveKafkaListenerContainerFactory",
    )
    fun onMessage(message: String) {
        val item =
            try {
                RssItem.fromJson(message)
            } catch (e: Exception) {
                log.warn("skipping malformed message: {}", message.take(200), e)
                return
            }
        sendAiAlertUseCase.handle(item)
    }
}
