package dev.rockyh.rsswatch.notify.domain

import dev.rockyh.rsswatch.shared.contract.RssItem

/** AI 記事の即時通知を外部へ投稿する抽象(実装は infrastructure の AiDiscordWebhookClient)。 */
interface AiAlertPublisher {

    /** 記事 1 件をタイトルとリンクだけで投稿する。失敗しても例外は投げず [PostOutcome] で返す。 */
    fun post(item: RssItem): PostOutcome
}
