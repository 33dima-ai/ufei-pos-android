package ru.ufei.pos

import android.content.Context
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.cio.*
import io.ktor.server.engine.*
import io.ktor.server.plugins.cors.routing.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.CopyOnWriteArrayList

class LocalP2pServer(private val context: Context, private val remoteSiteUrl: String) {
    private val prefs = context.getSharedPreferences("ufei_pos_offline", Context.MODE_PRIVATE)
    private var server: ApplicationEngine? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    data class ChatMsg(val id: Long, val sender: String, val text: String, val time: String)
    val chatMessages = CopyOnWriteArrayList<ChatMsg>()

    fun start(port: Int = 8080) {
        server = embeddedServer(CIO, port = port) {
            install(CORS) {
                anyHost()
                allowHeader(HttpHeaders.ContentType)
                allowMethod(HttpMethod.Get)
                allowMethod(HttpMethod.Post)
            }
            routing {
                get("/p2p/chat") {
                    val arr = JSONArray()
                    chatMessages.takeLast(50).forEach { m ->
                        arr.put(JSONObject().apply {
                            put("id", m.id)
                            put("sender", m.sender)
                            put("text", m.text)
                            put("time", m.time)
                        })
                    }
                    call.respondText(arr.toString(), ContentType.Application.Json)
                }

                post("/p2p/chat") {
                    val body = JSONObject(call.receiveText())
                    val sender = body.optString("sender", "Касса")
                    val text = body.optString("text", "").trim()
                    if (text.isNotEmpty()) {
                        val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
                        chatMessages.add(ChatMsg(System.currentTimeMillis(), sender, text, time))
                    }
                    call.respondText("{\"ok\":true}", ContentType.Application.Json)
                }

                get("/wp-json/ff-pos/v1/menu") {
                    val cachedMenu = prefs.getString("cached_menu", "[]") ?: "[]"
                    call.respondText(cachedMenu, ContentType.Application.Json)
                }

                get("/wp-json/ff-pos/v1/kitchen") {
                    val orders = getLocalOrdersJson()
                    val resp = JSONObject().apply {
                        put("orders", orders)
                        put("recipes", JSONObject())
                    }
                    call.respondText(resp.toString(), ContentType.Application.Json)
                }

                get("/wp-json/ff-pos/v1/public-queue") {
                    call.respondText(getLocalOrdersJson().toString(), ContentType.Application.Json)
                }

                get("/wp-json/ff-pos/v1/online-orders") {
                    val all = getLocalOrdersJson()
                    val online = JSONArray()
                    for (i in 0 until all.length()) {
                        val o = all.getJSONObject(i)
                        if (o.optString("status") == "new_online") online.put(o)
                    }
                    call.respondText(online.toString(), ContentType.Application.Json)
                }

                post("/wp-json/ff-pos/v1/checkout") {
                    val reqObj = JSONObject(call.receiveText())
                    val nextId = prefs.getInt("local_order_seq", 5000) + 1
                    prefs.edit().putInt("local_order_seq", nextId).apply()

                    val src = reqObj.optString("source", "pos")
                    val status = if (src == "app" || src == "site") "new_online" else "cooking"
                    val timeStr = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

                    val items = reqObj.optJSONArray("items") ?: JSONArray()
                    var total = 0.0
                    for (i in 0 until items.length()) {
                        val it = items.getJSONObject(i)
                        total += it.optDouble("price", 0.0) * it.optInt("qty", 1)
                    }
                    total = maxOf(0.0, total - reqObj.optDouble("discount_sum", 0.0)) + reqObj.optDouble("tips", 0.0)

                    val orderRecord = JSONObject().apply {
                        put("id", nextId)
                        put("status", status)
                        put("source", src)
                        put("total", total)
                        put("created_at", timeStr)
                        put("time", timeStr)
                        put("customer_name", reqObj.optString("customer_name", "Гость"))
                        put("customer_phone", reqObj.optString("customer_phone", ""))
                        put("items", items)
                        put("raw_payload", reqObj)
                        put("synced", false)
                    }

                    val list = getLocalOrdersJson()
                    list.put(orderRecord)
                    prefs.edit().putString("local_orders", list.toString()).apply()

                    val res = JSONObject().apply {
                        put("ok", true)
                        put("order_id", nextId)
                        put("total", total)
                    }
                    call.respondText(res.toString(), ContentType.Application.Json)
                }

                post("/wp-json/ff-pos/v1/kitchen/status") {
                    val reqObj = JSONObject(call.receiveText())
                    val oid = reqObj.optInt("order_id", 0)
                    val newSt = reqObj.optString("status", "")
                    val list = getLocalOrdersJson()
                    for (i in 0 until list.length()) {
                        val o = list.getJSONObject(i)
                        if (o.optInt("id") == oid && newSt.isNotEmpty()) {
                            o.put("status", newSt)
                        }
                    }
                    prefs.edit().putString("local_orders", list.toString()).apply()
                    call.respondText("{\"ok\":true}", ContentType.Application.Json)
                }
            }
        }.start(wait = false)

        scope.launch {
            while (isActive) {
                syncWithRemoteSite()
                delay(15_000)
            }
        }
    }

    private fun getLocalOrdersJson(): JSONArray {
        val raw = prefs.getString("local_orders", "[]") ?: "[]"
        return try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
    }

    private fun syncWithRemoteSite() {
        val base = remoteSiteUrl.trimEnd('/')
        if (base.isEmpty()) return
        try {
            val conn = URL("$base/wp-json/ff-pos/v1/menu").openConnection() as HttpURLConnection
            conn.connectTimeout = 4000
            conn.readTimeout = 4000
            if (conn.responseCode == 200) {
                val menuJson = conn.inputStream.bufferedReader().readText()
                if (menuJson.startsWith("[")) {
                    prefs.edit().putString("cached_menu", menuJson).apply()
                }
            }
            conn.disconnect()

            val list = getLocalOrdersJson()
            var changed = false
            for (i in 0 until list.length()) {
                val ord = list.getJSONObject(i)
                if (!ord.optBoolean("synced", true) && ord.has("raw_payload")) {
                    val postConn = URL("$base/wp-json/ff-pos/v1/checkout").openConnection() as HttpURLConnection
                    postConn.requestMethod = "POST"
                    postConn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    postConn.doOutput = true
                    postConn.outputStream.write(ord.getJSONObject("raw_payload").toString().toByteArray(Charsets.UTF_8))
                    if (postConn.responseCode == 200) {
                        ord.put("synced", true)
                        changed = true
                    }
                    postConn.disconnect()
                }
            }
            if (changed) {
                prefs.edit().putString("local_orders", list.toString()).apply()
            }
        } catch (_: Exception) {}
    }

    fun stop() {
        scope.cancel()
        server?.stop(500, 1000)
    }
}
