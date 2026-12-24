package dev.rockyh.rsswatch.fetch.presentation

import dev.rockyh.rsswatch.fetch.application.FetchFeedsUseCase
import org.junit.jupiter.api.Test
import org.mockito.Mockito

class FastFetchSchedulerTest {

    @Test
    fun fetches_only_the_feeds_that_are_due() {
        val useCase = Mockito.mock(FetchFeedsUseCase::class.java)
        val scheduler = FastFetchScheduler(useCase)

        scheduler.run()

        Mockito.verify(useCase).fetchDue()
        Mockito.verifyNoMoreInteractions(useCase)
    }
}
