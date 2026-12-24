import android.content.Context
import android.webkit.WebSettings
import android.webkit.WebView
import dalvik.system.BaseDexClassLoader
import dalvik.system.DelegateLastClassLoader
import dalvik.system.DexClassLoader
import dalvik.system.DexFile
import dalvik.system.InMemoryDexClassLoader
import dalvik.system.PathClassLoader
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.crypto.Cipher
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLSession
import javax.net.ssl.X509TrustManager

class PaperReaderRuleFixtures(private val webView: WebView, private val context: Context) {
    fun webViewJavascript(configured: WebView) {
        // ruleid: paperreader-webview-javascript-enabled
        configured.settings.javaScriptEnabled = true
        // ruleid: paperreader-webview-javascript-enabled
        configured.settings.setJavaScriptEnabled(true)
        // ruleid: paperreader-webview-javascript-enabled
        configured.settings.apply { javaScriptEnabled = true }
        // ruleid: paperreader-webview-javascript-enabled
        with(configured.settings) { javaScriptEnabled = true }
        // ok: paperreader-webview-javascript-enabled
        configured.settings.javaScriptEnabled = false
        // ok: paperreader-webview-javascript-enabled
        configured.settings.apply { javaScriptEnabled = false }
    }

    fun webViewFileAccess(settings: WebSettings) {
        // ruleid: paperreader-webview-file-access-from-file-urls
        settings.allowFileAccessFromFileURLs = true
        // ruleid: paperreader-webview-file-access-from-file-urls
        settings.allowUniversalAccessFromFileURLs = true
        // ruleid: paperreader-webview-file-access-from-file-urls
        settings.setAllowFileAccessFromFileURLs(true)
        // ruleid: paperreader-webview-file-access-from-file-urls
        settings.setAllowUniversalAccessFromFileURLs(true)
        // ok: paperreader-webview-file-access-from-file-urls
        settings.allowFileAccessFromFileURLs = false
        // ok: paperreader-webview-file-access-from-file-urls
        settings.setAllowUniversalAccessFromFileURLs(false)
    }

    fun dynamicLoading(path: String, dir: java.io.File, parent: ClassLoader, buffer: java.nio.ByteBuffer) {
        // ruleid: paperreader-dynamic-code-loading
        DexClassLoader(path, dir.absolutePath, null, parent)
        // ruleid: paperreader-dynamic-code-loading
        dalvik.system.DexClassLoader(path, dir.absolutePath, null, parent)
        // ruleid: paperreader-dynamic-code-loading
        PathClassLoader(path, parent)
        // ruleid: paperreader-dynamic-code-loading
        dalvik.system.PathClassLoader(path, parent)
        // ruleid: paperreader-dynamic-code-loading
        InMemoryDexClassLoader(buffer, parent)
        // ruleid: paperreader-dynamic-code-loading
        dalvik.system.InMemoryDexClassLoader(buffer, parent)
        // ruleid: paperreader-dynamic-code-loading
        BaseDexClassLoader(path, dir, parent)
        // ruleid: paperreader-dynamic-code-loading
        dalvik.system.BaseDexClassLoader(path, dir, parent)
        // ruleid: paperreader-dynamic-code-loading
        DelegateLastClassLoader(path, parent)
        // ruleid: paperreader-dynamic-code-loading
        dalvik.system.DelegateLastClassLoader(path, parent)
        // ruleid: paperreader-dynamic-code-loading
        DexFile(path)
        // ruleid: paperreader-dynamic-code-loading
        dalvik.system.DexFile(path)
        // ruleid: paperreader-dynamic-code-loading
        DexFile.loadDex(path, dir.absolutePath, 0)
        // ruleid: paperreader-dynamic-code-loading
        dalvik.system.DexFile.loadDex(path, dir.absolutePath, 0)
        // ok: paperreader-dynamic-code-loading
        parent.loadClass("dev.paperreader.app.Example")
    }

    fun processExec() {
        // ruleid: paperreader-process-exec
        Runtime.getRuntime().exec("ls")
        // ruleid: paperreader-process-exec
        ProcessBuilder("ls")
        // ok: paperreader-process-exec
        listOf("ls").joinToString()
    }

    fun urls(): List<String> = listOf(
        // ruleid: paperreader-cleartext-http-url
        "http://example.org/paper.pdf",
        // ruleid: paperreader-cleartext-http-url
        "http://arxiv.org/abs/2401.00001",
        // ruleid: paperreader-cleartext-http-url
        "http://dx.doi.org/10.1000/xyz",
        // ruleid: paperreader-cleartext-http-url
        "http://www.w3.org.attacker.example/x",
        // ruleid: paperreader-cleartext-http-url
        "http://schemas.android.com.evil.test",
        // ruleid: paperreader-cleartext-http-url
        "HTTP://example.org/upper",
        // ruleid: paperreader-cleartext-http-url
        "Http://www.w3.org.evil.test/",
        // ok: paperreader-cleartext-http-url
        "http://www.w3.org/2000/svg",
        // ok: paperreader-cleartext-http-url
        "http://dx.doi.org/",
        // ok: paperreader-cleartext-http-url
        "http://doi.org/",
        // ok: paperreader-cleartext-http-url
        "http://arxiv.org/abs/",
        // ok: paperreader-cleartext-http-url
        "https://example.org/paper.pdf",
    )

