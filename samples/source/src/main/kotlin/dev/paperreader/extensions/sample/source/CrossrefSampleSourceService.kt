package dev.paperreader.extensions.sample.source

import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import dev.paperreader.extensions.api.ExtensionFailure
import dev.paperreader.extensions.api.ExtensionFailureCode
import dev.paperreader.extensions.api.ExtensionPayloadValidator
import dev.paperreader.extensions.api.IPaperReadableDocumentCallback
import dev.paperreader.extensions.api.IPaperSourceCallback
import dev.paperreader.extensions.api.IPaperSourceService
import dev.paperreader.extensions.api.PaperExtensionContract
import dev.paperreader.extensions.api.SourceCapability
import dev.paperreader.extensions.api.SourceExtensionDescriptor
import dev.paperreader.extensions.api.SourceGetPaperRequest
import dev.paperreader.extensions.api.SourceGetReadableDocumentRequest
import dev.paperreader.extensions.api.SourceIdentifierType
import dev.paperreader.extensions.api.SourcePaperRecord
import dev.paperreader.extensions.api.SourcePaperResponse
import dev.paperreader.extensions.api.SourceRelatedPapersRequest
import dev.paperreader.extensions.api.SourceRole
import dev.paperreader.extensions.api.SourceSearchPage
import dev.paperreader.extensions.api.SourceSearchRequest
import dev.paperreader.extensions.api.SourceSearchSort
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import org.json.JSONObject

/** Minimal real-network example: Crossref is used only for exact DOI metadata lookup. */
class CrossrefSampleSourceService : Service() {
    private val executor = Executors.newSingleThreadExecutor()
    private val requests = ConcurrentHashMap<String, Future<*>>()
    private val connections = ConcurrentHashMap<String, HttpURLConnection>()

    private val binder = object : IPaperSourceService.Stub() {
        override fun getDescriptor(): Bundle {
            requirePaperReaderCaller()
            return SOURCE_DESCRIPTOR.toBundle()
        }

        override fun search(requestBundle: Bundle, callback: IPaperSourceCallback) {
            requirePaperReaderCaller()
            val request = decode(callback) { SourceSearchRequest.fromBundle(requestBundle) } ?: return
            submit(request.requestId, callback) {
                val doi = normalizeDoi(request.query)
                val record = doi?.let { fetchRecord(request.requestId, it) }
                SourceSearchPage(request.requestId, listOfNotNull(record), null).toBundle()
            }
        }

        override fun getPaper(requestBundle: Bundle, callback: IPaperSourceCallback) {
            requirePaperReaderCaller()
            val request = decode(callback) { SourceGetPaperRequest.fromBundle(requestBundle) } ?: return
            submit(request.requestId, callback) {
                val record = normalizeDoi(request.providerRecordId)?.let { fetchRecord(request.requestId, it) }
                SourcePaperResponse(request.requestId, record).toBundle()
            }
        }

        override fun getReadableDocument(requestBundle: Bundle, callback: IPaperReadableDocumentCallback) {
            requirePaperReaderCaller()
            val requestId = runCatching {
                SourceGetReadableDocumentRequest.fromBundle(requestBundle).requestId
            }.getOrDefault("invalid-request")
            callback.onFailure(
                ExtensionFailure(
                    requestId,
                    ExtensionFailureCode.UNAVAILABLE,
                    "Crossref sample does not provide readable documents",
                ).toBundle(),
            )
        }

        override fun getRelatedPapers(requestBundle: Bundle, callback: IPaperSourceCallback) {
            requirePaperReaderCaller()
            val request = decode(callback) { SourceRelatedPapersRequest.fromBundle(requestBundle) } ?: return
            callback.onFailure(
                ExtensionFailure(
                    request.requestId,
                    ExtensionFailureCode.UNAVAILABLE,
                    "Crossref sample does not provide a citation graph",
                ).toBundle(),
            )
        }

        override fun cancel(requestId: String) {
            requirePaperReaderCaller()
            connections.remove(requestId)?.disconnect()
            requests.remove(requestId)?.cancel(true)
        }
    }

    override fun onBind(intent: Intent?): IBinder? =
        binder.takeIf { intent?.action == PaperExtensionContract.SOURCE_SERVICE_ACTION }

