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
    return SourcePaperRecord(
        providerRecordId = returnedDoi,
        title = message.optJSONArray("title").firstString()?.take(PaperExtensionContract.MAX_TITLE_CHARACTERS)
            ?: error("Crossref record has no title"),
        authors = message.optJSONArray("author").authors().take(PaperExtensionContract.MAX_AUTHORS),
        subjects = message.optJSONArray("subject").strings().take(PaperExtensionContract.MAX_SUBJECTS).toSet(),
        doi = returnedDoi,
        citationCount = message.optInt("is-referenced-by-count", -1).takeIf { it >= 0 },
        publishedDate = message.dateParts("published-print") ?: message.dateParts("published-online")
            ?: message.dateParts("issued"),
    )
}

private fun JSONObject.dateParts(key: String): String? {
    val parts = optJSONObject(key)?.optJSONArray("date-parts")?.optJSONArray(0) ?: return null
    val year = parts.optInt(0, -1).takeIf { it > 0 } ?: return null
    val month = parts.optInt(1, 1).coerceIn(1, 12)
    val day = parts.optInt(2, 1).coerceIn(1, 31)
    return runCatching { LocalDate.of(year, month, day).toString() }.getOrNull()
}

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
