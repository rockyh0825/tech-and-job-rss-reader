package dev.rockyh.rsswatch.notify.infrastructure

import dev.rockyh.rsswatch.notify.ConditionalOnAiNotifyEnabled
import dev.rockyh.rsswatch.notify.domain.AiAlertPublisher
import dev.rockyh.rsswatch.notify.domain.PostOutcome
import dev.rockyh.rsswatch.shared.contract.RssItem
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient

/**
 * AI 記事の即時通知を専用チャンネルの Discord Webhook へ POST する(infrastructure)。
 *
 * 速さを優先し、情報源の名前・タイトル・リンクだけを送る(要約・サムネイル・サイト導線は付けない)。
 * 投稿の transport とエラーの扱いは [DiscordPoster] に委譲する。
 */
@Component
@ConditionalOnAiNotifyEnabled
class AiDiscordWebhookClient(
    restClientBuilder: RestClient.Builder,
    @Value("\${rss-watch.notify.ai.discord-webhook-url:}") private val webhookUrl: String,
    @Value("\${rss-watch.notify.discord.max-retries:2}") maxRetries: Int,
    sleeper: (Long) -> Unit = { Thread.sleep(it) },
) : AiAlertPublisher {

    private val poster = DiscordPoster(restClientBuilder, webhookUrl, maxRetries, sleeper)

    override fun post(item: RssItem): PostOutcome {
        if (webhookUrl.isBlank()) {
            log.warn("AI 用 Discord Webhook URL が空のため投稿をスキップします。RSS_WATCH_NOTIFY_AI_DISCORD_WEBHOOK_URL を設定してください。")
            return PostOutcome(emptyList(), IllegalStateException("AI 用 Discord Webhook URL が設定されていません(空文字)"))
        }
        return poster.postArticles(
            posts = listOf(DiscordPoster.ArticlePost(guid = item.guid, embed = toEmbed(item))),
            ctaEmbed = null,
        )
    }

    private fun toEmbed(item: RssItem): DiscordPoster.Embed =
        DiscordPoster.Embed(
            author = DiscordPoster.EmbedAuthor(name = "⚡ ${item.feedName}".clampTo(DiscordPoster.MAX_AUTHOR_NAME_LENGTH)),
            title = item.title.clampTo(DiscordPoster.MAX_TITLE_LENGTH),
            url = item.url,
            description = null,
            thumbnail = null,
            fields = null,
        )

    companion object {
        private val log = LoggerFactory.getLogger(AiDiscordWebhookClient::class.java)
    }
}
