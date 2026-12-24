import android.webkit.WebView
import dalvik.system.DexClassLoader
import dalvik.system.PathClassLoader

class PaperReaderRuleFixtures(private val webView: WebView) {
    fun webViewJavascript(configured: WebView) {
        // ruleid: paperreader-webview-javascript-enabled
        configured.settings.javaScriptEnabled = true
        // ruleid: paperreader-webview-javascript-enabled
        configured.settings.setJavaScriptEnabled(true)
        // ok: paperreader-webview-javascript-enabled
        configured.settings.javaScriptEnabled = false
    }

    fun dynamicLoading(path: String, dir: java.io.File, parent: ClassLoader) {
        // ruleid: paperreader-dynamic-code-loading
        DexClassLoader(path, dir.absolutePath, null, parent)
        // ruleid: paperreader-dynamic-code-loading
        PathClassLoader(path, parent)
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
        // ok: paperreader-cleartext-http-url
        "http://www.w3.org/2000/svg",
        // ok: paperreader-cleartext-http-url
        "https://example.org/paper.pdf",
    )

    fun javascriptBridge(bridge: Any) {
        // ruleid: paperreader-javascript-interface
        webView.addJavascriptInterface(bridge, "paperReader")
        // ok: paperreader-javascript-interface
        webView.loadUrl("https://example.org/")
    }
}

class GoogleSearchActivity : ComponentActivity() {
    fun configure(webSettings: WebSettings) {
        // ok: paperreader-webview-javascript-enabled
        webSettings.setJavaScriptEnabled(true)
    }
}

class ReadablePaperWebViewFixture {
    private fun runAppOwnedCommand(script: String) {
        // ok: paperreader-webview-javascript-enabled
        settings.javaScriptEnabled = true
    }

    private fun otherCommand(script: String) {
        // ruleid: paperreader-webview-javascript-enabled
        settings.javaScriptEnabled = true
    }
}
