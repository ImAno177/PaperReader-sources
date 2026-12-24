package dev.paperreader.extensions.sources.openreview

import java.net.URI
import java.net.URLDecoder
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class OpenReviewServiceTest {
    @Test
    fun `search maps articles with verbatim license and an openreview pdf manifestation`() {
        val page = OpenReviewService.searchPage("request-1", 0, 20, root(resource("openreview-search.json")))

        assertEquals("request-1", page.requestId)
        val first = page.records.first()
        assertEquals("aBcDeFgHiJ", first.providerRecordId)
        assertEquals("Example retrieval paper", first.title)
        assertEquals("An abstract about retrieval.", first.abstractText)
        assertEquals(listOf("Ada Example", "Grace Sample"), first.authors)
        assertEquals(null, first.doi)
        assertEquals(null, first.arxivId)
        assertEquals(null, first.publishedDate)
        val manifestation = first.manifestations.single()
        assertEquals("other", manifestation.type)
        assertEquals("https://openreview.net/pdf/0123456789abcdef0123456789abcdef01234567.pdf", manifestation.pdfUrl)
        assertEquals("CC BY 4.0", manifestation.license)
        assertEquals(null, manifestation.landingPageUrl)
    }

    @Test
    fun `comments and notes without a venue id are never mapped as articles`() {
        val page = OpenReviewService.searchPage("request-1", 0, 20, root(resource("openreview-search.json")))

        assertEquals(listOf("aBcDeFgHiJ", "Ab12Cd34Ef", "Gh56Ij78Kl"), page.records.map { it.providerRecordId })
        assertEquals(false, page.records.any { it.title == "Reply without a venue id" })
    }

    @Test
    fun `wrong-shaped notes and fields are skipped instead of failing the page`() {
        val page = OpenReviewService.searchPage("request-1", 0, 20, root(resource("openreview-search.json")))

        assertEquals(false, page.records.any { it.providerRecordId == "uVwXyZ0123" })
        assertEquals(3, page.records.size)
    }

    @Test
    fun `a remote or traversal pdf value is not mapped to a manifestation`() {
        val page = OpenReviewService.searchPage("request-1", 0, 20, root(resource("openreview-search.json")))

        val remote = page.records.first { it.providerRecordId == "Ab12Cd34Ef" }
        assertEquals(emptyList<Any>(), remote.manifestations)
        val traversal = page.records.first { it.providerRecordId == "Gh56Ij78Kl" }
        assertEquals(emptyList<Any>(), traversal.manifestations)
    }

    @Test
    fun `oversized title skips the note and oversized authors are dropped`() {
        val longTitle = "t".repeat(513)
        val longAuthor = "a".repeat(257)
        val page = OpenReviewService.searchPage(
            "request-1",
            0,
            20,
            root(
                """{"notes":[
                  {"id":"aaaaaaaaaa","content":{"title":{"value":"$longTitle"},"venueid":{"value":"v/1"}}},
                  {"id":"bbbbbbbbbb","content":{"title":{"value":"Kept"},"venueid":{"value":"v/1"},
                    "authors":{"value":["$longAuthor","Kept Author"]}}}
                ]}""",
            ),
        )

        assertEquals(listOf("bbbbbbbbbb"), page.records.map { it.providerRecordId })
        assertEquals(listOf("Kept Author"), page.records.single().authors)
    }

    @Test
    fun `page continues from the offset only while a full page is returned`() {
        val notes = (1..3).joinToString(",") {
            """{"id":"id00000$it","content":{"title":{"value":"Paper $it"},"venueid":{"value":"v/1"}}}"""
        }

        val full = OpenReviewService.searchPage("r", offset = 4, limit = 3, root = root("""{"notes":[$notes]}"""))
        assertEquals("7", full.nextCursor)
        assertEquals(3, full.records.size)

        val partial = OpenReviewService.searchPage("r", offset = 4, limit = 5, root = root("""{"notes":[$notes]}"""))
        assertNull(partial.nextCursor)
    }

    @Test
    fun `limit caps the records and the page size decides the next cursor`() {
        val page = OpenReviewService.searchPage("r", offset = 0, limit = 1, root = root(resource("openreview-search.json")))

        assertEquals(1, page.records.size)
        assertEquals("1", page.nextCursor)
    }

    @Test
    fun `empty result has no records and no next cursor`() {
        val page = OpenReviewService.searchPage("r", offset = 0, limit = 20, root = root("""{"notes":[],"count":0}"""))

        assertEquals(emptyList<Any>(), page.records)
        assertNull(page.nextCursor)
    }

    @Test
    fun `response without a notes array is an invalid response`() {
        assertThrows(IllegalArgumentException::class.java) {
            OpenReviewService.searchPage("r", offset = 0, limit = 20, root = root("""["not", "an", "object"]"""))
        }
        assertThrows(IllegalArgumentException::class.java) {
            OpenReviewService.searchPage("r", offset = 0, limit = 20, root = root("""{"count":1}"""))
        }
    }

    @Test
    fun `hostile query cannot change the host, the path, or the query keys`() {
        val hostile = "x&type=exact&host=evil.example/../#frag?term=y ünïcode %2F \u0000"
        val url = OpenReviewService.searchUrl(hostile, limit = 20, offset = 40)

        val uri = URI(url)
        assertEquals("https", uri.scheme)
        assertEquals("api2.openreview.net", uri.host)
        assertEquals("/notes/search", uri.rawPath)
        assertEquals(null, uri.rawFragment)
        val pairs = uri.rawQuery.split("&").associate { part ->
            val (key, value) = part.split("=", limit = 2)
            key to URLDecoder.decode(value, "UTF-8")
        }
        assertEquals(setOf("term", "type", "content", "source", "limit", "offset"), pairs.keys)
        assertEquals(hostile, pairs.getValue("term"))
        assertEquals("terms", pairs.getValue("type"))
        assertEquals("all", pairs.getValue("content"))
        assertEquals("forum", pairs.getValue("source"))
        assertEquals("20", pairs.getValue("limit"))
        assertEquals("40", pairs.getValue("offset"))
    }

    @Test
    fun `search url rejects a page size outside the provider bound`() {
        assertThrows(IllegalArgumentException::class.java) { OpenReviewService.searchUrl("ok", limit = 0, offset = 0) }
        assertThrows(IllegalArgumentException::class.java) { OpenReviewService.searchUrl("ok", limit = 51, offset = 0) }
        assertThrows(IllegalArgumentException::class.java) { OpenReviewService.searchUrl("ok", limit = 1, offset = -1) }
    }

    private fun root(json: String) = Json.parseToJsonElement(json)

    private fun resource(name: String): String =
        requireNotNull(javaClass.classLoader?.getResource(name)) { "Missing fixture $name" }.readText()
}
