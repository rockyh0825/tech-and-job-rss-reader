package dev.rockyh.rsswatch.fetch.application

import dev.rockyh.rsswatch.capabilities.KeywordExtractionPort
import dev.rockyh.rsswatch.fetch.domain.FeedConfigSource
import dev.rockyh.rsswatch.fetch.domain.FeedDefinition
import dev.rockyh.rsswatch.fetch.domain.FeedParser
import dev.rockyh.rsswatch.fetch.domain.FeedThrottledException
import dev.rockyh.rsswatch.fetch.domain.FetchBackoff
import dev.rockyh.rsswatch.fetch.domain.ItemPublisher
import dev.rockyh.rsswatch.fetch.domain.ParsedEntry
import dev.rockyh.rsswatch.shared.contract.RssItem
import java.time.Clock
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service

/**
 * フィードを巡回し、パース → キーワード抽出 → publish する(パイプラインの入口)。
 * 独自の巡回間隔を持つフィードは [fetchDue]、それ以外は [fetchAll] が担当する。応答の遅いフィードが
 * 1 つあると同じ巡回の後続が待たされるため、短い間隔で見たいフィードを別の巡回に分けている。
 * 個別フィードの失敗はログを残してスキップし、残りのフィードの巡回を継続する(要件 1.3)。
 *
 * publishedAt が [maxEntryAgeDays] 日より古いエントリは publish しない(issue #67)。
 * gihyo.jp のようにフィードへ全アーカイブ(数百件)を載せる配信元をそのまま流すと、
 * 毎サイクル同じ旧記事が Kafka・SSE へ再配信されるため、入口で足切りする。
 * publishedAt を持たないエントリは判定できないので従来どおり publish する(フェイルオープン)。
 */
@Service
class FetchFeedsUseCase(
    private val feedConfigSource: FeedConfigSource,
    private val feedParser: FeedParser,
    private val itemPublisher: ItemPublisher,
    private val keywordExtractionPort: KeywordExtractionPort,
    private val clock: Clock = Clock.systemUTC(),
    @Value("\${rss-watch.fetch.max-entry-age-days:7}") private val maxEntryAgeDays: Long = 7,
) {

    init {
        require(maxEntryAgeDays > 0) { "rss-watch.fetch.max-entry-age-days must be positive: $maxEntryAgeDays" }
    }

    private val log = LoggerFactory.getLogger(javaClass)

    /** 次回の巡回時刻(キーはフィードの URL)。再起動直後に全件巡回しても害はないため、メモリにだけ持つ。 */
    private val backoffs = ConcurrentHashMap<String, FetchBackoff>()

    /** 独自の巡回間隔を持たない全フィードを巡回する。 */
    fun fetchAll() {
        feedConfigSource.feeds().filter { it.interval == null }.forEach { feed ->
            try {
                fetchOne(feed)
            } catch (e: Exception) {
                logSkipped(feed, e)
            }
        }
    }

    /** 独自の巡回間隔を持つフィードのうち、巡回時刻が来たものだけを巡回する。 */
    fun fetchDue() {
        feedConfigSource.feeds().forEach { feed ->
            val interval = feed.interval ?: return@forEach
            val backoff = backoffs[feed.url] ?: FetchBackoff()
            if (backoff.isDue(clock.instant())) {
                backoffs[feed.url] = fetchWithBackoff(feed, interval, backoff)
            }
        }
    }

    private fun fetchWithBackoff(feed: FeedDefinition, interval: Duration, backoff: FetchBackoff): FetchBackoff =
        try {
            fetchOne(feed)
            backoff.afterSuccess(clock.instant(), interval)
        } catch (e: FeedThrottledException) {
            backoff.afterThrottled(clock.instant(), interval, e.retryAfter).also {
                log.warn("フィード「{}」の巡回間隔を延ばします(次回: {}): {}", feed.name, it.nextFetchAt, e.message)
            }
        } catch (e: Exception) {
            logSkipped(feed, e)
            backoff.afterFailure(clock.instant(), interval)
        }

    private fun logSkipped(feed: FeedDefinition, e: Exception) {
        log.warn("フィード「{}」の巡回に失敗したためスキップします: {}", feed.name, e.message, e)
    }

    private fun fetchOne(feed: FeedDefinition) {
        val cutoff = clock.instant().minus(Duration.ofDays(maxEntryAgeDays))
        val (fresh, stale) =
            feedParser.parse(feed).partition { entry ->
                entry.publishedAt == null || !entry.publishedAt.isBefore(cutoff)
            }
        if (stale.isNotEmpty()) {
            log.debug("フィード「{}」の {} 件は publishedAt が {} より古いため publish しません", feed.name, stale.size, cutoff)
        }
        fresh.forEach { entry ->
            itemPublisher.publish(toRssItem(feed, entry))
        }
    }

    private fun toRssItem(feed: FeedDefinition, entry: ParsedEntry): RssItem {
        val keywords = keywordExtractionPort.extract("${entry.title}\n${entry.summary}")
        return RssItem(
            guid = entry.guid,
            feedName = feed.name,
            category = feed.category.value,
            title = entry.title,
            url = entry.url,
            summary = entry.summary,
            publishedAt = entry.publishedAt,
            fetchedAt = clock.instant(),
            keywords = keywords.toList(),
        )
    }
}
