package pt.sangriaman.relogiovoz

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.wifi.WifiManager
import android.util.Log
import java.io.File
import java.io.InputStream

/**
 * Coluna Spotify Connect: o relógio aparece no Spotify do telemóvel como um altifalante.
 *
 * Usa o librespot (open source, compilado para Android no GitHub Actions e incluído no APK
 * como liblibrespot.so). O librespot entrega o áudio já descodificado (PCM 44,1 kHz, 16 bits,
 * estéreo) pela saída-padrão; aqui toca-se com um AudioTrack. Os eventos (a tocar, em pausa,
 * nome da música) chegam por um pequeno script que os escreve na saída de erros.
 *
 * Precisa de Spotify Premium (o Spotify Connect para aparelhos de terceiros só funciona com Premium).
 */
object SpotifyConnect {
    private const val TAG = "SpotifyConnect"
    private const val RATE = 44_100

    @Volatile private var process: Process? = null
    @Volatile private var running = false
    @Volatile var playing = false
        private set
    private var track: AudioTrack? = null
    private var multicast: WifiManager.MulticastLock? = null
    private var appCtx: Context? = null
    private var restarts = 0

    /** O binário do librespot vem dentro do APK? (só nas versões compiladas com ele) */
    fun available(ctx: Context) = binary(ctx).canExecute()

    private fun binary(ctx: Context) = File(ctx.applicationInfo.nativeLibraryDir, "liblibrespot.so")

    fun start(ctx: Context) {
        if (running) return
        appCtx = ctx.applicationContext
        if (!available(ctx)) {
            Log.w(TAG, "librespot não está incluído neste APK")
            return
        }
        if (!Prefs.spotifyEnabled(ctx)) return
        running = true
        restarts = 0
        Thread({ loop() }, "spotify-connect").start()
    }

    fun stop() {
        running = false
        try { process?.destroy() } catch (_: Exception) { }
        process = null
        releaseTrack()
        try { multicast?.release() } catch (_: Exception) { }
        multicast = null
        setPlaying(false, null)
    }

    /** Volta a arrancar (ex.: depois de mudar o nome da coluna nas definições). */
    fun restart(ctx: Context) {
        stop()
        Thread.sleep(300)
        start(ctx)
    }

    private fun loop() {
        val ctx = appCtx ?: return
        // O Spotify do telemóvel descobre a coluna por mDNS: o Android só deixa receber
        // pacotes multicast com este "trinco" ativo.
        try {
            val wifi = ctx.getSystemService(Context.WIFI_SERVICE) as WifiManager
            multicast = wifi.createMulticastLock("tricky-spotify").apply { setReferenceCounted(false); acquire() }
        } catch (e: Exception) { Log.w(TAG, "Sem multicast lock", e) }

        while (running) {
            val started = System.currentTimeMillis()
            try {
                runOnce(ctx)
            } catch (e: Exception) {
                Log.w(TAG, "librespot falhou", e)
            }
            if (!running) break
            setPlaying(false, null)
            // se morreu logo a seguir a arrancar, esperar mais antes de tentar de novo
            restarts = if (System.currentTimeMillis() - started < 30_000) restarts + 1 else 0
            val wait = (5_000L * (1 shl restarts.coerceAtMost(5))).coerceAtMost(300_000L)
            Log.i(TAG, "librespot terminou; volto a arrancar daqui a ${wait / 1000} s")
            try { Thread.sleep(wait) } catch (_: InterruptedException) { break }
        }
    }

    private fun runOnce(ctx: Context) {
        val cache = File(ctx.filesDir, "spotify").apply { mkdirs() }
        val script = File(ctx.filesDir, "spotify-evento.sh")
        // escreve na saída de erros (a saída-padrão é o áudio!)
        script.writeText(
            "#!/system/bin/sh\n" +
                "echo \"EVT|\$PLAYER_EVENT|\$NAME|\$(echo \"\$ARTISTS\" | tr '\\n' ',')|\$VOLUME\" >&2\n"
        )
        val cmd = listOf(
            binary(ctx).absolutePath,
            "--name", Prefs.spotifyName(ctx),
            "--device-type", "speaker",
            "--backend", "pipe",
            "--format", "S16",
            "--bitrate", "160",
            "--cache", cache.absolutePath,
            "--disable-audio-cache",
            "--initial-volume", "60",
            "--onevent", "/system/bin/sh ${script.absolutePath}"
        )
        Log.i(TAG, "A arrancar: ${cmd.joinToString(" ")}")
        val pb = ProcessBuilder(cmd)
        pb.environment()["HOME"] = ctx.filesDir.absolutePath
        pb.environment()["TMPDIR"] = ctx.cacheDir.absolutePath
        val p = pb.start()
        process = p

        val errThread = Thread({ readEvents(p.errorStream) }, "spotify-eventos").apply { isDaemon = true; start() }
        pumpAudio(p.inputStream)
        try { p.waitFor() } catch (_: InterruptedException) { }
        errThread.join(1000)
        remember("librespot saiu (código ${try { p.exitValue() } catch (_: Exception) { -1 }}) — fail")
        Log.i(TAG, "librespot saiu com o código ${try { p.exitValue() } catch (_: Exception) { -1 }}")
        process = null
    }

