package dev.paperreader.extensions.sources.inspire

import dev.paperreader.extensions.api.SourceManifestation
import dev.paperreader.extensions.api.SourcePaperRecord
import java.net.URI
import java.net.URLDecoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class InspireServiceTest {
    @Test
    fun `single record maps identifiers dates subjects and open manifestations`() {
        val record = requireNotNull(InspireService.record(json(resource("inspire-record.json"))))

        assertEquals("1124337", record.providerRecordId)
        assertEquals(
            "Observation of a new particle in the search for the Standard Model Higgs boson with the ATLAS detector at the LHC",
            record.title,
        )
        assertEquals("Arxiv abstract text.", record.abstractText)
        assertEquals(listOf("Aad, Georges", "Abbott, Brad"), record.authors)
        assertEquals("1207.7214", record.arxivId)
        assertEquals("10.1016/j.physletb.2012.08.020", record.doi)
        assertEquals(18186, record.citationCount)
        assertEquals("2012-07-01", record.publishedDate)
        assertEquals(
            setOf("Experiment-HEP", "hep-ex", "Higgs particle: mass: measured", "Higgs boson"),
            record.subjects,
        )
        assertEquals(
            listOf(
                SourceManifestation(
                    type = "preprint",
                    pdfUrl = "https://arxiv.org/pdf/1207.7214",
                    license = "arXiv nonexclusive-distrib 1.0",
                ),
            ),
            record.manifestations,
        )
    }

    @Test
    fun `abstracts are shown only when their source is arXiv or CERN`() {
        assertNull(abstractOf("""[{"source":"Elsevier","value":"publisher text"}]"""))
        assertNull(abstractOf("""[{"source":"Springer","value":"publisher text"},{"value":"no source"}]"""))
        assertEquals("cern text", abstractOf("""[{"source":"Elsevier","value":"x"},{"source":"CERN","value":"cern text"}]"""))
    }

    @Test
    fun `keywords are used only from author or absent sources or the INSPIRE schema`() {
        val record = requireNotNull(
            InspireService.record(
                json(
                    """{"metadata":{"control_number":5,"titles":[{"title":"T"}],"keywords":[
                    {"value":"absent source"},
                    {"source":"author","value":"author keyword"},
                    {"source":"Elsevier","value":"publisher keyword"},
                    {"schema":"INSPIRE","value":"inspire keyword"}]}}""",
                ),
            ),
        )

        assertEquals(setOf("absent source", "author keyword", "inspire keyword"), record.subjects)
    }

    @Test
    fun `email addresses are never requested and never reach the record`() {
        assertFalse(InspireService.SEARCH_FIELDS.contains("email"))
        assertTrue(InspireService.SEARCH_FIELDS.contains("authors.full_name"))

        val record = requireNotNull(InspireService.record(json(resource("inspire-record.json"))))

        assertTrue(record.authors.none { it.contains('@') })
        assertTrue(record.subjects.none { it.contains('@') })
    }

    @Test
    fun `partial publication dates are normalized and invalid dates are not invented`() {
        assertEquals("2012-07-01", InspireService.isoDate("2012-07"))
        assertEquals("2012-01-01", InspireService.isoDate("2012"))
        assertEquals("2012-07-01", InspireService.isoDate("2012-07-01"))
        assertNull(InspireService.isoDate("2012-02-30"))
        assertNull(InspireService.isoDate("12-07"))
        assertNull(InspireService.isoDate("2012-13"))
        assertNull(InspireService.isoDate(null))

        val fallback = requireNotNull(
            InspireService.record(
                json("""{"metadata":{"control_number":6,"titles":[{"title":"T"}],"earliest_date":"2012-99","preprint_date":"2011-03-04"}}"""),
            ),
        )
        assertEquals("2011-03-04", fallback.publishedDate)
    }

    @Test
    fun `wrong shaped and unidentified records are skipped`() {
        assertNull(InspireService.record(json("""{"metadata":{"control_number":"abc","titles":[{"title":"T"}]}}""")))
        assertNull(InspireService.record(json("""{"metadata":{"titles":[{"title":"T"}]}}""")))
        assertNull(InspireService.record(json("""{"metadata":{"control_number":0,"titles":[{"title":"T"}]}}""")))
        assertNull(InspireService.record(json("""{"metadata":{"control_number":7,"titles":"wrong"}}""")))
        assertNull(InspireService.record(json("""{"metadata":{"control_number":7,"titles":[{"title":"   "}]}}""")))
        assertNull(InspireService.record(json("""{"metadata":{"control_number":7,"titles":[{"title":"${"x".repeat(513)}"}]}}""")))
        assertNull(InspireService.record(json("""["not","an","object"]""")))
    }

    @Test
    fun `wrong shaped fields are dropped without losing the record`() {
        val record = requireNotNull(
            InspireService.record(
                json(
                    """{"metadata":{"control_number":8,"titles":[{"title":"T"}],
                    "authors":[1,{"full_name":"Kept"},{"full_name":""}],
                    "arxiv_eprints":[{"value":"not an arXiv id"}],
                    "dois":[{"value":"not a doi"}],
                    "citation_count":-4,
                    "documents":[{"url":"https://example.org/a.pdf","fulltext":"yes"}]}}""",
                ),
            ),
        )

        assertEquals(listOf("Kept"), record.authors)
        assertNull(record.arxivId)
        assertNull(record.doi)
        assertNull(record.citationCount)
        assertEquals(emptyList<SourceManifestation>(), record.manifestations)
    }

    @Test
    fun `manifestations need an open https fulltext document and keep the license verbatim`() {
        val record = requireNotNull(InspireService.record(json(resource("inspire-record.json"))))

        assertEquals(1, record.manifestations.size)
        assertEquals("https://arxiv.org/pdf/1207.7214", record.manifestations.single().pdfUrl)
    }

    @Test
    fun `hostile user text cannot change the host path or query keys`() {
        val hostile = "higgs&fields=emails#/../?q=x%2F \"quote\" \uFF04 \u7BA1\u8272\n&size=500&page=99"
        val term = requireNotNull(InspireService.searchTerm(hostile))
        val url = InspireService.literatureUrl(term, 50, 3, "mostrecent", InspireService.SEARCH_FIELDS)

        val uri = URI(url)
        assertEquals("https", uri.scheme)
        assertEquals("inspirehep.net", uri.host)
        assertEquals("/api/literature", uri.path)
        val params = uri.rawQuery.split("&").map { part ->
            part.substringBefore("=") to URLDecoder.decode(part.substringAfter("="), "UTF-8")
        }
        assertEquals(listOf("q", "size", "page", "sort", "fields"), params.map { it.first })
        assertEquals("higgs fields emails q x 2F quote \u7BA1\u8272 size 500 page 99", params[0].second)
        assertEquals("50", params[1].second)
        assertEquals("3", params[2].second)
        assertEquals(InspireService.SEARCH_FIELDS, params[4].second)
    }

    @Test
    fun `relevance search omits the sort parameter`() {
        val url = InspireService.literatureUrl("higgs", 10, 1, null, InspireService.SEARCH_FIELDS)

        assertFalse(URI(url).rawQuery.contains("sort="))
    }

    @Test
    fun `exact DOI and arXiv identifiers become field queries`() {
        assertEquals(
            "doi:\"10.1016/j.physletb.2012.08.020\"",
            InspireService.searchTerm("https://doi.org/10.1016/j.physletb.2012.08.020"),
        )
        assertEquals("doi:\"10.1016/x\"", InspireService.searchTerm("doi:10.1016/x"))
        assertEquals("arxiv:1207.7214", InspireService.searchTerm("arXiv:1207.7214v2"))
        assertEquals("arxiv:\"hep-th/9901001\"", InspireService.searchTerm("https://arxiv.org/abs/hep-th/9901001v1"))
        assertEquals("10 1016 evil", InspireService.searchTerm("10.1016/\"evil"))
    }

    @Test
    fun `free text reduces to plain words and blank text has no query`() {
        assertEquals(
            "Higgs \u7389\u8272\u5B50 x fields emails",
            InspireService.searchTerm("Higgs \u7389\u8272\u5B50 \"x\"\n&fields=emails"),
        )
        assertEquals("higgs boson", InspireService.searchTerm("not higgs AND or boson and"))
        assertNull(InspireService.searchTerm("   "))
        assertNull(InspireService.searchTerm("\"\"\""))
    }

    @Test
    fun `search pages advance only while results remain`() {
        val first = InspireService.searchPage(
            "req",
            root(
                """{"hits":{"total":5,"hits":[
                {"metadata":{"control_number":1,"titles":[{"title":"A"}]}},
                {"metadata":{"control_number":2,"titles":[{"title":"B"}]}}]}}""",
            ),
            page = 1,
            limit = 2,
        )
        assertEquals(listOf("1", "2"), first.records.map { it.providerRecordId })
        assertEquals("2", first.nextCursor)

        val last = InspireService.searchPage(
            "req",
            root("""{"hits":{"total":5,"hits":[{"metadata":{"control_number":5,"titles":[{"title":"E"}]}}]}}"""),
            page = 3,
            limit = 2,
        )
        assertEquals(listOf("5"), last.records.map { it.providerRecordId })
        assertNull(last.nextCursor)
    }

    @Test
    fun `search limit caps records and keeps the next page`() {
        val page = InspireService.searchPage("req", resourceRoot("inspire-search.json"), page = 1, limit = 1)

        assertEquals(listOf("1124337"), page.records.map { it.providerRecordId })
        assertEquals("2", page.nextCursor)
    }

    @Test
    fun `not found and empty results are empty pages`() {
        val notFound = InspireService.searchPage("req", null, page = 1, limit = 10)
        assertEquals(emptyList<SourcePaperRecord>(), notFound.records)
        assertNull(notFound.nextCursor)

        val empty = InspireService.searchPage("req", root("""{"hits":{"total":0,"hits":[]}}"""), page = 1, limit = 10)
        assertEquals(emptyList<SourcePaperRecord>(), empty.records)
        assertNull(empty.nextCursor)
    }

    @Test
    fun `page windows reject cursors beyond the INSPIRE result window`() {
        assertTrue(InspireService.pageWithinWindow(200, 50))
        assertFalse(InspireService.pageWithinWindow(201, 50))
        assertFalse(InspireService.pageWithinWindow(0, 5))
        assertFalse(InspireService.pageWithinWindow(Int.MAX_VALUE, 50))
    }

    @Test
    fun `reference links resolve to unique canonical record ids in order`() {
        assertEquals(listOf("4328", "1124337"), InspireService.referencedRecordIds(resourceRoot("inspire-references.json")))
        assertEquals(emptyList<String>(), InspireService.referencedRecordIds(root("""{"metadata":{}}""")))
    }

    @Test
    fun `reference batch keeps the requested order and skips missing records`() {
        val batch = root(
            """{"hits":{"total":2,"hits":[
            {"metadata":{"control_number":1,"titles":[{"title":"One"}]}},
            {"metadata":{"control_number":2,"titles":[{"title":"Two"}]}}]}}""",
        )

        assertEquals(listOf("2", "1"), InspireService.orderedRecords(listOf("2", "9", "1"), batch).map { it.providerRecordId })
        assertEquals("recid:4328 or recid:1124337", InspireService.recordBatchQuery(listOf("4328", "1124337")))
    }

    @Test
    fun `citation query uses refersto with the record id and bounded size`() {
        val url = InspireService.literatureUrl(
            "refersto:recid:1124337",
            50,
            1,
            "mostrecent",
            InspireService.SEARCH_FIELDS,
        )
        val params = URI(url).rawQuery.split("&").associate { part ->
            part.substringBefore("=") to URLDecoder.decode(part.substringAfter("="), "UTF-8")
        }

        assertEquals("refersto:recid:1124337", params["q"])
        assertEquals("50", params["size"])
        assertEquals("mostrecent", params["sort"])
    }

    @Test
    fun `record ids accept only canonical positive decimal values`() {
        assertTrue(InspireService.isRecordId("1124337"))
        assertFalse(InspireService.isRecordId("0"))
        assertFalse(InspireService.isRecordId("1/../../x"))
        assertFalse(InspireService.isRecordId("12345678901"))
        assertFalse(InspireService.isRecordId(""))
    }

    @Test
    fun `malformed JSON and non-object roots are invalid responses`() {
        assertThrows(IllegalArgumentException::class.java) { InspireService.parseRoot("{") }
        assertThrows(IllegalArgumentException::class.java) { InspireService.parseRoot("[]") }
    }

    private fun abstractOf(abstracts: String): String? =
        InspireService.record(
            json("""{"metadata":{"control_number":9,"titles":[{"title":"T"}],"abstracts":$abstracts}}"""),
        )?.abstractText

    private fun json(text: String): JsonElement = Json.parseToJsonElement(text)

    private fun root(text: String): JsonObject = InspireService.parseRoot(text)

    private fun resourceRoot(name: String) = InspireService.parseRoot(resource(name))

    private fun resource(name: String): String =
        requireNotNull(javaClass.getResource("/$name")).readText()
}
