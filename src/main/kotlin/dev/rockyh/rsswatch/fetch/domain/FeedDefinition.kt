package dev.rockyh.rsswatch.fetch.domain

import dev.rockyh.rsswatch.shared.contract.ItemCategory
import java.time.Duration

/** 収集対象フィードの定義(feeds.toml の 1 エントリ)。 */
data class FeedDefinition(
    val name: String,
    val url: String,
    val category: ItemCategory,
    val type: FeedType = FeedType.RSS,
    /** フィード独自の巡回間隔。null なら全フィード共通の巡回(既定 15 分)に乗る。 */
    val interval: Duration? = null,
)

/** 情報源の形式。どの [FeedParser] で読むかを決める。 */
enum class FeedType(val value: String) {
    /** RSS / Atom フィード。 */
    RSS("rss"),

    /** フィードを配信していないサイトの、記事一覧ページ。 */
    HTML("html"),
    ;

    companion object {
        fun from(value: String): FeedType =
            entries.firstOrNull { it.value == value }
                ?: throw IllegalArgumentException(
                    "invalid type: \"$value\" (must be one of ${entries.map { it.value }})",
                )
    }
}
