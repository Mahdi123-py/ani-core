package com.example.data.metadata

import com.example.data.anicli.AniCliService
import com.example.data.anicli.AnimeDescriptionSanitizer
import com.example.data.anicli.MiruroProvider
import com.example.data.bangumi.BangumiService
import com.example.data.models.AnimeItem
import com.example.data.models.AnimeRating
import com.example.data.models.AnimeSource
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class UnifiedMetadataTest {

    @Test
    fun animeRating_preservesOriginalScaleAndFormatsAttributionAndVotes() {
        val bangumi = AnimeRating.fromScore(
            rawValue = 8.7,
            scale = 10,
            source = "Bangumi",
            voteCount = 12_400,
            isExternal = false
        )!!
        assertEquals("8.7/10", bangumi.formatCompact())
        assertEquals("8.7/10 · Bangumi (12.4K votes)", bangumi.formatDetailed())
        assertEquals(8.7, bangumi.normalizedOutOfTen, 0.001)

        val anilist = AnimeRating.fromScore(
            rawValue = 86.0,
            scale = 100,
            source = "AniList",
            voteCount = null,
            isExternal = true
        )!!
        assertEquals("86/100", anilist.formatCompact())
        assertEquals("86/100 · AniList", anilist.formatDetailed())
        assertEquals(8.6, anilist.normalizedOutOfTen, 0.001)

        assertNull(AnimeRating.fromScore(0.0, 10, "Test"))
        assertNull(AnimeRating.fromScore(-2.0, 10, "Test"))
        assertNull(AnimeRating.fromScore(11.0, 10, "Test"))
        assertNull(AnimeRating.fromScore(Double.NaN, 10, "Test"))
    }

    @Test
    fun animeItem_effectiveRating_supportsLegacyDoubleAndHidesMissing() {
        val legacy = AnimeItem(
            id = "legacy-1",
            title = "Legacy Show",
            coverUrl = "https://example.com/p.jpg",
            rating = 8.4,
            source = AnimeSource.ANIMEKO
        )
        val eff = legacy.effectiveRating
        assertNotNull(eff)
        assertEquals("8.4/10", eff!!.formatCompact())
        assertEquals("Animeko", eff.source)
        assertFalse(eff.isExternal)

        val missing = AnimeItem(
            id = "missing-1",
            title = "Unrated Show",
            coverUrl = "",
            rating = 0.0,
            ratingInfo = null,
            source = AnimeSource.HIANIME
        )
        assertNull(missing.effectiveRating)
    }

    @Test
    fun mergeMetadataFrom_neverOverwritesValidDirectProviderFields() {
        val providerItem = AnimeItem(
            id = "123",
            title = "Original",
            coverUrl = "https://example.com/cover.jpg",
            rating = 8.5,
            ratingInfo = AnimeRating(8.5, 10, "Bangumi", voteCount = 500, isExternal = false),
            description = "Direct provider synopsis.",
            source = AnimeSource.ANIMEKO
        )
        val externalItem = AnimeItem(
            id = "123",
            title = "External",
            coverUrl = "https://other.example/cover.jpg",
            rating = 9.0,
            ratingInfo = AnimeRating(90.0, 100, "AniList", isExternal = true),
            description = "External synopsis.",
            source = AnimeSource.ANIMEKO
        )

        val merged = providerItem.mergeMetadataFrom(externalItem, AnimeDescriptionSanitizer::clean)
        assertEquals("8.5/10", merged.effectiveRating?.formatCompact())
        assertEquals("Bangumi", merged.effectiveRating?.source)
        assertEquals(500, merged.effectiveRating?.voteCount)
        assertEquals("Direct provider synopsis.", merged.description)
    }

    @Test
    fun bangumiService_extractsScoreVoteCountAndScaleTen() {
        val service = BangumiService()
        val json = JSONObject(
            """
            {
              "rating": {
                "score": 8.9,
                "total": 45210
              }
            }
            """.trimIndent()
        )
        val rating = service.extractBangumiRating(json)
        assertNotNull(rating)
        assertEquals(8.9, rating!!.value, 0.001)
        assertEquals(10, rating.scale)
        assertEquals("Bangumi", rating.source)
        assertEquals(45210, rating.voteCount)
        assertFalse(rating.isExternal)

        val zeroJson = JSONObject("""{"rating":{"score":0.0,"total":0}}""")
        assertNull(service.extractBangumiRating(zeroJson))
    }

    @Test
    fun miruroProvider_preservesHundredScaleAndTenScaleAndExtractsWatchPageRating() {
        val provider = MiruroProvider(baseUrl = "https://www.miruro.cx")
        val searchPayload = """
            items:[
              {
                id:"naruto-123",
                anilistId:20,
                malId:20,
                title:{english:"Naruto",romaji:"Naruto",native:"ナルト"},
                averageScore:82,
                seasonYear:2002,
                episodes:220,
                description:"<b>Moments prior</b> to Naruto Uzumaki's birth."
              },
              {
                id:"score-ten-show",
                anilistId:99,
                malId:99,
                title:{english:"Score Ten Show"},
                score:8.7,
                year:2024
              },
              {
                id:"no-rating-show",
                anilistId:100,
                malId:100,
                title:{english:"No Rating Show"},
                year:2025
              }
            ]
        """.trimIndent()

        val outcome = provider.parseSearchResponseDetailed(searchPayload, "text/html")
        assertEquals(3, outcome.items.size)

        val naruto = outcome.items[0]
        assertEquals(82.0, naruto.ratingInfo!!.value, 0.001)
        assertEquals(100, naruto.ratingInfo!!.scale)
        assertEquals("82/100", naruto.effectiveRating!!.formatCompact())
        assertEquals(8.2, naruto.rating, 0.001)
        assertEquals("Miruro", naruto.ratingInfo!!.source)
        assertNull(naruto.ratingInfo!!.voteCount)
        assertEquals("Moments prior to Naruto Uzumaki's birth.", naruto.description)

        val tenScale = outcome.items[1]
        assertEquals(8.7, tenScale.ratingInfo!!.value, 0.001)
        assertEquals(10, tenScale.ratingInfo!!.scale)
        assertEquals("8.7/10", tenScale.effectiveRating!!.formatCompact())

        val noRating = outcome.items[2]
        assertNull(noRating.ratingInfo)
        assertNull(noRating.effectiveRating)
        assertEquals(0.0, noRating.rating, 0.001)

        val watchHtml = """
            <html>
              <head><meta property="og:description" content="A long-awaited journey through the northern lands begins today." /></head>
              <body><script>window.__DATA__ = {averageScore:89, seasonYear:2023};</script></body>
            </html>
        """.trimIndent()
        val detailItem = provider.parseSubjectDetailsFromHtml(watchHtml, "154587:frieren:52991", 28)
        assertEquals("89/100", detailItem.effectiveRating?.formatCompact())
        assertEquals("2023", detailItem.year)
        assertTrue(detailItem.description.contains("northern lands"))
    }

    @Test
    fun hiAnimeService_doesNotFabricateRatingsAndParsesRealScoreOnly() {
        val searchHtml = """
            <div class="flw-item">
              <div class="film-poster">
                <div class="tick-rate">18+</div>
                <img src="https://img.example/poster.jpg" />
              </div>
              <h3 class="film-name"><a href="/watch/sample-anime-1234" title="Sample Anime">Sample Anime</a></h3>
            </div>
        """.trimIndent()

        val client = mockClient { req ->
            jsonResponse(req, searchHtml, "text/html")
        }
        val service = AniCliService(clientProvider = { client })
        val results = runBlocking { service.search("Sample") }
        assertEquals(1, results.size)
        assertEquals(0.0, results[0].rating, 0.001)
        assertNull(results[0].ratingInfo)
        assertNull(results[0].effectiveRating)
        assertEquals("", results[0].description)

        val malDetailHtml = """
            <div class="anisc-info">
              <div class="item"><span class="item-head">MAL Score:</span> <span class="name">8.45</span></div>
              <div class="tick-rate">PG-13</div>
            </div>
        """.trimIndent()
        val parsedMal = service.parseScoreFromHtml(malDetailHtml)
        assertNotNull(parsedMal)
        assertEquals("8.5/10", parsedMal!!.formatCompact())
        assertEquals("MAL", parsedMal.source)

        assertNull(service.parseScoreFromHtml("""<div class="tick-rate">18+</div>"""))
    }

    @Test
    fun externalEnricher_usesExactMiruroAniListIdAndNeverPopularity() = runBlocking {
        val callCount = AtomicInteger(0)
        var capturedBody = ""
        val client = mockClient { req ->
            callCount.incrementAndGet()
            val buffer = okio.Buffer()
            req.body?.writeTo(buffer)
            capturedBody = buffer.readUtf8()
            val body = """
                {
                  "data": {
                    "Media": {
                      "id": 154587,
                      "averageScore": 91,
                      "popularity": 250000,
                      "description": "An elf mage reflects on mortality after defeating the Demon King.<br><br>New journeys begin."
                    }
                  }
                }
            """.trimIndent()
            jsonResponse(req, body)
        }

        val enricher = ExternalMetadataEnricher(clientProvider = { client })
        val miruroItem = AnimeItem(
            id = "154587:frieren:52991",
            title = "Frieren",
            coverUrl = "https://example.com/f.jpg",
            rating = 0.0,
            description = "",
            source = AnimeSource.MIRURO,
            year = "2023"
        )

        val enriched = enricher.enrichIfNeeded(miruroItem)
        assertTrue(capturedBody.contains("154587"))
        assertEquals("91/100", enriched.effectiveRating?.formatCompact())
        assertEquals("AniList", enriched.effectiveRating?.source)
        assertTrue(enriched.effectiveRating!!.isExternal)
        assertNull(enriched.effectiveRating!!.voteCount)
        assertEquals(9.1, enriched.rating, 0.001)
        assertTrue(enriched.description.contains("elf mage"))
        assertFalse(enriched.description.contains("<br>"))

        val cached = enricher.enrichIfNeeded(miruroItem)
        assertEquals("91/100", cached.effectiveRating?.formatCompact())
        assertEquals(1, callCount.get())
    }

    @Test
    fun externalEnricher_neverUsesNonAniListNumericIdFromBangumiOrHiAnime() = runBlocking {
        val bodies = mutableListOf<String>()
        val client = mockClient { req ->
            val buffer = okio.Buffer()
            req.body?.writeTo(buffer)
            bodies.add(buffer.readUtf8())
            jsonResponse(req, """{"data":{"Page":{"media":[]}}}""")
        }
        val enricher = ExternalMetadataEnricher(clientProvider = { client })
        val hiAnimeItem = AnimeItem(
            id = "unique-show-99999",
            title = "Unique Show",
            coverUrl = "",
            source = AnimeSource.HIANIME,
            numericId = "99999",
            year = "2024"
        )
        enricher.enrichIfNeeded(hiAnimeItem)
        assertTrue(bodies.isNotEmpty())
        assertTrue(bodies.none { it.contains("Media(id:") || it.contains("idMal:") })
    }

    @Test
    fun externalEnricher_rejectsAmbiguousMatchesYearConflictsAndSeasonMismatches() {
        val enricher = ExternalMetadataEnricher()

        val noYearTarget = AnimeItem(
            id = "slug-1",
            title = "Fruits Basket",
            coverUrl = "",
            source = AnimeSource.HIANIME
        )
        val ambiguousCandidates = JSONArray(
            """
            [
              {"id": 120, "format": "TV", "averageScore": 77, "title": {"english": "Fruits Basket", "romaji": "Fruits Basket"}, "startDate": {"year": 2001}},
              {"id": 105334, "format": "TV", "averageScore": 82, "title": {"english": "Fruits Basket", "romaji": "Fruits Basket"}, "startDate": {"year": 2019}}
            ]
            """.trimIndent()
        )
        assertNull(enricher.selectBestConservativeMatch(noYearTarget, ambiguousCandidates))

        val year2019Target = noYearTarget.copy(year = "2019")
        val picked = enricher.selectBestConservativeMatch(year2019Target, ambiguousCandidates)
        assertNotNull(picked)
        assertEquals(105334, picked!!.getInt("id"))

        val year2024Target = noYearTarget.copy(year = "2024")
        assertNull(enricher.selectBestConservativeMatch(year2024Target, ambiguousCandidates))

        val season1Target = AnimeItem(
            id = "slug-s1",
            title = "Jujutsu Kaisen",
            coverUrl = "",
            source = AnimeSource.HIANIME,
            year = "2020"
        )
        val season2Candidate = JSONArray(
            """
            [
              {"id": 145064, "format": "TV", "averageScore": 88, "title": {"english": "Jujutsu Kaisen Season 2", "romaji": "Jujutsu Kaisen 2nd Season"}, "startDate": {"year": 2023}}
            ]
            """.trimIndent()
        )
        assertNull(enricher.selectBestConservativeMatch(season1Target, season2Candidate))
    }

    @Test
    fun externalEnricher_deduplicatesConcurrentRequests() = runBlocking {
        val callCount = AtomicInteger(0)
        val client = mockClient { req ->
            callCount.incrementAndGet()
            Thread.sleep(60)
            jsonResponse(
                req,
                """{"data":{"Media":{"id":21,"averageScore":87,"description":"A pirate adventure."}}}"""
            )
        }
        val enricher = ExternalMetadataEnricher(clientProvider = { client })
        val item = AnimeItem(
            id = "21:one-piece:21",
            title = "One Piece",
            coverUrl = "",
            source = AnimeSource.MIRURO
        )
        val d1 = async { enricher.fetchMetadata(item) }
        val d2 = async { enricher.fetchMetadata(item) }
        val r1 = d1.await()
        val r2 = d2.await()
        assertTrue(r1 is ExternalMetadataResult.Matched)
        assertTrue(r2 is ExternalMetadataResult.Matched)
        assertEquals(1, callCount.get())
    }

    private fun mockClient(handler: (okhttp3.Request) -> Response): OkHttpClient {
        return OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> handler(chain.request()) })
            .build()
    }

    private fun jsonResponse(
        request: okhttp3.Request,
        body: String,
        contentType: String = "application/json"
    ): Response {
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(body.toResponseBody(contentType.toMediaType()))
            .build()
    }
}
