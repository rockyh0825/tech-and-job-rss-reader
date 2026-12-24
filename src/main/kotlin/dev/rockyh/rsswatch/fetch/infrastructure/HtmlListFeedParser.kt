package dev.rockyh.rsswatch.fetch.infrastructure

import dev.rockyh.rsswatch.fetch.domain.FeedDefinition
import dev.rockyh.rsswatch.fetch.domain.FeedParser
import dev.rockyh.rsswatch.fetch.domain.ParsedEntry
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * RSS を配信していないサイトの記事一覧ページから、記事の URL・タイトル・日付を取り出す [FeedParser] 実装。
 *
 * 「見出しを含むリンク」と「日付」を同じカードに持つものを記事とみなす。日付はリンクの外に置かれるため、
 * リンクから外側へたどり、別の記事のリンクが混ざる手前までを 1 枚のカードとして日付を探す。
 * クラス名は改修で変わりやすく、URL の形(`/news/` 等)は重要な発表ほど例外になるため、どちらにも依存しない。
 *
 * 記事が 1 件も見つからなければ例外を投げる(サイト改修で読めなくなったことを「新着なし」と区別する)。
 */
@Component
class HtmlListFeedParser(private val client: ConditionalFeedClient) : FeedParser {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun parse(feed: FeedDefinition): List<ParsedEntry> =
        client.fetch(feed.url) { response ->
            val entries = extract(Jsoup.parse(response.body, null, feed.url))
            check(entries.isNotEmpty()) { "一覧ページから記事を抽出できませんでした(サイト改修の可能性): ${feed.url}" }
            if (entries.all { it.publishedAt == null }) {
                log.warn("フィード「{}」の日付を 1 件も解釈できませんでした(表記変更の可能性)", feed.name)
            }
            entries
        }

    private fun extract(document: Document): List<ParsedEntry> =
        document
            .select(TITLE_LINK)
            .mapNotNull(::toEntry)
            .distinctBy { it.guid }

    private fun toEntry(link: Element): ParsedEntry? {
        val url = articleUrl(link)
        val title = link.selectFirst(HEADING)?.text().orEmpty()
        if (url.isEmpty() || title.isEmpty()) return null
        val date = findDate(link, url) ?: return null
        return ParsedEntry(guid = url, title = title, url = url, summary = "", publishedAt = parseDate(date))
    }

    /** ページ内の位置(`#...`)を除いた絶対 URL。guid を兼ねるため、同じ記事で揺れないようにする。 */
    private fun articleUrl(link: Element): String = link.absUrl("href").substringBefore('#')

    /** リンクを含むカードの中から日付の文字列を探す。日付がなければ null(記事ではないリンク)。 */
    private fun findDate(link: Element, url: String): String? =
        generateSequence(link) { it.parent() }
            .takeWhile { card -> card.select(TITLE_LINK).all { articleUrl(it) == url } }
            .firstNotNullOfOrNull(::dateIn)

    private fun dateIn(card: Element): String? =
        card.select("*").firstOrNull { it.normalName() == "time" || DATE_TEXT.matches(it.ownText()) }?.text()

    /** 日付しか載っていないため、UTC の 0 時として扱う。 */
    private fun parseDate(text: String): Instant? =
        DATE_FORMATS.firstNotNullOfOrNull { format ->
            runCatching { LocalDate.parse(text.trim(), format) }.getOrNull()
        }?.atStartOfDay(ZoneOffset.UTC)?.toInstant()

    companion object {
        private const val HEADING = "h1, h2, h3, h4, h5, h6"

        private const val TITLE_LINK = "a[href]:has($HEADING)"

        /** `Dec 21, 2026` / `December 21, 2026` 形式。 */
        private val DATE_TEXT = Regex("""[A-Z][a-z]+ \d{1,2}, \d{4}""")

        private val DATE_FORMATS =
            listOf("MMM d, uuuu", "MMMM d, uuuu").map { DateTimeFormatter.ofPattern(it, Locale.ENGLISH) }
    }
}
