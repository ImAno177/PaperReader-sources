package dev.paperreader.extensions.sources.inspire

import dev.paperreader.extensions.api.PaperExtensionContract
import dev.paperreader.extensions.api.SourceCapability
import dev.paperreader.extensions.api.SourceExtensionDescriptor
import dev.paperreader.extensions.api.SourceGetPaperRequest
import dev.paperreader.extensions.api.SourceIdentifierType
import dev.paperreader.extensions.api.SourceManifestation
import dev.paperreader.extensions.api.SourcePaperRecord
import dev.paperreader.extensions.api.SourcePaperRelation
import dev.paperreader.extensions.api.SourcePaperResponse
import dev.paperreader.extensions.api.SourceRelatedPapersRequest
import dev.paperreader.extensions.api.SourceRole
import dev.paperreader.extensions.api.SourceSearchPage
import dev.paperreader.extensions.api.SourceSearchRequest
import dev.paperreader.extensions.api.SourceSearchSort
import dev.paperreader.extensions.sources.common.PaperSourceService
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

class InspireService : PaperSourceService() {
    override val hostSignerSha256: String = BuildConfig.PAPERREADER_HOST_SIGNER_SHA256
    override val allowedHosts = setOf("inspirehep.net")
    override val descriptor = SourceExtensionDescriptor(
        packageName = BuildConfig.APPLICATION_ID,
        providerId = "inspire",
        displayName = "INSPIRE-HEP",
        minimumRequestIntervalMillis = 340,
        capabilities = setOf(
            SourceCapability.SEARCH,
            SourceCapability.DETAILS,
            SourceCapability.PDF_LINK,
            SourceCapability.CITATION_GRAPH,
        ),
        roles = setOf(SourceRole.CONTENT_SOURCE),
        identifierLookupTypes = setOf(SourceIdentifierType.DOI, SourceIdentifierType.ARXIV),
        supportedSorts = setOf(SourceSearchSort.RELEVANCE, SourceSearchSort.NEWEST),
    )

    override suspend fun searchSource(request: SourceSearchRequest): SourceSearchPage {
        val sort = sortParameter(request.sort)
        val term = InspireService.searchTerm(request.query)
        val page = InspireService.pageOf(request.cursor)
        if (term == null || page == null || !InspireService.pageWithinWindow(page, request.limit)) {
            return emptyPage(request.requestId)
        }
        val root = fetchRoot(request.requestId, InspireService.literatureUrl(term, request.limit, page, sort, InspireService.SEARCH_FIELDS))
        return InspireService.searchPage(request.requestId, root, page, request.limit)
    }

    override suspend fun getPaperSource(request: SourceGetPaperRequest): SourcePaperResponse {
        require(InspireService.isRecordId(request.providerRecordId)) { "INSPIRE record ID required" }
        val root = fetchRoot(request.requestId, InspireService.recordUrl(request.providerRecordId, InspireService.SEARCH_FIELDS))
        return SourcePaperResponse(request.requestId, root?.let { InspireService.record(it) })
    }

    override suspend fun getRelatedPapersSource(request: SourceRelatedPapersRequest): SourceSearchPage {
        val recid = resolveRecordId(request) ?: return emptyPage(request.requestId)
        return when (request.relation) {
            SourcePaperRelation.REFERENCES -> referencesPage(request, recid)
            SourcePaperRelation.CITATIONS -> citationsPage(request, recid)
        }
    }

    private suspend fun referencesPage(request: SourceRelatedPapersRequest, recid: String): SourceSearchPage {
        val offset = InspireService.offsetOf(request.cursor) ?: return emptyPage(request.requestId)
        val root = fetchRoot(request.requestId, InspireService.recordUrl(recid, InspireService.REFERENCE_FIELDS))
            ?: return emptyPage(request.requestId)
        val ids = InspireService.referencedRecordIds(root)
        if (offset >= ids.size) return emptyPage(request.requestId)
        val slice = ids.subList(offset, minOf(ids.size, offset + request.limit))
        val batch = fetchRoot(
            request.requestId,
            InspireService.literatureUrl(InspireService.recordBatchQuery(slice), slice.size, 1, null, InspireService.SEARCH_FIELDS),
        )
        val next = (offset + slice.size).takeIf { it < ids.size }?.toString()
        return SourceSearchPage(request.requestId, InspireService.orderedRecords(slice, batch), next)
    }

