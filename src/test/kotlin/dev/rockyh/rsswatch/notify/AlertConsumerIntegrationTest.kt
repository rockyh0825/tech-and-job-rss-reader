package dev.rockyh.rsswatch.notify

import com.sun.net.httpserver.HttpServer
import dev.rockyh.rsswatch.shared.contract.RssItem
import dev.rockyh.rsswatch.testing.PostgresTestConfiguration
import java.net.InetSocketAddress
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.kafka.config.KafkaListenerEndpointRegistry
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.kafka.test.context.EmbeddedKafka
import org.springframework.kafka.test.utils.ContainerTestUtils
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource

/** Kafka に流れた AI 記事が Discord(ローカルの偽サーバー)へ即通知されることを、実際の配線で検証する。 */
@SpringBootTest(properties = ["rss-watch.fetch.initial-delay-ms=3600000", "rss-watch.notify.discord.max-retries=0"])
@EmbeddedKafka(
    partitions = 1,
    topics = ["rss.items"],
    bootstrapServersProperty = "spring.kafka.bootstrap-servers",
)
@Import(PostgresTestConfiguration::class)
class AlertConsumerIntegrationTest {

    @Autowired
    lateinit var kafkaTemplate: KafkaTemplate<String, String>

    @Autowired
    lateinit var listenerRegistry: KafkaListenerEndpointRegistry

    @BeforeEach
    fun prepare() {
        posts.clear()
        failuresLeft.set(0)
        // auto-offset-reset=latest のため、パーティション割り当て前に publish すると取りこぼす
        ContainerTestUtils.waitForAssignment(listenerRegistry.getListenerContainer("alert")!!, 1)
    }

    private fun publish(guid: String, title: String = "Introducing $guid", category: String = "ai") {
        val now = Instant.now()
        val item = RssItem(guid, "OpenAI News", category, title, "https://example.com/$guid", "", now, now, emptyList())
        kafkaTemplate.send("rss.items", item.feedName, item.toJson()).get()
    }

    private fun postsOf(guid: String): Int = posts.count { "https://example.com/$guid\"" in it }

    private fun await(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline && !condition()) Thread.sleep(100)
        assertTrue(condition(), "condition not met; posts=$posts")
    }

    @Test
    fun posts_once_even_when_the_same_item_is_delivered_twice() {
        publish("alert-dup")
        publish("alert-dup")
        // 1 パーティションなので、後続が届いた時点で前の 2 件は処理済み
        publish("alert-dup-marker")

        await { postsOf("alert-dup-marker") == 1 }
        assertEquals(1, postsOf("alert-dup"))
    }

    @Test
    fun posts_on_redelivery_after_a_failed_post() {
        failuresLeft.set(1)
        publish("alert-retry")
        await { postsOf("alert-retry") == 1 }

        publish("alert-retry")
        await { postsOf("alert-retry") == 2 }

        publish("alert-retry")
        publish("alert-retry-marker")
        await { postsOf("alert-retry-marker") == 1 }
        assertEquals(2, postsOf("alert-retry"))
    }

    @Test
    fun ignores_unrelated_and_malformed_messages() {
        publish("alert-tech", category = "tech")
        kafkaTemplate.send("rss.items", "x", "not json").get()
        publish("alert-ignore-marker")

        await { postsOf("alert-ignore-marker") == 1 }
        assertEquals(0, postsOf("alert-tech"))
    }

    companion object {
        private val posts = CopyOnWriteArrayList<String>()
        private val failuresLeft = AtomicInteger()

        private val discord: HttpServer =
            HttpServer.create(InetSocketAddress("localhost", 0), 0).apply {
                createContext("/webhook") { exchange ->
                    posts += exchange.requestBody.readAllBytes().decodeToString()
                    val failing = failuresLeft.getAndUpdate { maxOf(0, it - 1) } > 0
                    exchange.sendResponseHeaders(if (failing) 500 else 204, -1)
                    exchange.close()
                }
                start()
            }

        @JvmStatic
        @DynamicPropertySource
        fun webhookUrl(registry: DynamicPropertyRegistry) {
            registry.add("rss-watch.notify.ai.discord-webhook-url") { "http://localhost:${discord.address.port}/webhook" }
        }

        @JvmStatic
        @AfterAll
        fun stopDiscord() = discord.stop(0)
    }
}
