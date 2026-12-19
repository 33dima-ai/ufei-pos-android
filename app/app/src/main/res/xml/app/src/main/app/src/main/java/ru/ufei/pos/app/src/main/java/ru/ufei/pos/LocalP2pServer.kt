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
                allowNonSimpleContentTypes = true
                allowCredentials = true
                allowHeader(HttpHeaders.ContentType)
                allowHeader(HttpHeaders.Authorization)
                allowMethod(HttpMethod.Get)
                allowMethod(HttpMethod.Post)
                allowMethod(HttpMethod.Options)
            }
            routing {
                get("/p2p/ping") {
                    call.respondText("{\"ok\":true,\"role\":\"master\"}", ContentType.Application.Json)
                }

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

                get("/wp-json/ff-pos/v1/promotions") {
                    call.respondText("[]", ContentType.Application.Json)
                }

                get("/wp-json/ff-pos/v1/kitchen") {
                    val all = getLocalOrdersJson()
                    val active = JSONArray()
                    for (i in 0 until all.length()) {
                        val o = all.getJSONObject(i)
                        val st = o.optString("status")
                        if (st == "new_online" || st == "cooking" || st == "ready") active.put(o)
                    }
                    val resp = JSONObject().apply {
                        put("orders", active)
                        put("recipes", JSONObject())
                    }
                    call.respondText(resp.toString(), ContentType.Application.Json)
                }

                get("/wp-json/ff-pos/v1/courier-orders") {
                    val all = getLocalOrdersJson()
                    val deliv = JSONArray()
                    for (i in 0 until all.length()) {
                        val o = all.getJSONObject(i)
                        val st = o.optString("status")
                        if (o.optString("delivery_mode") == "delivery" && (st == "new_online" || st == "cooking" || st == "ready" || st == "delivering")) {
                            deliv.put(o)
                        }
                    }
                    call.respondText(deliv.toString(), ContentType.Application.Json)
                }

                get("/wp-json/ff-pos/v1/public-queue") {
                    val all = getLocalOrdersJson()
                    val q = JSONArray()
                    for (i in 0 until all.length()) {
                        val o = all.getJSONObject(i)
                        val st = o.optString("status")
                        if (st == "cooking" || st == "ready" || st == "delivering") q.put(o)
                    }
                    call.respondText(q.toString(), ContentType.Application.Json)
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

                get("/wp-json/ff-pos/v1/order-status") {
                    val id = call.request.queryParameters["id"]?.toIntOrNull() ?: 0
                    val all = getLocalOrdersJson()
                    var st = "new"
                    for (i in 0 until all.length()) {
                        val o = all.getJSONObject(i)
                        if (o.optInt("id") == id) {
                            st = o.optString("status", "new")
                            if (st == "new_online") st = "new"
                            break
                        }
                    }
                    call.respondText("{\"id\":$id,\"status\":\"$st\"}", ContentType.Application.Json)
                }

                get("/wp-json/ff-pos/v1/history") {
                    val all = getLocalOrdersJson()
                    val rev = JSONArray()
                    for (i in all.length() - 1 downTo 0) rev.put(all.getJSONObject(i))
                    call.respondText(rev.toString(), ContentType.Application.Json)
                }
                            post("/wp-json/ff-pos/v1/checkout") {
                    val reqObj = JSONObject(call.receiveText())
                    val existingId = reqObj.optInt("existing_order_id", 0)
                    val list = getLocalOrdersJson()

                    if (existingId > 0) {
                        var foundTotal = 0.0
                        for (i in 0 until list.length()) {
                            val o = list.getJSONObject(i)
                            if (o.optInt("id") == existingId) {
                                foundTotal = o.optDouble("total", 0.0)
                                o.put("status", "done")
                                o.put("paid_at_pos", true)
                                o.put("payment_method", reqObj.optString("payment_method", "cash"))
                                o.put("payment", if (reqObj.optString("payment_method") == "card") "Карта" else "Наличные")
                                o.put("synced", false)
                            }
                        }
                        saveLocalOrdersJson(list)
                        call.respondText("{\"ok\":true,\"order_id\":$existingId,\"total\":$foundTotal}", ContentType.Application.Json)
                        return@post
                    }


                    val nextId = prefs.getInt("local_order_seq", 5000) + 1
                    prefs.edit().putInt("local_order_seq", nextId).apply()

                    val src = reqObj.optString("source", "pos")
                    val status = if (src == "app" || src == "site") "new_online" else "cooking"
                    val timeStr = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

                    val items = reqObj.optJSONArray("items") ?: JSONArray()
                    var total = 0.0
                    val descParts = mutableListOf<String>()
                    for (i in 0 until items.length()) {
                        val it = items.getJSONObject(i)
                        val q = it.optInt("qty", 1)
                        total += it.optDouble("price", 0.0) * q
                        descParts.add("${it.optString("name", "Позиция")} ×$q")
                    }
                    total = maxOf(0.0, total - reqObj.optDouble("discount_sum", 0.0)) + reqObj.optDouble("tips", 0.0)

                    val orderRecord = JSONObject().apply {
                        put("id", nextId)
                        put("status", status)
                        put("source", src)
                        put("delivery_mode", reqObj.optString("delivery_mode", "pickup"))
                        put("delivery_address", reqObj.optString("delivery_address", ""))
                        put("total", total)
                        put("discount", reqObj.optDouble("discount_sum", 0.0))
                        put("payment_method", reqObj.optString("payment_method", "cash"))
                        put("payment", if (reqObj.optString("payment_method") == "card") "Карта" else "Наличные")
                        put("created_at", timeStr)
                        put("time", timeStr)
                        put("customer_name", reqObj.optString("customer_name", "Гость"))
                        put("customer_phone", reqObj.optString("customer_phone", ""))
                        put("items", items)
                        put("items_text", descParts.joinToString(", "))
                        put("raw_payload", reqObj)
                        put("synced", false)
                    }

                    list.put(orderRecord)
                    saveLocalOrdersJson(list)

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
                    saveLocalOrdersJson(list)
                    call.respondText("{\"ok\":true}", ContentType.Application.Json)
                }
            }
        }.start(wait = false)

        scope.launch {
            while (isActive) {
                syncWithRemoteSite()
                delay(12_000)
            }
        }
    }

    @Synchronized
    private fun getLocalOrdersJson(): JSONArray {
        val raw = prefs.getString("local_orders", "[]") ?: "[]"
        return try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
    }

    @Synchronized
    private fun saveLocalOrdersJson(arr: JSONArray) {
        prefs.edit().putString("local_orders", arr.toString()).commit()
    }

       private fun syncWithRemoteSite() {
        val base = remoteSiteUrl.trimEnd('/')
        if (base.isEmpty()) return
        try {
            // 1. Обновляем кэш меню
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

            // 2. Отправляем на сайт локальные заказы, созданные без интернета
            val list = getLocalOrdersJson()
            var changed = false
            for (i in 0 until list.length()) {
                val ord = list.getJSONObject(i)
                if (!ord.optBoolean("synced", true) && ord.has("raw_payload")) {
                    val postConn = URL("$base/wp-json/ff-pos/v1/checkout").openConnection() as HttpURLConnection
                    postConn.requestMethod = "POST"
                    postConn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    postConn.connectTimeout = 4000
                    postConn.readTimeout = 4000
                    postConn.doOutput = true
                    postConn.outputStream.write(ord.getJSONObject("raw_payload").toString().toByteArray(Charsets.UTF_8))
                    if (postConn.responseCode == 200) {
                        ord.put("synced", true)
                        changed = true
                    }
                    postConn.disconnect()
                }
            }
            if (changed) saveLocalOrdersJson(list)

            // 3. Подтягиваем с сайта текущие активные заказы (кухня + доставка), чтобы они не пропадали при обрыве сети
            val kConn = URL("$base/wp-json/ff-pos/v1/kitchen").openConnection() as HttpURLConnection
            kConn.connectTimeout = 4000
            kConn.readTimeout = 4000
            if (kConn.responseCode == 200) {
                val kResp = JSONObject(kConn.inputStream.bufferedReader().readText())
                val remoteOrders = kResp.optJSONArray("orders") ?: JSONArray()
                val merged = JSONArray()

                // Сначала сохраняем неотправленные локальные заказы (ID >= 5000)
                val currentLocal = getLocalOrdersJson()
                for (i in 0 until currentLocal.length()) {
                    val loc = currentLocal.getJSONObject(i)
                    if (!loc.optBoolean("synced", true)) {
                        merged.put(loc)
                    }
                }

                // Добавляем актуальные заказы с сайта с пометкой synced = true
                for (i in 0 until remoteOrders.length()) {
                    val rOrd = remoteOrders.getJSONObject(i)
                    rOrd.put("synced", true)
                    merged.put(rOrd)
                }

                saveLocalOrdersJson(merged)
            }
            kConn.disconnect()
        } catch (_: Exception) {}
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
            if (changed) saveLocalOrdersJson(list)
        } catch (_: Exception) {}
    }

    fun stop() {
        scope.cancel()
        server?.stop(500, 1000)
    }
}
