package ru.ufei.pos

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.widget.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class ChatDialog(
    private val context: Context,
    private val senderName: String,
    private val getServerUrl: () -> String
) {
    private var dialog: AlertDialog? = null
    private var job: Job? = null
    private lateinit var messagesBox: LinearLayout
    private lateinit var scroll: ScrollView

    fun show() {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
            setBackgroundColor(Color.parseColor("#1E1E2E"))
        }

        scroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 550
            )
        }
        messagesBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(messagesBox)
        root.addView(scroll)

        val inputRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 16, 0, 0)
        }
        val input = EditText(context).apply {
            hint = "Сообщение..."
            setHintTextColor(Color.GRAY)
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val sendBtn = Button(context).apply {
            text = "➤"
            setBackgroundColor(Color.parseColor("#28A745"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                val txt = input.text.toString().trim()
                if (txt.isNotEmpty()) {
                    input.setText("")
                    sendMessage(txt)
                }
            }
        }
        inputRow.addView(input)
        inputRow.addView(sendBtn)
        root.addView(inputRow)

        dialog = AlertDialog.Builder(context)
            .setTitle("💬 Чат: Касса ↔ Кухня")
            .setView(root)
            .setNegativeButton("Закрыть") { d, _ -> d.dismiss() }
            .setOnDismissListener { job?.cancel() }
            .show()

        job = CoroutineScope(Dispatchers.Main).launch {
            while (isActive) {
                refreshMessages()
                delay(2500)
            }
        }
    }

    private fun sendMessage(text: String) {
        val base = getServerUrl().trimEnd('/')
        if (base.isEmpty()) return
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val conn = URL("$base/p2p/chat").openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                conn.doOutput = true
                val payload = JSONObject().apply {
                    put("sender", senderName)
                    put("text", text)
                }
                conn.outputStream.write(payload.toString().toByteArray(Charsets.UTF_8))
                conn.responseCode
                conn.disconnect()
                withContext(Dispatchers.Main) { refreshMessages() }
            } catch (_: Exception) {}
        }
    }

    private suspend fun refreshMessages() {
        val base = getServerUrl().trimEnd('/')
        if (base.isEmpty()) return
        val arr = withContext(Dispatchers.IO) {
            try {
                val conn = URL("$base/p2p/chat").openConnection() as HttpURLConnection
                conn.connectTimeout = 2000
                conn.readTimeout = 2000
                val res = if (conn.responseCode == 200) conn.inputStream.bufferedReader().readText() else "[]"
                conn.disconnect()
                JSONArray(res)
            } catch (_: Exception) { JSONArray() }
        }

        messagesBox.removeAllViews()
        for (i in 0 until arr.length()) {
            val m = arr.getJSONObject(i)
            val isMe = m.optString("sender") == senderName
            val tv = TextView(context).apply {
                text = "${m.optString("sender")} (${m.optString("time")}):\n${m.optString("text")}"
                setTextColor(Color.WHITE)
                textSize = 14f
                setPadding(20, 12, 20, 12)
                setBackgroundColor(Color.parseColor(if (isMe) "#2B5278" else "#2F2F42"))
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    setMargins(0, 6, 0, 6)
                    gravity = if (isMe) Gravity.END else Gravity.START
                }
                layoutParams = lp
            }
            messagesBox.addView(tv)
        }
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }
}
