package dev.paperreader.extensions.sources.openalex

import dev.paperreader.extensions.api.SourceCapability
import dev.paperreader.extensions.api.SourceExtensionDescriptor
import dev.paperreader.extensions.api.SourceGetPaperRequest
import dev.paperreader.extensions.api.SourceIdentifierType
import dev.paperreader.extensions.api.SourceManifestation
import dev.paperreader.extensions.api.SourcePaperRecord
import dev.paperreader.extensions.api.SourcePaperResponse
import dev.paperreader.extensions.api.SourceRole
import dev.paperreader.extensions.api.SourceSearchPage
import dev.paperreader.extensions.api.SourceSearchRequest
import dev.paperreader.extensions.api.SourceSearchSort
import dev.paperreader.extensions.sources.common.PaperSourceService
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.TreeMap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

class OpenAlexService : PaperSourceService() {
    override val hostSignerSha256: String = BuildConfig.PAPERREADER_HOST_SIGNER_SHA256
    override val allowedHosts = setOf("api.openalex.org")
    override val descriptor = SourceExtensionDescriptor(
        packageName = BuildConfig.APPLICATION_ID,
        providerId = "openalex",
        displayName = "OpenAlex",
        minimumRequestIntervalMillis = 1_000,
        capabilities = setOf(SourceCapability.SEARCH, SourceCapability.DETAILS),
        roles = setOf(SourceRole.CONTENT_SOURCE),
        identifierLookupTypes = setOf(SourceIdentifierType.DOI, SourceIdentifierType.PMID),
        supportedSorts = setOf(SourceSearchSort.RELEVANCE),
    )

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun searchSource(request: SourceSearchRequest): SourceSearchPage {
        require(request.sort == SourceSearchSort.RELEVANCE) { "OpenAlex supports relevance sort only" }
        requireFirstPage(request.cursor)
        exactLookupPath(request.query)?.let { path ->
            return SourceSearchPage(request.requestId, listOfNotNull(lookup(request.requestId, path)), null)
        }
        val root = json.parseToJsonElement(get(request.requestId, searchUrl(request.query, request.limit))).jsonObject
        return searchPage(request.requestId, root, request.limit)
    }

    override suspend fun getPaperSource(request: SourceGetPaperRequest): SourcePaperResponse {
        val path = exactLookupPath(request.providerRecordId)
        require(path != null) { "OpenAlex work ID, DOI, or PMID required" }
        return SourcePaperResponse(request.requestId, lookup(request.requestId, path))
    }

    private suspend fun lookup(requestId: String, path: String): SourcePaperRecord? = try {
        record(json.parseToJsonElement(get(requestId, "$BASE/works/$path?select=$SELECT_FIELDS")))
    } catch (_: SourceNotFoundException) {
        null
    }