    private suspend fun citationsPage(request: SourceRelatedPapersRequest, recid: String): SourceSearchPage {
        val page = InspireService.pageOf(request.cursor)
        if (page == null || !InspireService.pageWithinWindow(page, request.limit)) return emptyPage(request.requestId)
        val root = fetchRoot(
            request.requestId,
            InspireService.literatureUrl("refersto:recid:$recid", request.limit, page, "mostrecent", InspireService.SEARCH_FIELDS),
        )
        return InspireService.searchPage(request.requestId, root, page, request.limit)
    }

    private suspend fun resolveRecordId(request: SourceRelatedPapersRequest): String? {
        request.providerRecordId?.let { id ->
            require(InspireService.isRecordId(id)) { "INSPIRE record ID required" }
            return id
        }
        val identifier = request.identifier ?: return null
        if (request.identifierType != SourceIdentifierType.DOI && request.identifierType != SourceIdentifierType.ARXIV) {
            return null
        }
        val term = InspireService.searchTerm(identifier) ?: return null
        val root = fetchRoot(request.requestId, InspireService.literatureUrl(term, 1, 1, null, InspireService.CONTROL_NUMBER_FIELDS))
            ?: return null
        return InspireService.hitsOf(root).firstNotNullOfOrNull { hit ->
            val metadata = (hit as? JsonObject)?.get("metadata") as? JsonObject
            metadata?.get("control_number")?.let { InspireService.intOf(it) }?.toString()?.takeIf { InspireService.isRecordId(it) }
        }
    }

    private suspend fun fetchRoot(requestId: String, url: String): JsonObject? = try {
        InspireService.parseRoot(get(requestId, url))
    } catch (_: SourceNotFoundException) {
        null
    }

    private fun sortParameter(sort: SourceSearchSort): String? = when (sort) {
        SourceSearchSort.RELEVANCE -> null
        SourceSearchSort.NEWEST -> "mostrecent"
        SourceSearchSort.OLDEST -> throw IllegalArgumentException("INSPIRE does not sort oldest first")
    }

    private fun emptyPage(requestId: String) = SourceSearchPage(requestId, emptyList(), null)

