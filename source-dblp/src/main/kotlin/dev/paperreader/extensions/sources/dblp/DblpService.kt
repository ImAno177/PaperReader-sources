package dev.paperreader.extensions.sources.dblp

import dev.paperreader.extensions.api.SourceCapability
import dev.paperreader.extensions.api.SourceExtensionDescriptor
import dev.paperreader.extensions.api.SourceGetPaperRequest
import dev.paperreader.extensions.api.SourcePaperRecord
import dev.paperreader.extensions.api.SourcePaperResponse
import dev.paperreader.extensions.api.SourceRole
import dev.paperreader.extensions.api.SourceSearchPage
import dev.paperreader.extensions.api.SourceSearchRequest
import dev.paperreader.extensions.api.SourceSearchSort
import dev.paperreader.extensions.sources.common.PaperSourceService
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

class DblpService : PaperSourceService() {
    override val hostSignerSha256: String = BuildConfig.PAPERREADER_HOST_SIGNER_SHA256
    override val allowedHosts = setOf("api.dblp.org")
    override val descriptor = SourceExtensionDescriptor(
        packageName = BuildConfig.APPLICATION_ID,
        providerId = "dblp",
        displayName = "dblp",
        minimumRequestIntervalMillis = 1_000,
        capabilities = setOf(SourceCapability.SEARCH, SourceCapability.DETAILS),
        roles = setOf(SourceRole.SEARCH_ENGINE),
        identifierLookupTypes = emptySet(),
        supportedSorts = setOf(SourceSearchSort.RELEVANCE),
    )

    override suspend fun searchSource(request: SourceSearchRequest): SourceSearchPage {
        require(request.sort == SourceSearchSort.RELEVANCE) { "dblp supports relevance sort only" }
        val offset = request.cursor?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        return searchPage(request.requestId, request.query, request.limit, offset) { url, accept ->
            fetch(request.requestId, url, accept)
        }
    }

    override suspend fun getPaperSource(request: SourceGetPaperRequest): SourcePaperResponse =
        SourcePaperResponse(
            request.requestId,
            recordPage(request.providerRecordId) { url, accept -> fetch(request.requestId, url, accept) },
        )

    private suspend fun fetch(requestId: String, url: String, accept: String): String? = try {
        get(requestId, url, accept = accept)
    } catch (_: SourceNotFoundException) {
        null
    }

    internal companion object {
        const val BASE = "https://api.dblp.org/v1"
        const val APP_ID = "PaperReader-dblp_1.0"
        const val JSON = "application/json"
        const val XML = "application/xml"
        const val MAX_PAGE_SIZE = 1_000
        val RECORD_KEY = Regex("[a-z]+(?:/[A-Za-z0-9][A-Za-z0-9._+-]*)+")

        suspend fun searchPage(
            requestId: String,
            query: String,
            limit: Int,
            offset: Int,
            fetch: suspend (url: String, accept: String) -> String?,
        ): SourceSearchPage {
            val body = fetch(searchUrl(query, limit, offset), JSON)
                ?: return SourceSearchPage(requestId, emptyList(), null)
            return DblpParser.searchPage(requestId, limit, offset, body)
        }

        suspend fun recordPage(
            key: String,
            fetch: suspend (url: String, accept: String) -> String?,
        ): SourcePaperRecord? {
            require(key.length <= 256 && RECORD_KEY.matches(key)) { "dblp record key required" }
            val body = fetch(recordUrl(key), XML) ?: return null
            return DblpParser.record(body, key)
        }

        fun searchUrl(query: String, limit: Int, offset: Int): String {
            val pageSize = limit.coerceIn(1, MAX_PAGE_SIZE)
            return "$BASE/search/publ/api?q=${encode(query)}&format=json&h=$pageSize" +
                "&f=${offset.coerceAtLeast(0)}&app=$APP_ID"
        }

        fun recordUrl(key: String): String {
            val path = key.split('/').joinToString("/") { encode(it) }
            return "$BASE/rec/$path.xml?app=$APP_ID"
        }

        private fun encode(value: String): String =
            URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")
    }
}
