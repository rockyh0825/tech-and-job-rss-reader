package dev.rockyh.rsswatch.live.application

/** 最近見た guid を [limit] 件まで覚える。超えたら、最後に見たのが最も古いものから忘れる。 */
class RecentGuids(private val limit: Int) {

    private val guids =
        object : LinkedHashMap<String, Unit>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<String, Unit>): Boolean = size > limit
        }

    /** [guid] を覚え、初めて見たものなら true を返す。 */
    @Synchronized
    fun addIfNew(guid: String): Boolean = guids.put(guid, Unit) == null
}
