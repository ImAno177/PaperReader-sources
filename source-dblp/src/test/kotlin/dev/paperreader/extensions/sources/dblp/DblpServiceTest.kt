package dev.paperreader.extensions.sources.dblp

import dev.paperreader.extensions.sources.common.PaperSourceService
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DblpServiceTest {
    @Test
    fun `JSON text is unescaped and homonym numbers are dropped`() {
        val body = """{"result":{"hits":{"@total":"1","hit":[{"info":{"key":"conf/x/Wang24","title":"Q&amp;A at Scale.","year":"2024",
            "authors":{"author":[{"text":"Wei Wang 0001"},{"text":"Brian O&apos;Neil"}]},
            "ee":"https://example.org/p?a=1&amp;b=2"}}]}}}"""
        val record = DblpParser.searchPage("r", limit = 10, offset = 0, body = body).records.single()

        assertEquals("Q&A at Scale.", record.title)
        assertEquals(2024, record.publicationYear)
        assertEquals(listOf("Wei Wang", "Brian O'Neil"), record.authors)
        assertEquals("https://example.org/p?a=1&b=2", record.manifestations.single().landingPageUrl)
    }

    @Test
    fun `search page maps records with exact DOI and electronic edition manifestations`() {
        val page = DblpParser.searchPage("request-1", limit = 2, offset = 0, body = resource("dblp-search.json"))

        assertEquals("request-1", page.requestId)
        assertEquals(listOf("books/sp/02/Codd02", "journals/cacm/Codd83"), page.records.map { it.providerRecordId })
        val record = page.records.last()
        assertEquals("A Relational Model of Data for Large Shared Data Banks (Reprint).", record.title)
        assertEquals(listOf("E. F. Codd"), record.authors)
        assertEquals("10.1145/357980.358007", record.doi)
        assertNull(record.arxivId)
        assertNull(record.abstractText)
        assertNull(record.citationCount)
        assertNull(record.publishedDate)
        val manifestation = record.manifestations.single()
        assertEquals("other", manifestation.type)
        assertEquals("https://doi.org/10.1145/357980.358007", manifestation.landingPageUrl)
        assertNull(manifestation.pdfUrl)
        assertNull(manifestation.license)
        assertEquals("2", page.nextCursor)
    }

    @Test
    fun `next cursor stops once the offset reaches the reported total`() {
        val lastPage = DblpParser.searchPage("request-2", limit = 2, offset = 4, body = resource("dblp-search.json"))

        assertNull(lastPage.nextCursor)
    }

    @Test
    fun `page keeps paging from the raw hit count when the limit drops entries`() {
        val page = DblpParser.searchPage("request-3", limit = 1, offset = 0, body = resource("dblp-search.json"))

        assertEquals(listOf("books/sp/02/Codd02"), page.records.map { it.providerRecordId })
        assertEquals("2", page.nextCursor)
    }

    @Test
    fun `empty result is an empty page without a cursor`() {
        val body = """{"result":{"status":{"@code":"200","text":"OK"},"hits":{"@total":"0","@computed":"0","@sent":"0","@first":"0"}}}"""

        val page = DblpParser.searchPage("request-4", limit = 10, offset = 0, body = body)

        assertEquals(emptyList<String>(), page.records.map { it.providerRecordId })
        assertNull(page.nextCursor)
    }

    @Test
    fun `not found search response is an empty page`() = runTest {
        val page = DblpService.searchPage("request-5", "no such paper", 10, 0) { _, _ -> null }

        assertEquals(emptyList<String>(), page.records.map { it.providerRecordId })
        assertNull(page.nextCursor)
    }

    @Test
    fun `rate limit and server failures propagate instead of becoming empty pages`() = runTest {
        expectFailure(PaperSourceService.SourceRateLimitedException::class.java) {
            DblpService.searchPage("request-6", "graph", 10, 0) { _, _ ->
                throw PaperSourceService.SourceRateLimitedException(1_000)
            }
        }
        expectFailure(PaperSourceService.SourceUnavailableException::class.java) {
            DblpService.recordPage("journals/cacm/Codd83") { _, _ ->
                throw PaperSourceService.SourceUnavailableException("Provider returned HTTP 503")
            }
        }
    }

    @Test
    fun `invalid JSON is an invalid response`() {
        assertThrows(IllegalArgumentException::class.java) {
            DblpParser.searchPage("request-7", limit = 10, offset = 0, body = "{not json")
        }
    }

    @Test
    fun `wrong shaped hits and fields are skipped instead of failing the page`() {
        val body = """
            {"result":{"hits":{"@total":"10","hit":[
              "not an object",
              {"info":"not an object"},
              {"info":{"key":"conf/x/Missing","authors":"Anyone"}},
              {"info":{"key":"conf/x/Valid","title":"Valid title","authors":{"author":[{"text":"A"},7,{"@pid":"x"}]},"ee":[7,{"nested":true},"https://example.org/paper"]}}
            ]}}}
        """.trimIndent()

        val page = DblpParser.searchPage("request-8", limit = 10, offset = 0, body = body)

        assertEquals(listOf("conf/x/Valid"), page.records.map { it.providerRecordId })
        val record = page.records.single()
        assertEquals(listOf("A"), record.authors)
        assertEquals("https://example.org/paper", record.manifestations.single().landingPageUrl)
        assertEquals("4", page.nextCursor)
    }

    @Test
    fun `manifestations are capped at the SDK maximum`() {
        val links = (1..25).joinToString(",") { "\"https://example.org/p/$it\"" }
        val body = """{"result":{"hits":{"@total":"1","hit":[{"info":{"key":"conf/x/Many","title":"Many","ee":[$links]}}]}}}"""

        val record = DblpParser.searchPage("request-9", limit = 10, offset = 0, body = body).records.single()

        assertEquals(20, record.manifestations.size)
    }

    @Test
    fun `search URL carries only the documented keys for hostile query text`() {
        val url = DblpService.searchUrl("x&format=xml&h=9999#frag/../?", limit = 50, offset = 3)
        val uri = URI(url)

        assertEquals("https", uri.scheme)
        assertEquals("api.dblp.org", uri.host)
        assertEquals("/v1/search/publ/api", uri.path)
        assertEquals(listOf("q", "format", "h", "f", "app"), uri.rawQuery.split('&').map { it.substringBefore('=') })
        val params = queryParams(url)
        assertEquals("x&format=xml&h=9999#frag/../?", params["q"])
        assertEquals("json", params["format"])
        assertEquals("50", params["h"])
        assertEquals("3", params["f"])
    }

    @Test
    fun `search URL carries non-ASCII query text as UTF-8`() {
        val url = DblpService.searchUrl("Nguyễn 数据库", limit = 10, offset = 0)

        assertFalse(url.any { it.code > 127 })
        assertEquals("Nguyễn 数据库", queryParams(url)["q"])
    }

    @Test
    fun `search page size is capped at the dblp maximum`() {
        assertEquals("1000", queryParams(DblpService.searchUrl("graph", limit = 5_000, offset = 0))["h"])
    }

    @Test
    fun `record URL uses the API host and one path segment per key part`() {
        val uri = URI(DblpService.recordUrl("conf/semweb/AuerBKLCI07"))

        assertEquals("api.dblp.org", uri.host)
        assertEquals("/v1/rec/conf/semweb/AuerBKLCI07.xml", uri.path)
    }

    @Test
    fun `record keys cannot change the host or the path`() {
        assertTrue(DblpService.RECORD_KEY.matches("journals/cacm/Codd83"))
        assertFalse(DblpService.RECORD_KEY.matches("journals/../../admin"))
        assertFalse(DblpService.RECORD_KEY.matches("journals/cacm/Codd83?format=xml"))
        assertFalse(DblpService.RECORD_KEY.matches("https://evil.example/x"))
        assertFalse(DblpService.RECORD_KEY.matches("journals//Codd83"))
    }

    @Test
    fun `details reject a value that is not a dblp record key`() = runTest {
        expectFailure(IllegalArgumentException::class.java) {
            DblpService.recordPage("journals/../admin") { _, _ -> null }
        }
    }

    @Test
    fun `missing record is a null record rather than a failure`() = runTest {
        assertNull(DblpService.recordPage("journals/cacm/Codd70") { _, _ -> null })
    }

    @Test
    fun `record XML maps the entry with its DOI and electronic edition`() {
        val record = requireNotNull(DblpParser.record(resource("dblp-record.xml"), "journals/cacm/Codd83"))

        assertEquals("journals/cacm/Codd83", record.providerRecordId)
        assertEquals("A Relational Model of Data for Large Shared Data Banks (Reprint).", record.title)
        assertEquals(listOf("E. F. Codd"), record.authors)
        assertEquals("10.1145/357980.358007", record.doi)
        assertNull(record.publishedDate)
        assertEquals("https://doi.org/10.1145/357980.358007", record.manifestations.single().landingPageUrl)
    }

    @Test
    fun `record XML for another key is not returned`() {
        assertNull(DblpParser.record(resource("dblp-record.xml"), "journals/cacm/Codd70"))
    }

    @Test
    fun `invalid record XML is an invalid response`() {
        assertThrows(IllegalArgumentException::class.java) {
            DblpParser.record("<dblp><article key=\"journals/cacm/Codd83\"", "journals/cacm/Codd83")
        }
    }

    @Test
    fun `electronic editions map only exact https identifiers`() {
        fun record(vararg editions: String) = requireNotNull(
            DblpParser.record(entryXml(editions.toList()), "journals/corr/abs-2301-00001"),
        )

        val versioned = record("https://arxiv.org/abs/2301.00001v2")
        assertEquals("2301.00001v2", versioned.arxivId)
        assertEquals(1, versioned.manifestations.size)

        val insecure = record("http://arxiv.org/abs/2301.00001")
        assertNull(insecure.arxivId)
        assertTrue(insecure.manifestations.isEmpty())

        val withQuery = record("https://arxiv.org/abs/2301.00001?context=cs")
        assertNull(withQuery.arxivId)
        assertEquals(1, withQuery.manifestations.size)

        assertNull(record("https://arxiv.org.evil.example/abs/2301.00001").arxivId)
        assertNull(record("https://doi.org/10.1000/xyz%2F1").doi)

        assertNull(record("https://doi.org/10.1000/one", "https://doi.org/10.1000/two").doi)
        assertEquals("10.1000/one", record("https://doi.org/10.1000/one", "https://doi.org/10.1000/one").doi)
        assertNull(record("https://example.org/paper.pdf").arxivId)
    }

    private fun queryParams(url: String): Map<String, String> = URI(url).rawQuery
        .split('&')
        .associate { part ->
            val key = part.substringBefore('=')
            key to URLDecoder.decode(part.substringAfter('=', ""), StandardCharsets.UTF_8.name())
        }

    private fun entryXml(editions: List<String>): String {
        val ee = editions.joinToString("") { "<ee>$it</ee>" }
        return "<dblp><article key=\"journals/corr/abs-2301-00001\"><author>A</author>" +
            "<title>Title</title>$ee</article></dblp>"
    }

    private suspend fun expectFailure(type: Class<out Throwable>, block: suspend () -> Unit) {
        try {
            block()
        } catch (error: Throwable) {
            if (type.isInstance(error)) return
            throw error
        }
        fail("Expected ${type.simpleName}")
    }

    private fun resource(name: String): String = requireNotNull(javaClass.classLoader)
        .getResourceAsStream(name)
        ?.bufferedReader(StandardCharsets.UTF_8)
        ?.use { it.readText() }
        ?: error("Missing test resource $name")
}
