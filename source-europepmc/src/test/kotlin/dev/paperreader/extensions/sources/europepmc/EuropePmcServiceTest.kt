package dev.paperreader.extensions.sources.europepmc

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EuropePmcServiceTest {
    @Test
    fun `labelled DOI becomes a quoted exact query`() {
        listOf("doi:10.1000/Biomed(1)", "https://doi.org/10.1000/biomed(1)", "DOI: 10.1000/biomed(1)").forEach { raw ->
            assertEquals("DOI:\"10.1000/biomed(1)\"", with(EuropePmcService) { raw.exactQuery() })
        }
    }

    @Test
    fun `trusted PDF is found after an untrusted one`() {
        val json = resource("europe-pmc-work.json").replace(
            "\"fullTextUrl\": [{",
            "\"fullTextUrl\": [{\"documentStyle\": \"pdf\", \"url\": \"https://example.org/x.pdf\"}, {",
        )

        assertEquals(
            "https://europepmc.org/articles/PMC1234567/bin/paper.pdf",
            EuropePmcService.record(Json.parseToJsonElement(json))!!.manifestations.single().pdfUrl,
        )
    }

    @Test
    fun `open access record keeps trusted full text and biomedical identifiers`() {
        val record = EuropePmcService.record(Json.parseToJsonElement(resource("europe-pmc-work.json")))

        requireNotNull(record)
        assertEquals("12345678", record.pmid)
        assertEquals("PMC1234567", record.pmcid)
        assertEquals("https://europepmc.org/articles/PMC1234567/bin/paper.pdf", record.manifestations.single().pdfUrl)
    }

    @Test
    fun `untrusted full text host is not exposed even when record says open access`() {
        val hostile = resource("europe-pmc-work.json").replace("https://europepmc.org/", "https://evil.example/")
        val record = EuropePmcService.record(Json.parseToJsonElement(hostile))
        assertNull(requireNotNull(record).manifestations.single().pdfUrl)
    }

    @Test
    fun `preprint server records are not labelled version of record`() {
        val preprint = resource("europe-pmc-work.json").replace("\"MED\"", "\"PPR\"")
        val record = requireNotNull(EuropePmcService.record(Json.parseToJsonElement(preprint)))
        assertEquals("preprint", record.manifestations.single().type)
    }

    @Test
    fun `oversized fields are bounded instead of failing the page`() {
        val json = resource("europe-pmc-work.json")
            .replace("A biomedical paper", "t".repeat(513))
            .replace("Verified abstract.", "a".repeat(32 * 1024 + 1))
            .replace("Grace Hopper", "n".repeat(257))
        val record = requireNotNull(EuropePmcService.record(Json.parseToJsonElement(json)))
        assertEquals(512, record.title.length)
        assertEquals(32 * 1024, record.abstractText?.length)
        assertEquals(256, record.authors.single().length)
    }

    private fun resource(name: String): String =
        requireNotNull(javaClass.getResource("/$name")).readText()
}
