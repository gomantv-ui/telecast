package com.telecast.tv

import android.os.Build
import fi.iki.elonen.NanoHTTPD
import org.json.JSONObject

data class PlayRequest(
    val url: String,
    val title: String,
    val type: String,
    val headers: Map<String, String>,
    val positionSec: Double
)

/**
 * Pequeño servidor HTTP en la tele (puerto 8765) que recibe órdenes de la extensión de Chrome.
 *   GET  /info    -> datos de la app
 *   GET  /status  -> estado del reproductor (JSON)
 *   POST /play    -> {url, title, type, headers, position}
 *   POST /cmd     -> {action, value}
 */
class CastServer(port: Int, private val listener: Listener) : NanoHTTPD(port) {

    interface Listener {
        fun onPlay(request: PlayRequest)
        fun onCommand(action: String, value: String?)
        fun currentStatus(): String
    }

    override fun serve(session: IHTTPSession): Response {
        if (session.method == Method.OPTIONS) {
            return cors(newFixedLengthResponse(Response.Status.OK, MIME_PLAINTEXT, ""))
        }
        return try {
            when (session.uri) {
                "/info" -> json(
                    JSONObject()
                        .put("app", "TeleCast")
                        .put("version", 1)
                        .put("device", Build.MODEL ?: "TV")
                        .toString()
                )
                "/status" -> json(listener.currentStatus())
                "/play" -> {
                    val o = JSONObject(readBody(session))
                    val headers = HashMap<String, String>()
                    o.optJSONObject("headers")?.let { hj ->
                        hj.keys().forEach { k -> headers[k] = hj.optString(k) }
                    }
                    val url = o.getString("url")
                    if (!url.startsWith("http://") && !url.startsWith("https://")) {
                        throw IllegalArgumentException("La URL tiene que empezar por http:// o https://")
                    }
                    listener.onPlay(
                        PlayRequest(
                            url = url,
                            title = o.optString("title", "Vídeo"),
                            type = o.optString("type", ""),
                            headers = headers,
                            positionSec = o.optDouble("position", 0.0)
                        )
                    )
                    json("{\"ok\":true}")
                }
                "/cmd" -> {
                    val o = JSONObject(readBody(session))
                    val value = if (o.has("value") && !o.isNull("value")) o.get("value").toString() else null
                    listener.onCommand(o.getString("action"), value)
                    json("{\"ok\":true}")
                }
                else -> cors(newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "No encontrado"))
            }
        } catch (e: Exception) {
            cors(
                newFixedLengthResponse(
                    Response.Status.BAD_REQUEST, "application/json",
                    JSONObject().put("error", e.message ?: e.toString()).toString()
                )
            )
        }
    }

    private fun readBody(session: IHTTPSession): String {
        val len = session.headers["content-length"]?.toIntOrNull() ?: 0
        if (len <= 0) return "{}"
        val buf = ByteArray(len)
        var read = 0
        val input = session.inputStream
        while (read < len) {
            val n = input.read(buf, read, len - read)
            if (n < 0) break
            read += n
        }
        return String(buf, 0, read, Charsets.UTF_8)
    }

    private fun json(body: String): Response =
        cors(newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", body))

    private fun cors(r: Response): Response {
        r.addHeader("Access-Control-Allow-Origin", "*")
        r.addHeader("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        r.addHeader("Access-Control-Allow-Headers", "*")
        r.addHeader("Access-Control-Allow-Private-Network", "true")
        r.addHeader("Cache-Control", "no-store")
        return r
    }
}
