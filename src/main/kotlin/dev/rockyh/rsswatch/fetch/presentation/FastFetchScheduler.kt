package dev.rockyh.rsswatch.fetch.presentation

import dev.rockyh.rsswatch.fetch.application.FetchFeedsUseCase
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * 独自の巡回間隔(feeds.toml の `interval-minutes`)を持つフィードの巡回を起動する入力アダプタ。
 * 短い周期で起動し、間隔が来たフィードだけを巡回する。[FetchScheduler] とは別スレッドで動く。
 */
@Component
class FastFetchScheduler(
    private val fetchFeedsUseCase: FetchFeedsUseCase,
) {

    @Scheduled(
        initialDelayString = "\${rss-watch.fetch.initial-delay-ms:10000}",
        fixedDelayString = "\${rss-watch.fetch.due-check-interval-ms:60000}",
    )
    fun run() {
        fetchFeedsUseCase.fetchDue()
    }
}
