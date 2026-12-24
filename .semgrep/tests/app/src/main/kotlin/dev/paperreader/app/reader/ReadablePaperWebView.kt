class ReadablePaperWebView(private val settings: WebSettings) {
    private fun runAppOwnedCommand(script: String) {
        // ok: paperreader-webview-javascript-enabled-reader-file
        settings.javaScriptEnabled = true
    }

    private fun otherCommand(script: String) {
        // ruleid: paperreader-webview-javascript-enabled-reader-file
        settings.javaScriptEnabled = true
    }
}
