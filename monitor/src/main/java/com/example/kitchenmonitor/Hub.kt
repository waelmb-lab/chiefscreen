package com.example.kitchenmonitor

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Minimal HTTP client for the kitchen hub.
 * Every call returns the reply as a JSONObject, or null when the hub cannot be reached.
 * A reply with an HTTP error carries "_http" (for example 401 = wrong PIN).
 */
class HubClient(private val host: String, private val pin: String) {

    fun get(path: String): JSONObject? = call("GET", path, null)

    fun post(path: String, body: JSONObject): JSONObject? = call("POST", path, body.toString())

    private fun call(method: String, path: String, body: String?): JSONObject? {
        var conn: HttpURLConnection? = null
        return try {
            val c = URL("http://" + host + path).openConnection() as HttpURLConnection
            conn = c
            c.requestMethod = method
            c.connectTimeout = 3000
            c.readTimeout = 6000
            c.useCaches = false
            if (pin.isNotEmpty()) c.setRequestProperty("X-Pin", pin)
            if (body != null) {
                val bytes = body.toByteArray(Charsets.UTF_8)
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                c.setFixedLengthStreamingMode(bytes.size)
                c.outputStream.use { it.write(bytes) }
            }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val text = if (stream == null) "" else stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = if (text.isEmpty()) JSONObject() else JSONObject(text)
            if (code !in 200..299) json.put("_http", code)
            json
        } catch (e: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