    internal companion object {
        const val BASE = "https://inspirehep.net/api"
        const val SEARCH_FIELDS =
            "titles,abstracts,authors.full_name,arxiv_eprints,dois,control_number,citation_count,earliest_date," +
                "preprint_date,publication_info,inspire_categories,keywords,documents"
        const val REFERENCE_FIELDS = "references.record"
        const val CONTROL_NUMBER_FIELDS = "control_number"
        const val MAX_RESULT_WINDOW = 10_000
        private const val REFERENCE_KEY = "\$ref"
        private const val MAX_MANIFESTATIONS = 20
        private val RECORD_ID = Regex("[1-9]\\d{0,9}")
        private val RECORD_URL = Regex("https://inspirehep\\.net/api/literature/([1-9]\\d{0,9})")
        private val DATE = Regex("\\d{4}(-\\d{2}){0,2}")
        private val DOI_PATTERN = Regex("10\\.\\d{4,9}/[^\\s\"\\\\]+", RegexOption.IGNORE_CASE)
        private val ARXIV_ID = Regex("(?:\\d{4}\\.\\d{4,5}|[a-z][a-z0-9.-]*/\\d{7})", RegexOption.IGNORE_CASE)
        private val ARXIV_VERSION = Regex("v\\d+$")
        private val DOI_PREFIXES = listOf("doi:", "https://doi.org/", "http://doi.org/", "https://dx.doi.org/", "http://dx.doi.org/")
        private val ARXIV_PREFIXES = listOf("arxiv:", "https://arxiv.org/abs/", "http://arxiv.org/abs/")
        private val BOOLEAN_OPERATORS = setOf("and", "or", "not")

        fun isRecordId(value: String): Boolean = RECORD_ID.matches(value)

        fun parseRoot(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

        fun pageOf(cursor: String?): Int? = if (cursor == null) 1 else cursor.toIntOrNull()?.takeIf { it >= 1 }

        fun offsetOf(cursor: String?): Int? = if (cursor == null) 0 else cursor.toIntOrNull()?.takeIf { it >= 0 }

        fun pageWithinWindow(page: Int, limit: Int): Boolean =
            page >= 1 && limit >= 1 && page.toLong() * limit <= MAX_RESULT_WINDOW

        fun searchTerm(query: String): String? {
            val text = query.trim()
            doiOf(text)?.let { return "doi:\"$it\"" }
            arxivIdOf(text)?.let { id -> return if ('/' in id) "arxiv:\"$id\"" else "arxiv:$id" }
            val words = text.replace(Regex("[^\\p{L}\\p{N}\\s]"), " ").trim().split(Regex("\\s+"))
                .filter { it.isNotEmpty() && it.lowercase() !in BOOLEAN_OPERATORS }
            return words.takeIf { it.isNotEmpty() }?.joinToString(" ")
        }

        fun literatureUrl(query: String, size: Int, page: Int, sort: String?, fields: String): String {
            val parameters = buildList {
                add("q" to query)
                add("size" to size.toString())
                add("page" to page.toString())
                sort?.let { add("sort" to it) }
                add("fields" to fields)
            }
            return "$BASE/literature?" + parameters.joinToString("&") { (key, value) -> "$key=${encode(value)}" }
        }

        fun recordUrl(recid: String, fields: String): String = "$BASE/literature/$recid?fields=${encode(fields)}"

        fun recordBatchQuery(ids: List<String>): String = ids.joinToString(" or ") { "recid:$it" }

        fun referencedRecordIds(root: JsonObject): List<String> {
            val metadata = root["metadata"] as? JsonObject ?: return emptyList()
            return metadata.objects("references").mapNotNull { reference ->
                (reference["record"] as? JsonObject)?.text(REFERENCE_KEY)?.let { RECORD_URL.matchEntire(it)?.groupValues?.get(1) }
            }.distinct()
        }

        fun orderedRecords(ids: List<String>, root: JsonObject?): List<SourcePaperRecord> {
            val byId = hitsOf(root).mapNotNull(::record).associateBy { it.providerRecordId }
            return ids.mapNotNull { byId[it] }
        }

        fun searchPage(requestId: String, root: JsonObject?, page: Int, limit: Int): SourceSearchPage {
            if (root == null) return SourceSearchPage(requestId, emptyList(), null)
            val hits = hitsOf(root)
            val total = totalOf(root)
            val hasMore = hits.size >= limit && total != null && page.toLong() * limit < total && pageWithinWindow(page + 1, limit)
            return SourceSearchPage(
                requestId,
                hits.mapNotNull(::record).take(limit),
                (page + 1).takeIf { hasMore }?.toString(),
            )
        }

        fun record(element: JsonElement): SourcePaperRecord? {
            val metadata = (element as? JsonObject)?.get("metadata") as? JsonObject ?: return null
            val id = metadata["control_number"]?.let(::intOf)?.toString()?.takeIf(RECORD_ID::matches) ?: return null
            val title = title(metadata) ?: return null
            return runCatching {
                SourcePaperRecord(
                    providerRecordId = id,
                    title = title,
                    abstractText = abstractText(metadata),
                    authors = authors(metadata),
                    subjects = subjects(metadata),
                    doi = metadata.objects("dois").firstNotNullOfOrNull { entry ->
                        entry.text("value")?.trim()?.takeIf(DOI_PATTERN::matches)
                    },
                    arxivId = metadata.objects("arxiv_eprints").firstNotNullOfOrNull { entry ->
                        entry.text("value")?.trim()?.takeIf(ARXIV_ID::matches)
                    },
                    citationCount = metadata["citation_count"]?.let(::intOf)?.takeIf { it >= 0 },
                    publishedDate = publishedDate(metadata),
                    manifestations = metadata.objects("documents").mapNotNull(::manifestation).take(MAX_MANIFESTATIONS),
                )
            }.getOrNull()
        }

        fun isoDate(value: String?): String? {
            val text = value?.trim()?.takeIf(DATE::matches) ?: return null
            val full = when (text.count { it == '-' }) {
                0 -> "$text-01-01"
                1 -> "$text-01"
                else -> text
            }
            return runCatching { LocalDate.parse(full).toString() }.getOrNull()
        }

        private fun hitsOf(root: JsonObject?): List<JsonElement> =
            ((root?.get("hits") as? JsonObject)?.get("hits") as? JsonArray).orEmpty()

        private fun totalOf(root: JsonObject): Int? {
            val total = (root["hits"] as? JsonObject)?.get("total")
            return intOf(total ?: return null) ?: ((total as? JsonObject)?.get("value")?.let(::intOf))
        }

        private fun title(metadata: JsonObject): String? {
            val titles = metadata.objects("titles").mapNotNull { entry ->
                entry.text("title")?.trim()?.takeIf(String::isNotEmpty)?.let { entry.text("source") to it }
            }
            return (titles.firstOrNull { it.first == null } ?: titles.firstOrNull())?.second
                ?.takeIf { it.length <= PaperExtensionContract.MAX_TITLE_CHARACTERS }
        }

        private fun abstractText(metadata: JsonObject): String? = metadata.objects("abstracts")
            .filter { entry -> entry.text("source").let { it == "arXiv" || it == "CERN" } }
            .firstNotNullOfOrNull { entry ->
                entry.text("value")?.trim()?.takeIf {
                    it.isNotEmpty() && it.length <= PaperExtensionContract.MAX_ABSTRACT_CHARACTERS
                }
            }

        private fun authors(metadata: JsonObject): List<String> = metadata.objects("authors")
            .mapNotNull { author -> author.text("full_name")?.trim()?.takeIf { it.isNotEmpty() && it.length <= 256 } }
            .take(PaperExtensionContract.MAX_AUTHORS)

        private fun subjects(metadata: JsonObject): Set<String> {
            val values = metadata.objects("inspire_categories").mapNotNull { it.text("term") } +
                metadata.objects("arxiv_eprints").flatMap { it.strings("categories") } +
                metadata.objects("keywords").filter(::isUsableKeyword).mapNotNull { it.text("value") }
            return values.map(String::trim)
                .filter { it.isNotEmpty() && it.length <= 256 }
                .distinct()
                .take(PaperExtensionContract.MAX_SUBJECTS)
                .toSet()
        }

        private fun isUsableKeyword(keyword: JsonObject): Boolean {
            val source = keyword.text("source")
            return source == null || source == "author" || keyword.text("schema") == "INSPIRE"
        }

        private fun publishedDate(metadata: JsonObject): String? =
            isoDate(metadata.text("earliest_date"))
                ?: isoDate(metadata.text("preprint_date"))
                ?: metadata.objects("publication_info").firstNotNullOfOrNull { info ->
                    info["year"]?.let(::intOf)?.let { isoDate(it.toString()) }
                }

        private fun manifestation(document: JsonObject): SourceManifestation? {
            if (document.bool("fulltext") != true || document.bool("hidden") == true) return null
            val url = document.text("url")?.trim()?.takeIf(::isHttpsUrl) ?: return null
            val license = document["license"] as? JsonObject
            val licenseText = license?.text("license")?.takeIf(String::isNotBlank)
                ?: license?.text("url")?.takeIf(String::isNotBlank)
            return runCatching {
                SourceManifestation(
                    type = if (URI(url).host.equals("arxiv.org", ignoreCase = true)) "preprint" else "other",
                    pdfUrl = url,
                    license = licenseText,
                )
            }.getOrNull()
        }

        private fun isHttpsUrl(value: String): Boolean = runCatching {
            val uri = URI(value)
            uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null
        }.getOrDefault(false)

        private fun doiOf(text: String): String? = text.stripPrefixes(DOI_PREFIXES).takeIf(DOI_PATTERN::matches)

        private fun arxivIdOf(text: String): String? =
            text.stripPrefixes(ARXIV_PREFIXES).replace(ARXIV_VERSION, "").takeIf(ARXIV_ID::matches)

        private fun String.stripPrefixes(prefixes: List<String>): String {
            val prefix = prefixes.firstOrNull { regionMatches(0, it, 0, it.length, ignoreCase = true) } ?: return this
            return substring(prefix.length).trim()
        }

        private fun intOf(element: JsonElement): Int? = (element as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull

        private fun JsonObject.objects(key: String): List<JsonObject> =
            (this[key] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

        private fun JsonObject.strings(key: String): List<String> =
            (this[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content }

        private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

        private fun JsonObject.bool(key: String): Boolean? =
            (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull

        private fun encode(value: String): String =
            URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")
    }
}
