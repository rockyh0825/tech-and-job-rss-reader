package dev.rockyh.rsswatch.fetch.infrastructure

import dev.rockyh.rsswatch.fetch.domain.FeedDefinition
import dev.rockyh.rsswatch.fetch.domain.FeedParser
import dev.rockyh.rsswatch.fetch.domain.FeedType
import dev.rockyh.rsswatch.fetch.domain.ParsedEntry
import org.springframework.context.annotation.Primary
import org.springframework.stereotype.Component

/** フィードの `type` に応じたパーサへ振り分ける [FeedParser] 実装。 */
@Component
@Primary
class FeedParserRouter(
    private val romeFeedParser: RomeFeedParser,
    private val htmlListFeedParser: HtmlListFeedParser,
) : FeedParser {

    override fun parse(feed: FeedDefinition): List<ParsedEntry> =
        when (feed.type) {
            FeedType.RSS -> romeFeedParser
            FeedType.HTML -> htmlListFeedParser
        }.parse(feed)
}
