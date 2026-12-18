package com.example.voiceagent

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.ContactsContract
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.telephony.SmsManager
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

class MainActivity : Activity() {

    companion object {
        // Model badalna ho to sirf yahan badlo
        const val MODEL = "claude-sonnet-5-5"
        const val SYSTEM = """You are the brain of a voice assistant app on an Android phone.
The user speaks Hindi, English or Hinglish. Reply with ONLY one JSON object, no other text:
{"action":"call|sms|email|open_app|none","name":"contact name or empty","number":"phone number if the user said digits, else empty","text":"sms or email body","subject":"email subject","to":"email address if given","app":"app name for open_app","reply":"one short friendly sentence in the user's language"}
Use action "none" for normal questions and put the answer in reply."""
    }

    private lateinit var status: TextView
    private lateinit var keyField: EditText
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("va", Context.MODE_PRIVATE)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 96, 48, 48)
        }
        keyField = EditText(this).apply {
            hint = "Claude API key (sk-ant-...)"
            setText(prefs.getString("key", ""))
            setSingleLine()
        }
        val mic = Button(this).apply {
            text = "🎤 Bolo"
            textSize = 24f
        }
        status = TextView(this).apply {
            text = "Mic dabao aur bolo"
            textSize = 18f
            gravity = Gravity.START
            setPadding(0, 48, 0, 0)
        }
        root.addView(keyField)
        root.addView(mic)
        root.addView(status)
        setContentView(root)

        tts = TextToSpeech(this) {
            tts?.language = Locale("hi", "IN")
        }

        requestPermissions(
            arrayOf(
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.CALL_PHONE,
                Manifest.permission.SEND_SMS,
                Manifest.permission.READ_CONTACTS
            ), 1
        )

        mic.setOnClickListener {
            prefs.edit().putString("key", keyField.text.toString().trim()).apply()
            listen()
        }
    }

    private fun setStatus(s: String) = runOnUiThread { status.text = s }

    private fun listen() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            setStatus("Mic permission do")
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            setStatus("Is phone me speech recognition nahi mila")
            return
        }
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(p: Bundle?) = setStatus("Sun raha hoon...")
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(v: Float) {}
                override fun onBufferReceived(b: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(p: Bundle?) {}
                override fun onEvent(t: Int, p: Bundle?) {}
                override fun onError(e: Int) = setStatus("Samajh nahi aaya (error $e). Dobara bolo.")
                override fun onResults(r: Bundle?) {
                    val text = r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (text.isNullOrBlank()) {
                        setStatus("Kuch sunai nahi diya")
                    } else {
                        handleCommand(text)
                    }
                }
            })
        }
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
        recognizer!!.startListening(i)
    }

    private fun handleCommand(text: String) {
        val key = keyField.text.toString().trim()
        if (key.isEmpty()) {
            setStatus("Pehle API key daalo")
            return
        }
        setStatus("Tumne kaha: $text\nSoch raha hoon...")
        Thread {
            try {
                val result = askClaude(key, text)
                runOnUiThread { runAction(result) }
            } catch (e: Exception) {
                setStatus("Error: ${e.message}")
            }
        }.start()
    }

    private fun askClaude(key: String, userText: String): JSONObject {
        val c = URL("https://api.anthropic.com/v1/messages").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.setRequestProperty("x-api-key", key)
        c.setRequestProperty("anthropic-version", "2023-06-01")
        c.setRequestProperty("content-type", "application/json")
        c.connectTimeout = 15000
        c.readTimeout = 60000
        c.doOutput = true
        val body = JSONObject()
            .put("model", MODEL)
            .put("max_tokens", 500)
            .put("system", SYSTEM)
            .put(
                "messages",
                JSONArray().put(JSONObject().put("role", "user").put("content", userText))
            )
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = c.responseCode
        val stream = if (code in 200..299) c.inputStream else c.errorStream
        val raw = stream.bufferedReader().readText()
        if (code !in 200..299) throw Exception("API $code: $raw")
        val out = JSONObject(raw).getJSONArray("content").getJSONObject(0).getString("text")
        val s = out.indexOf('{')
        val e = out.lastIndexOf('}')
        return JSONObject(out.substring(s, e + 1))
    }

    private fun runAction(a: JSONObject) {
        val reply = a.optString("reply")
        setStatus(reply)
        tts?.speak(reply, TextToSpeech.QUEUE_FLUSH, null, "r")

        when (a.optString("action")) {
            "call" -> {
                val num = resolveNumber(a) ?: return setStatus("Number nahi mila")
                confirm("Call karun: $num ?") {
                    startActivity(Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(num))))
                }
            }
            "sms" -> {
                val num = resolveNumber(a) ?: return setStatus("Number nahi mila")
                val msg = a.optString("text")
                confirm("$num ko SMS bhejun?\n\n$msg") {
                    val sm = if (Build.VERSION.SDK_INT >= 31)
                        getSystemService(SmsManager::class.java)
                    else
                        @Suppress("DEPRECATION") SmsManager.getDefault()
                    sm.sendTextMessage(num, null, msg, null, null)
                    setStatus("SMS bhej diya")
                }
            }
            "email" -> {
                val i = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + a.optString("to")))
                    .putExtra(Intent.EXTRA_SUBJECT, a.optString("subject"))
                    .putExtra(Intent.EXTRA_TEXT, a.optString("text"))
                startActivity(i)
            }
            "open_app" -> openApp(a.optString("app"))
        }
    }

    private fun resolveNumber(a: JSONObject): String? {
        val direct = a.optString("number")
        if (direct.isNotBlank()) return direct
        val name = a.optString("name")
        if (name.isBlank()) return null
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        val col = ContactsContract.CommonDataKinds.Phone.NUMBER
        val cur = contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(col),
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " LIKE ?",
            arrayOf("%$name%"),
            null
        )
        cur?.use { if (it.moveToFirst()) return it.getString(0) }
        return null
    }

    private fun openApp(name: String) {
        val li = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val match = packageManager.queryIntentActivities(li, 0).firstOrNull {
            it.loadLabel(packageManager).toString().contains(name, ignoreCase = true)
        }
        val launch = match?.let { packageManager.getLaunchIntentForPackage(it.activityInfo.packageName) }
        if (launch != null) startActivity(launch) else setStatus("App nahi mila: $name")
    }

    private fun confirm(msg: String, onYes: () -> Unit) {
        AlertDialog.Builder(this)
            .setMessage(msg)
            .setPositiveButton("Haan") { _, _ -> onYes() }
            .setNegativeButton("Nahi", null)
            .show()
    }

    override fun onDestroy() {
        recognizer?.destroy()
        tts?.shutdown()
        super.onDestroy()
    }
}
