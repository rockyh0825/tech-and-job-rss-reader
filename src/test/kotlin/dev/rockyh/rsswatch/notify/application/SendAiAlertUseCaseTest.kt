package dev.rockyh.rsswatch.notify.application

import dev.rockyh.rsswatch.notify.domain.AiAlertPublisher
import dev.rockyh.rsswatch.notify.domain.DigestMessageStore
import dev.rockyh.rsswatch.notify.domain.DiscordMessageRef
import dev.rockyh.rsswatch.notify.domain.PostOutcome
import dev.rockyh.rsswatch.notify.domain.PostedGuidStore
import dev.rockyh.rsswatch.shared.contract.RssItem
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class SendAiAlertUseCaseTest {

    private val now = Instant.parse("2026-12-23T00:00:00Z")

    private class FakePublisher(var failure: Throwable? = null) : AiAlertPublisher {
        val posted = mutableListOf<String>()
        var attempts = 0

        override fun post(item: RssItem): PostOutcome {
            attempts++
            failure?.let { return PostOutcome(emptyList(), it) }
            posted += item.guid
            return PostOutcome(listOf(item.guid), null, listOf(DiscordMessageRef(item.guid, "ch", "msg-${item.guid}")))
        }
    }

    private class FakePostedGuids(initial: Set<String> = emptySet()) : PostedGuidStore {
        val guids = initial.toMutableSet()
        var queries = 0
        var writeError: RuntimeException? = null

        override fun postedGuids(since: Instant): Set<String> {
            queries++
            return guids.toSet()
        }

        override fun markPosted(guids: List<String>) {
            writeError?.let { throw it }
            this.guids += guids
        }
    }

    private class FakeMessages(private val error: RuntimeException? = null) : DigestMessageStore {
        val recorded = mutableListOf<DiscordMessageRef>()

        override fun record(messages: List<DiscordMessageRef>) {
            error?.let { throw it }
            recorded += messages
        }

        override fun messagesSince(since: Instant): List<DiscordMessageRef> = recorded
    }

    private val publisher = FakePublisher()
    private val postedGuids = FakePostedGuids()
    private val messages = FakeMessages()

    private fun useCase(
        postedGuids: FakePostedGuids = this.postedGuids,
        messages: FakeMessages = this.messages,
        properties: AiAlertProperties = AiAlertProperties(),
    ) = SendAiAlertUseCase(properties, publisher, postedGuids, messages, Clock.fixed(now, ZoneOffset.UTC))

    private fun item(guid: String = "g1", title: String = "Introducing Claude") =
        RssItem(guid, "Anthropic News", "ai", title, "https://example.com/$guid", "", now, now, emptyList())

    @Test
    fun posts_a_matching_item_and_records_it() {
        useCase().handle(item())

        assertEquals(listOf("g1"), publisher.posted)
        assertEquals(setOf("g1"), postedGuids.guids)
        assertEquals(listOf(DiscordMessageRef("g1", "ch", "msg-g1")), messages.recorded)
    }

    @Test
    fun posts_the_same_item_only_once() {
        val useCase = useCase()

        repeat(3) { useCase.handle(item()) }

        assertEquals(listOf("g1"), publisher.posted)
    }

    @Test
    fun does_not_post_an_item_already_posted_before_a_restart() {
        useCase(postedGuids = FakePostedGuids(setOf("g1"))).handle(item())

        assertEquals(0, publisher.attempts)
    }

    @Test
    fun skips_the_database_for_items_that_do_not_match_the_rule() {
        useCase().handle(item(title = "Meet Skydive"))

        assertEquals(0, publisher.attempts)
        assertEquals(0, postedGuids.queries)
    }

    @Test
    fun retries_on_the_next_delivery_when_posting_fails() {
        val useCase = useCase()
        publisher.failure = RuntimeException("discord down")
        useCase.handle(item())
        assertEquals(emptySet(), postedGuids.guids)

        publisher.failure = null
        useCase.handle(item())

        assertEquals(listOf("g1"), publisher.posted)
        assertEquals(setOf("g1"), postedGuids.guids)
    }

    @Test
    fun does_not_post_again_when_only_recording_the_post_failed() {
        val useCase = useCase()
        postedGuids.writeError = RuntimeException("db write error")
        useCase.handle(item())
        useCase.handle(item())
        assertEquals(listOf("g1"), publisher.posted)

        // DB が復旧したら、投稿はせずに記録だけを済ませる
        postedGuids.writeError = null
        useCase.handle(item())

        assertEquals(listOf("g1"), publisher.posted)
        assertEquals(setOf("g1"), postedGuids.guids)
    }

    @Test
    fun marks_the_item_as_posted_even_when_recording_the_message_fails() {
        useCase(messages = FakeMessages(RuntimeException("db error"))).handle(item())

        assertEquals(setOf("g1"), postedGuids.guids)
    }

    @Test
    fun applies_the_configured_rule() {
        val properties =
            AiAlertProperties(alertKeywords = listOf("Skydive"), excludeUrlParts = listOf("/g2"), maxAgeHours = 1)
        val useCase = useCase(properties = properties)

        useCase.handle(item("g1", "Meet Skydive"))
        useCase.handle(item("g2", "Meet Skydive"))
        useCase.handle(item("g3", "Introducing Claude"))
        useCase.handle(item("g4", "Meet Skydive").copy(publishedAt = now.minusSeconds(3601)))

        assertEquals(listOf("g1"), publisher.posted)
    }

    @Test
    fun rejects_a_non_positive_max_age() {
        assertFailsWith<IllegalArgumentException> { AiAlertProperties(maxAgeHours = 0) }
    }
}
