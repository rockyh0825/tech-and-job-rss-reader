package dev.rockyh.rsswatch.fetch.infrastructure

import dev.rockyh.rsswatch.fetch.domain.FeedDefinition
import dev.rockyh.rsswatch.fetch.domain.FeedType
import dev.rockyh.rsswatch.shared.contract.ItemCategory
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class FeedParserRouterTest {

    private val client = ConditionalFeedClient()
    private val router = FeedParserRouter(RomeFeedParser(client), HtmlListFeedParser(client))

    @TempDir
    lateinit var tempDir: Path

    private fun titlesOf(content: String, type: FeedType): List<String> {
        val path = tempDir.resolve("source")
        path.writeText(content)
        return router.parse(FeedDefinition("f", path.toUri().toString(), ItemCategory.AI, type)).map { it.title }
    }

    @Test
    fun parses_each_feed_with_the_parser_for_its_type() {
        val rss =
            "<rss version=\"2.0\"><channel><title>t</title><link>https://e.com</link><description>d</description>" +
                "<item><title>RSSの記事</title><link>https://e.com/1</link></item></channel></rss>"
        val html = "<li><a href=\"https://e.com/2\"><h3>HTMLの記事</h3></a><time>Dec 2, 2026</time></li>"

        assertEquals(listOf("RSSの記事"), titlesOf(rss, FeedType.RSS))
        assertEquals(listOf("HTMLの記事"), titlesOf(html, FeedType.HTML))
    }
}
