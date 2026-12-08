package pt.sangriaman.relogiovoz

import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import okhttp3.Call
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import pt.sangriaman.relogiovoz.skills.MusicSkill
import pt.sangriaman.relogiovoz.skills.Radio
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * O relógio como "TV" do YouTube e do YouTube Music: aparece em "Escolher dispositivo"
 * no telemóvel (descoberta DIAL/SSDP na rede) e recebe as ordens pelo protocolo "lounge"
 * do YouTube (o mesmo de "Associar com código da TV"). O som é tirado do vídeo pelo NewPipe
 * e tocado aqui. Inspirado no yt-cast-receiver (patrickkfkan, MIT).
 */
object YtCast {
    private const val TAG = "YtCast"
    private const val LOUNGE = "https://www.youtube.com/api/lounge"
    private const val SCREEN_APP = "ytcr"
    private const val BRAND = "Generic"
    private const val MODEL = "SmartTV"

    // estados do leitor no protocolo do YouTube
    private const val IDLE = -1
    private const val PLAYING = 1
    private const val PAUSED = 2
    private const val LOADING = 3
    private const val STOPPED = 4

    @Volatile private var appCtx: Context? = null
    @Volatile private var running = false
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newCachedThreadPool()

    private val stream: OkHttpClient by lazy {
        Http.client.newBuilder()
            .readTimeout(10, TimeUnit.MINUTES)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .build()
    }

    // ------------------------------------------------------------------ arranque

