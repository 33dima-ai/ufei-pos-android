package ru.ufei.pos

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.webkit.*
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var localServer: LocalP2pServer? = null
    private var lanDiscovery: LanDiscovery? = null
    private var discoveredMasterUrl: String = ""
    private var pendingWebPermission: PermissionRequest? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ensureCameraPermission()

        val prefs = getSharedPreferences("ufei_pos_cfg", Context.MODE_PRIVATE)
        val savedUrl = prefs.getString("site_url", "") ?: ""
        if (savedUrl.isEmpty()) showUrlSetupScreen(prefs) else initWorkspace(savedUrl)
    }

    private fun ensureCameraPermission() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 101)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                pendingWebPermission?.grant(pendingWebPermission?.resources)
            } else {
                pendingWebPermission?.deny()
            }
            pendingWebPermission = null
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
        val urlInput = EditText(this).apply {
            setText("https://ufei.ru")
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#222232"))
            setPadding(24, 24, 24, 24)
        }
        val btn = Button(this).apply {
            text = "Подключиться"
            setBackgroundColor(Color.parseColor("#28A745"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                var u = urlInput.text.toString().trim().trimEnd('/')
                if (u.isNotEmpty()) {
                    if (!u.startsWith("http")) u = "https://$u"
                    prefs.edit().putString("site_url", u).apply()
                    initWorkspace(u)
                }
            }
        }
        root.addView(title)
        root.addView(urlInput)
        root.addView(btn)
        setContentView(root)
    }
    @SuppressLint("SetJavaScriptEnabled")
    private fun initWorkspace(siteUrl: String) {
        val frame = FrameLayout(this)
        webView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.allowFileAccess = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView?, r: WebResourceRequest?): Boolean {
                    val uri = r?.url ?: return false
                    if (uri.scheme == "rawbt") { openRawBt(uri); return true }
                    return false
                }
                override fun onPageFinished(v: WebView?, u: String?) {
                    super.onPageFinished(v, u)
                    injectP2pBridgeScript()
                }
                override fun onReceivedError(v: WebView?, r: WebResourceRequest?, e: WebResourceError?) {
                    if (r?.isForMainFrame == true) {
                        val html = getSharedPreferences("ufei_pos_offline", Context.MODE_PRIVATE)
                            .getString("cached_html_${BuildConfig.APP_ROLE}", "") ?: ""
                        if (html.isNotEmpty()) v?.loadDataWithBaseURL(siteUrl, html, "text/html", "UTF-8", null)
                        else if (discoveredMasterUrl.isNotEmpty() && BuildConfig.APP_ROLE == "app") v?.loadUrl("$discoveredMasterUrl/app")
                    }
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest?) {
                    if (request == null) return
                    runOnUiThread {
                        if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                            request.grant(request.resources)
                        } else {
                            pendingWebPermission = request
                            ActivityCompat.requestPermissions(this@MainActivity, arrayOf(Manifest.permission.CAMERA), 101)
                        }
                    }
                }
            }

            addJavascriptInterface(object {
                @JavascriptInterface
                fun savePageHtml(html: String) {
                    if (html.length > 500) {
                        getSharedPreferences("ufei_pos_offline", Context.MODE_PRIVATE)
                            .edit().putString("cached_html_${BuildConfig.APP_ROLE}", html).apply()
                    }
                }

                @JavascriptInterface
                fun getLocalP2pBase(): String = if (BuildConfig.IS_MASTER) "http://127.0.0.1:8080" else discoveredMasterUrl

                @JavascriptInterface
                fun isDeviceOnline(): Boolean = checkInternetAvailable()

                @JavascriptInterface
                fun scanQrCode() {
                    runOnUiThread {
                        val scanner = GmsBarcodeScanning.getClient(this@MainActivity)
                        scanner.startScan()
                            .addOnSuccessListener { barcode ->
                                val raw = barcode.rawValue ?: ""
                                if (raw.isNotEmpty()) {
                                    val safe = raw.replace("'", "\\'")
                                    webView.evaluateJavascript(
                                        "stopQrScan(); var inp=document.getElementById('cardInput'); if(inp){inp.value='$safe';} if(typeof checkCard==='function'){checkCard('$safe');}",
                                        null
                                    )
                                }
                            }
                            .addOnFailureListener {
                                Toast.makeText(this@MainActivity, "Не удалось запустить сканер", Toast.LENGTH_SHORT).show()
                            }
                    }
                }

                @JavascriptInterface
                fun localApiRequest(path: String, method: String, body: String): String {
                    val base = if (BuildConfig.IS_MASTER) "http://127.0.0.1:8080" else discoveredMasterUrl
                    if (base.isEmpty()) return "{\"error\":\"no_local_server\"}"
                    return try {
                        val conn = URL(base + path).openConnection() as HttpURLConnection
                        conn.requestMethod = method
                        conn.connectTimeout = 3000
                        conn.readTimeout = 3000
                        if (method == "POST") {
                            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                            conn.doOutput = true
                            conn.outputStream.write(body.toByteArray(Charsets.UTF_8))
                        }
                        val code = conn.responseCode
                        val text = if (code in 200..299) conn.inputStream.bufferedReader().readText() else "{\"error\":\"HTTP $code\"}"
                        conn.disconnect()
                        text
                    } catch (e: Exception) {
                        "{\"error\":\"${e.message}\"}"
                    }
                }
            }, "AndroidPosBridge")
        }
        frame.addView(webView)

        if (BuildConfig.HAS_CHAT) {
            val fab = FloatingActionButton(this).apply {
                setImageResource(android.R.drawable.stat_notify_chat)
                setBackgroundColor(Color.parseColor("#FF9800"))
                layoutParams = FrameLayout.LayoutParams(-2, -2).apply {
                    gravity = Gravity.BOTTOM or Gravity.START
                    setMargins(28, 28, 28, 28)
                }
                setOnClickListener {
                                       val role = when (BuildConfig.APP_ROLE) {
                        "pos" -> "Касса"
                        "kitchen" -> "Кухня"
                        "courier" -> "Курьер"
                        else -> "Сотрудник"
                    }

                    ChatDialog(this@MainActivity, role) {
                        if (BuildConfig.IS_MASTER) "http://127.0.0.1:8080" else discoveredMasterUrl
                    }.show()
                }
                setOnLongClickListener { askChangeSiteUrl(); true }
            }
            frame.addView(fab)
        } else {
            val gear = Button(this).apply {
                text = "⚙"
                alpha = 0.45f
                setBackgroundColor(Color.TRANSPARENT)
                setTextColor(Color.WHITE)
                layoutParams = FrameLayout.LayoutParams(110, 110).apply { gravity = Gravity.TOP or Gravity.END }
                setOnLongClickListener { askChangeSiteUrl(); true }
            }
            frame.addView(gear)
        }
        setContentView(frame)

        lanDiscovery = LanDiscovery(this)
        if (BuildConfig.IS_MASTER) {
            localServer = LocalP2pServer(this, siteUrl).also { it.start(8080) }
            lanDiscovery?.registerMasterServer(8080)
        } else {
            lanDiscovery?.discoverMasterServer { discoveredMasterUrl = it }
        }

        val target = "$siteUrl/${BuildConfig.APP_ROLE}"
        if (checkInternetAvailable()) {
                          val target = "$siteUrl/${BuildConfig.APP_ROLE}"
        if (checkInternetAvailable()) {
            webView.clearCache(true)
            webView.loadUrl(target)
        } else {
            val html = getSharedPreferences("ufei_pos_offline", Context.MODE_PRIVATE)
                .getString("cached_html_${BuildConfig.APP_ROLE}", "") ?: ""
            if (html.isNotEmpty()) webView.loadDataWithBaseURL(siteUrl, html, "text/html", "UTF-8", null)
            else if (discoveredMasterUrl.isNotEmpty() && BuildConfig.APP_ROLE == "app") webView.loadUrl("$discoveredMasterUrl/app")
            else webView.loadUrl(target)
        }

            webView.clearCache(true)
            webView.loadUrl(target)
        }

            webView.loadUrl(target)
        } else {
            val html = getSharedPreferences("ufei_pos_offline", Context.MODE_PRIVATE)
                .getString("cached_html_${BuildConfig.APP_ROLE}", "") ?: ""
            if (html.isNotEmpty()) webView.loadDataWithBaseURL(siteUrl, html, "text/html", "UTF-8", null)
            else if (discoveredMasterUrl.isNotEmpty() && BuildConfig.APP_ROLE == "app") webView.loadUrl("$discoveredMasterUrl/app")
            else webView.loadUrl(target)
        }

        private fun injectP2pBridgeScript() {
        val js = "(function(){if(window.__ufeiBridgeInstalled)return;window.__ufeiBridgeInstalled=true;setTimeout(function(){try{if(document.documentElement&&document.documentElement.outerHTML){AndroidPosBridge.savePageHtml(document.documentElement.outerHTML);}}catch(e){}},2000);window.startQrScan=function(){if(typeof AndroidPosBridge!=='undefined'&&AndroidPosBridge.scanQrCode){AndroidPosBridge.scanQrCode();}};const origFetch=window.fetch;window.fetch=async function(resource,init){const urlStr=(typeof resource==='string')?resource:(resource&&resource.url?resource.url:'');const p2pBase=AndroidPosBridge.getLocalP2pBase();if(urlStr.indexOf('ff-pos/v1')!==-1){try{const res=await origFetch(resource,init);if(res&&res.ok)return res;}catch(err){}if(p2pBase){let endpoint='';const idx=urlStr.indexOf('/ff-pos/v1');if(idx!==-1){endpoint='/wp-json'+urlStr.substring(idx);if(endpoint.indexOf('?')===-1&&endpoint.indexOf('&')!==-1){endpoint=endpoint.replace('&','?');}}if(endpoint){return origFetch(p2pBase+endpoint,init);}}}return origFetch(resource,init);};})();"
        webView.evaluateJavascript(js, null)
    }

    private fun openRawBt(uri: Uri) {
        try { startActivity(Intent(Intent.ACTION_VIEW, uri).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }) }
        catch (_: Exception) { Toast.makeText(this, "Установите приложение RawBT", Toast.LENGTH_LONG).show() }
    }

       private fun openRawBt(uri: Uri) {
        try { startActivity(Intent(Intent.ACTION_VIEW, uri).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }) }
        catch (_: Exception) { Toast.makeText(this, "Установите приложение RawBT", Toast.LENGTH_LONG).show() }
    }

       private fun injectP2pBridgeScript() {
        val js = "(function(){if(window.__ufeiBridgeInstalled)return;window.__ufeiBridgeInstalled=true;setTimeout(function(){try{if(document.documentElement&&document.documentElement.outerHTML){AndroidPosBridge.savePageHtml(document.documentElement.outerHTML);}}catch(e){}},2000);window.startQrScan=function(){if(typeof AndroidPosBridge!=='undefined'&&AndroidPosBridge.scanQrCode){AndroidPosBridge.scanQrCode();}};const origFetch=window.fetch;window.fetch=async function(resource,init){const urlStr=(typeof resource==='string')?resource:(resource&&resource.url?resource.url:'');const p2pBase=AndroidPosBridge.getLocalP2pBase();if(urlStr.indexOf('ff-pos/v1')!==-1){try{const res=await origFetch(resource,init);if(res&&res.ok)return res;}catch(err){}if(p2pBase){let endpoint='';const idx=urlStr.indexOf('/ff-pos/v1');if(idx!==-1){endpoint='/wp-json'+urlStr.substring(idx);if(endpoint.indexOf('?')===-1&&endpoint.indexOf('&')!==-1){endpoint=endpoint.replace('&','?');}}if(endpoint){return origFetch(p2pBase+endpoint,init);}}}return origFetch(resource,init);};})();"
        webView.evaluateJavascript(js, null)
    }

    private fun openRawBt(uri: Uri) {
        try { startActivity(Intent(Intent.ACTION_VIEW, uri).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }) }
        catch (_: Exception) { Toast.makeText(this, "Установите приложение RawBT", Toast.LENGTH_LONG).show() }
    }

    private fun askChangeSiteUrl() {
        val prefs = getSharedPreferences("ufei_pos_cfg", Context.MODE_PRIVATE)
        val inp = EditText(this).apply { setText(prefs.getString("site_url", "https://ufei.ru")) }
        AlertDialog.Builder(this).setTitle("Адрес сайта").setView(inp)
            .setPositiveButton("Сохранить") { _, _ ->
                var u = inp.text.toString().trim().trimEnd('/')
                if (u.isNotEmpty()) {
                    if (!u.startsWith("http")) u = "https://$u"
                    prefs.edit().putString("site_url", u).apply()
                    recreate()
                }
            }.setNegativeButton("Отмена", null).show()
    }

    private fun checkInternetAvailable(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
               caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    override fun onDestroy() {
        super.onDestroy()
        lanDiscovery?.stop()
        localServer?.stop()
    }
}
