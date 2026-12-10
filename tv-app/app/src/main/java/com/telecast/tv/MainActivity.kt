package com.telecast.tv

import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Locale
import kotlin.math.abs

@OptIn(UnstableApi::class)
class MainActivity : AppCompatActivity(), CastServer.Listener {

    companion object {
        const val PORT = 8765
        const val DEFAULT_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"
        val SPEEDS = floatArrayOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
    }

    private lateinit var playerView: PlayerView
    private lateinit var idleView: View
    private lateinit var ipText: TextView
    private lateinit var osd: TextView
    private lateinit var prefs: SharedPreferences

    private var player: ExoPlayer? = null
    private var server: CastServer? = null
    private val main = Handler(Looper.getMainLooper())

    private var currentTitle = ""
    private var posKey = ""
    private var lastError: String? = null
    private var ipAddress = "…"
    private var tickCount = 0

    @Volatile
    private var statusJson: String = "{\"state\":\"idle\"}"

    private data class Opt(val id: String, val label: String, val group: Tracks.Group?, val index: Int)

    // ---------------------------------------------------------------- ciclo de vida

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        playerView = findViewById(R.id.playerView)
        idleView = findViewById(R.id.idleView)
        ipText = findViewById(R.id.ipText)
        osd = findViewById(R.id.osd)
        prefs = getSharedPreferences("telecast", MODE_PRIVATE)

        playerView.resizeMode = prefs.getInt("resize", AspectRatioFrameLayout.RESIZE_MODE_FIT)

