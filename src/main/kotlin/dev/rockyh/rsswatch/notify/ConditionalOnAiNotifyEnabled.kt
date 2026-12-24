package dev.rockyh.rsswatch.notify

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty

/**
 * AI ニュース即時通知の有効化条件。AI 用の Discord Webhook URL が設定されているときだけ Bean を登録する。
 * 各ダイジェストとは独立にオン/オフできる。
 *
 * `ai.discord-webhook-url` に application.yml のデフォルト値は置かないこと(未設定=未定義で無効にするため)。
 * 共有の部品(投稿済み管理など)は [ConditionalOnAnyNotifyEnabled] を使う。
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@ConditionalOnProperty(name = ["rss-watch.notify.ai.discord-webhook-url"])
annotation class ConditionalOnAiNotifyEnabled
