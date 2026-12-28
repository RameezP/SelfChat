package selfchat

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowInsets
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast

/** Shows the same page as the laptop, served by this app itself. */
class MainActivity : Activity() {
    private lateinit var web: WebView
    private companion object { const val SEND_FILES = 2 }
    private var picked: ValueCallback<Array<Uri>>? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        web = WebView(this)
        web.setBackgroundColor(getColor(R.color.panel))
        val frame = FrameLayout(this).apply { addView(web) }
        // Keep the page clear of the status bar, the navigation bar and the keyboard.
        frame.setOnApplyWindowInsetsListener { view, insets ->
            val edge = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            view.setPadding(edge.left, edge.top, edge.right, edge.bottom)
            WindowInsets.CONSUMED
        }
        setContentView(frame)

        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true // unsent drafts
        web.settings.allowFileAccess = false
        web.addJavascriptInterface(Bridge(), "SelfChatApp")
        web.webViewClient = object : WebViewClient() {
            // Links in notes open in the browser, never inside this app.
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.url.toString().startsWith("${Server.HOME}/")) return false
                try { startActivity(Intent(Intent.ACTION_VIEW, request.url)) } catch (e: Exception) { }
                return true
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(view: WebView, result: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                picked?.onReceiveValue(null)
                picked = result
                val pick = Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE)
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                startActivityForResult(pick, 1)
                return true
            }
        }
        CookieManager.getInstance().setCookie(Server.HOME, "key=${Server.secret}; HttpOnly; SameSite=Strict")

        SyncService.start(this)
        openPage(0)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
    }

    /** The server needs a moment to start the first time. */
    private fun openPage(tries: Int) {
        when {
            isDestroyed -> return
            SyncService.running -> web.loadUrl("${Server.HOME}/")
            SyncService.portBusy || tries > 50 -> AlertDialog.Builder(this)
                .setTitle("Self Chat can't start")
                .setMessage("Another app is using its connection. If the old version is running in Termux, press Ctrl + C there, then try again.")
                .setPositiveButton("Try again") { _, _ -> SyncService.start(this); web.postDelayed({ openPage(0) }, 500) }
                .setNegativeButton("Close") { _, _ -> finish() }
                .setCancelable(false).show()
            else -> web.postDelayed({ openPage(tries + 1) }, 100)
        }
    }

    override fun onStart() {
        super.onStart()
        if (!SyncService.running && web.url != null) SyncService.start(this) // after pressing Stop
    }

    override fun onWindowFocusChanged(focused: Boolean) {
        super.onWindowFocusChanged(focused)
        if (focused) Core.shareNewClipboard()
    }

    @Deprecated("Simple and enough here")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        val many = data?.clipData
        val uris = when {
            result != RESULT_OK -> null
            many != null -> Array(many.itemCount) { many.getItemAt(it).uri }
            else -> data?.data?.let { arrayOf(it) }
        }
        if (request == SEND_FILES) {
            if (uris?.all(Files::send) == false) Toast.makeText(this, "Some files could not be read", Toast.LENGTH_LONG).show()
            return
        }
        picked?.onReceiveValue(uris)
        picked = null
    }

    @Deprecated("Simple and enough here")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else moveTaskToBack(true)
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }

    /** What the page can ask the app to do. */
    private inner class Bridge {
        @JavascriptInterface fun copy(text: String) = Core.putOnClipboard(text)
        @JavascriptInterface fun readClipboard() = Core.readClipboard()
        @JavascriptInterface fun pickFiles() = runOnUiThread {
            val pick = Intent(Intent.ACTION_GET_CONTENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            startActivityForResult(pick, SEND_FILES)
        }

        @SuppressLint("BatteryLife")
        @JavascriptInterface fun allow(what: String) = runOnUiThread {
            val screen = if (what == "battery") {
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            } else Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            try { startActivity(screen) } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "Open this in your phone's settings", Toast.LENGTH_LONG).show()
            }
        }
    }
}

/** "Send to laptop" in the text selection menu of any app. */
class SendTextActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val text = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString() ?: ""
        if (!SyncService.running) SyncService.start(this)
        val message = when {
            !Core.clipOn -> "Clipboard sharing is off in Self Chat"
            !Core.sendClip(text, true) -> "That text can't be sent"
            Core.connected -> "Sent to laptop"
            else -> "Laptop not connected. Sends if it connects within 2 minutes"
        }
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        finish()
    }
}

/** "Self Chat" in Android's Share menu: files go to the laptop, links and text become a note. */
class ShareActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (!SyncService.running) SyncService.start(this)
        @Suppress("DEPRECATION")
        val files = if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
            intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
        } else listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim() ?: ""
        val sent = files.count(Files::send)
        val message = when {
            files.isNotEmpty() && sent < files.size -> "Some files could not be read"
            files.isNotEmpty() -> if (Core.connected) "Sending to laptop" else "Sends when your laptop connects"
            text.isNotEmpty() -> { Core.addNote(text, listOf()); "Saved as a note" }
            else -> "Nothing to share"
        }
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        finish()
    }
}
