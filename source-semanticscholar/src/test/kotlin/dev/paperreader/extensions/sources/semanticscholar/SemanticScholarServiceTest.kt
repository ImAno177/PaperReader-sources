package dev.paperreader.extensions.sources.semanticscholar

import dev.paperreader.extensions.api.SourceIdentifierType
import dev.paperreader.extensions.api.SourcePaperRelation
import dev.paperreader.extensions.api.SourceRelatedPapersRequest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class SemanticScholarServiceTest {
    @Test
    fun `title match is used only when the title is the query`() {
        fun same(query: String, title: String) = SemanticScholarService.isSameTitle(query, title)

        assertEquals(true, same("attention is all you need", "Attention Is All You Need"))
        assertEquals(true, same("Segment anything in 3D", "Segment Anything in 3D: with NeRFs"))
        assertEquals(false, same("deep learning for protein folding", "Deep learning for protein structure prediction"))
    }

    @Test
    fun `numeric PubMed Central ID gains its prefix`() {
        val record = SemanticScholarService.record(
            Json.parseToJsonElement(
                """{"paperId":"${"a".repeat(40)}","title":"T","externalIds":{"PubMedCentral":"2323736"}}""",
            ),
        )

        assertEquals("PMC2323736", requireNotNull(record).pmcid)
    }

    @Test
    fun `oversized or invalid fields never fail the page`() {
        fun cited(n: Int, fields: String) = """{"citedPaper":{"paperId":"${"$n".repeat(40)}",$fields}}"""
        val page = SemanticScholarService.relatedPapersPage(
            "request-1",
            SourcePaperRelation.REFERENCES,
            offset = 0,
            limit = 20,
            root = Json.parseToJsonElement(
                """{"data":[${cited(1, """"title":"${"t".repeat(513)}"""")},
                ${cited(2, """"title":"Long abstract","abstract":"${"a".repeat(32_769)}"""")},
                ${cited(3, """"title":"Long author","authors":[{"name":"${"n".repeat(257)}"},{"name":"Ada"}]""")},
                ${cited(4, """"title":"Bad arXiv","externalIds":{"ArXiv":"not-an-id"}""")},
                ${cited(5, """"title":"Bad date","publicationDate":"2021-02-30"""")}]}""",
            ),
        )

        assertEquals(listOf("Long abstract", "Long author", "Bad arXiv", "Bad date"), page.records.map { it.title })
        assertNull(page.records[0].abstractText)
        assertEquals(listOf("Ada"), page.records[1].authors)
        assertNull(page.records[2].arxivId)
        assertNull(page.records[3].publishedDate)
    }

    @Test
    fun `title shaped natural language uses closest title matching`() {
        assertEquals(true, SemanticScholarService.isTitleLikeQuery("attention is all you need"))
        assertEquals(false, SemanticScholarService.isTitleLikeQuery("graph neural networks"))
        assertEquals(false, SemanticScholarService.isTitleLikeQuery("https://arxiv.org/abs/1706.03762"))
    }

    @Test
    fun `record preserves canonical identifiers and citation observation`() {
        val record = SemanticScholarService.record(Json.parseToJsonElement(resource("semantic-scholar-paper.json")))

        requireNotNull(record)
        assertEquals("attention is all you need", record.title.lowercase())
        assertEquals("10.48550/arxiv.1706.03762", record.doi)
        assertEquals("1706.03762", record.arxivId)
        assertEquals(152_341, record.citationCount)
        assertEquals("2017-06-12", record.publishedDate)
    }

    @Test
    fun `malformed record without a trusted paper id is skipped`() {
        val record = SemanticScholarService.record(Json.parseToJsonElement("""{"paperId":"bad","title":"Paper"}"""))
        assertNull(record)
    }

    @Test
    fun `references page reads cited papers and skips elided or incomplete entries`() {
        val page = SemanticScholarService.relatedPapersPage(
            "request-1",
            SourcePaperRelation.REFERENCES,
            offset = 0,
            limit = 20,
            root = Json.parseToJsonElement(resource("semantic-scholar-references.json")),
        )

        assertEquals("request-1", page.requestId)
        assertEquals(
            listOf("0123456789abcdef0123456789abcdef01234567", "fedcba9876543210fedcba9876543210fedcba98"),
            page.records.map { it.providerRecordId },
        )
        val first = page.records.first()
        assertEquals("Deep residual learning for image recognition", first.title)
        assertEquals("10.1109/cvpr.2016.90", first.doi)
        assertEquals("1512.03385", first.arxivId)
        assertEquals("2016-06-27", first.publishedDate)
        val second = page.records.last()
        assertEquals("12345", second.pmid)
        assertEquals("PMC9999", second.pmcid)
        assertEquals(5, second.citationCount)
        assertEquals("2", page.nextCursor)
    }

    @Test
    fun `references page skips entries of the wrong shape instead of failing`() {
        val paper = """{"paperId":"0123456789abcdef0123456789abcdef01234567","title":"Kept"}"""
        val page = SemanticScholarService.relatedPapersPage(
            "request-1",
            SourcePaperRelation.REFERENCES,
            offset = 0,
            limit = 20,
            root = Json.parseToJsonElement(
                """{"next":{"offset":5},"data":[null,"x",{"citedPaper":"x"},{"citedPaper":$paper}]}""",
            ),
        )
        assertEquals(listOf("Kept"), page.records.map { it.title })
        assertEquals(null, page.nextCursor)

        val fields = SemanticScholarService.relatedPapersPage(
            "request-3",
            SourcePaperRelation.REFERENCES,
            offset = 0,
            limit = 20,
            root = Json.parseToJsonElement(
                """{"data":[{"citedPaper":{"paperId":{"x":1},"title":"Bad id"}},""" +
                    """{"citedPaper":{"paperId":"0123456789abcdef0123456789abcdef01234567","title":"Odd fields",""" +
                    """"authors":[null,"x",{"name":"Ada Lovelace"}],"externalIds":"DOI","year":"x"}}]}""",
            ),
        )
        assertEquals(listOf("Odd fields"), fields.records.map { it.title })
        assertEquals(listOf("Ada Lovelace"), fields.records.single().authors)
        assertEquals(null, fields.records.single().doi)

        val empty = SemanticScholarService.relatedPapersPage(
            "request-2",
            SourcePaperRelation.CITATIONS,
            offset = 0,
            limit = 20,
            root = Json.parseToJsonElement("""{"data":null}"""),
        )
        assertEquals(emptyList<Any>(), empty.records)
    }

    @Test
    fun `references page has no next cursor once the offset reaches next`() {
        val page = SemanticScholarService.relatedPapersPage(
            "request-1",
            SourcePaperRelation.REFERENCES,
            offset = 2,
            limit = 20,
            root = Json.parseToJsonElement(resource("semantic-scholar-references.json")),
        )

        assertNull(page.nextCursor)
    }

    @Test
    fun `citations page reads citing papers and ignores the cited key`() {
        val page = SemanticScholarService.relatedPapersPage(
            "request-2",
            SourcePaperRelation.CITATIONS,
            offset = 0,
            limit = 20,
            root = Json.parseToJsonElement(resource("semantic-scholar-citations.json")),
        )

        assertEquals(
            listOf("Citing paper with a DOI", "Citing paper with a publication year only"),
            page.records.map { it.title },
        )
        assertEquals("10.1000/citing.paper", page.records.first().doi)
        assertEquals("Ada Example", page.records.first().authors.single())
        assertNull(page.records.last().publishedDate)
        assertEquals(2022, page.records.last().publicationYear)
        assertNull(page.nextCursor)
    }

    @Test
    fun `related papers page honors the requested limit`() {
        val page = SemanticScholarService.relatedPapersPage(
            "request-1",
            SourcePaperRelation.REFERENCES,
            offset = 0,
            limit = 1,
            root = Json.parseToJsonElement(resource("semantic-scholar-references.json")),
        )

        assertEquals(1, page.records.size)
        assertEquals("2", page.nextCursor)
    }

    @Test
    fun `provider record ID builds a references URL with offset and limit`() {
        val url = SemanticScholarService.relatedPapersUrl(
            relatedRequest(SourcePaperRelation.REFERENCES, providerRecordId = PAPER_ID),
            offset = 0,
        )

        assertEquals(
            "https://api.semanticscholar.org/graph/v1/paper/$PAPER_ID/references?offset=0&limit=10&fields=$FIELDS",
            url,
        )
    }

    @Test
    fun `DOI identifier is URL encoded as a lookup ID`() {
        val url = SemanticScholarService.relatedPapersUrl(
            relatedRequest(SourcePaperRelation.CITATIONS, SourceIdentifierType.DOI, "10.1109/CVPR.2016.90"),
            offset = 40,
        )

        assertEquals(
            "https://api.semanticscholar.org/graph/v1/paper/DOI%3A10.1109%2FCVPR.2016.90/citations?offset=40&limit=10&fields=$FIELDS",
            url,
        )
    }

    @Test
    fun `arXiv identifier drops the version suffix`() {
        val url = SemanticScholarService.relatedPapersUrl(
            relatedRequest(SourcePaperRelation.REFERENCES, SourceIdentifierType.ARXIV, "1512.03385v2"),
            offset = 0,
        )

        assertEquals(
            "https://api.semanticscholar.org/graph/v1/paper/ARXIV%3A1512.03385/references?offset=0&limit=10&fields=$FIELDS",
            url,
        )
    }

    @Test
    fun `legacy arXiv identifier keeps its category and drops the version suffix`() {
        val url = SemanticScholarService.relatedPapersUrl(
            relatedRequest(SourcePaperRelation.REFERENCES, SourceIdentifierType.ARXIV, "hep-th/9901001v3"),
            offset = 0,
        )

        assertEquals(
            "https://api.semanticscholar.org/graph/v1/paper/ARXIV%3Ahep-th%2F9901001/references?offset=0&limit=10&fields=$FIELDS",
            url,
        )
    }

    @Test
    fun `PMID identifier maps to a PubMed lookup ID`() {
        val url = SemanticScholarService.relatedPapersUrl(
            relatedRequest(SourcePaperRelation.CITATIONS, SourceIdentifierType.PMID, "12345"),
            offset = 0,
        )

        assertEquals(
            "https://api.semanticscholar.org/graph/v1/paper/PMID%3A12345/citations?offset=0&limit=10&fields=$FIELDS",
            url,
        )
    }

    @Test
    fun `PMCID identifier maps to a bare PubMed Central lookup number`() {
        val url = SemanticScholarService.relatedPapersUrl(
            relatedRequest(SourcePaperRelation.CITATIONS, SourceIdentifierType.PMCID, "pmc9999"),
            offset = 0,
        )

        assertEquals(
            "https://api.semanticscholar.org/graph/v1/paper/PMCID%3A9999/citations?offset=0&limit=10&fields=$FIELDS",
            url,
        )
    }

    @Test
    fun `provider record ID that is not a Semantic Scholar paper ID is rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            SemanticScholarService.relatedPapersUrl(
                relatedRequest(SourcePaperRelation.REFERENCES, providerRecordId = "not-a-paper-id"),
                offset = 0,
            )
        }
    }

    private fun relatedRequest(
        relation: SourcePaperRelation,
        identifierType: SourceIdentifierType? = null,
        identifier: String? = null,
        providerRecordId: String? = null,
    ): SourceRelatedPapersRequest = SourceRelatedPapersRequest(
        requestId = "request-url",
        relation = relation,
        limit = 10,
        providerRecordId = providerRecordId,
        identifierType = identifierType,
        identifier = identifier,
    )

    private fun resource(name: String): String =
        requireNotNull(javaClass.getResource("/$name")).readText()

    private companion object {
        const val PAPER_ID = "0123456789abcdef0123456789abcdef01234567"
        const val FIELDS = "paperId,title,abstract,authors,year,publicationDate,externalIds,citationCount"
    }
}
