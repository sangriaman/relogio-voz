package pt.sangriaman.relogiovoz

import android.util.Log
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Atualizações quase imediatas: o relógio fica ligado a um canal do ntfy.sh (grátis, sem conta).
 * Quando o GitHub Actions publica uma versão nova, envia uma mensagem para este canal e o relógio
 * vai logo verificar. A mensagem só diz "verifica"; a instalação continua a passar pelo
 * Updater, que confirma a versão e a assinatura do APK.
 */
object PushUpdates {
    private const val TAG = "PushUpdates"
    const val TOPIC = "tricky-relogios-k2ws14am929"
    private const val URL = "https://ntfy.sh/$TOPIC/json"

    // ligação que fica aberta: o ntfy manda um "keepalive" a cada ~45 s
    private val client = Http.client.newBuilder()
        .readTimeout(120, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS)
        .build()

    /** Fica à escuta para sempre (correr numa corrotina/thread de IO). [onUpdate] é chamado a cada aviso. */
    fun listen(isActive: () -> Boolean, onUpdate: () -> Unit) {
        var backoff = 5_000L
        while (isActive()) {
            try {
                val req = Request.Builder().url(URL).header("User-Agent", Http.UA).build()
                client.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) throw IllegalStateException("HTTP ${r.code}")
                    Log.i(TAG, "Ligado ao canal de atualizações")
                    backoff = 5_000L
                    val src = r.body?.source() ?: return@use
                    while (isActive()) {
                        val line = src.readUtf8Line() ?: break
                        if (line.isBlank()) continue
                        val ev = try { JSONObject(line).optString("event") } catch (_: Exception) { "" }
                        if (ev == "message") {
                            Log.i(TAG, "Aviso de versão nova: $line")
                            onUpdate()
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Canal de atualizações caiu: ${e.message}")
            }
            if (!isActive()) break
            try { Thread.sleep(backoff) } catch (_: InterruptedException) { break }
            backoff = (backoff * 2).coerceAtMost(300_000L)
        }
    }
}
