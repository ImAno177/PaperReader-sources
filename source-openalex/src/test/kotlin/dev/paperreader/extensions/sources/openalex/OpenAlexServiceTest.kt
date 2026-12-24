package dev.paperreader.extensions.sources.openalex

import dev.paperreader.extensions.api.SourceManifestation
import dev.paperreader.extensions.sources.common.PaperSourceService
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class OpenAlexServiceTest {
    @Test
    fun `work keeps canonical identifiers, authors, and abstract text`() {
        val record = requireNotNull(OpenAlexService.record(Json.parseToJsonElement(resource("openalex-work.json"))))

        assertEquals("W2741809807", record.providerRecordId)
        assertEquals("The state of OA: a large-scale analysis of open access articles", record.title)
        assertEquals("10.7717/peerj.4375", record.doi)
        assertEquals("29456894", record.pmid)
        assertEquals("PMC5815332", record.pmcid)
        assertEquals("1706.03762", record.arxivId)
        assertEquals("2018-02-13", record.publishedDate)
        assertEquals(listOf("Heather A. Piwowar", "Jason Priem"), record.authors)
        assertEquals("Open access papers are widely read and cited", record.abstractText)
    }

    @Test
    fun `manifestations map OpenAlex versions and pass the license through exactly`() {
        val manifestations = requireNotNull(OpenAlexService.record(Json.parseToJsonElement(resource("openalex-work.json")))).manifestations

        assertEquals(
            listOf(
                SourceManifestation(
                    type = "version_of_record",
                    version = "publishedVersion",
                    landingPageUrl = "https://journals.example.org/article/1",
                    pdfUrl = "https://journals.example.org/article/1.pdf",
                    license = "cc-by",
                ),
                SourceManifestation(
                    type = "accepted_manuscript",
                    version = "acceptedVersion",
                    landingPageUrl = "https://repo.example.edu/handle/1",
                    pdfUrl = "https://repo.example.edu/handle/1/paper.pdf",
                ),
                SourceManifestation(
                    type = "preprint",
                    version = "submittedVersion",
                    landingPageUrl = "https://arxiv.org/abs/1706.03762",
                    pdfUrl = "https://arxiv.org/pdf/1706.03762",
                    license = "CC BY-NC-SA 4.0 (as provided)",
                ),
                SourceManifestation(
                    type = "other",
                    version = "updatedVersion",
                    pdfUrl = "https://other.example.org/p.pdf",
                    license = "other-oa",
                ),
                SourceManifestation(
                    type = "version_of_record",
                    version = "publishedVersion",
                    pdfUrl = "https://unique.example.org/x.pdf",
                ),
            ),
            manifestations,
        )
    }

    @Test
    fun `search page skips wrong-shaped works and never emits a cursor`() {
        val root = Json.parseToJsonElement(resource("openalex-search.json")).jsonObject

        val page = OpenAlexService.searchPage("request-1", root, limit = 5)

        assertEquals("request-1", page.requestId)
        assertEquals(listOf("W3", "W4"), page.records.map { it.providerRecordId })
        assertEquals(listOf("Second valid paper", "Third valid paper"), page.records.map { it.title })
        assertNull(page.records.first().doi)
        assertNull(page.records.first().publishedDate)
        assertEquals("10.1000/third.paper", page.records.last().doi)
        assertEquals("hep-th/9901001", page.records.last().arxivId)
        assertEquals("Ada Example", page.records.last().authors.single())
        assertEquals("https://example.org/third.pdf", page.records.last().manifestations.single().pdfUrl)
        assertNull(page.nextCursor)
    }

    @Test
    fun `search page honors the requested limit`() {
        val root = Json.parseToJsonElement(resource("openalex-search.json")).jsonObject

        val page = OpenAlexService.searchPage("request-1", root, limit = 1)

        assertEquals(listOf("W3"), page.records.map { it.providerRecordId })
    }

    @Test
    fun `response without a results array is an invalid response`() {
        val root = Json.parseToJsonElement("""{"meta":{"count":0}}""").jsonObject

        assertThrows(IllegalArgumentException::class.java) {
            OpenAlexService.searchPage("request-1", root, limit = 5)
        }
    }

    @Test
    fun `exact identifiers map to lookup paths and free text does not`() {
        assertEquals("doi:10.7717%2Fpeerj.4375", OpenAlexService.exactLookupPath("https://doi.org/10.7717/PeerJ.4375"))
        assertEquals("doi:10.7717%2Fpeerj.4375", OpenAlexService.exactLookupPath("doi:10.7717/peerj.4375"))
        assertEquals("doi:10.7717%2Fpeerj.4375", OpenAlexService.exactLookupPath(" 10.7717/peerj.4375 "))
        assertEquals("pmid:29456894", OpenAlexService.exactLookupPath("PMID: 29456894"))
        assertEquals("W2741809807", OpenAlexService.exactLookupPath("w2741809807"))
        assertNull(OpenAlexService.exactLookupPath("graph neural networks"))
        assertNull(OpenAlexService.exactLookupPath("pmid:0123"))
        assertNull(OpenAlexService.exactLookupPath("10.12/short"))
    }

    @Test
    fun `search URL encodes the query and requests only the fields the parser reads`() {
        assertEquals(
            "https://api.openalex.org/works?search=graph%20neural%20%26%20networks&per_page=5&select=${OpenAlexService.SELECT_FIELDS}",
            OpenAlexService.searchUrl("graph neural & networks", 5),
        )
    }

    @Test
    fun `paging past the first page is refused instead of replaying page one`() {
        OpenAlexService.requireFirstPage(null)

        assertThrows(PaperSourceService.SourceUnavailableException::class.java) {
            OpenAlexService.requireFirstPage("IlsxNjA5MzcyODAwMDAwLCAnaHR0cHM")
        }
    }

    @Test
    fun `abstract is rebuilt from the inverted index in word order`() {
        val index = Json.parseToJsonElement("""{"b":[1,-1],"a":[0],"c":[2,99999999],"":[3]}""").jsonObject

        assertEquals("a b c", OpenAlexService.abstractText(index))
    }

    private fun resource(name: String): String =
        requireNotNull(javaClass.getResource("/$name")).readText()
}
