package dev.rockyh.rsswatch.fetch.infrastructure

import dev.rockyh.rsswatch.fetch.domain.FeedDefinition
import dev.rockyh.rsswatch.fetch.domain.FeedType
import dev.rockyh.rsswatch.fetch.domain.ParsedEntry
import dev.rockyh.rsswatch.shared.contract.ItemCategory
import java.nio.file.Path
import java.time.Instant
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class HtmlListFeedParserTest {

    private val parser = HtmlListFeedParser(ConditionalFeedClient())

    @TempDir
    lateinit var tempDir: Path

    private fun parseBody(body: String): List<ParsedEntry> {
        val path = tempDir.resolve("list.html")
        path.writeText("<html><head><base href=\"https://www.example.com/news\"></head><body>$body</body></html>")
        return parse(path)
    }

    private fun parse(path: Path): List<ParsedEntry> =
        parser.parse(FeedDefinition("一覧", path.toUri().toString(), ItemCategory.AI, FeedType.HTML))

    /** 2026-12-24 に取得した https://www.anthropic.com/news(不要な属性・スクリプトを除き、一覧の行を間引いたもの)。 */
    private fun parseAnthropicNews(): List<ParsedEntry> {
        val html = javaClass.getResource("/fetch/anthropic-news.html")!!.readText()
        val path = tempDir.resolve("anthropic.html")
        path.writeText(html.replace("<head>", "<head><base href=\"https://www.anthropic.com/news\">"))
        return parse(path)
    }

    @Test
    fun extracts_url_title_and_date_from_the_real_page() {
        val entry = parseAnthropicNews().single { it.url == "https://www.anthropic.com/news/piloting-a-speed-limit" }

        assertEquals("Piloting a speed limit on AI self-improvement", entry.title)
        assertEquals(entry.url, entry.guid)
        assertEquals(Instant.parse("2026-12-21T00:00:00Z"), entry.publishedAt)
    }

    @Test
    fun finds_announcements_whose_url_is_not_under_news() {
        val byUrl = parseAnthropicNews().associateBy { it.url }

        assertEquals(
            "Introducing Claude Opus 5.6 and Claude Sonnet 5.6",
            byUrl["https://www.anthropic.com/claude-opus-5-6-and-sonnet-5-6"]?.title,
        )
        assertEquals("Introducing Claude Conjectures", byUrl["https://www.anthropic.com/conjectures"]?.title)
    }

    @Test
    fun lists_each_article_once_and_nothing_but_articles() {
        val urls = parseAnthropicNews().map { it.url.removePrefix("https://www.anthropic.com") }

        assertEquals(
            setOf(
                "/claude-opus-5-6-and-sonnet-5-6",
                "/conjectures",
                "/news/joint-statement-cryptography",
                "/research/aligning-claude",
                "/news/updating-claudes-constitution",
                "/features/ebola-response",
                "/institute/econ-scenarios",
                "/features/making-of-claude-code",
                "/features/project-deal",
                "/features/claude-on-mars",
                "/news/piloting-a-speed-limit",
                "/news/expanding-safeguards-ai-research",
            ),
            urls.toSet(),
        )
        assertEquals(urls.toSet().size, urls.size)
    }

    @Test
    fun does_not_borrow_the_date_of_a_neighbouring_article() {
        val entries =
            parseBody(
                """
                <ul>
                  <li><a href="/about"><h3>会社案内</h3></a></li>
                  <li><a href="/a"><h3>記事A</h3></a><time>Dec 21, 2026</time></li>
                </ul>
                """,
            )

        assertEquals(listOf("記事A"), entries.map { it.title })
    }

    @Test
    fun reads_dates_written_with_full_or_abbreviated_month_names_outside_time_elements() {
        val entries =
            parseBody(
                """
                <li><a href="/a"><h3>A</h3></a><div>December 1, 2026</div></li>
                <li><a href="/b"><h3>B</h3></a><div>Dec 2, 2026</div></li>
                """,
            )

        assertEquals(
            listOf(Instant.parse("2026-12-01T00:00:00Z"), Instant.parse("2026-12-02T00:00:00Z")),
            entries.map { it.publishedAt },
        )
    }

    @Test
    fun keeps_an_article_with_an_unreadable_date_without_published_at() {
        val entries = parseBody("""<li><a href="/a"><h3>A</h3></a><time>3 days ago</time></li>""")

        assertNull(entries.single().publishedAt)
    }

    @Test
    fun strips_the_fragment_so_the_same_article_keeps_one_guid() {
        val entries =
            parseBody(
                """
                <li><a href="/a#top"><h3>A</h3></a><a href="/a"><h3>A</h3></a><time>Dec 2, 2026</time></li>
                """,
            )

        assertEquals(listOf("https://www.example.com/a"), entries.map { it.guid })
    }

    @Test
    fun fails_when_no_article_is_found() {
        // 「新着なし」ではなく、サイト改修で一覧を読めなくなったものとして扱う
        val error = assertFailsWith<IllegalStateException> { parseBody("<h1>News</h1><a href=\"/x\">x</a>") }

        assertTrue("一覧" in error.message.orEmpty())
    }
}