    /** Copia o PCM do librespot para o altifalante. */
    private fun pumpAudio(input: InputStream) {
        val minBuf = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val buf = ByteArray(8192)
        try {
            while (running) {
                val n = input.read(buf)
                if (n < 0) break
                if (n == 0) continue
                val t = track ?: createTrack(minBuf).also { track = it }
                var off = 0
                while (off < n) {
                    val w = t.write(buf, off, n - off)
                    if (w <= 0) break
                    off += w
                }
            }
        } catch (e: Exception) {
            if (running) Log.w(TAG, "Erro no áudio", e)
        } finally {
            releaseTrack()
        }
    }

    private fun createTrack(minBuf: Int): AudioTrack =
        AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBuf * 4, 32_768))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
            .also { it.play() }

    private fun releaseTrack() {
        val t = track ?: return
        track = null
        try { t.stop() } catch (_: Exception) { }
        try { t.release() } catch (_: Exception) { }
    }

    private var title: String? = null

    // --- diagnóstico: últimas linhas do librespot, enviadas para um canal ntfy quando há erros
    const val DIAG_TOPIC = "tricky-diag-k2ws14am929"
    private val recent = ArrayDeque<String>()
    @Volatile private var lastDiag = 0L

    private fun remember(line: String) {
        synchronized(recent) {
            recent.addLast(line.take(300))
            while (recent.size > 40) recent.removeFirst()
        }
        val l = line.lowercase()
        if (l.contains("error") || l.contains("warn") || l.contains("unavailable") || l.contains("panick") ||
            l.startsWith("evt|end_of_track") || l.startsWith("evt|loading") || l.startsWith("evt|track_changed") ||
            l.contains("skip") || l.contains("unable") || l.contains("fail")) sendDiag()
    }

    private fun sendDiag() {
        val now = System.currentTimeMillis()
        if (now - lastDiag < 20_000) return
        lastDiag = now
        Thread {
            try {
                Thread.sleep(6000) // juntar as linhas seguintes ao erro
                val text = synchronized(recent) { recent.joinToString("\n") }
                val ctx = appCtx
                val who = if (ctx != null) Prefs.spotifyName(ctx) else "relógio"
                val req = okhttp3.Request.Builder()
                    .url("https://ntfy.sh/$DIAG_TOPIC")
                    .header("Title", "Spotify: erro no $who")
                    .post(okhttp3.RequestBody.create(null, text.take(3800).toByteArray()))
                    .build()
                Http.client.newCall(req).execute().close()
            } catch (e: Exception) { Log.w(TAG, "Diagnóstico não enviado", e) }
        }.start()
    }

    private fun readEvents(err: InputStream) {
        try {
            err.bufferedReader().forEachLine { line ->
                if (line.startsWith("EVT|")) {
                    val parts = line.split("|")
                    val event = parts.getOrNull(1).orEmpty()
                    val name = parts.getOrNull(2).orEmpty()
                    val artists = parts.getOrNull(3).orEmpty().trim(',', ' ')
                    if (name.isNotBlank()) title = if (artists.isBlank()) name else "$name — $artists"
                    when (event) {
                        "playing", "track_changed" -> if (event == "playing" || playing) setPlaying(true, title)
                        "paused" -> setPlaying(false, title)
                        "stopped", "session_disconnected" -> { title = null; setPlaying(false, null) }
                    }
                    remember(line)
                } else {
                    Log.i(TAG, line)
                    remember(line)
                }
            }
        } catch (_: Exception) { }
    }

    private fun setPlaying(now: Boolean, label: String?) {
        val was = playing
        playing = now
        if (now && !was) {
            // a rádio/YouTube da app calam-se quando o Spotify começa a tocar
            try { if (pt.sangriaman.relogiovoz.skills.Radio.isPlaying()) pt.sangriaman.relogiovoz.skills.Radio.stop() } catch (_: Exception) { }
        }
        Bus.nowPlaying.value = when {
            now -> "🟢 Spotify: ${label ?: "a tocar"}"
            label != null -> "⏸ Spotify: $label"
            Bus.nowPlaying.value.startsWith("🟢 Spotify") || Bus.nowPlaying.value.startsWith("⏸ Spotify") -> ""
            else -> Bus.nowPlaying.value
        }
    }
}
