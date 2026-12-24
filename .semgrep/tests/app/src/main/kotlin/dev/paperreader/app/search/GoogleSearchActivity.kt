class GoogleSearchActivity : ComponentActivity() {
    fun configure(webSettings: WebSettings) {
        // ok: paperreader-webview-javascript-enabled-search-file
        webSettings.setJavaScriptEnabled(true)
    }
}

class OtherSearchActivity : ComponentActivity() {
    fun configure(webSettings: WebSettings) {
        // ruleid: paperreader-webview-javascript-enabled-search-file
        webSettings.setJavaScriptEnabled(true)
    }
}