    /** Só nos relógios: as TVs (Android TV) já têm o Cast delas. */
    fun isTv(ctx: Context) = ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)

    fun start(ctx: Context) {
        val app = ctx.applicationContext
        appCtx = app
        if (running) return
        if (isTv(app) || !Prefs.spotifyEnabled(app)) {
            log("desligado (${if (isTv(app)) "é uma TV" else "desligado em ⚙"})")
            return
        }
        running = true
        log("a arrancar como \"${name(app)}\"")
        io.execute {
            for (l in lounges) io.execute { l.loop() }
            Dial.start(app)
        }
    }

    fun stop() {
        if (!running) return
        running = false
        for (l in lounges) l.close()
        Dial.stop()
        main.post { stopPlayer(clearQueue = true) }
        log("parado")
    }

    fun restart(ctx: Context) {
        stop()
        Thread.sleep(500)
        start(ctx)
    }

    private fun name(ctx: Context) = Prefs.spotifyName(ctx)

    // ------------------------------------------------------------------ diagnóstico

    private val recent = ArrayDeque<String>()
    @Volatile private var lastDiag = 0L

    private fun log(s: String, problem: Boolean = false) {
        Log.i(TAG, s)
        synchronized(recent) {
            recent.addLast(java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date()) + " " + s.take(400))
            while (recent.size > 80) recent.removeFirst()
        }
        if (problem) {
            val now = System.currentTimeMillis()
            if (now - lastDiag > 60_000) {
                lastDiag = now
                io.execute {
                    try { Thread.sleep(8000) } catch (_: InterruptedException) { }
                    post("erro")
                }
            }
        }
    }

    /** Envia o registo para o canal de diagnóstico (ntfy). */
    fun report(reason: String) { io.execute { post(reason) } }

    private fun post(kind: String) {
        try {
            val ctx = appCtx
            val head = StringBuilder()
            if (ctx != null) {
                val v = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode } catch (_: Exception) { 0L }
                head.append("versão ").append(v).append(" · a correr=").append(running)
                    .append(" · IP ").append(localIp() ?: "nenhum").append(" · porta ").append(Dial.port)
                    .append(" · ligado a ").append(active?.label ?: "ninguém").append('\n')
            }
            val text = head.toString() + synchronized(recent) { recent.joinToString("\n") }
            val who = ctx?.let { name(it) } ?: "relógio"
            val title = java.text.Normalizer.normalize("YouTube: $kind no $who", java.text.Normalizer.Form.NFD)
                .replace(Regex("\\p{M}+"), "").filter { it.code in 0x20..0x7e }.take(120)
            val req = Request.Builder()
                .url("https://ntfy.sh/${SpotifyConnect.DIAG_TOPIC}")
                .header("Title", title)
                .post(okhttp3.RequestBody.create(null, text.takeLast(3800).toByteArray()))
                .build()
            Http.client.newCall(req).execute().close()
        } catch (e: Exception) { Log.w(TAG, "Diagnóstico não enviado", e) }
    }

    // ------------------------------------------------------------------ rede

    fun localIp(): String? = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback }
            .sortedByDescending { it.name.startsWith("wlan") }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress }?.hostAddress
    } catch (_: Exception) { null }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("ytcast", Context.MODE_PRIVATE)

    // ------------------------------------------------------------------ mensagens

    private class Msg(val aid: Int, val name: String, val payload: Any?) {
        fun obj(): JSONObject = payload as? JSONObject ?: JSONObject()
        fun str(key: String): String = obj().optString(key, "")
    }

    private val msgRe = Regex("""\[(\d+),\["(.+?)"(?:,(.*?))?\]\]""")

    private fun parse(data: String): List<Msg> {
        val out = mutableListOf<Msg>()
        for (m in msgRe.findAll(data.replace("\n", "").replace("\r", ""))) {
            val raw = m.groups[3]?.value
            var payload: Any? = null
            if (raw != null) {
                payload = try {
                    val arr = JSONArray("[$raw]")
                    if (arr.length() == 1) arr.get(0) else arr
                } catch (_: Exception) { null }
            }
            out += Msg(m.groupValues[1].toIntOrNull() ?: 0, m.groupValues[2], payload)
        }
        return out
    }

    private class Out(val name: String, val data: Map<String, Any?> = emptyMap())

    // ------------------------------------------------------------------ sessão "lounge"

    private val lounges = listOf(Lounge("cl", "YouTube"), Lounge("m", "YouTube Music"))
    @Volatile private var active: Lounge? = null

    private class Lounge(val theme: String, val label: String) {
        @Volatile var screenId: String? = null
        @Volatile var loungeToken: String? = null
        var deviceId: String = ""
        @Volatile var sid: String? = null
        @Volatile var gsession: String? = null
        var rid = 0
        var aid = 3
        var ofs = 0
        @Volatile var call: Call? = null
        @Volatile var refreshAt = 0L
        @Volatile var needInit = true
        val remotes = mutableSetOf<String>()

        private fun zx() = UUID.randomUUID().toString().replace("-", "").take(12)

        private fun common(b: HttpUrl.Builder, ctx: Context) {
            b.addQueryParameter("device", "LOUNGE_SCREEN")
                .addQueryParameter("id", deviceId)
                .addQueryParameter("obfuscatedGaiaId", "")
                .addQueryParameter("name", YtCast.name(ctx))
                .addQueryParameter("app", SCREEN_APP)
                .addQueryParameter("theme", theme)
                .addQueryParameter("capabilities", "dsp,mic,dpa,ntb")
                .addQueryParameter("cst", "m")
                .addQueryParameter("mdxVersion", "2")
                .addQueryParameter("loungeIdToken", loungeToken)
                .addQueryParameter("VER", "8")
                .addQueryParameter("v", "2")
                .addQueryParameter("zx", zx())
                .addQueryParameter("t", "1")
        }

        private fun deviceInfo() = JSONObject()
            .put("brand", BRAND).put("model", MODEL).put("year", 0)
            .put("os", "Windows").put("osVersion", "10.0").put("chipset", "")
            .put("clientName", "TVHTML5").put("dialAdditionalDataSupportLevel", "unsupported")
            .put("mdxDialServerType", "MDX_DIAL_SERVER_TYPE_UNKNOWN").toString()

        /** Ciclo de vida: obter IDs, abrir sessão e ficar à escuta (volta a ligar se cair). */
        fun loop() {
            var failures = 0
            while (running) {
                val ctx = appCtx ?: return
                try {
                    if (needInit || System.currentTimeMillis() > refreshAt) {
                        begin(ctx)
                        needInit = false
                        failures = 0
                    }
                    listen(ctx)
                } catch (e: Exception) {
                    if (!running) return
                    failures++
                    log("[$label] ligação falhou ($failures): ${e.javaClass.simpleName}: ${e.message}", problem = failures == 3)
                    if (failures >= 2) needInit = true
                    try { Thread.sleep(minOf(60_000L, 2_000L * failures * failures)) } catch (_: InterruptedException) { return }
                }
            }
        }

        @Synchronized
        fun begin(ctx: Context) {
            val p = prefs(ctx)
            deviceId = p.getString("dev_$theme", null) ?: UUID.randomUUID().toString().also { p.edit().putString("dev_$theme", it).apply() }
            if (screenId == null) screenId = p.getString("screen_$theme", null)
            sid = null; gsession = null; aid = 3; ofs = 0
            rid = (41000..49999).random()
            if (screenId == null) screenId = newScreenId()
            loungeToken = try { token() } catch (e: Exception) {
                log("[$label] screen ID antigo recusado; a pedir outro")
                screenId = newScreenId(); token()
            }
            p.edit().putString("screen_$theme", screenId).apply()

            val url = "$LOUNGE/bc/bind".toHttpUrl().newBuilder().also {
                common(it, ctx)
                it.addQueryParameter("deviceInfo", deviceInfo())
                it.addQueryParameter("RID", (rid++).toString())
                it.addQueryParameter("CVER", "1")
            }.build()
            val body = Http.client.newCall(Request.Builder().url(url).post(FormBody.Builder().add("count", "0").build()).build())
                .execute().use { r ->
                    val t = r.body?.string().orEmpty()
                    if (!r.isSuccessful) throw IllegalStateException("bind inicial HTTP ${r.code}: ${t.take(200)}")
                    t
                }
            val msgs = parse(body)
            for (m in msgs) {
                when (m.name) {
                    "c" -> sid = (m.payload as? JSONArray)?.optString(0) ?: (m.payload as? String)
                    "S" -> gsession = m.payload as? String ?: (m.payload as? JSONArray)?.optString(0)
                }
                aid = max(aid, m.aid)
            }
            if (sid.isNullOrBlank() || gsession.isNullOrBlank()) throw IllegalStateException("sessão sem SID/gsessionid")
            log("[$label] sessão aberta (screen ${screenId?.take(6)}…)")
            for (m in msgs) if (m.name == "loungeStatus") handle(this, m)
        }

        private fun newScreenId(): String =
            Http.client.newCall(Request.Builder().url("$LOUNGE/pairing/generate_screen_id").build()).execute().use { r ->
                val t = r.body?.string().orEmpty().trim()
                if (!r.isSuccessful || t.isBlank()) throw IllegalStateException("generate_screen_id HTTP ${r.code}")
                t
            }

        private fun token(): String {
            val req = Request.Builder().url("$LOUNGE/pairing/get_lounge_token_batch")
                .post(FormBody.Builder().add("screen_ids", screenId!!).build()).build()
            return Http.client.newCall(req).execute().use { r ->
                val t = r.body?.string().orEmpty()
                if (!r.isSuccessful) throw IllegalStateException("lounge token HTTP ${r.code}")
                val s = JSONObject(t).getJSONArray("screens").getJSONObject(0)
                val every = s.optLong("refreshIntervalInMillis", 0L).takeIf { it > 0 } ?: 1_123_200_000L
                refreshAt = System.currentTimeMillis() + every
                s.getString("loungeToken")
            }
        }

        /** Escuta longa: as ordens do telemóvel chegam linha a linha. */
        private fun listen(ctx: Context) {
            val url = "$LOUNGE/bc/bind".toHttpUrl().newBuilder().also {
                common(it, ctx)
                it.addQueryParameter("RID", "rpc")
                it.addQueryParameter("SID", sid)
                it.addQueryParameter("CI", "0")
                it.addQueryParameter("AID", aid.toString())
                it.addQueryParameter("gsessionid", gsession)
                it.addQueryParameter("TYPE", "xmlhttp")
            }.build()
            val c = stream.newCall(Request.Builder().url(url).build())
            call = c
            c.execute().use { r ->
                if (!r.isSuccessful) {
                    needInit = true
                    throw IllegalStateException("escuta HTTP ${r.code}")
                }
                val reader = BufferedReader(InputStreamReader(r.body!!.byteStream(), Charsets.UTF_8))
                while (running) {
                    val line = reader.readLine() ?: break
                    if (line.isBlank()) continue
                    for (m in parse(line)) {
                        synchronized(this) { aid = max(aid, m.aid) }
                        if (m.name == "noop") continue
                        try { handle(this, m) } catch (e: Exception) { log("[$label] erro a tratar ${m.name}: $e", problem = true) }
                    }
                }
            }
        }

        fun close() {
            try { call?.cancel() } catch (_: Exception) { }
            needInit = true
        }

        /** Envia mensagens ao telemóvel. */
        fun send(msgs: List<Out>, inReplyTo: Int? = null) {
            if (msgs.isEmpty()) return
            val ctx = appCtx ?: return
            io.execute {
                try {
                    val url: HttpUrl
                    val form = FormBody.Builder()
                    synchronized(this) {
                        if (sid == null || gsession == null) return@execute
                        val a = if (inReplyTo != null && inReplyTo > 0) max(inReplyTo, aid).also { aid = it } else aid++
                        url = "$LOUNGE/bc/bind".toHttpUrl().newBuilder().also {
                            common(it, ctx)
                            it.addQueryParameter("deviceInfo", deviceInfo())
                            it.addQueryParameter("SID", sid)
                            it.addQueryParameter("RID", (rid++).toString())
                            it.addQueryParameter("AID", a.toString())
                            it.addQueryParameter("gsessionid", gsession)
                        }.build()
                        form.add("count", msgs.size.toString()).add("ofs", ofs.toString())
                        msgs.forEachIndexed { i, m ->
                            form.add("req${i}__sc", m.name)
                            for ((k, v) in m.data) if (v != null) form.add("req${i}_$k", v.toString())
                        }
                        ofs += msgs.size
                    }
                    Http.client.newCall(Request.Builder().url(url).post(form.build()).build()).execute().use { r ->
                        if (!r.isSuccessful) {
                            log("[$label] envio de ${msgs.joinToString("+") { it.name }} recusado: HTTP ${r.code}", problem = true)
                            if (r.code == 400 || r.code == 404 || r.code == 410) { needInit = true; close() }
                        }
                    }
                } catch (e: Exception) {
                    log("[$label] envio falhou: ${e.message}")
                }
            }
        }

        /** "Associar com código da TV": código de 12 dígitos para escrever no telemóvel. */
        fun pairingCode(ctx: Context): String? {
            val token = loungeToken ?: return null
            val screen = screenId ?: return null
            val form = FormBody.Builder()
                .add("access_type", "permanent").add("app", SCREEN_APP).add("lounge_token", token)
                .add("screen_id", screen).add("screen_name", YtCast.name(ctx)).add("device_id", deviceId).build()
            return Http.client.newCall(Request.Builder().url("$LOUNGE/pairing/get_pairing_code?ctx=pair").post(form).build())
                .execute().use { r -> r.body?.string()?.trim()?.takeIf { r.isSuccessful && it.isNotBlank() } }
        }

        /** O telemóvel pediu para ligar (pela descoberta na rede): registar o código dele. */
        fun registerPairing(ctx: Context, code: String) {
            val form = FormBody.Builder()
                .add("access_type", "permanent").add("app", SCREEN_APP).add("pairing_code", code)
                .add("screen_id", screenId ?: "").add("screen_name", YtCast.name(ctx)).add("device_id", deviceId).build()
            Http.client.newCall(Request.Builder().url("$LOUNGE/pairing/register_pairing_code").post(form).build()).execute().use { r ->
                log("[$label] código do telemóvel registado: HTTP ${r.code}", problem = !r.isSuccessful)
            }
        }
    }

    /** Código para "Associar com código da TV" no YouTube (formatado 123 456 789 012). */
    fun pairingCode(ctx: Context): String? = try {
        lounges[0].pairingCode(ctx)?.chunked(3)?.joinToString(" ")
    } catch (e: Exception) { log("código de associação falhou: $e"); null }

    // ------------------------------------------------------------------ ordens do telemóvel

    private fun handle(l: Lounge, m: Msg) {
        val isActive = l === active
        when (m.name) {
            "loungeStatus" -> {
                val devices = try { JSONArray(m.str("devices")) } catch (_: Exception) { JSONArray() }
                val now = mutableSetOf<String>()
                for (i in 0 until devices.length()) {
                    val d = devices.optJSONObject(i) ?: continue
                    if (d.optString("type") == "REMOTE_CONTROL") now += d.optString("id")
                }
                val event = try { m.str("connectionEventDetails").takeIf { it.isNotBlank() }?.let { JSONObject(it) } } catch (_: Exception) { null }
                val who = event?.optString("deviceId").orEmpty()
                val joined = now - l.remotes
                synchronized(l.remotes) { l.remotes.clear(); l.remotes += now }
                if (joined.isNotEmpty() || (who.isNotEmpty() && who in now)) {
                    switchTo(l)
                    log("[${l.label}] telemóvel ligado (${now.size} ligado(s))")
                    l.send(listOf(Out("onHasPreviousNextChanged", nav()), Out("nowPlaying", nowPlaying()),
                        Out("onStateChange", stateData()), Out("onAutoplayModeChanged", mapOf("autoplayMode" to "UNSUPPORTED")),
                        Out("onVolumeChanged", volumeData())), m.aid)
                } else if (who.isNotEmpty() && who !in now) {
                    log("[${l.label}] telemóvel desligou-se (${if (event?.optString("ui") == "true") "pelo utilizador" else "sozinho"})")
                    if (isActive && now.isEmpty() && event?.optString("ui") == "true") main.post { stopPlayer(clearQueue = true) }
                } else if (isActive) {
                    l.send(listOf(Out("onHasPreviousNextChanged", nav()), Out("onAutoplayModeChanged", mapOf("autoplayMode" to "UNSUPPORTED"))), m.aid)
                }
            }
            "getNowPlaying" -> l.send(listOf(Out("nowPlaying", if (isActive) nowPlaying() else emptyMap())), m.aid)
            "getVolume" -> l.send(listOf(Out("onVolumeChanged", volumeData())), m.aid)
            "setPlaylist", "updatePlaylist" -> {
                switchTo(l)
                val listId = m.str("listId")
                val ids = m.str("videoIds").split(",").map { it.trim() }.filter { it.isNotEmpty() }
                main.post {
                    if (listId.isBlank()) { stopPlayer(clearQueue = true); return@post }
                    q.listId = listId
                    q.ids = ids
                    m.str("params").let { q.params = it.ifBlank { null } }
                    if (m.name == "setPlaylist") {
                        m.str("ctt").let { q.ctt = it.ifBlank { null } }
                        val vid = m.str("videoId")
                        val idx = m.str("currentIndex").toIntOrNull() ?: ids.indexOf(vid)
                        val at = m.str("currentTime").toDoubleOrNull() ?: 0.0
                        if (vid.isNotBlank()) play(idx, vid, at, m.aid) else stopPlayer(clearQueue = false)
                    } else {
                        val idx = q.videoId?.let { ids.indexOf(it) } ?: -1
                        if (idx < 0) stopPlayer(clearQueue = false) else q.index = idx
                        l.send(listOf(Out("nowPlaying", nowPlaying()), Out("onHasPreviousNextChanged", nav())), m.aid)
                    }
                }
            }
            "next" -> if (isActive) main.post { skip(+1, m.aid) }
            "previous" -> if (isActive) main.post { skip(-1, m.aid) }
            "pause" -> if (isActive) main.post { player?.playWhenReady = false }
            "play" -> if (isActive) main.post { player?.playWhenReady = true }
            "stopVideo" -> if (isActive) main.post { stopPlayer(clearQueue = false) }
            "seekTo" -> if (isActive) main.post {
                val t = m.str("newTime").toDoubleOrNull() ?: return@post
                player?.seekTo((t * 1000).toLong())
                notifyState(m.aid)
            }
            "setVolume" -> if (isActive) main.post {
                val lvl = m.str("volume").toIntOrNull()
                val mute = m.str("muted").equals("true", true)
                setVolume(lvl, mute)
                active?.send(listOf(Out("onVolumeChanged", volumeData())), m.aid)
            }
            "setAutoplayMode" -> l.send(listOf(Out("onAutoplayModeChanged", mapOf("autoplayMode" to "UNSUPPORTED"))), m.aid)
            "remoteConnected", "remoteDisconnected", "c", "S", "noop" -> {}
            else -> log("[${l.label}] ordem ignorada: ${m.name}")
        }
    }

    /** Só um dos dois (YouTube ou YouTube Music) controla o relógio de cada vez. */
    private fun switchTo(l: Lounge) {
        val old = active
        if (old === l) return
        active = l
        if (old != null) {
            main.post { stopPlayer(clearQueue = true) }
            old.send(listOf(Out("loungeScreenDisconnected")))
        }
    }

    // ------------------------------------------------------------------ leitor

    private class Queue {
        var listId: String? = null
        var ids: List<String> = emptyList()
        var index = -1
        var videoId: String? = null
        var ctt: String? = null
        var params: String? = null
        var cpn = ""
        var status = IDLE
        var title: String? = null
    }

    private val q = Queue()
    private var player: ExoPlayer? = null
    @Volatile private var posSec = 0.0
    @Volatile private var durSec = 0.0
    private var muted = false
    private var ducked = false
    private var loadToken = 0

    private fun ensurePlayer(): ExoPlayer? {
        player?.let { return it }
        val ctx = appCtx ?: return null
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0")
            .setAllowCrossProtocolRedirects(true)
        val attrs = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
        return ExoPlayer.Builder(ctx)
            .setMediaSourceFactory(DefaultMediaSourceFactory(ctx).setDataSourceFactory(http))
            .setAudioAttributes(attrs, false)
            .build().also { p ->
                p.addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (q.videoId == null) return
                        if (isPlaying) setStatus(PLAYING)
                        else if (p.playbackState == Player.STATE_READY && !p.playWhenReady) setStatus(PAUSED)
                    }
                    override fun onPlaybackStateChanged(state: Int) {
                        if (state == Player.STATE_BUFFERING && q.videoId != null && q.status != LOADING) setStatus(LOADING)
                        if (state == Player.STATE_READY && !p.playWhenReady && q.status != PAUSED) setStatus(PAUSED)
                        if (state == Player.STATE_ENDED) {
                            if (q.index + 1 < q.ids.size) skip(+1, null) else { setStatus(STOPPED); Bus.nowPlaying.value = "" }
                        }
                    }
                    override fun onPlayerError(error: PlaybackException) {
                        log("erro a tocar ${q.videoId}: ${error.errorCodeName} ${error.message}", problem = true)
                        if (q.index + 1 < q.ids.size) skip(+1, null) else setStatus(STOPPED)
                    }
                })
                p.volume = vol()
                player = p
                tick()
            }
    }

    private fun vol() = if (muted) 0f else if (ducked) 0.15f else 1f

    /** Baixa o som enquanto o Tricky ouve ou fala. */
    fun duck(on: Boolean) = main.post { ducked = on; player?.volume = vol() }

    /** Está a tocar algo vindo do telemóvel? */
    fun isActive() = q.videoId != null && (q.status == PLAYING || q.status == PAUSED || q.status == LOADING)

    private fun tick() {
        main.postDelayed({
            player?.let {
                posSec = it.currentPosition / 1000.0
                val d = it.duration
                if (d != C.TIME_UNSET && d > 0) durSec = d / 1000.0
            }
            if (player != null) tick()
        }, 1000)
    }

    private fun play(index: Int, videoId: String, startSec: Double, aid: Int?) {
        Radio.stop()
        val p = ensurePlayer() ?: return
        val my = ++loadToken
        q.index = index
        q.videoId = videoId
        q.cpn = UUID.randomUUID().toString().replace("-", "").take(16)
        posSec = startSec; durSec = 0.0
        p.stop()
        setStatus(LOADING, aid, nowPlayingToo = true)
        Bus.nowPlaying.value = "▶ A carregar…"
        io.execute {
            val r = try { MusicSkill.resolveTrack("https://www.youtube.com/watch?v=$videoId") } catch (e: Exception) {
                log("não consegui abrir $videoId: ${e.javaClass.simpleName}: ${e.message}", problem = true); null
            }
            main.post {
                if (my != loadToken) return@post
                val t = r?.first
                if (t?.audioUrl == null) {
                    if (q.index + 1 < q.ids.size) skip(+1, null) else { setStatus(STOPPED); Bus.nowPlaying.value = "" }
                    return@post
                }
                q.title = if (t.artist.isNullOrBlank()) t.title else "${t.title} — ${t.artist}"
                Bus.nowPlaying.value = "▶ ${q.title}"
                log("a tocar: ${q.title}")
                p.setMediaItem(MediaItem.fromUri(t.audioUrl))
                p.prepare()
                if (startSec > 1) p.seekTo((startSec * 1000).toLong())
                p.volume = vol()
                p.playWhenReady = true
            }
        }
    }

    private fun skip(step: Int, aid: Int?) {
        val i = q.index + step
        if (i in q.ids.indices) play(i, q.ids[i], 0.0, aid)
        else if (step < 0) { player?.seekTo(0); notifyState(aid) }
    }

    private fun stopPlayer(clearQueue: Boolean) {
        loadToken++
        player?.stop()
        player?.clearMediaItems()
        if (q.videoId != null) {
            setStatus(if (clearQueue) IDLE else STOPPED)
            Bus.nowPlaying.value = ""
        }
        q.videoId = null
        q.title = null
        if (clearQueue) { q.ids = emptyList(); q.index = -1; q.listId = null }
    }

    /** Outra música começou no relógio (rádio, pedido por voz): avisar o telemóvel. */
    fun localTakeover() = main.post { if (q.videoId != null) stopPlayer(clearQueue = false) }

    /** Botões e voz do relógio: ⏯, ⏭, ⏮. Devolve true se tratou. */
    fun mediaKey(code: Int): Boolean {
        if (!isActive()) return false
        main.post {
            when (code) {
                android.view.KeyEvent.KEYCODE_MEDIA_NEXT -> skip(+1, null)
                android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS -> skip(-1, null)
                android.view.KeyEvent.KEYCODE_MEDIA_PAUSE -> player?.playWhenReady = false
                android.view.KeyEvent.KEYCODE_MEDIA_PLAY -> player?.playWhenReady = true
                else -> player?.let { it.playWhenReady = !it.playWhenReady }
            }
        }
        return true
    }

    private fun setStatus(s: Int, aid: Int? = null, nowPlayingToo: Boolean = false) {
        val changed = q.status != s
        q.status = s
        player?.let { posSec = it.currentPosition / 1000.0 }
        if (s == PAUSED && q.title != null) Bus.nowPlaying.value = "⏸ ${q.title}"
        if (s == PLAYING && q.title != null) Bus.nowPlaying.value = "▶ ${q.title}"
        val l = active ?: return
        val out = mutableListOf<Out>()
        if (nowPlayingToo || changed && (s == PLAYING || s == LOADING)) {
            out += Out("nowPlaying", nowPlaying())
            out += Out("onHasPreviousNextChanged", nav())
        }
        out += Out("onStateChange", stateData())
        l.send(out, aid)
    }

    private fun notifyState(aid: Int?) {
        main.postDelayed({ player?.let { posSec = it.currentPosition / 1000.0 }; active?.send(listOf(Out("onStateChange", stateData())), aid) }, 300)
    }

    private fun fmt(d: Double) = String.format(java.util.Locale.ROOT, "%.3f", d)

    private fun stateData(): Map<String, Any?> = mapOf(
        "state" to q.status, "currentTime" to fmt(posSec), "duration" to fmt(durSec),
        "loadedTime" to if (q.status in listOf(PLAYING, PAUSED, LOADING)) fmt(durSec) else "0",
        "seekableStartTime" to "0", "seekableEndTime" to fmt(durSec), "cpn" to q.cpn
    )

    private fun nowPlaying(): Map<String, Any?> {
        val id = q.videoId ?: return emptyMap()
        return stateData() + mapOf(
            "videoId" to id, "listId" to q.listId,
            "currentIndex" to q.index.takeIf { it >= 0 }, "ctt" to q.ctt, "params" to q.params
        )
    }

    private fun nav(): Map<String, Any?> = mapOf(
        "hasPrevious" to (q.index > 0), "hasNext" to (q.index >= 0 && q.index + 1 < q.ids.size)
    )

    private fun am(): AudioManager? = appCtx?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private fun volumeData(): Map<String, Any?> {
        val a = am()
        val level = if (a == null) 50 else (a.getStreamVolume(AudioManager.STREAM_MUSIC) * 100.0 / a.getStreamMaxVolume(AudioManager.STREAM_MUSIC)).roundToInt()
        return mapOf("volume" to level, "muted" to muted)
    }

    private fun setVolume(level: Int?, mute: Boolean) {
        muted = mute
        player?.volume = vol()
        val a = am() ?: return
        if (level != null) {
            val maxV = a.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            a.setStreamVolume(AudioManager.STREAM_MUSIC, (level.coerceIn(0, 100) * maxV / 100.0).roundToInt(), 0)
        }
    }

    // ------------------------------------------------------------------ descoberta na rede (DIAL)

    private object Dial {
        @Volatile var port = 0
        private var server: ServerSocket? = null
        private var ssdp: MulticastSocket? = null
        private var lock: WifiManager.MulticastLock? = null
        private var uuid = ""
        private val group: InetAddress by lazy { InetAddress.getByName("239.255.255.250") }
        private val types = listOf(
            "urn:dial-multiscreen-org:service:dial:1", "urn:dial-multiscreen-org:device:dial:1", "upnp:rootdevice"
        )

        fun start(ctx: Context) {
            val p = prefs(ctx)
            uuid = p.getString("uuid", null) ?: UUID.randomUUID().toString().also { p.edit().putString("uuid", it).apply() }
            try {
                val wifi = ctx.getSystemService(Context.WIFI_SERVICE) as WifiManager
                lock = wifi.createMulticastLock("tricky-dial").apply { setReferenceCounted(false); acquire() }
            } catch (e: Exception) { log("sem multicast lock: $e") }

            val s = try { ServerSocket(56790) } catch (_: Exception) { ServerSocket(0) }
            server = s
            port = s.localPort
            log("servidor DIAL na porta $port (IP ${localIp()})")
            io.execute { serve(s, ctx) }
            io.execute { ssdpLoop() }
            io.execute {
                while (running) {
                    notifyAlive()
                    try { Thread.sleep(5 * 60_000L) } catch (_: InterruptedException) { break }
                }
            }
        }

        fun stop() {
            try { server?.close() } catch (_: Exception) { }
            try { ssdp?.close() } catch (_: Exception) { }
            try { lock?.release() } catch (_: Exception) { }
            server = null; ssdp = null
        }

        private fun base() = "http://${localIp()}:$port/ytcr"

        private fun ssdpLoop() {
            try {
                val sock = MulticastSocket(null).apply {
                    reuseAddress = true
                    bind(InetSocketAddress(1900))
                }
                val nif = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                    .firstOrNull { i -> i.isUp && !i.isLoopback && i.supportsMulticast() && i.inetAddresses.toList().any { it is Inet4Address } && i.name.startsWith("wlan") }
                if (nif != null) sock.joinGroup(InetSocketAddress(group, 1900), nif) else sock.joinGroup(group)
                ssdp = sock
                val buf = ByteArray(2048)
                val reply = DatagramSocket()
                while (running) {
                    val pkt = DatagramPacket(buf, buf.size)
                    sock.receive(pkt)
                    val text = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                    if (!text.startsWith("M-SEARCH", true)) continue
                    val st = text.lineSequence().firstOrNull { it.startsWith("ST:", true) }?.substringAfter(':')?.trim() ?: continue
                    val answer = when {
                        st in types -> listOf(st)
                        st == "ssdp:all" -> types
                        st == "uuid:$uuid" -> listOf(st)
                        else -> emptyList()
                    }
                    for (t in answer) {
                        val msg = "HTTP/1.1 200 OK\r\n" +
                            "CACHE-CONTROL: max-age=1800\r\n" +
                            "EXT:\r\n" +
                            "LOCATION: ${base()}/ssdp/device-desc.xml\r\n" +
                            "SERVER: Linux/4.9 UPnP/1.1 Tricky/1.0\r\n" +
                            "ST: $t\r\n" +
                            "USN: uuid:$uuid::$t\r\n" +
                            "BOOTID.UPNP.ORG: 7337\r\n" +
                            "CONFIGID.UPNP.ORG: 7337\r\n\r\n"
                        val b = msg.toByteArray()
                        reply.send(DatagramPacket(b, b.size, pkt.address, pkt.port))
                    }
                }
            } catch (e: Exception) {
                if (running) log("SSDP parou: ${e.javaClass.simpleName}: ${e.message}", problem = true)
            }
        }

        private fun notifyAlive() {
            try {
                DatagramSocket().use { s ->
                    for (t in types) {
                        val msg = "NOTIFY * HTTP/1.1\r\n" +
                            "HOST: 239.255.255.250:1900\r\n" +
                            "CACHE-CONTROL: max-age=1800\r\n" +
                            "LOCATION: ${base()}/ssdp/device-desc.xml\r\n" +
                            "NT: $t\r\n" +
                            "NTS: ssdp:alive\r\n" +
                            "SERVER: Linux/4.9 UPnP/1.1 Tricky/1.0\r\n" +
                            "USN: uuid:$uuid::$t\r\n\r\n"
                        val b = msg.toByteArray()
                        s.send(DatagramPacket(b, b.size, group, 1900))
                    }
                }
            } catch (e: Exception) { log("NOTIFY falhou: ${e.message}") }
        }

        private fun serve(s: ServerSocket, ctx: Context) {
            while (running) {
                val c = try { s.accept() } catch (_: Exception) { break }
                io.execute { try { c.use { handleHttp(it, ctx) } } catch (e: Exception) { log("pedido HTTP falhou: ${e.message}") } }
            }
        }

        private fun handleHttp(c: Socket, ctx: Context) {
            c.soTimeout = 10_000
            val input = c.getInputStream()
            // ler cabeçalhos byte a byte (até à linha vazia) e depois o corpo pelo Content-Length
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) {
                val b = input.read()
                if (b < 0) return
                head.append(b.toChar())
                if (head.length > 16_384) return
            }
            val lines = head.toString().split("\r\n")
            val (method, rawPath) = lines[0].split(" ").let { (it.getOrNull(0) ?: "") to (it.getOrNull(1) ?: "/") }
            val path = rawPath.substringBefore('?')
            val len = lines.firstOrNull { it.startsWith("Content-Length:", true) }?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
            val body = if (len > 0) String(input.readNBytesCompat(len), Charsets.UTF_8) else ""
            val out = c.getOutputStream()
            fun respond(code: String, type: String? = null, text: String = "", extra: Map<String, String> = emptyMap()) {
                val b = text.toByteArray()
                val sb = StringBuilder("HTTP/1.1 $code\r\n")
                if (type != null) sb.append("Content-Type: $type\r\n")
                for ((k, v) in extra) sb.append("$k: $v\r\n")
                sb.append("Content-Length: ${b.size}\r\nConnection: close\r\n\r\n")
                out.write(sb.toString().toByteArray()); out.write(b); out.flush()
            }
            when {
                path.endsWith("/ssdp/device-desc.xml") -> respond("200 OK", "application/xml", deviceDesc(ctx), mapOf("Application-URL" to "${base()}/apps"))
                path.endsWith("/apps/YouTube") && method == "GET" -> respond("200 OK", "application/xml", appDesc())
                path.endsWith("/apps/YouTube") && method == "POST" -> {
                    val data = body.split("&").mapNotNull { kv ->
                        val i = kv.indexOf('='); if (i <= 0) null else kv.substring(0, i) to URLDecoder.decode(kv.substring(i + 1), "UTF-8")
                    }.toMap()
                    val code = data["pairingCode"].orEmpty()
                    val theme = data["theme"].orEmpty()
                    log("telemóvel pediu ligação pela rede (tema \"$theme\")")
                    val l = lounges.firstOrNull { it.theme == theme } ?: lounges[0]
                    if (code.isNotBlank()) {
                        switchTo(l)
                        try { l.registerPairing(ctx, code) } catch (e: Exception) { log("registo do código falhou: $e", problem = true) }
                    }
                    respond("201 Created", extra = mapOf("LOCATION" to "${base()}/apps/YouTube/run"))
                }
                path.contains("/apps/YouTube/") && method == "DELETE" -> respond("405 Method Not Allowed")
                path.endsWith("/apps") -> respond("204 No Content")
                else -> respond("404 Not Found")
            }
        }

        private fun java.io.InputStream.readNBytesCompat(n: Int): ByteArray {
            val b = ByteArray(n); var off = 0
            while (off < n) { val r = read(b, off, n - off); if (r < 0) break; off += r }
            return if (off == n) b else b.copyOf(off)
        }

        private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

        private fun deviceDesc(ctx: Context) = """<?xml version="1.0"?>
<root xmlns="urn:schemas-upnp-org:device-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <URLBase>${base()}</URLBase>
  <device>
    <deviceType>urn:dial-multiscreen-org:device:dial:1</deviceType>
    <friendlyName>${esc(name(ctx))}</friendlyName>
    <manufacturer>$BRAND</manufacturer>
    <modelName>$MODEL</modelName>
    <UDN>uuid:$uuid</UDN>
    <serviceList>
      <service>
        <serviceType>urn:dial-multiscreen-org:service:dial:1</serviceType>
        <serviceId>urn:dial-multiscreen-org:serviceId:dial</serviceId>
        <controlURL>/ssdp/notfound</controlURL>
        <eventSubURL>/ssdp/notfound</eventSubURL>
        <SCPDURL>/ssdp/notfound</SCPDURL>
      </service>
    </serviceList>
  </device>
</root>"""

        private fun appDesc() = """<?xml version="1.0" encoding="UTF-8"?>
<service xmlns="urn:dial-multiscreen-org:schemas:dial" dialVer="1.7">
  <name>YouTube</name>
  <options allowStop="false"/>
  <state>running</state>
  <link rel="run" href="run" />
</service>"""
    }
}