    internal companion object {
        const val BASE = "https://api.openalex.org"
        const val SELECT_FIELDS =
            "id,doi,title,display_name,publication_date,authorships,ids,abstract_inverted_index,locations"
        const val CURSOR_NEEDS_KEY = "OpenAlex paging past the first page needs a free API key"
        const val MAX_ABSTRACT_WORD_POSITION = 100_000
        const val MAX_ABSTRACT_CHARACTERS = 32 * 1024
        const val MAX_TITLE_CHARACTERS = 512
        const val MAX_AUTHORS = 100
        const val MAX_AUTHOR_CHARACTERS = 256
        const val MAX_MANIFESTATIONS = 20
        const val MAX_URL_CHARACTERS = 2_048
        const val MAX_LICENSE_CHARACTERS = 512
        const val MAX_VERSION_CHARACTERS = 64
        val WORK_ID = Regex("(?i)W[1-9]\\d{0,14}")
        val DOI_IDENTIFIER = Regex("(?i)(?:doi:\\s*|https?://(?:dx\\.)?doi\\.org/)?(10\\.\\d{4,9}/\\S+)")
        val PMID_IDENTIFIER = Regex("(?i)pmid:\\s*([1-9]\\d{0,9})")
        val PMID = Regex("[1-9]\\d{0,9}")
        val PMCID = Regex("PMC[1-9]\\d{0,9}", RegexOption.IGNORE_CASE)
        val ARXIV_ID = Regex("(?:\\d{4}\\.\\d{4,5}|[a-z][a-z0-9.-]*/\\d{7})(?:v\\d+)?", RegexOption.IGNORE_CASE)
        val ISO_DATE = Regex("\\d{4}-\\d{2}-\\d{2}")

        fun exactLookupPath(value: String): String? {
            val text = value.trim()
            DOI_IDENTIFIER.matchEntire(text)?.let { match ->
                return "doi:${encode(match.groupValues[1].lowercase())}"
            }
            PMID_IDENTIFIER.matchEntire(text)?.let { match ->
                return "pmid:${match.groupValues[1]}"
            }
            return text.takeIf(WORK_ID::matches)?.uppercase()
        }

        fun searchUrl(query: String, limit: Int): String =
            "$BASE/works?search=${encode(query.trim())}&per_page=$limit&select=$SELECT_FIELDS"

        fun requireFirstPage(cursor: String?) {
            if (cursor != null) throw PaperSourceService.SourceUnavailableException(CURSOR_NEEDS_KEY)
        }

        fun searchPage(requestId: String, root: JsonObject, limit: Int): SourceSearchPage {
            val results = root["results"] as? JsonArray
                ?: throw IllegalArgumentException("OpenAlex response has no results array")
            return SourceSearchPage(requestId, results.mapNotNull(::record).take(limit), null)
        }

        fun record(element: JsonElement): SourcePaperRecord? {
            val value = element as? JsonObject ?: return null
            val id = value.text("id")?.substringAfterLast('/')?.takeIf(WORK_ID::matches)?.uppercase()
                ?: return null
            val title = (value.text("title") ?: value.text("display_name"))
                ?.trim()
                ?.take(MAX_TITLE_CHARACTERS)
                ?.takeIf(String::isNotBlank)
                ?: return null
            val ids = value["ids"] as? JsonObject
            return runCatching {
                SourcePaperRecord(
                    providerRecordId = id,
                    title = title,
                    abstractText = abstractText(value["abstract_inverted_index"] as? JsonObject),
                    authors = authors(value["authorships"] as? JsonArray),
                    doi = (value.text("doi") ?: ids?.text("doi"))?.normalizedDoi(),
                    arxivId = ids?.text("arxiv")?.substringAfter("/abs/", "")?.takeIf(ARXIV_ID::matches),
                    pmid = ids?.text("pmid")?.trimEnd('/')?.substringAfterLast('/')?.takeIf(PMID::matches),
                    pmcid = ids?.text("pmcid")?.pmcidOrNull(),
                    publishedDate = value.text("publication_date")?.takeIf(ISO_DATE::matches),
                    manifestations = manifestations(value["locations"] as? JsonArray),
                )
            }.getOrNull()
        }

        fun abstractText(index: JsonObject?): String? {
            val entries = index ?: return null
            val words = TreeMap<Int, String>()
            for ((word, positions) in entries) {
                if (word.isBlank()) continue
                for (position in (positions as? JsonArray).orEmpty()) {
                    val offset = (position as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: continue
                    if (offset in 0..MAX_ABSTRACT_WORD_POSITION) words[offset] = word
                }
            }
            return words.values.joinToString(" ")
                .take(MAX_ABSTRACT_CHARACTERS)
                .trim()
                .takeIf(String::isNotBlank)
        }

        private fun authors(entries: JsonArray?): List<String> = entries.orEmpty().mapNotNull { entry ->
            val authorship = entry as? JsonObject ?: return@mapNotNull null
            ((authorship["author"] as? JsonObject)?.text("display_name") ?: authorship.text("raw_author_name"))
                ?.trim()
                ?.take(MAX_AUTHOR_CHARACTERS)
                ?.takeIf(String::isNotBlank)
        }.take(MAX_AUTHORS)

        private fun manifestations(locations: JsonArray?): List<SourceManifestation> =
            locations.orEmpty().mapNotNull { element ->
                val location = element as? JsonObject ?: return@mapNotNull null
                if (location.flag("is_oa") != true) return@mapNotNull null
                val pdfUrl = location.text("pdf_url")?.httpsUrlOrNull() ?: return@mapNotNull null
                val version = location.text("version")
                runCatching {
                    SourceManifestation(
                        type = version.manifestationType(),
                        version = version?.takeIf { it.length <= MAX_VERSION_CHARACTERS },
                        landingPageUrl = location.text("landing_page_url")?.httpsUrlOrNull(),
                        pdfUrl = pdfUrl,
                        license = location.text("license")
                            ?.takeIf { it.isNotBlank() && it.length <= MAX_LICENSE_CHARACTERS },
                    )
                }.getOrNull()
            }.distinctBy(SourceManifestation::pdfUrl).take(MAX_MANIFESTATIONS)

        private fun String?.manifestationType(): String = when (this) {
            "submittedVersion" -> "preprint"
            "acceptedVersion" -> "accepted_manuscript"
            "publishedVersion" -> "version_of_record"
            else -> "other"
        }

        private fun String.normalizedDoi(): String? =
            DOI_IDENTIFIER.matchEntire(trim())?.groupValues?.get(1)?.lowercase()

        private fun String.pmcidOrNull(): String? {
            val tail = trimEnd('/').substringAfterLast('/')
            val candidate = if (tail.startsWith("PMC", ignoreCase = true)) tail.uppercase() else "PMC$tail"
            return candidate.takeIf(PMCID::matches)
        }

        private fun String.httpsUrlOrNull(): String? = takeIf { it.length <= MAX_URL_CHARACTERS }?.takeIf { value ->
            runCatching {
                val uri = URI(value)
                uri.scheme.equals("https", ignoreCase = true) && uri.userInfo == null && !uri.host.isNullOrBlank()
            }.getOrDefault(false)
        }

        private fun JsonObject.text(key: String): String? =
            (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

        private fun JsonObject.flag(key: String): Boolean? =
            (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull

        private fun encode(value: String): String =
            URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")
    }
}
