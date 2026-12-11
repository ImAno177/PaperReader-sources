package dev.paperreader.extensions.sources.common

import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import dev.paperreader.extensions.api.ExtensionFailure
import dev.paperreader.extensions.api.ExtensionFailureCode
import dev.paperreader.extensions.api.ExtensionPayloadValidator
import dev.paperreader.extensions.api.IPaperSourceCallback
import dev.paperreader.extensions.api.IPaperReadableDocumentCallback
import dev.paperreader.extensions.api.IPaperSourceService
import dev.paperreader.extensions.api.PaperExtensionContract
import dev.paperreader.extensions.api.SourceExtensionDescriptor
import dev.paperreader.extensions.api.SourceGetPaperRequest
import dev.paperreader.extensions.api.SourcePaperResponse
import dev.paperreader.extensions.api.SourceSearchPage
import dev.paperreader.extensions.api.SourceSearchRequest
import dev.paperreader.extensions.api.SourceGetReadableDocumentRequest
import dev.paperreader.extensions.api.SourceReadableDocumentChunk
import dev.paperreader.extensions.api.SourceReadableDocumentMetadata
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

abstract class PaperSourceService : Service() {
    protected abstract val descriptor: SourceExtensionDescriptor
    protected abstract val hostSignerSha256: String
    protected abstract val allowedHosts: Set<String>
    protected open val rateLimitBackoffBaseMillis: Long = DEFAULT_RATE_LIMIT_BACKOFF_MILLIS
    protected open val userAgent: String by lazy {
        val versionName = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull()
        buildSourceUserAgent(descriptor.providerId, versionName)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val connections = ConcurrentHashMap<String, HttpURLConnection>()
    private val rateGates = ConcurrentHashMap<String, Mutex>()
    private val nextRequestAtMillis = ConcurrentHashMap<String, Long>()
    private val rateLimitPolicies = ConcurrentHashMap<String, SourceRateLimitPolicy>()
    private val clockMillis: () -> Long = { System.nanoTime() / 1_000_000L }
    private val hostSignerBytes: ByteArray? by lazy {
        hostSignerSha256.takeIf(HOST_SIGNER_HEX::matches)?.hexToBytes()
    }

    protected abstract suspend fun searchSource(request: SourceSearchRequest): SourceSearchPage
    protected abstract suspend fun getPaperSource(request: SourceGetPaperRequest): SourcePaperResponse
    protected open suspend fun getReadableDocumentSource(
        request: SourceGetReadableDocumentRequest,
    ): SourceReadableDocumentPayload = throw UnsupportedOperationException("Readable documents are not supported")

    private val binder = object : IPaperSourceService.Stub() {
        override fun getDescriptor(): Bundle {
            requirePaperReaderCaller()
            return this@PaperSourceService.descriptor.toBundle()
        }

        override fun search(request: Bundle, callback: IPaperSourceCallback) {
            requirePaperReaderCaller()
            decode(request, callback, SourceSearchRequest::fromBundle)?.let { decoded ->
                submit(decoded.requestId, callback) { searchSource(decoded).toBundle() }
            }
        }

        override fun getPaper(request: Bundle, callback: IPaperSourceCallback) {
            requirePaperReaderCaller()
            decode(request, callback, SourceGetPaperRequest::fromBundle)?.let { decoded ->
                submit(decoded.requestId, callback) { getPaperSource(decoded).toBundle() }
            }
        }

        override fun getReadableDocument(
            request: Bundle,
            callback: IPaperReadableDocumentCallback,
        ) {
            requirePaperReaderCaller()
            decodeReadable(request, callback, SourceGetReadableDocumentRequest::fromBundle)?.let { decoded ->
                submitReadable(decoded.requestId, callback) { getReadableDocumentSource(decoded) }
            }
        }

        override fun cancel(requestId: String) {
            requirePaperReaderCaller()
            connections.remove(requestId)?.disconnect()
            jobs.remove(requestId)?.cancel()
        }
    }

    final override fun onBind(intent: Intent?): IBinder? =
        binder.takeIf { intent?.action == PaperExtensionContract.SOURCE_SERVICE_ACTION }

    final override fun onDestroy() {
        connections.values.forEach(HttpURLConnection::disconnect)
        scope.cancel()
        super.onDestroy()
    }

    protected suspend fun get(
        requestId: String,
        rawUrl: String,
        accept: String = "application/json",
        maximumBytes: Long = MAX_RESPONSE_BYTES.toLong(),
    ): String {
        require(maximumBytes in 1..MAX_READABLE_DOCUMENT_BYTES)
        val uri = URI(rawUrl)
        val host = uri.host?.lowercase()
        require(uri.scheme == "https" && host != null && host in allowedHosts) { "Unexpected source URL" }
        val gate = rateGates.computeIfAbsent(host) { Mutex() }
        return gate.withLock {
            awaitRateGate(host)
            withContext(Dispatchers.IO) {
                val connection = uri.toURL().openConnection() as HttpURLConnection
                connections[requestId] = connection
                try {
                    connection.requestMethod = "GET"
                    connection.connectTimeout = CONNECT_TIMEOUT_MILLIS
                    connection.readTimeout = READ_TIMEOUT_MILLIS
                    connection.instanceFollowRedirects = false
                    connection.setRequestProperty("Accept", accept)
                    connection.setRequestProperty("User-Agent", userAgent)
                    when (val status = connection.responseCode) {
                        404 -> throw SourceNotFoundException()
                        429 -> {
                            val policy = rateLimitPolicies.computeIfAbsent(host) {
                                SourceRateLimitPolicy(
                                    baseMillis = rateLimitBackoffBaseMillis,
                                    maximumMillis = maxOf(
                                        rateLimitBackoffBaseMillis,
                                        DEFAULT_MAX_RATE_LIMIT_BACKOFF_MILLIS,
                                    ),
                                )
                            }
                            val retryAfter = parseRetryAfter(connection.getHeaderField("Retry-After"))
                            val cooldown = retryAfter?.coerceAtLeast(MIN_RATE_LIMIT_DELAY_MILLIS)
                                ?: policy.nextBackoffMillis()
                            val blockedUntil = clockMillis() + cooldown
                            nextRequestAtMillis[host] = nextRequestAtMillis[host]
                                ?.let { existing -> maxOf(existing, blockedUntil) }
                                ?: blockedUntil
                            throw SourceRateLimitedException(cooldown)
                        }
                        in 200..299 -> {
                            rateLimitPolicies[host]?.reset()
                            readBounded(connection, maximumBytes)
                        }
                        else -> throw SourceUnavailableException("Provider returned HTTP $status")
                    }
                } finally {
                    connections.remove(requestId, connection)
                    connection.disconnect()
                }
            }
        }
    }

    private suspend fun awaitRateGate(host: String) {
        val scheduledAt = nextRequestAtMillis[host]
        if (scheduledAt != null) {
            val waitMillis = (scheduledAt - clockMillis()).coerceAtLeast(0L)
            if (waitMillis > 0L) delay(waitMillis)
        }
        nextRequestAtMillis[host] = clockMillis() + descriptor.minimumRequestIntervalMillis
    }

    private fun readBounded(connection: HttpURLConnection, maximumBytes: Long): String {
        val declaredLength = connection.contentLengthLong
        require(declaredLength <= maximumBytes || declaredLength < 0) { "Provider response is too large" }
        val output = ByteArrayOutputStream()
        connection.inputStream.use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(output.size().toLong() + count <= maximumBytes) { "Provider response is too large" }
                output.write(buffer, 0, count)
            }
        }
        return output.toString(StandardCharsets.UTF_8.name())
    }

    private fun submit(requestId: String, callback: IPaperSourceCallback, block: suspend () -> Bundle) {
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val response = block()
                ExtensionPayloadValidator.requireBinderSafe(response)
                callback.onSuccess(response)
            } catch (_: CancellationException) {
                runCatching {
                    callback.onFailure(
                        ExtensionFailure(requestId, ExtensionFailureCode.CANCELLED, "Request cancelled").toBundle(),
                    )
                }
            } catch (error: Exception) {
                Log.w(
                    LOG_TAG,
                    "${descriptor.providerId} request failed (${error.javaClass.simpleName}): " +
                        error.safeMessage("No diagnostic message"),
                    error,
                )
                runCatching { callback.onFailure(error.toFailure(requestId).toBundle()) }
            } finally {
                val currentJob = currentCoroutineContext()[Job]
                if (currentJob != null) {
                    jobs.remove(requestId, currentJob)
                }
            }
        }
        if (jobs.putIfAbsent(requestId, job) == null) {
            job.start()
        } else {
            job.cancel()
            runCatching {
                callback.onFailure(
                    ExtensionFailure(
                        requestId,
                        ExtensionFailureCode.INVALID_REQUEST,
                        "Duplicate request ID",
                    ).toBundle(),
                )
            }
        }
    }

    private fun <T> decode(request: Bundle, callback: IPaperSourceCallback, block: (Bundle) -> T): T? =
        try {
            block(request)
        } catch (error: Exception) {
            runCatching {
                callback.onFailure(
                    ExtensionFailure(
                        requestId = "invalid-request",
                        code = ExtensionFailureCode.INVALID_REQUEST,
                        message = error.safeMessage("Invalid request"),
                    ).toBundle(),
                )
            }
            null
        }

    private fun <T> decodeReadable(
        request: Bundle,
        callback: IPaperReadableDocumentCallback,
        block: (Bundle) -> T,
    ): T? = try {
        block(request)
    } catch (error: Exception) {
        runCatching {
            callback.onFailure(
                ExtensionFailure(
                    requestId = "invalid-request",
                    code = ExtensionFailureCode.INVALID_REQUEST,
                    message = error.safeMessage("Invalid request"),
                ).toBundle(),
            )
        }
        null
    }

    private fun submitReadable(
        requestId: String,
        callback: IPaperReadableDocumentCallback,
        block: suspend () -> SourceReadableDocumentPayload,
    ) {
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val payload = block()
                require(payload.metadata.requestId == requestId)
                sliceReadableDocumentChunks(payload.body).forEachIndexed { index, bytes ->
                    callback.onChunk(
                        SourceReadableDocumentChunk(
                            requestId = requestId,
                            sequence = index,
                            bytes = bytes,
                        ).toBundle(),
                    )
                }
                callback.onComplete(payload.metadata.toBundle())
            } catch (_: CancellationException) {
                runCatching {
                    callback.onFailure(
                        ExtensionFailure(requestId, ExtensionFailureCode.CANCELLED, "Request cancelled").toBundle(),
                    )
                }
            } catch (error: Exception) {
                Log.w(
                    LOG_TAG,
                    "${descriptor.providerId} readable request failed (${error.javaClass.simpleName}): " +
                        error.safeMessage("No diagnostic message"),
                    error,
                )
                runCatching { callback.onFailure(error.toFailure(requestId).toBundle()) }
            } finally {
                val currentJob = currentCoroutineContext()[Job]
                if (currentJob != null) {
                    jobs.remove(requestId, currentJob)
                }
            }
        }
        if (jobs.putIfAbsent(requestId, job) == null) {
            job.start()
        } else {
            job.cancel()
            runCatching {
                callback.onFailure(
                    ExtensionFailure(
                        requestId,
                        ExtensionFailureCode.INVALID_REQUEST,
                        "Duplicate request ID",
                    ).toBundle(),
                )
            }
        }
    }

    private fun requirePaperReaderCaller() {
        val packages = packageManager.getPackagesForUid(Binder.getCallingUid()).orEmpty()
        require(HOST_PACKAGE in packages) { "Caller is not PaperReader" }
        val signerBytes = requireNotNull(hostSignerBytes) { "Host signer is not configured" }
        require(
            packageManager.hasSigningCertificate(
                HOST_PACKAGE,
                signerBytes,
                PackageManager.CERT_INPUT_SHA256,
            ),
        ) { "PaperReader signer is not trusted" }
    }

    private fun Exception.toFailure(requestId: String): ExtensionFailure = when (this) {
        is SourceRateLimitedException -> ExtensionFailure(
            requestId,
            ExtensionFailureCode.RATE_LIMITED,
            "Provider rate limited the request",
            retryAfterMillis,
        )
        is SourceUnavailableException -> ExtensionFailure(
            requestId,
            ExtensionFailureCode.UNAVAILABLE,
            safeMessage("Provider is unavailable"),
        )
        is IllegalArgumentException -> ExtensionFailure(
            requestId,
            ExtensionFailureCode.INVALID_RESPONSE,
            safeMessage("Provider returned an invalid response"),
        )
        else -> ExtensionFailure(
            requestId,
            ExtensionFailureCode.UNAVAILABLE,
            safeMessage("Provider is unavailable"),
        )
    }

    private fun Exception.safeMessage(fallback: String): String =
        message?.trim()?.take(512)?.takeIf(String::isNotBlank) ?: fallback

    private fun parseRetryAfter(value: String?): Long? {
        value ?: return null
        value.toLongOrNull()?.let { return it.coerceAtLeast(0).times(1_000) }
        return runCatching {
            (ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() -
                Instant.now().toEpochMilli()).coerceAtLeast(0)
        }.getOrNull()
    }

    private fun String.hexToBytes(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    protected class SourceNotFoundException : RuntimeException()
    protected class SourceRateLimitedException(val retryAfterMillis: Long?) : RuntimeException()
    protected class SourceUnavailableException(message: String) : RuntimeException(message)

    private companion object {
        const val HOST_PACKAGE = "dev.paperreader.app"
        const val CONNECT_TIMEOUT_MILLIS = 10_000
        const val READ_TIMEOUT_MILLIS = 20_000
        const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024
        const val MAX_READABLE_DOCUMENT_BYTES = MAX_SOURCE_READABLE_DOCUMENT_BYTES
        const val MIN_RATE_LIMIT_DELAY_MILLIS = 1_000L
        const val DEFAULT_RATE_LIMIT_BACKOFF_MILLIS = 60_000L
        const val DEFAULT_MAX_RATE_LIMIT_BACKOFF_MILLIS = 5 * 60_000L
        const val LOG_TAG = "PaperSourceService"
        val HOST_SIGNER_HEX = Regex("[0-9a-fA-F]{64}")
    }
}