    fun javascriptBridge(bridge: Any) {
        // ruleid: paperreader-javascript-interface
        webView.addJavascriptInterface(bridge, "paperReader")
        // ok: paperreader-javascript-interface
        webView.loadUrl("https://example.org/")
    }

    fun manifestCleartext(): List<String> = listOf(
        // ruleid: paperreader-cleartext-traffic-permitted
        """<application android:usesCleartextTraffic="true" />""",
        // ruleid: paperreader-cleartext-traffic-permitted
        """<domain-config cleartextTrafficPermitted="true" />""",
        // ok: paperreader-cleartext-traffic-permitted
        """<application android:usesCleartextTraffic="false" />""",
    )

    fun fileModes() {
        // ruleid: paperreader-world-accessible-file-mode
        context.openFileOutput("cache", Context.MODE_WORLD_READABLE)
        // ruleid: paperreader-world-accessible-file-mode
        context.openFileOutput("cache", MODE_WORLD_WRITEABLE)
        // ok: paperreader-world-accessible-file-mode
        context.openFileOutput("cache", Context.MODE_PRIVATE)
    }

    fun ciphers(transformation: String) {
        // ruleid: paperreader-weak-cipher
        Cipher.getInstance("AES")
        // ruleid: paperreader-weak-cipher
        Cipher.getInstance("AES/ECB/PKCS5Padding")
        // ruleid: paperreader-weak-cipher
        Cipher.getInstance("AES/ECB")
        // ruleid: paperreader-weak-cipher
        Cipher.getInstance("DES")
        // ruleid: paperreader-weak-cipher
        Cipher.getInstance("DESede")
        // ruleid: paperreader-weak-cipher
        Cipher.getInstance("RC4")
        // ruleid: paperreader-weak-cipher
        Cipher.getInstance("ARCFOUR")
        // ruleid: paperreader-weak-cipher
        Cipher.getInstance("Blowfish")
        // ruleid: paperreader-weak-cipher
        Cipher.getInstance("DESede/CBC/PKCS5Padding")
        // ok: paperreader-weak-cipher
        Cipher.getInstance("AES/GCM/NoPadding")
        // ok: paperreader-weak-cipher
        Cipher.getInstance(transformation)
    }

    fun digests() {
        // ruleid: paperreader-weak-digest
        MessageDigest.getInstance("MD5")
        // ruleid: paperreader-weak-digest
        MessageDigest.getInstance("SHA-1")
        // ruleid: paperreader-weak-digest
        MessageDigest.getInstance("SHA1")
        // ok: paperreader-weak-digest
        MessageDigest.getInstance("SHA-256")
    }

    fun hostnameVerifiers() {
        // ruleid: paperreader-trust-all-hostnames
        val allowAll = HostnameVerifier { _, _ -> true }
        // ruleid: paperreader-trust-all-hostnames
        val allowNamed = HostnameVerifier { host, session -> true }
        // ruleid: paperreader-trust-all-hostnames
        val typedAllowAll: HostnameVerifier = HostnameVerifier { _, _ -> true }
        // ok: paperreader-trust-all-hostnames
        val checked = HostnameVerifier { host, _ -> host == "example.org" }
        val allowObject = object : HostnameVerifier {
            // ruleid: paperreader-trust-all-hostnames
            override fun verify(hostname: String, session: SSLSession): Boolean {
                return true
            }
        }
        val checkedObject = object : HostnameVerifier {
            // ok: paperreader-trust-all-hostnames
            override fun verify(hostname: String, session: SSLSession): Boolean {
                return hostname == "example.org"
            }
        }
    }
}

class EmptyTrustManager : X509TrustManager {
    // ruleid: paperreader-trust-all-certificates
    override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) {}

    override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) {}

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

class LoggingTrustManager : X509TrustManager {
    // ruleid: paperreader-trust-all-certificates
    override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) {
        println("accepted")
    }

    override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) {}

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

class ValidatingTrustManager : X509TrustManager {
    // ok: paperreader-trust-all-certificates
    override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) {
        throw CertificateException("untrusted")
    }

    override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) {}

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

class DelegatingTrustManager(private val platform: X509TrustManager) : X509TrustManager {
    // ok: paperreader-trust-all-certificates
    override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) {
        platform.checkServerTrusted(chain, authType)
    }

    override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) {}

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

class GoogleSearchActivity : ComponentActivity() {
    private lateinit var progress: ProgressBar

    fun configure(webSettings: WebSettings) {
        // ok: paperreader-webview-javascript-enabled
        webSettings.setJavaScriptEnabled(true)
    }
}

class OtherSearchActivity : ComponentActivity() {
    fun configure(webSettings: WebSettings) {
        // ruleid: paperreader-webview-javascript-enabled
        webSettings.setJavaScriptEnabled(true)
    }
}

class ReadablePaperWebViewFixture {
    private fun runAppOwnedCommand(script: String, onResult: (String?) -> Unit) {
        cancelAppOwnedCommand()
        // ok: paperreader-webview-javascript-enabled
        settings.javaScriptEnabled = true
    }

    private fun otherCommand(script: String) {
        // ruleid: paperreader-webview-javascript-enabled
        settings.javaScriptEnabled = true
    }
}

class SameNamedElsewhere {
    private fun runAppOwnedCommand(script: String) {
        // ruleid: paperreader-webview-javascript-enabled
        settings.javaScriptEnabled = true
    }
}
