package ru.ufei.pos

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.*
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.floatingactionbutton.FloatingActionButton

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var localServer: LocalP2pServer? = null
    private var lanDiscovery: LanDiscovery? = null
    private var discoveredMasterUrl: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val prefs = getSharedPreferences("ufei_pos_cfg", Context.MODE_PRIVATE)
        val savedUrl = prefs.getString("site_url", "") ?: ""

        if (savedUrl.isEmpty()) {
            showUrlSetupScreen(prefs)
        } else {
            initWorkspace(savedUrl)
        }
    }

    private fun showUrlSetupScreen(prefs: android.content.SharedPreferences) {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
            setBackgroundColor(Color.parseColor("#14141F"))
        }

        val title = TextView(this).apply {
            text = "Ufei Food POS"
            textSize = 26f
            setTextColor(Color.parseColor("#FF9800"))
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 16)
        }

        val sub = TextView(this).apply {
            text = "Укажите адрес вашего сайта WordPress:"
            textSize = 15f
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 24)
        }

        val urlInput = EditText(this).apply {
            setText("https://ufei.ru")
            hint = "https://ваш-сайт.ru"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            setBackgroundColor(Color.parseColor("#222232"))
            setPadding(24, 24, 24, 24)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val btn = Button(this).apply {
            text = "Подключиться"
            setBackgroundColor(Color.parseColor("#28A745"))
            setTextColor(Color.WHITE)
            textSize = 16f
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 24, 0, 0) }
            layoutParams = lp
            setOnClickListener {
                var entered = urlInput.text.toString().trim().trimEnd('/')
                if (entered.isNotEmpty()) {
                    if (!entered.startsWith("http://") && !entered.startsWith("https://")) {
                        entered = "https://$entered"
                    }
                    prefs.edit().putString("site_url", entered).apply()
                    initWorkspace(entered)
                }
            }
        }

        root.addView(title)
        root.addView(sub)
        root.addView(urlInput)
        root.addView(btn)
        setContentView(root)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun initWorkspace(siteUrl: String) {
        val frame = FrameLayout(this)

        webView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.allowFileAccess = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val uri = request?.url ?: return false
                    if (uri.scheme == "rawbt") {
                        openRawBt(uri)
                        return true
                    }
                    return false
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    injectP2pBridgeScript()
                }

                override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                    if (request?.isForMainFrame == true) {
                        val offlinePrefs = getSharedPreferences("ufei_pos_offline", Context.MODE_PRIVATE)
                        val cachedHtml = offlinePrefs.getString("cached_html_${BuildConfig.APP_ROLE}", "") ?: ""
                        if (cachedHtml.isNotEmpty()) {
                            view?.loadDataWithBaseURL(siteUrl, cachedHtml, "text/html", "UTF-8", null)
                        }
                    }
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest?) {
                    request?.grant(request.resources)
                }
            }

            addJavascriptInterface(object {
                @JavascriptInterface
                fun savePageHtml(html: String) {
                    if (html.length > 500) {
                        getSharedPreferences("ufei_pos_offline", Context.MODE_PRIVATE)
                            .edit()
                            .putString("cached_html_${BuildConfig.APP_ROLE}", html)
                            .apply()
                    }
                }

                @JavascriptInterface
                fun getLocalP2pBase(): String {
                    return if (BuildConfig.IS_MASTER) {
                        "http://127.0.0.1:8080"
                    } else {
                        discoveredMasterUrl
                    }
                }

                @JavascriptInterface
                fun isDeviceOnline(): Boolean {
                    return checkInternetAvailable()
                }
            }, "AndroidPosBridge")
        }

        frame.addView(webView)

        // Плавающая кнопка настроек URL (долгое нажатие) и чата Касса <-> Кухня
        if (BuildConfig.HAS_CHAT) {
            val chatFab = FloatingActionButton(this).apply {
                setImageResource(android.R.drawable.stat_notify_chat)
                setBackgroundColor(Color.parseColor("#FF9800"))
                val lp = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    gravity = Gravity.BOTTOM or Gravity.START
                    setMargins(28, 28, 28, 28)
                }
                layoutParams = lp
                setOnClickListener {
                    val roleName = if (BuildConfig.IS_MASTER) "Касса" else "Кухня"
                    ChatDialog(this@MainActivity, roleName) {
                        if (BuildConfig.IS_MASTER) "http://127.0.0.1:8080" else discoveredMasterUrl
                    }.show()
                }
                setOnLongClickListener {
                    askChangeSiteUrl()
                    true
                }
            }
            frame.addView(chatFab)
        } else {
            val settingsBtn = Button(this).apply {
                text = "⚙"
                alpha = 0.45f
                setBackgroundColor(Color.TRANSPARENT)
                setTextColor(Color.WHITE)
                val lp = FrameLayout.LayoutParams(110, 110).apply {
                    gravity = Gravity.TOP or Gravity.END
                }
                layoutParams = lp
                setOnLongClickListener {
                    askChangeSiteUrl()
                    true
                }
            }
            frame.addView(settingsBtn)
                private fun askChangeSiteUrl() {
        val prefs = getSharedPreferences("ufei_pos_cfg", Context.MODE_PRIVATE)
        val inp = EditText(this).apply {
            setText(prefs.getString("site_url", "https://ufei.ru"))
        }
        AlertDialog.Builder(this)
            .setTitle("Адрес сайта")
            .setView(inp)
            .setPositiveButton("Сохранить") { _, _ ->
                var u = inp.text.toString().trim().trimEnd('/')
                if (u.isNotEmpty()) {
                    if (!u.startsWith("http://") && !u.startsWith("https://")) {
                        u = "https://$u"
                    }
                    prefs.edit().putString("site_url", u).apply()
                    recreate()
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun checkInternetAvailable(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    override fun onDestroy() {
        super.onDestroy()
        lanDiscovery?.stop()
        localServer?.stop()
    }
}


        }

        setContentView(frame)

        // Запуск P2P-сервера на Кассе или автопоиск Кассы на остальных устройствах
        lanDiscovery = LanDiscovery(this)
        if (BuildConfig.IS_MASTER) {
            localServer = LocalP2pServer(this, siteUrl).also { it.start(8080) }
            lanDiscovery?.registerMasterServer(8080)
        } else {
            lanDiscovery?.discoverMasterServer { foundUrl ->
                discoveredMasterUrl = foundUrl
            }
        }

        val targetUrl = "$siteUrl/${BuildConfig.APP_ROLE}"
        if (checkInternetAvailable()) {
            webView.loadUrl(targetUrl)
        } else {
            val cachedHtml = getSharedPreferences("ufei_pos_offline", Context.MODE_PRIVATE)
                .getString("cached_html_${BuildConfig.APP_ROLE}", "") ?: ""
            if (cachedHtml.isNotEmpty()) {
                webView.loadDataWithBaseURL(siteUrl, cachedHtml, "text/html", "UTF-8", null)
            } else {
                webView.loadUrl(targetUrl)
            }
        }
    }

    private fun injectP2pBridgeScript() {
        val js = """
            (function() {
                if (window.__ufeiBridgeInstalled) return;
                window.__ufeiBridgeInstalled = true;
                try {
                    if (document.documentElement && document.documentElement.outerHTML) {
                        AndroidPosBridge.savePageHtml(document.documentElement.outerHTML);
                    }
