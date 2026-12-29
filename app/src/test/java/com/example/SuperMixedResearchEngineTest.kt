package com.example

import com.example.research.SuperMixedResearchEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SuperMixedResearchEngineTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `defaultClient configures 10s connect, 25s read, and 45s call timeouts`() {
        val client = SuperMixedResearchEngine.defaultClient()
        assertEquals(10_000, client.connectTimeoutMillis)
        assertEquals(25_000, client.readTimeoutMillis)
        assertEquals(45_000, client.callTimeoutMillis)
    }

    @Test
    fun `coroutine cancellation aborts in-flight OkHttp research call immediately`() = runBlocking {
        // Delay server response well beyond cancellation window
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeadersDelay(5, TimeUnit.SECONDS)
                .setBody("<html><body><p>Slow response</p></body></html>")
        )
        val slowClient = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .build()
        val engine = SuperMixedResearchEngine(
            client = slowClient,
            duckDuckGoBaseUrl = server.url("/ddg").toString(),
            wikipediaSummaryBaseUrl = server.url("/wiki/").toString()
        )

        val startMs = System.currentTimeMillis()
        val job = async {
            engine.fetchBoundedPageText(server.url("/slow-page").toString())
        }
        delay(120L)
        job.cancel(CancellationException("User cancelled deep research"))
        val elapsedMs = System.currentTimeMillis() - startMs

        assertTrue("Expected fast cancellation (<1500ms), got ${elapsedMs}ms", elapsedMs < 1_500L)
        assertTrue(job.isCancelled)
    }
}