data class SourceReadableDocumentPayload(
    val metadata: SourceReadableDocumentMetadata,
    val body: ByteArray,
) {
    init {
        require(body.isNotEmpty() && body.size <= MAX_SOURCE_READABLE_DOCUMENT_BYTES)
        require(metadata.documentSha256 == body.sha256())
    }

    private fun ByteArray.sha256(): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(this)
        .joinToString("") { "%02x".format(it) }
}

private const val MAX_SOURCE_READABLE_DOCUMENT_BYTES = 4L * 1024L * 1024L

internal fun sliceReadableDocumentChunks(
    body: ByteArray,
    chunkSize: Int = PaperExtensionContract.MAX_READABLE_DOCUMENT_CHUNK_BYTES,
): List<ByteArray> {
    require(chunkSize > 0)
    if (body.isEmpty()) return emptyList()
    val chunks = ArrayList<ByteArray>((body.size + chunkSize - 1) / chunkSize)
    var offset = 0
    while (offset < body.size) {
        val end = minOf(offset + chunkSize, body.size)
        chunks += body.copyOfRange(offset, end)
        offset = end
    }
    return chunks
}

private val USER_AGENT_UNSAFE_CHARS = Regex("[^A-Za-z0-9._-]")

internal fun buildSourceUserAgent(providerId: String, versionName: String?): String {
    val providerToken = providerId.replace(USER_AGENT_UNSAFE_CHARS, "_")
    val versionToken = versionName
        ?.trim()
        ?.replace(USER_AGENT_UNSAFE_CHARS, "_")
        ?.takeIf(String::isNotBlank)
        ?: "unknown"
    return "PaperReader-$providerToken/$versionToken (Android; +https://github.com/ImAno177/PaperReader-sources)"
}

internal class SourceRateLimitPolicy(
    private val baseMillis: Long,
    private val maximumMillis: Long = 5 * 60_000L,
) {
    private var strike = 0

    init {
        require(baseMillis > 0)
        require(maximumMillis >= baseMillis)
    }

    fun nextBackoffMillis(): Long {
        val multiplier = 1L shl strike.coerceIn(0, 3)
        strike = (strike + 1).coerceAtMost(3)
        return (baseMillis * multiplier).coerceAtMost(maximumMillis)
    }

    fun reset() {
        strike = 0
    }
}
