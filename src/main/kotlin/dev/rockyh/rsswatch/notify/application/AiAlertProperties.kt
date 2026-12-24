package dev.rockyh.rsswatch.notify.application

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * 即時通知のルールの設定。既定値は application.yml と揃える。
 *
 * @param alertKeywords タイトルに含まれていたら通知する語
 * @param excludeUrlParts URL に含まれていたら通知しない文字列
 * @param maxAgeHours 公開からこの時間を過ぎた記事は通知しない(1 以上)
 */
@ConfigurationProperties(prefix = "rss-watch.notify.ai")
data class AiAlertProperties(
    val alertKeywords: List<String> = listOf("GPT", "Gemini", "Claude", "Introducing"),
    val excludeUrlParts: List<String> = listOf("/customer-stories/"),
    val maxAgeHours: Long = 48,
) {

    init {
        require(maxAgeHours > 0) { "rss-watch.notify.ai.max-age-hours must be positive: $maxAgeHours" }
        // 空文字は全記事に一致してしまう
        require((alertKeywords + excludeUrlParts).none { it.isBlank() }) {
            "rss-watch.notify.ai.alert-keywords / exclude-url-parts must not contain blanks"
        }
    }
}
