package dev.rockyh.rsswatch.notify.infrastructure

import dev.rockyh.rsswatch.notify.domain.DiscordMessageRef
import dev.rockyh.rsswatch.shared.contract.RssItem
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient

class AiDiscordWebhookClientTest {

    private val webhookUrl = "https://discord.example/webhook/ai"
    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()

    private fun client(webhookUrl: String = this.webhookUrl) =
        AiDiscordWebhookClient(builder, webhookUrl, maxRetries = 0, sleeper = {})

    private fun item(title: String = "Introducing Claude") =
        RssItem(
            guid = "g1",
            feedName = "Anthropic News",
            category = "ai",
            title = title,
            url = "https://www.anthropic.com/x",
            summary = "概要",
            publishedAt = Instant.EPOCH,
            fetchedAt = Instant.EPOCH,
            keywords = emptyList(),
        )

    @Test
    fun posts_only_the_source_title_and_link_without_a_trailing_site_link() {
        // expect は 1 回だけ: 導線の 2 通目を送ると失敗する
        server
            .expect(requestTo("$webhookUrl?wait=true"))
            .andExpect(jsonPath("$.embeds.length()").value(1))
            .andExpect(jsonPath("$.embeds[0].author.name").value("⚡ Anthropic News"))
            .andExpect(jsonPath("$.embeds[0].title").value("Introducing Claude"))
            .andExpect(jsonPath("$.embeds[0].url").value("https://www.anthropic.com/x"))
            .andExpect(jsonPath("$.embeds[0].fields").doesNotExist())
            .andExpect(jsonPath("$.embeds[0].thumbnail").doesNotExist())
            .andRespond(withSuccess("""{"id":"m1","channel_id":"c1"}""", MediaType.APPLICATION_JSON))

        val outcome = client().post(item())

        assertNull(outcome.failure)
        assertEquals(listOf("g1"), outcome.postedGuids)
        assertEquals(listOf(DiscordMessageRef("g1", "c1", "m1")), outcome.postedMessages)
        server.verify()
    }

    @Test
    fun clamps_a_title_longer_than_the_discord_limit() {
        server
            .expect(requestTo("$webhookUrl?wait=true"))
            .andExpect(jsonPath("$.embeds[0].title").value("a".repeat(255) + "…"))
            .andRespond(withSuccess())

        client().post(item(title = "a".repeat(300)))

        server.verify()
    }

    @Test
    fun returns_the_failure_instead_of_throwing() {
        server.expect(requestTo("$webhookUrl?wait=true")).andRespond(withStatus(HttpStatus.NOT_FOUND))

        val outcome = client().post(item())

        assertNotNull(outcome.failure)
        assertEquals(emptyList(), outcome.postedGuids)
    }

    @Test
    fun reports_a_failure_without_sending_when_the_webhook_url_is_blank() {
        val outcome = client(webhookUrl = "").post(item())

        assertNotNull(outcome.failure)
        server.verify()
    }
}