    override fun onDestroy() {
        connections.values.forEach(HttpURLConnection::disconnect)
        requests.values.forEach { it.cancel(true) }
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun fetchRecord(requestId: String, doi: String): SourcePaperRecord? {
        val encoded = URLEncoder.encode(doi, StandardCharsets.UTF_8.name()).replace("+", "%20")
        val message = try {
            fetchJson(requestId, "$CROSSREF/works/$encoded").getJSONObject("message")
        } catch (_: NotFoundException) {
            return null
        }
        return parseCrossrefWork(message, doi)
    }

    private fun fetchJson(requestId: String, url: String): JSONObject {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        connections[requestId] = connection
        connection.apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            instanceFollowRedirects = false
            setRequestProperty("Accept", "application/json")
            setRequestProperty(
                "User-Agent",
                "PaperReader-Crossref-Sample/0.1 (https://github.com/ImAno177/PaperReader-sources)",
            )
        }
        when (connection.responseCode) {
            404 -> throw NotFoundException()
            429 -> throw RateLimitedException(connection.getHeaderField("Retry-After")?.toLongOrNull()?.times(1_000))
            !in 200..299 -> error("Crossref returned HTTP ${connection.responseCode}")
        }
        val output = ByteArrayOutputStream()
        connection.inputStream.use { input ->
            val buffer = ByteArray(8 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(output.size() + count <= MAX_RESPONSE_BYTES) { "Crossref response is too large" }
                output.write(buffer, 0, count)
            }
        }
        return JSONObject(output.toString(StandardCharsets.UTF_8.name()))
    }

    private fun submit(requestId: String, callback: IPaperSourceCallback, block: () -> Bundle) {
        val task = FutureTask {
            try {
                val response = block()
                ExtensionPayloadValidator.requireBinderSafe(response)
                callback.onSuccess(response)
            } catch (limited: RateLimitedException) {
                callback.onFailure(
                    ExtensionFailure(
                        requestId,
                        ExtensionFailureCode.RATE_LIMITED,
                        "Crossref rate limited the request",
                        limited.retryAfterMillis,
                    ).toBundle(),
                )
            } catch (error: Exception) {
                if (!Thread.currentThread().isInterrupted) {
                    callback.onFailure(
                        ExtensionFailure(
                            requestId,
                            ExtensionFailureCode.UNAVAILABLE,
                            error.message?.take(512)?.takeIf(String::isNotBlank) ?: "Crossref is unavailable",
                        ).toBundle(),
                    )
                }
            } finally {
                requests.remove(requestId)
                connections.remove(requestId)?.disconnect()
            }
        }
        require(requests.putIfAbsent(requestId, task) == null) { "Duplicate request ID" }
        executor.execute(task)
    }

    private fun <T> decode(callback: IPaperSourceCallback, block: () -> T): T? = try {
        block()
    } catch (error: Exception) {
        callback.onFailure(
            ExtensionFailure(
                "invalid-request",
                ExtensionFailureCode.INVALID_REQUEST,
                error.message?.take(512) ?: "Invalid request",
            ).toBundle(),
        )
        null
    }

    private fun requirePaperReaderCaller() {
        val packages = packageManager.getPackagesForUid(Binder.getCallingUid()).orEmpty()
        require(PAPERREADER_PACKAGE in packages) { "Caller is not PaperReader" }
        require(
            packageManager.hasSigningCertificate(
                PAPERREADER_PACKAGE,
                BuildConfig.PAPERREADER_HOST_SIGNER_SHA256.hexToBytes(),
                PackageManager.CERT_INPUT_SHA256,
            ),
        ) { "PaperReader signer is not trusted" }
    }

    private fun String.hexToBytes(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private class RateLimitedException(val retryAfterMillis: Long?) : Exception()
    private class NotFoundException : Exception()

    private companion object {
        const val PAPERREADER_PACKAGE = "dev.paperreader.app"
        const val CROSSREF = "https://api.crossref.org"
        const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024
        val SOURCE_DESCRIPTOR = SourceExtensionDescriptor(
            packageName = "dev.paperreader.extensions.sample.source",
            providerId = "crossref-sample",
            displayName = "Crossref sample",
            minimumRequestIntervalMillis = 1_000,
            capabilities = setOf(SourceCapability.SEARCH, SourceCapability.DETAILS),
            roles = setOf(SourceRole.METADATA_ENGINE),
            identifierLookupTypes = setOf(SourceIdentifierType.DOI),
            supportedSorts = setOf(SourceSearchSort.RELEVANCE),
        )
    }
}
