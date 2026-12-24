package dev.paperreader.extensions.sources.openreview

import dev.paperreader.extensions.api.PaperExtensionContract
import dev.paperreader.extensions.api.SourceCapability
import dev.paperreader.extensions.api.SourceExtensionDescriptor
import dev.paperreader.extensions.api.SourceGetPaperRequest
import dev.paperreader.extensions.api.SourceManifestation
import dev.paperreader.extensions.api.SourcePaperRecord
import dev.paperreader.extensions.api.SourcePaperResponse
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

class OpenReviewService : PaperSourceService() {
    override val hostSignerSha256: String = BuildConfig.PAPERREADER_HOST_SIGNER_SHA256
    override val allowedHosts = setOf("api2.openreview.net")
    override val descriptor = SourceExtensionDescriptor(
        packageName = BuildConfig.APPLICATION_ID,
        providerId = "openreview",
        displayName = "OpenReview",
        minimumRequestIntervalMillis = 3_000,
        capabilities = setOf(SourceCapability.SEARCH, SourceCapability.PDF_LINK),
        roles = setOf(SourceRole.CONTENT_SOURCE),
        identifierLookupTypes = emptySet(),
        supportedSorts = setOf(SourceSearchSort.RELEVANCE),
    )

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun searchSource(request: SourceSearchRequest): SourceSearchPage {
        require(request.sort == SourceSearchSort.RELEVANCE) { "OpenReview supports relevance sort only" }
        val offset = request.cursor?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val body = try {
            get(request.requestId, searchUrl(request.query, request.limit, offset))
        } catch (_: SourceNotFoundException) {
            return SourceSearchPage(request.requestId, emptyList(), null)
        }
        return searchPage(request.requestId, offset, request.limit, json.parseToJsonElement(body))
    }

    override suspend fun getPaperSource(request: SourceGetPaperRequest): SourcePaperResponse {
        throw UnsupportedOperationException("OpenReview paper lookup needs a signed-in reader")
    }

    internal companion object {
        const val BASE = "https://api2.openreview.net"
        const val PDF_BASE = "https://openreview.net"
        const val MAX_AUTHORS = 100
        const val MAX_AUTHOR_CHARACTERS = 256
        val NOTE_ID = Regex("[0-9A-Za-z_-]{1,64}")
        val PDF_PATH = Regex("/(pdf|attachment)/[0-9A-Za-z._-]{1,256}\\.pdf")

        fun searchUrl(query: String, limit: Int, offset: Int): String {
            require(limit in 1..PaperExtensionContract.MAX_RESULTS_PER_PAGE)
            require(offset >= 0)
            return "$BASE/notes/search?term=${encode(query)}&type=terms&content=all&source=forum" +
                "&limit=$limit&offset=$offset"
        }

        fun searchPage(requestId: String, offset: Int, limit: Int, root: JsonElement): SourceSearchPage {
            val notes = ((root as? JsonObject)?.get("notes") as? JsonArray)
                ?: throw IllegalArgumentException("OpenReview search response has no notes array")
            val page = notes.take(limit)
            val records = page.mapNotNull(::record)
            val nextCursor = (offset.toLong() + page.size)
                .takeIf { page.size == limit && it <= Int.MAX_VALUE }
                ?.toString()
            return SourceSearchPage(requestId, records, nextCursor)
        }

        fun record(element: JsonElement): SourcePaperRecord? {
            val note = element as? JsonObject ?: return null
            val id = note["id"].string()?.takeIf(NOTE_ID::matches) ?: return null
            val content = note["content"] as? JsonObject ?: return null
            content.value("venueid")?.takeIf(String::isNotBlank) ?: return null
            val title = content.value("title")
                ?.takeIf { it.isNotBlank() && it.length <= PaperExtensionContract.MAX_TITLE_CHARACTERS }
                ?: return null
            val abstractText = content.value("abstract")
                ?.takeIf { it.isNotBlank() && it.length <= PaperExtensionContract.MAX_ABSTRACT_CHARACTERS }
            val authors = (content.raw("authors") as? JsonArray).orEmpty()
                .mapNotNull { author -> author.string()?.trim()?.takeIf { it.isNotBlank() && it.length <= MAX_AUTHOR_CHARACTERS } }
                .take(MAX_AUTHORS)
            val license = note["license"].string()?.takeIf { it.isNotBlank() && it.length <= 512 }
            val pdfUrl = content.value("pdf")?.let(::pdfUrl)
            val manifestations = listOfNotNull(
                pdfUrl?.let { SourceManifestation(type = "other", pdfUrl = it, license = license) },
            )
            return SourcePaperRecord(
                providerRecordId = id,
                title = title.trim(),
                abstractText = abstractText?.trim(),
                authors = authors,
                manifestations = manifestations,
            )
        }

        private fun pdfUrl(path: String): String? = path.takeIf(PDF_PATH::matches)?.let { "$PDF_BASE$it" }

        private fun JsonObject.raw(key: String): JsonElement? = (this[key] as? JsonObject)?.get("value")

        private fun JsonObject.value(key: String): String? = raw(key).string()

        private fun JsonElement?.string(): String? = (this as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content

        private fun encode(value: String): String =
            URLEncoder.encode(value.trim(), StandardCharsets.UTF_8.name()).replace("+", "%20")
    }
}
