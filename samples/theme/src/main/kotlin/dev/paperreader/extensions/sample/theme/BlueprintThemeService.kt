package dev.paperreader.extensions.sample.theme

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.content.pm.PackageManager
import dev.paperreader.extensions.api.ExtensionFailure
import dev.paperreader.extensions.api.ExtensionFailureCode
import dev.paperreader.extensions.api.IPaperThemeCallback
import dev.paperreader.extensions.api.IPaperThemeService
import dev.paperreader.extensions.api.PaperExtensionContract
import dev.paperreader.extensions.api.ThemeExtensionDescriptor
import dev.paperreader.extensions.api.ThemeSemanticIcon
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.FutureTask

class BlueprintThemeService : Service() {
    private val executor = Executors.newFixedThreadPool(2)
    private val requests = ConcurrentHashMap<String, Future<*>>()

    private val binder = object : IPaperThemeService.Stub() {
        override fun getDescriptor(): Bundle {
            requirePaperReaderCaller()
            return THEME_DESCRIPTOR.toBundle()
        }

        override fun getTheme(requestId: String, themeId: String, callback: IPaperThemeCallback) {
            requirePaperReaderCaller()
            submit(requestId, callback) {
                require(themeId == THEME_ID)
                callback.onTheme(blueprintTheme(requestId).toBundle())
            }
        }

        override fun openIcon(
            requestId: String,
            themeId: String,
            semanticKey: String,
            callback: IPaperThemeCallback,
        ) {
            requirePaperReaderCaller()
            submit(requestId, callback) {
                require(themeId == THEME_ID)
                val icon = requireNotNull(ThemeSemanticIcon.entries.firstOrNull { it.wireValue == semanticKey })
                val vectorXml = assets.open("icons/ic_tabler_${icon.wireValue}.xml")
                    .bufferedReader()
                    .use { it.readText() }
                val bytes = iconPathData(vectorXml)
                val pipe = ParcelFileDescriptor.createPipe()
                executor.execute {
                    ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { it.write(bytes) }
                }
                pipe[0].use { callback.onIcon(requestId, it) }
            }
        }

        override fun cancel(requestId: String) {
            requirePaperReaderCaller()
            requests.remove(requestId)?.cancel(true)
        }
    }

    override fun onBind(intent: Intent?): IBinder? =
        binder.takeIf { intent?.action == PaperExtensionContract.THEME_SERVICE_ACTION }

    override fun onDestroy() {
        requests.values.forEach { it.cancel(true) }
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun submit(requestId: String, callback: IPaperThemeCallback, block: () -> Unit) {
        require(requestId.isNotBlank() && requestId.length <= PaperExtensionContract.MAX_REQUEST_ID_CHARACTERS)
        val task = FutureTask {
            try {
                block()
            } catch (error: Exception) {
                if (!Thread.currentThread().isInterrupted) {
                    callback.onFailure(
                        ExtensionFailure(
                            requestId = requestId,
                            code = ExtensionFailureCode.INVALID_RESPONSE,
                            message = error.message?.take(512) ?: "Theme response failed",
                        ).toBundle(),
                    )
                }
            } finally {
                requests.remove(requestId)
            }
        }
        require(requests.putIfAbsent(requestId, task) == null) { "Duplicate request ID" }
        executor.execute(task)
    }

    private fun requirePaperReaderCaller() {
        val packages = packageManager.getPackagesForUid(Binder.getCallingUid()).orEmpty()
        require(packages.contains(PAPERREADER_PACKAGE)) { "Caller is not PaperReader" }
        require(
            packageManager.hasSigningCertificate(
                PAPERREADER_PACKAGE,
                BuildConfig.PAPERREADER_HOST_SIGNER_SHA256.hexToBytes(),
                PackageManager.CERT_INPUT_SHA256,
            ),
        ) { "PaperReader signer is not trusted" }
    }

    private fun String.hexToBytes(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private companion object {
        const val PAPERREADER_PACKAGE = "dev.paperreader.app"

        val THEME_DESCRIPTOR = ThemeExtensionDescriptor(
            packageName = "dev.paperreader.extensions.sample.theme",
            displayName = "Blueprint sample theme",
            themeIds = setOf(THEME_ID),
        )
    }
}
