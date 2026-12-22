package com.example.data.bangumi

import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.example.data.models.AnimeItem
import com.example.data.models.AnimeRating
import com.example.data.models.AnimeSource
import com.example.data.repository.AnimeRepository
import com.example.network.AniCoreNetworkManager
import com.example.network.TrafficPurpose
import com.example.ui.screens.SearchTab
import com.example.ui.screens.SearchViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class AnimekoSearchRegressionTest {

    @Test
    fun liveBangumiService_searchKnownTitles() = runBlocking {
        val service = BangumiService()
        val queries = listOf("Naruto", "One Piece", "Attack on Titan", "Dandadan")
        for (q in queries) {
            val results = service.search(q)
            val ratedCount = results.count { it.ratingInfo != null }
            val withDescCount = results.count { it.description.isNotBlank() }
            println("[LIVE] BangumiService.search('$q') -> count=${results.size} rated=$ratedCount withDesc=$withDescCount first=${results.firstOrNull()?.let { "${it.id}:${it.title}:rating=${it.ratingInfo?.value}/${it.ratingInfo?.scale}(n=${it.ratingInfo?.voteCount}):descLen=${it.description.length}:cover=${it.coverUrl}" }}")
            assertTrue("Expected live Bangumi results for '$q' but got 0", results.isNotEmpty())
            assertTrue("Expected at least one rated result for '$q' with responseGroup=large", ratedCount > 0)
            assertTrue("No result should have literal 'null' description", results.none { it.description == "null" })
            assertTrue("No result should have literal 'null' title", results.none { it.title == "null" })
        }
    }

    @Test
    fun liveOkHttpWithNetworkManager_searchKnownTitles() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        val client = AniCoreNetworkManager.getInstance(ctx).getOkHttpClient(TrafficPurpose.PROVIDER)
        val req = Request.Builder()
            .url("https://api.bgm.tv/search/subject/Naruto?type=2&responseGroup=large")
            .header("User-Agent", "Animeko/4.8.0 (Android; OpenAni/Animeko)")
            .build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            println("[LIVE] NetworkManager OkHttp HTTP ${resp.code} msg=${resp.message} bodyLen=${body.length}")
            assertEquals(200, resp.code)
        }
        val service = BangumiService(clientProvider = { client })
        val results = service.search("Naruto")
        println("[LIVE] BangumiService(NetworkManager).search('Naruto') -> count=${results.size} rated=${results.count { it.ratingInfo != null }}")
        assertTrue(results.isNotEmpty())
        assertTrue(results.any { it.ratingInfo != null })
    }

    @Test
    fun metadataCompatibility_missingNullMalformedAndFallbackFields() = runBlocking {
        val json = """
            {
              "results": 8,
              "list": [
                {
                  "id": 1001,
                  "name": "No Rating Or Summary",
                  "name_cn": "",
                  "images": {"large": "http://lain.bgm.tv/pic/cover/l/a.jpg"},
                  "air_date": ""
                },
                {
                  "id": 1002,
                  "name": "Null Rating And Summary",
                  "name_cn": null,
                  "rating": null,
                  "summary": null,
                  "images": null,
                  "air_date": null
                },
                "not-an-object",
                {
                  "id": "invalid-id",
                  "name": "Bad ID Entry"
                },
                {
                  "id": 1003,
                  "name": "Malformed Rating",
                  "name_cn": "异常评分",
                  "rating": "bad-string",
                  "summary": "<b>Valid</b> summary &amp; more.",
                  "images": {"common": "https://lain.bgm.tv/pic/cover/c/b.jpg"},
                  "air_date": "2024-10-01"
                },
                {
                  "id": 1004,
                  "name": "Out Of Range Rating",
                  "name_cn": "超范围评分",
                  "rating": {"score": 99.0, "total": -5},
                  "summary": "Real description here.",
                  "images": {"large": "", "medium": "http://lain.bgm.tv/pic/cover/m/c.jpg"},
                  "air_date": "2023-01-12"
                },
                {
                  "id": 1005,
                  "name": "Complete Entry",
                  "name_cn": "完整条目",
                  "rating": {"score": 8.8, "total": 12345},
                  "summary": "Full synopsis.",
                  "images": {"large": "https://lain.bgm.tv/pic/cover/l/d.jpg"},
                  "air_date": "2022-04-02"
                },
                {
                  "id": 1006,
                  "name": "Source: Animeko Special",
                  "name_cn": "",
                  "summary": "N/A",
                  "images": {"large": "https://lain.bgm.tv/pic/cover/l/e.jpg"}
                }
              ]
            }
        """.trimIndent()

        var requestedUrl = ""
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                requestedUrl = chain.request().url.toString()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(json.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()

        val service = BangumiService(clientProvider = { client })
        val results = service.search("Compatibility")
        println("[UNIT] metadataCompatibility count=${results.size} url=$requestedUrl")
        assertTrue("Expected responseGroup=large in URL: $requestedUrl", requestedUrl.contains("responseGroup=large"))
        assertEquals(6, results.size)
        // 1001: missing optional rating/summary
        assertEquals("1001", results[0].id)
        assertNull(results[0].ratingInfo)
        assertEquals("", results[0].description)
        assertEquals("https://lain.bgm.tv/pic/cover/l/a.jpg", results[0].coverUrl)
        // 1002: explicit JSON null values must not become literal "null"
        assertEquals("1002", results[1].id)
        assertEquals("Null Rating And Summary", results[1].title)
        assertNull(results[1].ratingInfo)
        assertEquals("", results[1].description)
        assertEquals("", results[1].coverUrl)
        assertEquals("", results[1].year)
        // 1003: malformed rating + fallback to common image
        assertEquals("1003", results[2].id)
        assertNull(results[2].ratingInfo)
        assertEquals("Valid summary & more.", results[2].description)
        assertEquals("https://lain.bgm.tv/pic/cover/c/b.jpg", results[2].coverUrl)
        // 1004: out-of-range rating + fallback past blank large to medium (https-upgraded)
        assertEquals("1004", results[3].id)
        assertNull(results[3].ratingInfo)
        assertEquals("https://lain.bgm.tv/pic/cover/m/c.jpg", results[3].coverUrl)
        // 1005: complete entry
        assertEquals("1005", results[4].id)
        assertEquals(8.8, results[4].ratingInfo!!.value, 0.001)
        assertEquals(12345, results[4].ratingInfo!!.voteCount)
        assertEquals("Full synopsis.", results[4].description)
        // 1006: title preserved
        assertEquals("1006", results[5].id)
        assertEquals("Source: Animeko Special", results[5].title)
    }

    @Test
    fun search_propagatesHttpErrorAndClosesResponseBody() = runBlocking {
        val bodyClosed = AtomicBoolean(false)
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val raw = """{"results":0,"list":[]}""".toByteArray()
                val trackedStream = object : ByteArrayInputStream(raw) {
                    override fun close() {
                        bodyClosed.set(true)
                        super.close()
                    }
                }
                val body = object : okhttp3.ResponseBody() {
                    override fun contentType() = "application/json".toMediaType()
                    override fun contentLength() = raw.size.toLong()
                    override fun source() = okio.Buffer().apply { readFrom(trackedStream) }.also {
                        // wrap close via trackedStream in ResponseBody.close()
                    }
                    override fun close() {
                        bodyClosed.set(true)
                        trackedStream.close()
                    }
                }
                val code = if (chain.request().url.toString().contains("ErrorQuery")) 503 else 200
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code == 503) "Service Unavailable" else "OK")
                    .body(body)
                    .build()
            })
            .build()

        val service = BangumiService(clientProvider = { client })

        // HTTP 503 must throw IOException rather than silently returning emptyList()
        bodyClosed.set(false)
        try {
            service.search("ErrorQuery")
            fail("Expected IOException for HTTP 503")
        } catch (e: IOException) {
            assertTrue("Expected HTTP 503 in message, got: ${e.message}", e.message?.contains("503") == true)
        }
        assertTrue("Response body must be closed on HTTP error", bodyClosed.get())

        // HTTP 200 with empty list returns emptyList() and closes body
        bodyClosed.set(false)
        val empty = service.search("EmptyQuery")
        assertTrue(empty.isEmpty())
        assertTrue("Response body must be closed on HTTP 200", bodyClosed.get())
    }

    @Test
    fun search_emptyObjectReturnsEmptyList() = runBlocking {
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("{}".toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()
        val service = BangumiService(clientProvider = { client })
        assertTrue(service.search("Anything").isEmpty())
    }

    @Test
    fun searchViewModel_animekoTabDeliversResultsAndSurfacesErrors() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val sample = listOf(
                AnimeItem(id = "403745", title = "Naruto", coverUrl = "https://lain.bgm.tv/pic/cover/l/1.jpg", source = AnimeSource.ANIMEKO),
                AnimeItem(id = "20", title = "Naruto 2", coverUrl = "https://lain.bgm.tv/pic/cover/l/2.jpg", source = AnimeSource.ANIMEKO)
            )
            var shouldFail = false
            val repo = object : AnimeRepository(context = null) {
                override suspend fun searchAnimeko(query: String): List<AnimeItem> {
                    if (shouldFail) throw IOException("Animeko (Bangumi) search failed with HTTP 429")
                    return sample
                }
                override suspend fun searchMiruro(query: String): List<AnimeItem> = listOf(
                    AnimeItem(id = "m-1", title = "Naruto (Miruro)", coverUrl = "https://example.com/m.jpg", source = AnimeSource.MIRURO)
                )
            }
            val vm = SearchViewModel(repo, SavedStateHandle())
            vm.onTabSelected(SearchTab.ANIMEKO)
            vm.performSearch("Naruto")
            advanceUntilIdle()
            assertEquals(2, vm.uiState.value.results.size)
            assertEquals(SearchTab.ANIMEKO, vm.uiState.value.executedTab)
            assertNull(vm.uiState.value.errorMessage)

            // On ANIMEKO tab, HTTP error surfaces cleanly instead of misleading empty state
            shouldFail = true
            vm.performSearch("Naruto")
            advanceUntilIdle()
            assertTrue(vm.uiState.value.results.isEmpty())
            assertNotNull(vm.uiState.value.errorMessage)
            assertTrue(vm.uiState.value.errorMessage!!.contains("429"))

            // On BOTH tab, Miruro results stay intact with an Animeko warning
            vm.onTabSelected(SearchTab.BOTH)
            vm.performSearch("Naruto")
            advanceUntilIdle()
            assertEquals(1, vm.uiState.value.results.size)
            assertEquals(AnimeSource.MIRURO, vm.uiState.value.results.first().source)
            assertNull(vm.uiState.value.errorMessage)
            assertNotNull(vm.uiState.value.providerWarning)
            assertTrue(vm.uiState.value.providerWarning!!.contains("Animeko"))
        } finally {
            Dispatchers.resetMain()
        }
    }
}
