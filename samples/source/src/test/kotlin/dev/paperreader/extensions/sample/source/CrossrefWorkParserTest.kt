package dev.paperreader.extensions.sample.source

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class CrossrefWorkParserTest {
    private val message: JSONObject
        get() = JSONObject(
            requireNotNull(javaClass.getResource("/crossref-work.json")).readText(),
        ).getJSONObject("message")

    @Test
    fun mapsFixtureToRecord() {
        val record = requireNotNull(parseCrossrefWork(message, SAMPLE_DOI))

        assertEquals(SAMPLE_DOI, record.providerRecordId)
        assertEquals(SAMPLE_DOI, record.doi)
        assertEquals("A sample work", record.title)
        assertEquals(listOf("Ada Example", "Mononym"), record.authors)
        assertEquals(setOf("Computer Science"), record.subjects)
        assertEquals(7, record.citationCount)
        assertEquals("2024-03-09", record.publishedDate)
    }

    @Test
    fun rejectsDifferentDoiAndMissingTitle() {
        assertThrows(IllegalArgumentException::class.java) { parseCrossrefWork(message, "10.5555/other") }
        assertThrows(IllegalStateException::class.java) {
            parseCrossrefWork(message.put("title", JSONArray()), SAMPLE_DOI)
        }
    }

    @Test
    fun leavesMissingOptionalFieldsEmpty() {
        val record = requireNotNull(
            parseCrossrefWork(JSONObject("""{"DOI":"$SAMPLE_DOI","title":["Bare"]}"""), SAMPLE_DOI),
        )

        assertEquals(emptyList<String>(), record.authors)
        assertNull(record.citationCount)
        assertNull(record.publishedDate)
    }

    @Test
    fun keepsOnlyTheYearOfPartialDates() {
        listOf("[2024]", "[2024,5]").forEach { parts ->
            val work = JSONObject("""{"DOI":"$SAMPLE_DOI","title":["T"],"issued":{"date-parts":[$parts]}}""")
            val record = requireNotNull(parseCrossrefWork(work, SAMPLE_DOI))

            assertNull(record.publishedDate)
            assertEquals(2024, record.publicationYear)
        }
    }

    @Test
    fun normalizesOnlyDois() {
        listOf("10.5555/Sample.2024", " https://doi.org/10.5555/SAMPLE.2024 ", "doi:10.5555/sample.2024").forEach {
            assertEquals(SAMPLE_DOI, normalizeDoi(it))
        }
        listOf("attention is all you need", "10.5555/", "10.5555/a b").forEach { assertNull(normalizeDoi(it)) }
    }

    private companion object {
        const val SAMPLE_DOI = "10.5555/sample.2024"
    }
}
