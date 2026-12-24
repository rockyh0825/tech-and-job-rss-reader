package dev.rockyh.rsswatch.notify.domain

import dev.rockyh.rsswatch.shared.contract.ItemCategory
import dev.rockyh.rsswatch.shared.contract.RssItem
import java.time.Duration
import java.time.Instant

/**
 * AI 記事を即通知するかどうかの判定。
 *
 * [keywords] は直前・直後が英数字でないときだけ一致させる(大文字小文字は無視)。`GPT-6.3` や日本語に続く
 * `GPT` には一致し、`ChatGPT` には一致しない。
 *
 * 公開日時が不明な記事や [maxAge] を過ぎた記事は通知しない(初回起動時やフィード追加時に、
 * 過去の記事が一斉に通知されるのを防ぐ)。
 */
class AiAlertPolicy(
    keywords: List<String>,
    private val excludeUrlParts: List<String>,
    private val maxAge: Duration,
) {

    private val keywordPatterns: List<Regex> =
        keywords.map { Regex("(?<![A-Za-z0-9])${Regex.escape(it)}(?![A-Za-z0-9])", RegexOption.IGNORE_CASE) }

    fun shouldAlert(item: RssItem, now: Instant): Boolean =
        item.category == ItemCategory.AI.value &&
            isRecent(item.publishedAt, now) &&
            excludeUrlParts.none { it in item.url } &&
            keywordPatterns.any { it.containsMatchIn(item.title) }

    private fun isRecent(publishedAt: Instant?, now: Instant): Boolean =
        publishedAt != null && !publishedAt.isBefore(now.minus(maxAge))
}
