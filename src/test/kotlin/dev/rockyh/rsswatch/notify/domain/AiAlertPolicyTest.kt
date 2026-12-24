package dev.rockyh.rsswatch.notify.domain

import dev.rockyh.rsswatch.shared.contract.RssItem
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

class AiAlertPolicyTest {

    private val now = Instant.parse("2026-12-23T00:00:00Z")
    private val policy =
        AiAlertPolicy(
            keywords = listOf("GPT", "Gemini", "Claude", "Introducing"),
            excludeUrlParts = listOf("/customer-stories/"),
            maxAge = Duration.ofHours(48),
        )

    private fun item(
        title: String = "Introducing Claude",
        url: String = "https://example.com/a",
        category: String = "ai",
        publishedAt: Instant? = now.minus(Duration.ofHours(1)),
    ) = RssItem(
        guid = url,
        feedName = "feed",
        category = category,
        title = title,
        url = url,
        summary = "",
        publishedAt = publishedAt,
        fetchedAt = now,
        keywords = emptyList(),
    )

    /** design.md 設計判断 1 の表(実際の記事への当てはめ)。 */
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "Introducing GPT‑6.2 Cyber and cyber-critical models in Daybreak | https://openai.com/index/introducing-gpt-6-2-cyber | true",
            "Pushing the frontier of natural conversations with Gemini Live 1 and Gemini Live Duplex 1 | https://deepmind.google/blog/x/ | true",
            "Introducing Claude Opus 5.6 and Claude Sonnet 5.6 | https://www.anthropic.com/claude-opus-5-6-and-sonnet-5-6 | true",
            "Introducing OpenAI Voyager | https://openai.com/index/voyager | true",
            "Hebbia gets the right answer in 40% fewer steps with GPT-6.3 | https://openai.com/business/customer-stories/hebbia | false",
            "How we built Intelligent UI in ChatGPT | https://openai.com/index/how-we-built-intelligent-ui | false",
            "Meet Skydive | https://openai.com/index/meet-skydive | false",
        ],
    )
    fun decides_on_real_articles_as_designed(title: String, url: String, expected: Boolean) {
        assertEquals(expected, policy.shouldAlert(item(title = title, url = url), now))
    }

    @ParameterizedTest
    @ValueSource(strings = ["GPT", "GPT-6.3", "新しいGPTを発表", "(Gemini)", "claude for work"])
    fun matches_keywords_at_word_boundaries_ignoring_case(title: String) {
        assertTrue(policy.shouldAlert(item(title = title), now))
    }

    @ParameterizedTest
    @ValueSource(strings = ["ChatGPT", "GPTs", "Geminids", "Claudette", ""])
    fun does_not_match_inside_other_words(title: String) {
        assertFalse(policy.shouldAlert(item(title = title), now))
    }

    @ParameterizedTest
    @ValueSource(strings = ["tech", "jobs", "cncf"])
    fun ignores_other_categories(category: String) {
        assertFalse(policy.shouldAlert(item(category = category), now))
    }

    @Test
    fun alerts_up_to_exactly_the_maximum_age() {
        val limit = now.minus(Duration.ofHours(48))

        assertTrue(policy.shouldAlert(item(publishedAt = limit), now))
        assertFalse(policy.shouldAlert(item(publishedAt = limit.minusMillis(1)), now))
    }

    @Test
    fun does_not_alert_when_the_publication_time_is_unknown() {
        assertFalse(policy.shouldAlert(item(publishedAt = null), now))
    }

    @Test
    fun alerts_an_article_dated_slightly_in_the_future() {
        // 日付しか持たない情報源では、時差で未来の日付になることがある
        assertTrue(policy.shouldAlert(item(publishedAt = now.plus(Duration.ofHours(9))), now))
    }

    @Test
    fun alerts_nothing_without_keywords() {
        val noKeywords = AiAlertPolicy(emptyList(), emptyList(), Duration.ofHours(48))

        assertFalse(noKeywords.shouldAlert(item(), now))
    }
}
