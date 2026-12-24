package dev.rockyh.rsswatch.fetch.infrastructure

import com.rometools.rome.io.SyndFeedInput
import com.rometools.rome.io.XmlReader
import dev.rockyh.rsswatch.fetch.domain.FeedDefinition
import dev.rockyh.rsswatch.fetch.domain.FeedParser
import dev.rockyh.rsswatch.fetch.domain.ParsedEntry
import org.springframework.stereotype.Component

/** Rome で RSS/Atom フィードをパースする [FeedParser] 実装。取得は [ConditionalFeedClient] に任せる。 */
@Component
class RomeFeedParser(private val client: ConditionalFeedClient) : FeedParser {

    override fun parse(feed: FeedDefinition): List<ParsedEntry> =
        client.fetch(feed.url) { response ->
            val syndFeed = XmlReader(response.body, response.contentType, true).use { SyndFeedInput().build(it) }
            syndFeed.entries.map { entry ->
                ParsedEntry(
                    guid = entry.uri ?: entry.link.orEmpty(),
                    title = entry.title.orEmpty(),
                    url = entry.link.orEmpty(),
                    summary = entry.description?.value.orEmpty(),
                    publishedAt = entry.publishedDate?.toInstant(),
                )
            }
        }
}
