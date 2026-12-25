package dev.paperreader.extensions.sample.source

import dev.paperreader.extensions.api.PaperExtensionContract
import dev.paperreader.extensions.api.SourcePaperRecord
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

private val DOI = Regex("10\\.\\d{4,9}/[-._;()/:a-z0-9]+")

internal fun normalizeDoi(raw: String): String? = raw.trim().lowercase()
    .removePrefix("https://doi.org/")
    .removePrefix("doi:")
    .takeIf { DOI.matches(it) }

/** Maps the `message` object of a Crossref work response, which must describe [requestedDoi]. */
internal fun parseCrossrefWork(message: JSONObject, requestedDoi: String): SourcePaperRecord? {
    val returnedDoi = normalizeDoi(message.optString("DOI")) ?: return null
    require(returnedDoi == requestedDoi) { "Crossref returned a different DOI" }
    val dates = listOf("published-print", "published-online", "issued").map(message::dateParts)
    val publishedDate = dates.firstNotNullOfOrNull(::isoDate)
    return SourcePaperRecord(
        providerRecordId = returnedDoi,
        title = message.optJSONArray("title").firstString()?.take(PaperExtensionContract.MAX_TITLE_CHARACTERS)
            ?: error("Crossref record has no title"),
        authors = message.optJSONArray("author").authors().take(PaperExtensionContract.MAX_AUTHORS),
        subjects = message.optJSONArray("subject").strings().take(PaperExtensionContract.MAX_SUBJECTS).toSet(),
        doi = returnedDoi,
        citationCount = message.optInt("is-referenced-by-count", -1).takeIf { it >= 0 },
        publishedDate = publishedDate,
        publicationYear = dates.firstNotNullOfOrNull { it.firstOrNull() }.takeIf { publishedDate == null && it in 1..9999 },
    )
}

private fun JSONObject.dateParts(key: String): List<Int> {
    val parts = optJSONObject(key)?.optJSONArray("date-parts")?.optJSONArray(0) ?: return emptyList()
    return List(parts.length()) { parts.optInt(it, 0) }
}

/** A date is complete only with a year, month, and day. A missing part is never filled in. */
private fun isoDate(parts: List<Int>): String? =
    if (parts.size == 3) runCatching { LocalDate.of(parts[0], parts[1], parts[2]).toString() }.getOrNull() else null

private fun JSONArray?.firstString(): String? = this?.optString(0)?.trim()?.takeIf(String::isNotBlank)

private fun JSONArray?.strings(): List<String> = buildList {
    val array = this@strings ?: return@buildList
    for (index in 0 until array.length()) array.optString(index).trim().takeIf(String::isNotBlank)?.let(::add)
}

private fun JSONArray?.authors(): List<String> = buildList {
    val array = this@authors ?: return@buildList
    for (index in 0 until array.length()) {
        val author = array.optJSONObject(index) ?: continue
        listOf(author.optString("given"), author.optString("family"))
            .map(String::trim)
            .filter(String::isNotBlank)
            .joinToString(" ")
            .takeIf(String::isNotBlank)
            ?.let(::add)
    }
}
