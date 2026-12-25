package dev.paperreader.extensions.sources.dblp

import dev.paperreader.extensions.api.PaperExtensionContract
import dev.paperreader.extensions.api.SourceManifestation
import dev.paperreader.extensions.api.SourcePaperRecord
import dev.paperreader.extensions.api.SourceSearchPage
import java.io.StringReader
import java.net.URI
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.xml.sax.InputSource

internal object DblpParser {
    private const val MAX_MANIFESTATIONS = 20
    private const val MAX_AUTHOR_CHARACTERS = 256
    private const val MAX_URL_CHARACTERS = 2_048

    private val DOI = Regex("10\\.\\d{4,9}/\\S+", RegexOption.IGNORE_CASE)
    private val XML_FEATURES = listOf(
        "http://apache.org/xml/features/nonvalidating/load-external-dtd",
        "http://xml.org/sax/features/external-general-entities",
        "http://xml.org/sax/features/external-parameter-entities",
    )
    private val HOMONYM_NUMBER = Regex("\\s+\\d{4}$")
    private val ARXIV_ID = Regex(
        "(?:\\d{4}\\.\\d{4,5}|[a-z][a-z0-9.-]*/\\d{7})(?:v\\d+)?",
        RegexOption.IGNORE_CASE,
    )

    fun searchPage(requestId: String, limit: Int, offset: Int, body: String): SourceSearchPage {
        val result = (Json.parseToJsonElement(body) as? JsonObject)?.get("result") as? JsonObject
            ?: invalid("dblp search response has no result")
        val hits = result["hits"] as? JsonObject ?: invalid("dblp search response has no hits")
        val total = hits["@total"].text()?.toIntOrNull() ?: invalid("dblp search response has no total")
        val hitElements = hits["hit"].elements()
        val records = hitElements
            .mapNotNull { hit -> ((hit as? JsonObject)?.get("info") as? JsonObject)?.let(::entryFromJson) }
            .mapNotNull(DblpEntry::toRecord)
            .take(limit)
        val nextOffset = offset.toLong() + hitElements.size
        val nextCursor = nextOffset.takeIf { hitElements.isNotEmpty() && it < total }?.toString()
        return SourceSearchPage(requestId, records, nextCursor)
    }

    fun record(body: String, key: String): SourcePaperRecord? {
        val root = parseXml(body).documentElement
        val element = root.childElements().firstOrNull { it.getAttribute("key") == key } ?: return null
        return DblpEntry(
            key = key,
            title = element.childElements("title").firstOrNull()?.textContent,
            authors = element.childElements("author").map { it.textContent },
            electronicEditions = element.childElements("ee").map { it.textContent },
            doi = null,
            year = element.childElements("year").firstOrNull()?.textContent,
        ).toRecord()
    }

    private fun entryFromJson(info: JsonObject): DblpEntry = DblpEntry(
        key = info["key"].text(),
        title = info["title"].text()?.unescape(),
        authors = ((info["authors"] as? JsonObject)?.get("author")).elements().mapNotNull { it.text()?.unescape() },
        electronicEditions = info["ee"].elements().mapNotNull { it.text()?.unescape() },
        doi = info["doi"].text()?.unescape(),
        year = info["year"].text(),
    )

    /** dblp escapes the XML special characters inside its JSON strings. */
    private fun String.unescape(): String = replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

    private fun parseXml(body: String): Document = try {
        DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            isExpandEntityReferences = false
            // Android's parser rejects these features, so the empty entity resolver below also blocks external entities.
            XML_FEATURES.forEach { feature -> runCatching { setFeature(feature, false) } }
        }.newDocumentBuilder().apply {
            setEntityResolver { _, _ -> InputSource(StringReader("")) }
        }.parse(InputSource(StringReader(body)))
    } catch (error: Exception) {
        throw IllegalArgumentException("dblp record response is not valid XML", error)
    }

    private fun Element.childElements(): List<Element> = (0 until childNodes.length)
        .mapNotNull { childNodes.item(it) as? Element }

    private fun Element.childElements(name: String): List<Element> = childElements().filter { it.tagName == name }

    private fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
        ?: ((this as? JsonObject)?.get("text") as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonElement?.elements(): List<JsonElement> = when (this) {
        null -> emptyList()
        is JsonArray -> this
        else -> listOf(this)
    }

    private fun invalid(message: String): Nothing = throw IllegalArgumentException(message)

    private class DblpEntry(
        val key: String?,
        val title: String?,
        val authors: List<String>,
        val electronicEditions: List<String>,
        val doi: String?,
        val year: String?,
    ) {
        fun toRecord(): SourcePaperRecord? {
            val recordKey = key?.takeIf { it.length <= 256 && DblpService.RECORD_KEY.matches(it) } ?: return null
            val recordTitle = title?.trim()
                ?.takeIf { it.isNotEmpty() && it.length <= PaperExtensionContract.MAX_TITLE_CHARACTERS }
                ?: return null
            val links = electronicEditions.mapNotNull(::httpsLinkOrNull).distinct()
            val dois = listOfNotNull(doi?.trim()?.takeIf(DOI::matches)) + links.mapNotNull(::doiFromLink)
            val arxivIds = links.mapNotNull(::arxivIdFromLink)
            return SourcePaperRecord(
                providerRecordId = recordKey,
                title = recordTitle,
                authors = authors
                    .map { it.trim().replace(HOMONYM_NUMBER, "") }
                    .filter { it.isNotEmpty() && it.length <= MAX_AUTHOR_CHARACTERS }
                    .take(PaperExtensionContract.MAX_AUTHORS),
                doi = dois.distinct().singleOrNull(),
                arxivId = arxivIds.distinct().singleOrNull(),
                manifestations = links.take(MAX_MANIFESTATIONS).map { link ->
                    SourceManifestation(type = "other", landingPageUrl = link)
                },
                publicationYear = year?.trim()?.toIntOrNull()?.takeIf { it in 1..9999 },
            )
        }
    }

    private fun httpsLinkOrNull(value: String): String? {
        val trimmed = value.trim()
        if (trimmed.length > MAX_URL_CHARACTERS || !trimmed.startsWith("https://")) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        return trimmed.takeIf { uri.scheme == "https" && !uri.host.isNullOrEmpty() }
    }

    private fun doiFromLink(link: String): String? {
        val uri = URI(link)
        if (uri.host != "doi.org" || uri.rawQuery != null || uri.rawFragment != null) return null
        val path = uri.rawPath?.removePrefix("/") ?: return null
        return path.takeIf { '%' !in it && DOI.matches(it) }
    }

    private fun arxivIdFromLink(link: String): String? {
        val uri = URI(link)
        if (uri.host != "arxiv.org" || uri.rawQuery != null || uri.rawFragment != null) return null
        val path = uri.rawPath ?: return null
        if (!path.startsWith("/abs/")) return null
        return path.removePrefix("/abs/").takeIf(ARXIV_ID::matches)
    }
}
