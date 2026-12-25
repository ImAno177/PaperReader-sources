package dev.paperreader.extensions.sources.crossref

import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CrossrefServiceTest {
    @Test
    fun `partial dates keep only the year`() {
        listOf("[2024]", "[2024,5]").forEach { parts ->
            val root = Json.parseToJsonElement(
                """{"DOI":"10.1000/example","title":["T"],"issued":{"date-parts":[$parts]}}""",
            ).jsonObject
            val record = requireNotNull(CrossrefService.record(root, "10.1000/example"))

            assertEquals(null, record.publishedDate)
            assertEquals(2024, record.publicationYear)
        }
    }

    @Test
    fun `exact DOI record normalizes JATS metadata and date`() {
        val root = Json.parseToJsonElement(resource("crossref-work.json")).jsonObject
        val record = CrossrefService.record(root, "10.1000/example")

        requireNotNull(record)
        assertEquals("A readable title", record.title)
        assertEquals("An abstract with markup.", record.abstractText)
        assertEquals(listOf("Ada Lovelace"), record.authors)
        assertEquals("2025-02-03", record.publishedDate)
    }

    @Test
    fun `mismatched DOI is rejected instead of contaminating identity`() {
        val root = Json.parseToJsonElement(resource("crossref-work.json")).jsonObject
        assertThrows(IllegalArgumentException::class.java) {
            CrossrefService.record(root, "10.1000/different")
        }
    }

    @Test
    fun `publication date uses ASCII digits in every device locale`() {
        val root = Json.parseToJsonElement(resource("crossref-work.json")).jsonObject
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG"))
            assertEquals("2025-02-03", CrossrefService.record(root, "10.1000/example")?.publishedDate)
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun `oversized title is bounded`() {
        val json = resource("crossref-work.json").replace("A readable", "t".repeat(600))
        val record = CrossrefService.record(Json.parseToJsonElement(json).jsonObject, "10.1000/example")
        assertEquals(512, record?.title?.length)
    }

    private fun resource(name: String): String =
        requireNotNull(javaClass.getResource("/$name")).readText()
}
