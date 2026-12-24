package dev.paperreader.extensions.sources.semanticscholar

import dev.paperreader.extensions.api.SourceCapability
import dev.paperreader.extensions.api.SourceExtensionDescriptor
import dev.paperreader.extensions.api.SourceGetPaperRequest
import dev.paperreader.extensions.api.SourceIdentifierType
import dev.paperreader.extensions.api.SourcePaperRecord
import dev.paperreader.extensions.api.SourcePaperRelation
import dev.paperreader.extensions.api.SourcePaperResponse
import dev.paperreader.extensions.api.SourceRelatedPapersRequest
import dev.paperreader.extensions.api.SourceRole
import dev.paperreader.extensions.api.SourceSearchPage
import dev.paperreader.extensions.api.SourceSearchRequest
import dev.paperreader.extensions.api.SourceSearchSort
import dev.paperreader.extensions.sources.common.PaperSourceService
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class SemanticScholarService : PaperSourceService() {
    override val hostSignerSha256: String = BuildConfig.PAPERREADER_HOST_SIGNER_SHA256
    override val allowedHosts = setOf("api.semanticscholar.org")
    override val descriptor = SourceExtensionDescriptor(
        packageName = BuildConfig.APPLICATION_ID,
        providerId = "semanticscholar",
        displayName = "Semantic Scholar",
        minimumRequestIntervalMillis = 1_000,
        capabilities = setOf(SourceCapability.SEARCH, SourceCapability.DETAILS, SourceCapability.CITATION_GRAPH),
        roles = setOf(SourceRole.SEARCH_ENGINE),
        identifierLookupTypes = emptySet(),
        supportedSorts = setOf(SourceSearchSort.RELEVANCE),
    )

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun searchSource(request: SourceSearchRequest): SourceSearchPage {
        require(request.sort == SourceSearchSort.RELEVANCE) { "Semantic Scholar supports relevance sort only" }
        val offset = request.cursor?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val fields = "paperId,title,abstract,authors,year,publicationDate,externalIds,citationCount"
        if (offset == 0 && isTitleLikeQuery(request.query)) {
            val titleQuery = request.query.trim().removeSurrounding("\"").trim()
            val titleMatch = runCatching {
                json.parseToJsonElement(
                    get(
                        request.requestId,
                        "$BASE/paper/search/match?query=${encode(titleQuery)}&fields=$fields",
                    ),
                ).jsonObject["data"]?.jsonArray?.firstOrNull()?.let(::record)
            }.getOrElse { error ->
                if (error is SourceNotFoundException) null else throw error
            }
            if (titleMatch != null) {
                return SourceSearchPage(request.requestId, listOf(titleMatch), null)
            }
        }
        val root = json.parseToJsonElement(
            get(
                request.requestId,
                "$BASE/paper/search?query=${encode(request.query)}&offset=$offset&limit=${request.limit}&fields=$fields",
            ),
        ).jsonObject
        val records = root["data"]?.jsonArray.orEmpty().mapNotNull(::record).take(request.limit)
        val nextCursor = root["next"]?.jsonPrimitive?.contentOrNull
            ?.toIntOrNull()
            ?.takeIf { it > offset }
            ?.toString()
        return SourceSearchPage(request.requestId, records, nextCursor)
    }

    override suspend fun getPaperSource(request: SourceGetPaperRequest): SourcePaperResponse {
        require(PAPER_ID.matches(request.providerRecordId)) { "Semantic Scholar paper ID required" }
        val fields = "paperId,title,abstract,authors,year,publicationDate,externalIds,citationCount"
        val result = try {
            record(json.parseToJsonElement(get(request.requestId, "$BASE/paper/${request.providerRecordId}?fields=$fields")))
        } catch (_: SourceNotFoundException) {
            null
        }
        return SourcePaperResponse(request.requestId, result)
    }

    override suspend fun getRelatedPapersSource(request: SourceRelatedPapersRequest): SourceSearchPage {
        val offset = request.cursor?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val root = try {
            json.parseToJsonElement(get(request.requestId, relatedPapersUrl(request, offset)))
        } catch (_: SourceNotFoundException) {
            return SourceSearchPage(request.requestId, emptyList(), null)
        }
        return relatedPapersPage(request.requestId, request.relation, offset, request.limit, root)
    }

    internal companion object {
    /** Prefer Semantic Scholar's closest-title endpoint for title-shaped natural language. */
    fun isTitleLikeQuery(query: String): Boolean {
        val normalized = query.trim().removeSurrounding("\"").trim()
        if (normalized.isEmpty() || normalized.contains(Regex("https?://|10\\.\\d{4,9}/|arxiv:"))) return false
        val tokens = normalized.split(Regex("\\s+")).filter(String::isNotBlank)
        return tokens.size >= 4 && tokens.any { it.lowercase() in TITLE_STOP_WORDS }
    }

    fun record(element: JsonElement): SourcePaperRecord? {
        val value = element.jsonObject
        val id = value["paperId"]?.jsonPrimitive?.contentOrNull
            ?.trim()
            ?.takeIf(PAPER_ID::matches)
            ?: return null
        val title = value["title"]?.jsonPrimitive?.contentOrNull
            ?.trim()
            ?.takeIf(String::isNotBlank)
            ?: return null
        val externalIds = value["externalIds"]?.jsonObject
        val doi = externalIds?.get("DOI")?.jsonPrimitive?.contentOrNull?.normalizeDoi()
        val arxivId = externalIds?.get("ArXiv")?.jsonPrimitive?.contentOrNull
            ?.trim()
            ?.takeIf(String::isNotBlank)
        val pmid = externalIds?.get("PubMed")?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.matches(Regex("[1-9]\\d{0,9}")) }
        val pmcid = externalIds?.get("PubMedCentral")?.jsonPrimitive?.contentOrNull
            ?.uppercase()
            ?.takeIf { it.matches(Regex("PMC[1-9]\\d{0,9}")) }
        val publishedDate = value["publicationDate"]?.jsonPrimitive?.contentOrNull
            ?.takeIf(ISO_DATE::matches)
            ?: value["year"]?.jsonPrimitive?.intOrNull
                ?.takeIf { it in 1..9999 }
                ?.let { "%04d-01-01".format(it) }
        val authors = value["authors"]?.jsonArray.orEmpty().mapNotNull { author ->
            author.jsonObject["name"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf(String::isNotBlank)
        }
        return SourcePaperRecord(
            providerRecordId = id,
            title = title,
            abstractText = value["abstract"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf(String::isNotBlank),
            authors = authors.take(100),
            doi = doi,
            arxivId = arxivId,
            pmid = pmid,
            pmcid = pmcid,
            citationCount = value["citationCount"]?.jsonPrimitive?.intOrNull?.takeIf { it >= 0 },
            publishedDate = publishedDate,
        )
    }

    fun relatedPapersUrl(request: SourceRelatedPapersRequest, offset: Int): String {
        val paperId = request.providerRecordId?.let { id ->
            require(PAPER_ID.matches(id)) { "Semantic Scholar paper ID required" }
            id
        } ?: relatedPaperLookupId(requireNotNull(request.identifierType), requireNotNull(request.identifier))
        val relation = when (request.relation) {
            SourcePaperRelation.REFERENCES -> "references"
            SourcePaperRelation.CITATIONS -> "citations"
        }
        return "$BASE/paper/${encode(paperId)}/$relation?offset=$offset&limit=${request.limit}&fields=$PAPER_FIELDS"
    }

    fun relatedPapersPage(
        requestId: String,
        relation: SourcePaperRelation,
        offset: Int,
        limit: Int,
        root: JsonElement,
    ): SourceSearchPage {
        val value = root.jsonObject
        val nestedKey = when (relation) {
            SourcePaperRelation.REFERENCES -> "citedPaper"
            SourcePaperRelation.CITATIONS -> "citingPaper"
        }
        val records = (value["data"] as? JsonArray).orEmpty().mapNotNull { entry ->
            ((entry as? JsonObject)?.get(nestedKey) as? JsonObject)?.let(::record)
        }.take(limit)
        val nextCursor = (value["next"] as? JsonPrimitive)?.contentOrNull
            ?.toIntOrNull()
            ?.takeIf { it > offset }
            ?.toString()
        return SourceSearchPage(requestId, records, nextCursor)
    }

    private fun relatedPaperLookupId(type: SourceIdentifierType, identifier: String): String = when (type) {
        SourceIdentifierType.DOI -> "DOI:$identifier"
        SourceIdentifierType.ARXIV -> "ARXIV:${identifier.replace(ARXIV_VERSION_SUFFIX, "")}"
        SourceIdentifierType.PMID -> "PMID:$identifier"
        SourceIdentifierType.PMCID -> "PMCID:${identifier.uppercase()}"
    }

    private fun String.normalizeDoi(): String? = trim()
        .removePrefix("https://doi.org/")
        .lowercase()
        .takeIf { it.matches(Regex("10\\.\\d{4,9}/\\S+")) }

    private fun encode(value: String): String =
        URLEncoder.encode(value.trim(), StandardCharsets.UTF_8.name()).replace("+", "%20")

        const val BASE = "https://api.semanticscholar.org/graph/v1"
        const val PAPER_FIELDS = "paperId,title,abstract,authors,year,publicationDate,externalIds,citationCount"
        val PAPER_ID = Regex("[0-9a-fA-F]{40}")
        val ARXIV_VERSION_SUFFIX = Regex("v\\d+$")
        val ISO_DATE = Regex("\\d{4}-\\d{2}-\\d{2}")
        val TITLE_STOP_WORDS = setOf("a", "an", "all", "and", "for", "in", "is", "of", "on", "the", "to", "you")
    }
}