        try {
            server = CastServer(PORT, this).also { it.start(5000, true) }
        } catch (e: Exception) {
            showOsd("No se pudo abrir el puerto $PORT: ${e.message}", 10000)
        }
        refreshIp()
        main.post(ticker)
    }

    override fun onStop() {
        super.onStop()
        savePosition()
        player?.pause()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        server?.stop()
        releasePlayer()
        super.onDestroy()
    }

    private val ticker = object : Runnable {
        override fun run() {
            tickCount++
            if (player == null && tickCount % 10 == 1) refreshIp()
            if (tickCount % 10 == 0) savePosition()
            statusJson = try { buildStatus() } catch (e: Exception) { "{\"state\":\"idle\"}" }
            main.postDelayed(this, 500)
        }
    }

    private fun refreshIp() {
        ipAddress = localIp()
        ipText.text = "IP de la tele: $ipAddress"
    }

    // ---------------------------------------------------------------- servidor -> app

    override fun onPlay(request: PlayRequest) {
        main.post {
            startPlayback(request)
            // Por si la app estaba en segundo plano, intentamos traerla al frente
            try {
                startActivity(
                    Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Exception) {
            }
        }
    }

    override fun onCommand(action: String, value: String?) {
        main.post { doCommand(action, value) }
    }

    override fun currentStatus(): String = statusJson

    // ---------------------------------------------------------------- reproducción

    private fun startPlayback(r: PlayRequest) {
        savePosition()
        releasePlayer()
        lastError = null

        val headers = HashMap<String, String>()
        var ua = DEFAULT_UA
        for ((k, v) in r.headers) {
            if (k.equals("User-Agent", ignoreCase = true)) ua = v else headers[k] = v
        }
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(ua)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(20000)
            .setDefaultRequestProperties(headers)

        val p = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(http))
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()

        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguage("es")
            .build()

        val builder = MediaItem.Builder()
            .setUri(r.url)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(r.title).build())
        when (r.type.lowercase(Locale.ROOT)) {
            "hls" -> builder.setMimeType(MimeTypes.APPLICATION_M3U8)
            "dash" -> builder.setMimeType(MimeTypes.APPLICATION_MPD)
        }

        currentTitle = r.title
        posKey = "pos_" + r.url.substringBefore('?').substringBefore('#')
        val resumeMs = if (r.positionSec > 1) (r.positionSec * 1000).toLong() else prefs.getLong(posKey, 0L)

        p.addListener(playerListener)
        p.setMediaItem(builder.build(), resumeMs.coerceAtLeast(0))
        p.prepare()
        p.playWhenReady = true

        player = p
        playerView.player = p
        idleView.visibility = View.GONE
        playerView.visibility = View.VISIBLE
        playerView.requestFocus()

        val msg = if (resumeMs > 5000) "▶ $currentTitle\nContinuando en ${fmt(resumeMs)}" else "▶ $currentTitle"
        showOsd(msg, 3500)
    }

    private fun stopPlayback() {
        savePosition()
        releasePlayer()
        playerView.visibility = View.GONE
        idleView.visibility = View.VISIBLE
        refreshIp()
    }

    private fun releasePlayer() {
        player?.let {
            it.removeListener(playerListener)
            it.release()
        }
        player = null
        playerView.player = null
    }

    private fun savePosition() {
        val p = player ?: return
        if (posKey.isEmpty()) return
        val pos = p.currentPosition
        val dur = p.duration
        if (dur == C.TIME_UNSET || dur <= 0 || p.isCurrentMediaItemLive) return
        val e = prefs.edit()
        if (pos > 10_000 && pos < dur - 30_000) e.putLong(posKey, pos) else e.remove(posKey)
        e.apply()
    }

    private val playerListener = object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) {
            if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                player?.seekToDefaultPosition()
                player?.prepare()
                return
            }
            val msg = when {
                error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> {
                    val code = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
                    "El servidor rechazó el vídeo (HTTP ${code ?: "?"}).\nSuele pasar si el enlace ha caducado: vuelve a enviarlo desde Chrome o prueba otro de la lista."
                }
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                    "No se pudo conectar con el servidor del vídeo."
                error.errorCode in 6000..6999 ->
                    "Este vídeo está protegido (DRM) y no se puede reproducir fuera de su web."
                error.errorCode in 3000..3999 ->
                    "Ese enlace no es un vídeo reproducible. Prueba otro de la lista en Chrome."
                error.errorCode in 4000..4999 ->
                    "La tele no puede decodificar este formato de vídeo."
                else -> "Error de reproducción: ${error.errorCodeName}"
            }
            lastError = msg
            showOsd(msg, 10000)
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_READY) lastError = null
            if (state == Player.STATE_ENDED) {
                if (posKey.isNotEmpty()) prefs.edit().remove(posKey).apply()
                showOsd("Fin del vídeo", 3000)
                main.postDelayed({
                    if (player?.playbackState == Player.STATE_ENDED) stopPlayback()
                }, 4000)
            }
        }
    }

    // ---------------------------------------------------------------- mando a distancia

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val p = player
        if (p == null || playerView.visibility != View.VISIBLE) return super.dispatchKeyEvent(event)
        val code = event.keyCode

        if (code == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP) {
                if (playerView.isControllerFullyVisible) playerView.hideController() else stopPlayback()
            }
            return true
        }

        if (event.action == KeyEvent.ACTION_DOWN) {
            when (code) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE -> { togglePlay(); return true }
                KeyEvent.KEYCODE_MEDIA_PLAY -> { p.play(); return true }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> { p.pause(); return true }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { seekBy(30_000); return true }
                KeyEvent.KEYCODE_MEDIA_REWIND -> { seekBy(-30_000); return true }
                KeyEvent.KEYCODE_MEDIA_STOP -> { stopPlayback(); return true }
                KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SETTINGS, KeyEvent.KEYCODE_INFO -> {
                    if (event.repeatCount == 0) showSettings(); return true
                }
            }
            if (!playerView.isControllerFullyVisible) {
                when (code) {
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        val rc = event.repeatCount
                        if (rc > 0 && rc % 2 == 1) return true // un poco de freno al mantener pulsado
                        val step = when {
                            rc < 6 -> 10_000L
                            rc < 16 -> 30_000L
                            rc < 30 -> 60_000L
                            else -> 120_000L
                        }
                        seekBy(if (code == KeyEvent.KEYCODE_DPAD_LEFT) -step else step)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        if (event.repeatCount == 0) {
                            togglePlay()
                            playerView.showController()
                        }
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> { playerView.showController(); return true }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (event.repeatCount == 0) showSettings(); return true
                    }
                }
            }
        } else if (event.action == KeyEvent.ACTION_UP && !playerView.isControllerFullyVisible) {
            when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun togglePlay() {
        val p = player ?: return
        if (p.playbackState == Player.STATE_ENDED) p.seekTo(0)
        if (p.isPlaying) {
            p.pause(); showOsd("⏸ Pausa", 1200)
        } else {
            p.play(); showOsd("▶ Reproduciendo", 1000)
        }
    }

    private fun seekBy(deltaMs: Long) {
        val p = player ?: return
        val dur = p.duration
        var t = p.currentPosition + deltaMs
        if (t < 0) t = 0
        if (dur != C.TIME_UNSET && dur > 0 && t > dur - 1000) t = dur - 1000
        p.seekTo(t)
        val sign = if (deltaMs >= 0) "⏩ +" else "⏪ −"
        val durTxt = if (dur != C.TIME_UNSET && dur > 0) " / ${fmt(dur)}" else ""
        showOsd("$sign${abs(deltaMs) / 1000}s    ${fmt(t)}$durTxt", 1500)
    }

    // ---------------------------------------------------------------- órdenes de Chrome

    private fun doCommand(action: String, value: String?) {
        val p = player ?: return
        when (action) {
            "play" -> p.play()
            "pause" -> p.pause()
            "toggle" -> togglePlay()
            "seek" -> value?.toDoubleOrNull()?.let {
                p.seekTo(it.toLong().coerceAtLeast(0))
                showOsd("⏱ ${fmt(it.toLong())}", 1500)
            }
            "seekRel" -> value?.toDoubleOrNull()?.let { seekBy(it.toLong()) }
            "stop" -> stopPlayback()
            "restart" -> p.seekTo(0)
            "speed" -> value?.toFloatOrNull()?.let { setSpeed(it) }
            "quality" -> applyTrack(C.TRACK_TYPE_VIDEO, value ?: "auto")
            "audio" -> applyTrack(C.TRACK_TYPE_AUDIO, value ?: "auto")
            "subs" -> applyTrack(C.TRACK_TYPE_TEXT, value ?: "off")
            "resize" -> setResize(
                when (value) {
                    "fill" -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                    "zoom" -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                }
            )
        }
    }

    private fun setSpeed(s: Float) {
        player?.setPlaybackSpeed(s)
        showOsd("Velocidad ${speedLabel(s)}", 1500)
    }

    private fun setResize(mode: Int) {
        playerView.resizeMode = mode
        prefs.edit().putInt("resize", mode).apply()
        showOsd("Imagen: ${resizeLabel()}", 1500)
    }

    // ---------------------------------------------------------------- pistas (calidad / audio / subtítulos)

    private fun trackOpts(type: Int): List<Opt> {
        val p = player ?: return emptyList()
        val out = ArrayList<Opt>()
        p.currentTracks.groups.forEachIndexed { gi, g ->
            if (g.type == type) {
                for (i in 0 until g.length) {
                    if (!g.isTrackSupported(i)) continue
                    out.add(Opt("g${gi}_$i", labelFor(type, g.getTrackFormat(i), out.size), g, i))
                }
            }
        }
        if (type == C.TRACK_TYPE_VIDEO) {
            out.sortByDescending { o ->
                val f = o.group!!.getTrackFormat(o.index)
                f.height.toLong() * 1_000_000_000L + f.bitrate.coerceAtLeast(0)
            }
        }
        return out
    }

    private fun labelFor(type: Int, f: Format, n: Int): String {
        if (type == C.TRACK_TYPE_VIDEO) {
            val sb = StringBuilder()
            if (f.height > 0) sb.append("${f.height}p") else sb.append("Pista ${n + 1}")
            if (f.frameRate > 31f) sb.append(" ${f.frameRate.toInt()}fps")
            if (f.bitrate > 0) sb.append(String.format(Locale.US, " · %.1f Mbps", f.bitrate / 1_000_000f))
            return sb.toString()
        }
        val lang = f.language?.takeIf { it.isNotBlank() && it != "und" }?.let { l ->
            Locale(l).getDisplayLanguage(Locale("es")).replaceFirstChar { it.uppercase() }
        }
        val label = f.label
        val sb = StringBuilder()
        when {
            label != null && lang != null && !label.contains(lang, ignoreCase = true) -> sb.append("$label ($lang)")
            label != null -> sb.append(label)
            lang != null -> sb.append(lang)
            else -> sb.append("Pista ${n + 1}")
        }
        if (type == C.TRACK_TYPE_AUDIO && f.channelCount > 2) sb.append(" · ${f.channelCount}ch")
        return sb.toString()
    }

    private fun overrideId(type: Int): String? {
        val p = player ?: return null
        val ov = p.trackSelectionParameters.overrides.values.firstOrNull { it.type == type } ?: return null
        if (ov.trackIndices.isEmpty()) return null
        p.currentTracks.groups.forEachIndexed { gi, g ->
            if (g.mediaTrackGroup == ov.mediaTrackGroup) return "g${gi}_${ov.trackIndices[0]}"
        }
        return null
    }

    private fun selectedId(type: Int): String {
        val p = player ?: return "auto"
        if (type == C.TRACK_TYPE_TEXT &&
            p.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
        ) return "off"
        overrideId(type)?.let { return it }
        if (type == C.TRACK_TYPE_VIDEO) return "auto"
        p.currentTracks.groups.forEachIndexed { gi, g ->
            if (g.type == type) {
                for (i in 0 until g.length) if (g.isTrackSelected(i)) return "g${gi}_$i"
            }
        }
        return if (type == C.TRACK_TYPE_TEXT) "off" else "auto"
    }

    /** Lista (id, texto) con "Automática"/"Desactivados" delante. */
    private fun optionList(type: Int): List<Pair<String, String>> {
        val list = ArrayList<Pair<String, String>>()
        when (type) {
            C.TRACK_TYPE_VIDEO -> {
                val h = player?.videoFormat?.height ?: 0
                list.add("auto" to if (h > 0) "Automática (ahora ${h}p)" else "Automática")
            }
            C.TRACK_TYPE_TEXT -> list.add("off" to "Desactivados")
        }
        trackOpts(type).forEach { list.add(it.id to it.label) }
        return list
    }

    private fun currentLabel(type: Int): String {
        val id = selectedId(type)
        return optionList(type).firstOrNull { it.first == id }?.second
            ?: if (type == C.TRACK_TYPE_TEXT) "Desactivados" else "Automática"
    }

    private fun applyTrack(type: Int, id: String) {
        val p = player ?: return
        val b = p.trackSelectionParameters.buildUpon().clearOverridesOfType(type)
        if (type == C.TRACK_TYPE_TEXT) b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, id == "off")
        if (id != "auto" && id != "off") {
            trackOpts(type).firstOrNull { it.id == id }?.let {
                b.setOverrideForType(TrackSelectionOverride(it.group!!.mediaTrackGroup, it.index))
            }
        }
        p.trackSelectionParameters = b.build()
        val name = when (type) {
            C.TRACK_TYPE_VIDEO -> "Calidad"
            C.TRACK_TYPE_AUDIO -> "Audio"
            else -> "Subtítulos"
        }
        val label = optionList(type).firstOrNull { it.first == id }?.second ?: id
        showOsd("$name: $label", 2000)
    }

    // ---------------------------------------------------------------- menú de opciones en la tele

    private fun showSettings() {
        val p = player ?: return
        val items = arrayOf(
            "Calidad: ${currentLabel(C.TRACK_TYPE_VIDEO)}",
            "Audio: ${currentLabel(C.TRACK_TYPE_AUDIO)}",
            "Subtítulos: ${currentLabel(C.TRACK_TYPE_TEXT)}",
            "Velocidad: ${speedLabel(p.playbackParameters.speed)}",
            "Imagen: ${resizeLabel()}",
            "Volver al principio",
            "Detener y salir"
        )
        AlertDialog.Builder(this)
            .setTitle(currentTitle.ifBlank { "Opciones" })
            .setItems(items) { _, which ->
                when (which) {
                    0 -> pickTrack(C.TRACK_TYPE_VIDEO, "Calidad")
                    1 -> pickTrack(C.TRACK_TYPE_AUDIO, "Audio")
                    2 -> pickTrack(C.TRACK_TYPE_TEXT, "Subtítulos")
                    3 -> pickSpeed()
                    4 -> pickResize()
                    5 -> player?.seekTo(0)
                    6 -> stopPlayback()
                }
            }
            .show()
    }

    private fun pickTrack(type: Int, title: String) {
        val opts = optionList(type)
        if (opts.size <= 1) {
            showOsd("Este vídeo no trae otras opciones de ${title.lowercase()}", 2500)
            return
        }
        val cur = selectedId(type)
        AlertDialog.Builder(this)
            .setTitle(title)
            .setSingleChoiceItems(opts.map { it.second }.toTypedArray(), opts.indexOfFirst { it.first == cur }) { d, w ->
                applyTrack(type, opts[w].first)
                d.dismiss()
            }
            .show()
    }

    private fun pickSpeed() {
        val cur = player?.playbackParameters?.speed ?: 1f
        val labels = SPEEDS.map { speedLabel(it) }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Velocidad")
            .setSingleChoiceItems(labels, SPEEDS.indexOfFirst { abs(it - cur) < 0.01f }) { d, w ->
                setSpeed(SPEEDS[w]); d.dismiss()
            }
            .show()
    }

    private fun pickResize() {
        val modes = intArrayOf(
            AspectRatioFrameLayout.RESIZE_MODE_FIT,
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
            AspectRatioFrameLayout.RESIZE_MODE_FILL
        )
        val labels = arrayOf("Ajustar (sin cortar)", "Rellenar pantalla (zoom)", "Estirar")
        AlertDialog.Builder(this)
            .setTitle("Imagen")
            .setSingleChoiceItems(labels, modes.indexOf(playerView.resizeMode)) { d, w ->
                setResize(modes[w]); d.dismiss()
            }
            .show()
    }

    // ---------------------------------------------------------------- estado para la extensión

    private fun buildStatus(): String {
        val p = player
        val o = JSONObject().put("ip", ipAddress)
        if (p == null) return o.put("state", "idle").toString()
        val state = when {
            lastError != null -> "error"
            p.playbackState == Player.STATE_ENDED -> "ended"
            p.playbackState == Player.STATE_BUFFERING -> "buffering"
            p.isPlaying -> "playing"
            else -> "paused"
        }
        val dur = p.duration
        o.put("state", state)
            .put("title", currentTitle)
            .put("position", p.currentPosition)
            .put("duration", if (dur == C.TIME_UNSET) 0L else dur)
            .put("live", p.isCurrentMediaItemLive)
            .put("speed", p.playbackParameters.speed.toDouble())
            .put("resize", resizeName())
            .put("quality", trackJson(C.TRACK_TYPE_VIDEO))
            .put("audio", trackJson(C.TRACK_TYPE_AUDIO))
            .put("subs", trackJson(C.TRACK_TYPE_TEXT))
        lastError?.let { o.put("error", it) }
        return o.toString()
    }

    private fun trackJson(type: Int): JSONObject {
        val arr = JSONArray()
        optionList(type).forEach { arr.put(JSONObject().put("id", it.first).put("label", it.second)) }
        return JSONObject().put("current", selectedId(type)).put("options", arr)
    }

    // ---------------------------------------------------------------- utilidades

    private val hideOsd = Runnable { osd.visibility = View.GONE }

    private fun showOsd(text: String, ms: Long) {
        osd.text = text
        osd.visibility = View.VISIBLE
        main.removeCallbacks(hideOsd)
        main.postDelayed(hideOsd, ms)
    }

    private fun resizeName(): String = when (playerView.resizeMode) {
        AspectRatioFrameLayout.RESIZE_MODE_FILL -> "fill"
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> "zoom"
        else -> "fit"
    }

    private fun resizeLabel(): String = when (playerView.resizeMode) {
        AspectRatioFrameLayout.RESIZE_MODE_FILL -> "Estirar"
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> "Rellenar (zoom)"
        else -> "Ajustar"
    }

    private fun speedLabel(s: Float): String =
        if (abs(s - 1f) < 0.01f) "Normal" else String.format(Locale.US, "%sx", s.toString().trimEnd('0').trimEnd('.'))

    private fun fmt(ms: Long): String {
        if (ms < 0 || ms == C.TIME_UNSET) return "--:--"
        val total = ms / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%d:%02d", m, s)
    }

    private fun localIp(): String {
        try {
            var fallback: String? = null
            for (ni in NetworkInterface.getNetworkInterfaces()) {
                if (!ni.isUp || ni.isLoopback) continue
                for (a in ni.inetAddresses) {
                    if (a is Inet4Address && !a.isLoopbackAddress) {
                        val ip = a.hostAddress ?: continue
                        val name = ni.name.lowercase(Locale.ROOT)
                        if (name.startsWith("wlan") || name.startsWith("eth")) return ip
                        if (fallback == null) fallback = ip
                    }
                }
            }
            if (fallback != null) return fallback
        } catch (_: Exception) {
        }
        return "sin red"
    }
}
