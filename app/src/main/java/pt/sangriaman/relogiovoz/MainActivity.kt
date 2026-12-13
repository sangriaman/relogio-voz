package pt.sangriaman.relogiovoz

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pt.sangriaman.relogiovoz.skills.HA
import pt.sangriaman.relogiovoz.skills.Radio
import pt.sangriaman.relogiovoz.skills.WeatherSkill
import pt.sangriaman.relogiovoz.skills.sendMediaKey
import kotlin.math.roundToInt

/**
 * Ecrã inicial do relógio: o assistente (Tricky ou Spartan) à esquerda; à direita as horas
 * e os widgets (tempo, música, botões da casa) e o acesso às apps.
 */
class MainActivity : Activity() {

    companion object {
        /** O ecrã inicial está à frente? (para o botão do meio do relógio) */
        @Volatile var front = false
        @Volatile var pausedAt = 0L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var plush: Mood
    private lateinit var bubble: TextView
    private lateinit var weather: TextView
    private lateinit var weatherSub: TextView
    private lateinit var weatherTemps: TextView
    private var alarmIcon: TextView? = null
    private lateinit var music: TextView
    private lateinit var homeRow: LinearLayout
    private lateinit var overlayButton: Button
    private lateinit var night: View
    private lateinit var nightClock: View
    private lateinit var nightLabel: View
    /** o ecrã está apagado (depois das 23h)? */
    private var screenOff = false
    private var peekUntil = 0L

    // cores do tema (Tricky: turquesa; Spartan: preto e verde)
    private lateinit var pal: Palette
    private val accent get() = pal.accent
    private val card get() = pal.bubble
    private var builtStamp = 0L

    /** Relógio do Pedro (tema Spartan, fora das TVs): ecrã de cartões ao estilo HTC. */
    private var flip = false
    private val gestures by lazy {
        android.view.GestureDetector(this, object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: android.view.MotionEvent?, e2: android.view.MotionEvent, vx: Float, vy: Float): Boolean {
                val start = e1 ?: return false
                val dx = e2.x - start.x
                val dy = e2.y - start.y
                // deslizar para a esquerda (ou para a direita) abre os alarmes do sistema
                if (kotlin.math.abs(dx) > dp(80) && kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.5f && kotlin.math.abs(vx) > 400) {
                    openAlarms()
                    return true
                }
                return false
            }
        })
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (flip && ::night.isInitialized && night.visibility != View.VISIBLE) gestures.onTouchEvent(ev)
        return super.dispatchTouchEvent(ev)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pal = Theme.palette(this)
        builtStamp = Prefs.uiStamp(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // voltar a acender por cima do ecrã de bloqueio quando o botão do meio apaga o ecrã
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        flip = pal.spartan && !packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
        setContentView(android.widget.FrameLayout(this).apply {
            addView(if (flip) buildFlipUi() else buildUi())
            addView(buildNight())
        })
        scope.launch {
            while (true) {
                applyNight()
                delay(20_000L)
            }
        }

        scope.launch { Bus.mode.collect { plush.mode = it } }
        scope.launch { Bus.status.collect { refreshBubble() } }
        scope.launch { Bus.heard.collect { refreshBubble() } }
        scope.launch { Bus.answer.collect { refreshBubble() } }
        scope.launch {
            Bus.nowPlaying.collect { music.text = if (it.isBlank()) "🎵" else it }
        }
        scope.launch { weatherLoop() }

        askPermissions()
    }

    override fun onResume() {
        super.onResume()
        // o aspeto, o nome ou a imagem mudaram nas definições: redesenhar o ecrã
        if (Prefs.uiStamp(this) != builtStamp) {
            recreate()
            return
        }
        front = true
        showNextAlarm()
        overlayButton.visibility = if (Settings.canDrawOverlays(this)) View.GONE else View.VISIBLE
        if (hasMic()) AssistantService.start(this)
    }

    override fun onPause() {
        front = false
        pausedAt = System.currentTimeMillis()
        super.onPause()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    // Sendo o ecrã inicial, o botão "voltar" não deve fechar a app.
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        // no relógio (ecrã inicial) o Voltar não faz nada; numa TV volta ao launcher da TV
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (isDefaultHome()) return true
            finish(); return true
        }
        // Botão do meio do relógio (KEY_MICMUTE no Linux = KEYCODE_MUTE no Android)
        if (keyCode == KeyEvent.KEYCODE_MUTE || keyCode == KeyEvent.KEYCODE_VOLUME_MUTE || event?.scanCode == 248) {
            if (event?.repeatCount == 0) AssistantService.instance?.listenForCommand()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun hasMic() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun askPermissions() {
        val needed = (if (android.os.Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS) else listOf(Manifest.permission.RECORD_AUDIO))
            .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (needed.isNotEmpty()) requestPermissions(needed.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (hasMic()) AssistantService.start(this) else Bus.status.value = "Preciso de acesso ao microfone."
    }

    // ------------------------------------------------------------------ widgets

    private fun refreshBubble() {
        val sb = StringBuilder()
        if (Bus.heard.value.isNotBlank()) sb.append("«${Bus.heard.value}»\n")
        if (Bus.answer.value.isNotBlank() && Bus.mode.value != "listening") sb.append(Bus.answer.value)
        val text = sb.toString().trim()
        bubble.text = if (text.isBlank()) Bus.status.value else text
    }

    /**
     * Pergunta do mosaico do tempo: de manhãzinha (até às 10h) o tempo de hoje;
     * no resto do dia já interessa a previsão para amanhã.
     */
    private fun weatherQuestion(): String {
        val h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        return if (h in 4..9) "como está o tempo hoje" else "qual é a previsão para amanhã"
    }

    /** Abre a lista de alarmes da app de relógio do sistema. */
    private fun openAlarms() {
        val i = Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(i)
        } catch (_: Exception) {
            android.widget.Toast.makeText(this, "Não há nenhuma app de alarmes instalada", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /** No mosaico dos alarmes aparece a hora do próximo alarme (ou só o relógio se não houver). */
    private fun showNextAlarm() {
        val v = alarmIcon ?: return
        val next = try {
            (getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager).nextAlarmClock
        } catch (_: Exception) { null }
        if (flip) {
            v.text = if (next == null) "" else {
                val c = java.util.Calendar.getInstance().apply { timeInMillis = next.triggerTime }
                val hm = String.format(java.util.Locale.ROOT, "%02d:%02d", c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE))
                val inDays = ((next.triggerTime - System.currentTimeMillis()) / 86_400_000L)
                if (inDays >= 1) "  ·  ⏰ $hm ${java.text.SimpleDateFormat("EEE", java.util.Locale("pt", "PT")).format(c.time)}" else "  ·  ⏰ $hm"
            }
            return
        }
        v.text = if (next == null) "⏰" else {
            val c = java.util.Calendar.getInstance().apply { timeInMillis = next.triggerTime }
            val hm = String.format(java.util.Locale.ROOT, "%02d:%02d", c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE))
            val inDays = ((next.triggerTime - System.currentTimeMillis()) / 86_400_000L)
            if (inDays >= 1) "⏰\n$hm ${java.text.SimpleDateFormat("EEE", java.util.Locale("pt", "PT")).format(c.time)}" else "⏰\n$hm"
        }
    }

    private suspend fun weatherLoop() {
        while (true) {
            try {
                val city = Prefs.city(this)
                val f = withContext(Dispatchers.IO) { WeatherSkill.fetch(city) }
                if (f != null) {
                    val cur = f.json.getJSONObject("current")
                    val d = f.json.getJSONObject("daily")
                    val code = cur.getInt("weather_code")
                    val t = cur.getDouble("temperature_2m").roundToInt()
                    val max = d.getJSONArray("temperature_2m_max").getDouble(0).roundToInt()
                    val min = d.getJSONArray("temperature_2m_min").getDouble(0).roundToInt()
                    val rain = d.getJSONArray("precipitation_probability_max").optInt(0, 0)
                    weather.text = "${WeatherSkill.icon(code)} $t°"
                    weatherSub.text = f.name
                    weatherTemps.text = "↑$max° ↓$min° 💧$rain%"
                } else {
                    weather.text = "?"
                    weatherSub.text = "Cidade \"$city\" não encontrada"
                    weatherTemps.text = ""
                }
            } catch (e: Exception) {
                if (weather.text == "…") weatherSub.text = "Sem dados do tempo"
            }
            delay(30 * 60 * 1000L)
        }
    }

    private suspend fun homeLoop() {
        while (true) {
            delay(60 * 1000L)
            refreshHome()
        }
    }

    /** Botões da casa, com cor conforme o estado (ligado/desligado). */
    private suspend fun refreshHome() {
        val names = Prefs.homeButtons(this)
        if (!HA.configured(this) || names.isEmpty()) {
            homeRow.visibility = View.GONE
            return
        }
        val entities = try { withContext(Dispatchers.IO) { HA.states(this@MainActivity) } } catch (e: Exception) { null }
        homeRow.removeAllViews()
        homeRow.visibility = View.VISIBLE
        if (entities == null) {
            homeRow.addView(chip("🏠 Home Assistant indisponível", false) {})
            return
        }
        for (name in names) {
            val e = HA.best(entities, name) ?: continue
            homeRow.addView(chip((if (e.isOn) "● " else "○ ") + e.name, e.isOn) {
                scope.launch {
                    withContext(Dispatchers.IO) {
                        try { HA.call(this@MainActivity, e, if (e.isOn) "turn_off" else "turn_on") } catch (_: Exception) { }
                    }
                    delay(800)
                    refreshHome()
                }
            })
        }
    }

    // ------------------------------------------------------------------ modo noite

    /** Ecrã escuro só com as horas; tocar mostra o ecrã normal durante 1 minuto. */
    private fun buildNight(): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
            isClickable = true
            setOnClickListener {
                peekUntil = System.currentTimeMillis() + 60_000L
                applyNight()
                scope.launch { delay(61_000L); applyNight() }
            }
        }
        nightClock = TextClock(this).apply {
            format24Hour = "HH:mm"
            format12Hour = "HH:mm"
            setTextColor(pal.nightClock)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            includeFontPadding = false
            gravity = Gravity.CENTER
            maxLines = 1
            setAutoSizeTextTypeUniformWithConfiguration(40, 220, 2, android.util.TypedValue.COMPLEX_UNIT_SP)
        }
        box.addView(nightClock, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        nightLabel = TextView(this).apply {
            text = "Dorme bem 🌙"
            textSize = 16f
            setTextColor(pal.nightText)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(10))
        }
        box.addView(nightLabel)
        night = box
        return box
    }

    /**
     * Ecrã apagado: a partir da hora em ⚙ (por omissão 23:00) até de manhã fica tudo preto
     * e o relógio deixa de manter o ecrã ligado (apaga-se ao fim do tempo de suspensão do Android).
     * "não" desliga esta função. Nas TVs não se aplica.
     */
    private fun isScreenOffTime(): Boolean {
        if (packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) return false
        val raw = Prefs.get(this, "screen_off").trim().ifBlank { "23:00" }
        if (Txt.norm(raw).startsWith("n")) return false
        val off = try {
            val (h, m) = raw.split(":").map { it.trim().toInt() }
            java.time.LocalTime.of(h, m)
        } catch (_: Exception) { return false }
        val now = java.time.LocalDateTime.now()
        val t = now.toLocalTime()
        val morning = Routine.morning(this, now.toLocalDate())
        return if (off > morning) t >= off || t < morning else t >= off && t < morning
    }

    private fun applyNight() {
        val peeking = System.currentTimeMillis() <= peekUntil
        val off = isScreenOffTime() && !peeking
        val on = (Routine.isNight(this) || off) && !peeking
        night.visibility = if (on) View.VISIBLE else View.GONE
        nightClock.visibility = if (off) View.INVISIBLE else View.VISIBLE
        nightLabel.visibility = if (off) View.INVISIBLE else View.VISIBLE
        if (off != screenOff) {
            screenOff = off
            if (off) {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                wakeScreen()
            }
        }
        val lp = window.attributes
        val want = if (off) 0f else if (on) 0.02f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        if (lp.screenBrightness != want) {
            lp.screenBrightness = want
            window.attributes = lp
        }
    }

    /** De manhã, voltar a acender o ecrã que se apagou à noite. */
    @Suppress("DEPRECATION")
    private fun wakeScreen() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
            if (pm.isInteractive) return
            pm.newWakeLock(
                android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "relogiovoz:manha"
            ).acquire(5_000L)
        } catch (_: Exception) { }
    }

    // ------------------------------------------------------------------ layout


    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun ask(text: String) {
        val s = AssistantService.instance
        if (s == null) Bus.status.value = "O ${Prefs.assistantName(this)} ainda está a acordar…" else s.runText(text)
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(pal.background)
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }

        // --- esquerda: o Tricky e o balão de fala
        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val avatar: View = if (pal.spartan) AvatarView(this) else PlushView(this)
        avatar.setOnClickListener { AssistantService.instance?.listenForCommand() }
        plush = avatar as Mood
        bubble = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            maxLines = 4
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = rounded(card, if (pal.spartan) 2f * resources.displayMetrics.density else 18f)
        }
        left.addView(avatar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        left.addView(bubble, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // --- direita: grelha de mosaicos
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), 0, 0, 0)
        }

        // Mosaico largo das horas (tocar = o Tricky diz as horas)
        val clock = TextClock(this).apply {
            format24Hour = "HH:mm"
            format12Hour = "HH:mm"
            setTextColor(pal.accent)
            typeface = if (pal.spartan) Typeface.create("sans-serif-condensed", Typeface.BOLD)
            else Typeface.create("sans-serif", Typeface.NORMAL)
            includeFontPadding = false
            gravity = Gravity.CENTER
            maxLines = 1
            setAutoSizeTextTypeUniformWithConfiguration(30, 140, 2, android.util.TypedValue.COMPLEX_UNIT_SP)
        }
        val date = TextClock(this).apply {
            format24Hour = "EEEE, d 'de' MMMM"
            format12Hour = "EEEE, d 'de' MMMM"
            textSize = 16f
            setTextColor(Color.WHITE)
            maxLines = 1
            gravity = Gravity.CENTER
        }
        val clockTile = tileBox(pal.tClock) { ask("que horas são") }.apply {
            addView(clock, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(date)
        }

        // Tempo
        weather = TextView(this).apply {
            text = "…"
            setTextColor(Color.WHITE)
            includeFontPadding = false
            maxLines = 1
            gravity = Gravity.CENTER_VERTICAL
            setAutoSizeTextTypeUniformWithConfiguration(24, 140, 2, android.util.TypedValue.COMPLEX_UNIT_SP)
        }
        // localidade e máx/mín/chuva: uma linha cada, a letra cresce até encher a largura
        weatherSub = TextView(this).apply {
            text = "Tempo"
            setTextColor(Color.WHITE)
            maxLines = 1
            includeFontPadding = false
            gravity = Gravity.BOTTOM or Gravity.START
            setAutoSizeTextTypeUniformWithConfiguration(14, 60, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        }
        weatherTemps = TextView(this).apply {
            setTextColor(Color.WHITE)
            maxLines = 1
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setAutoSizeTextTypeUniformWithConfiguration(14, 72, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        }
        val weatherTile = tileBox(pal.tWeather) { ask(weatherQuestion()) }.apply {
            addView(weather, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1.4f))
            addView(weatherSub, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 0.6f))
            addView(weatherTemps, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 0.8f))
        }

        // Música (mostra o que está a tocar)
        music = TextView(this).apply {
            text = "🎵"
            setTextColor(Color.WHITE)
            maxLines = 3
            gravity = Gravity.CENTER_VERTICAL
            setAutoSizeTextTypeUniformWithConfiguration(13, 44, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        }
        // toque: abre a app de YouTube; toque longo: a lista de sugestões tocada pelo assistente
        val musicTile = tileBox(pal.tMusic) {
            if (!openMusicApp()) musicDialog { ask("toca $it") }
        }.apply {
            addView(music, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(label("Música"))
            setOnLongClickListener { musicDialog { ask("toca $it") }; true }
        }

        val appsTile = iconTile(pal.tApps, "▦", "Apps") { startActivity(Intent(this, AppsActivity::class.java)) }
        val alarmTile = iconTile(pal.tAlarm, "⏰", "Alarmes") { openAlarms() }
        alarmIcon = (alarmTile as LinearLayout).getChildAt(0) as TextView

        // Barra fina: controlos de música e definições
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        bar.addView(barButton("⏮") { sendMediaKey(this, KeyEvent.KEYCODE_MEDIA_PREVIOUS) })
        bar.addView(barButton("⏯") {
            if (Radio.isPlaying()) Radio.stop().also { Bus.nowPlaying.value = "" }
            else sendMediaKey(this, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        })
        bar.addView(barButton("⏭") { sendMediaKey(this, KeyEvent.KEYCODE_MEDIA_NEXT) })
        bar.addView(barButton("⏹") {
            Radio.stop()
            sendMediaKey(this, KeyEvent.KEYCODE_MEDIA_PAUSE)
            Bus.nowPlaying.value = ""
        })
        bar.addView(barButton("⚙") { startActivity(Intent(this, SettingsActivity::class.java)) })
        overlayButton = Button(this).apply {
            text = "Permitir abrir apps"
            isAllCaps = false
            textSize = 13f
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
        }
        bar.addView(overlayButton)

        homeRow = LinearLayout(this).apply { visibility = View.GONE }

        grid.addView(row(1.35f, clockTile to 1f))
        if (resources.configuration.navigation == android.content.res.Configuration.NAVIGATION_DPAD ||
            packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) clockTile.post { clockTile.requestFocus() }
        // o tempo ocupa as duas filas de baixo à esquerda; à direita a música e,
        // por baixo dela e com a mesma largura, os alarmes e as apps (rádio e falar saíram)
        val rightCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        rightCol.addView(musicTile, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1.15f))
        rightCol.addView(row(0.9f, alarmTile to 1f, appsTile to 1f))
        grid.addView(row(2.05f, weatherTile to 1.15f, rightCol to 1f))
        grid.addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(40)).apply { topMargin = dp(4) })

        root.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        root.addView(grid, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1.3f))
        return root
    }

    // ------------------------------------------------------------------ ecrã de cartões (Pedro)

    /**
     * Ecrã do relógio do Pedro: horas e minutos em dois cartões grandes (estilo HTC),
     * por cima uma faixa fina com localidade, data e próximo alarme, o tempo e as definições.
     * Deslizar para o lado abre os alarmes da app Relógio do sistema.
     */
    private fun buildFlipUi(): View {
        val bg = Color.rgb(0x0F, 0x11, 0x13)
        val cardColor = Color.rgb(0x24, 0x28, 0x2D)
        val dim = Color.rgb(0xBD, 0xC1, 0xC6)
        val condensed = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding(dp(14), dp(10), dp(14), dp(8))
        }

        // vistas que o resto da app atualiza mas que este ecrã não mostra
        plush = object : Mood { override var mode: String = "idle" }
        bubble = TextView(this)
        music = TextView(this)
        weatherTemps = TextView(this)
        homeRow = LinearLayout(this)

        // --- faixa de cima
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        weatherSub = TextView(this).apply {
            text = Prefs.city(this@MainActivity)
            textSize = 20f
            typeface = condensed
            setTextColor(Color.WHITE)
            maxLines = 1
            includeFontPadding = false
        }
        val dateLine = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        dateLine.addView(TextClock(this).apply {
            format24Hour = "EEEE, d 'de' MMMM"
            format12Hour = "EEEE, d 'de' MMMM"
            textSize = 15f
            setTextColor(dim)
            maxLines = 1
        })
        val alarmLine = TextView(this).apply {
            textSize = 15f
            setTextColor(dim)
            maxLines = 1
        }
        alarmIcon = alarmLine
        dateLine.addView(alarmLine)
        info.addView(weatherSub)
        info.addView(dateLine)
        top.addView(info, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        weather = TextView(this).apply {
            text = "…"
            textSize = 28f
            typeface = condensed
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(dp(10), 0, dp(10), 0)
            minHeight = dp(48)
            isClickable = true
            setOnClickListener { ask(weatherQuestion()) }
        }
        top.addView(weather, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(52)))
        top.addView(TextView(this).apply {
            text = "⚙"
            textSize = 24f
            setTextColor(Color.rgb(0x9A, 0xA0, 0xA6))
            gravity = Gravity.CENTER
            contentDescription = "Definições"
            isClickable = true
            setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        }, LinearLayout.LayoutParams(dp(52), dp(52)))
        root.addView(top, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // --- os dois cartões
        val cards = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun card(fmt: String, gap: Int): View {
            val box = android.widget.FrameLayout(this).apply {
                background = rounded(cardColor, dp(14).toFloat())
                isClickable = true
                setOnClickListener { ask("que horas são") }
            }
            box.addView(TextClock(this).apply {
                format24Hour = fmt
                format12Hour = fmt
                typeface = condensed
                setTextColor(Color.WHITE)
                includeFontPadding = false
                gravity = Gravity.CENTER
                maxLines = 1
                setAutoSizeTextTypeUniformWithConfiguration(60, 400, 2, android.util.TypedValue.COMPLEX_UNIT_SP)
            }, android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.MATCH_PARENT
            ).apply { setMargins(dp(6), dp(2), dp(6), dp(2)) })
            // a risca a meio do cartão
            box.addView(View(this).apply { setBackgroundColor(bg) }, android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT, dp(3), Gravity.CENTER_VERTICAL
            ))
            box.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply { leftMargin = gap }
            return box
        }
        cards.addView(card("HH", 0))
        cards.addView(card("mm", dp(10)))
        root.addView(cards, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(8); bottomMargin = dp(6) })

        // --- linha de baixo: permissão (se faltar) e a dica do deslizar
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        overlayButton = Button(this).apply {
            text = "Permitir abrir apps"
            isAllCaps = false
            textSize = 13f
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
        }
        bottom.addView(overlayButton)
        bottom.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        bottom.addView(TextView(this).apply {
            text = "desliza para os alarmes ›"
            textSize = 14f
            setTextColor(Color.rgb(0x9A, 0xA0, 0xA6))
            setPadding(dp(8), dp(4), 0, dp(4))
            isClickable = true
            setOnClickListener { openAlarms() }
        })
        root.addView(bottom, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        return root
    }

    /** Uma linha da grelha com mosaicos lado a lado (pares vista/peso). */
    private fun row(weight: Float, vararg tiles: Pair<View, Float>): View {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tiles.forEachIndexed { i, (v, w) ->
            r.addView(v, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, w).apply {
                if (i > 0) leftMargin = dp(4)
            })
        }
        r.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, weight).apply { topMargin = dp(4) }
        return r
    }

    /**
     * Comando da TV (sticks Android TV): o mosaico pode receber o foco das setas,
     * fica com contorno branco e um pouco maior quando está selecionado, e o OK carrega nele.
     */
    private fun tvFocusable(v: View) {
        v.isFocusable = true
        val ring = android.graphics.drawable.GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            setStroke(dp(4), Color.WHITE)
            cornerRadius = dp(10).toFloat()
        }
        v.setOnFocusChangeListener { view, has ->
            view.foreground = if (has) ring else null
            view.animate().scaleX(if (has) 1.05f else 1f).scaleY(if (has) 1.05f else 1f).setDuration(120).start()
            view.translationZ = if (has) dp(6).toFloat() else 0f
        }
    }

    /** O Tricky é o ecrã inicial escolhido? (no relógio sim; num stick de TV normalmente não) */
    private fun isDefaultHome(): Boolean = try {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        packageManager.resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName == packageName
    } catch (_: Exception) { true }

    /** Mosaico vazio (cor lisa, cantos retos) que escurece ao tocar. */
    private fun tileBox(color: Int, onClick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = Theme.tile(pal, color, resources.displayMetrics.density)
        setPadding(dp(8), dp(6), dp(8), dp(6))
        isClickable = true
        setOnClickListener { onClick() }
        tvFocusable(this)
        setOnTouchListener { v, e ->
            when (e.action) {
                android.view.MotionEvent.ACTION_DOWN -> { v.alpha = 0.7f; v.scaleX = 0.97f; v.scaleY = 0.97f }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> { v.alpha = 1f; v.scaleX = 1f; v.scaleY = 1f }
            }
            false
        }
    }

    private fun label(text: String, color: Int = Color.WHITE) = TextView(this).apply {
        this.text = text
        textSize = 14f
        setTextColor(color)
        maxLines = 1
    }

    /** Mosaico com um ícone grande ao centro e o nome em baixo à esquerda. */
    private fun iconTile(color: Int, icon: String, name: String, textColor: Int = Color.WHITE, onClick: () -> Unit) = tileBox(color, onClick).apply {
        addView(TextView(this@MainActivity).apply {
            text = icon
            setTextColor(textColor)
            gravity = Gravity.CENTER
            includeFontPadding = false
            setAutoSizeTextTypeUniformWithConfiguration(16, 56, 2, android.util.TypedValue.COMPLEX_UNIT_SP)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        addView(label(name, textColor))
    }

    private fun barButton(text: String, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        textSize = 20f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        background = Theme.tile(pal, pal.tBar, resources.displayMetrics.density, mark = false)
        setOnClickListener { onClick() }
        tvFocusable(this)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply { rightMargin = dp(4) }
    }

    /**
     * Abre a app de música do mosaico Música: a escolhida em ⚙ ou, por ordem, InterTune
     * (YouTube Music sem anúncios, só áudio) ou YouTube Music. Nos relógios não se quer vídeo.
     * Devolve false se não houver nenhuma (aí abre a lista do leitor da própria app).
     */
    private fun openMusicApp(): Boolean {
        val chosen = Prefs.get(this, "music_app").trim()
        val apps = listOfNotNull(chosen.ifBlank { null }) + listOf(
            "dev.skye.intertune", "com.google.android.apps.youtube.music",
        )
        for (pkg in apps) {
            val launch = packageManager.getLaunchIntentForPackage(pkg) ?: continue
            // parar o que o assistente estiver a tocar, para não haver dois sons
            Radio.stop()
            Bus.nowPlaying.value = ""
            return try {
                startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            } catch (_: Exception) {
                false
            }
        }
        return false
    }

    private fun musicDialog(onPick: (String) -> Unit) {
        val presets = Theme.musicPresets(this)
        android.app.AlertDialog.Builder(this)
            .setTitle("O que queres ouvir?")
            .setItems(presets) { _, i ->
                if (i == presets.lastIndex) typeDialog("Que música?", onPick) else onPick(presets[i])
            }
            .show()
    }

    private fun radioDialog(onPick: (String) -> Unit) {
        val presets = arrayOf("Comercial", "RFM", "Cidade FM", "Mega Hits", "Antena 1", "Renascença")
        android.app.AlertDialog.Builder(this)
            .setTitle("Que rádio?")
            .setItems(presets) { _, i -> onPick(presets[i]) }
            .show()
    }

    private fun typeDialog(title: String, onPick: (String) -> Unit) {
        val input = android.widget.EditText(this)
        android.app.AlertDialog.Builder(this)
            .setTitle(title)
            .setView(input)
            .setPositiveButton("Tocar") { _, _ ->
                val t = input.text.toString().trim()
                if (t.isNotEmpty()) onPick(t)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun margins() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = 8 }

    private fun rounded(color: Int, radius: Float) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius
    }

    private fun chip(label: String, on: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 19f
        setTextColor(if (on) (if (pal.spartan) Color.BLACK else Color.rgb(0, 90, 95)) else Color.WHITE)
        setPadding(26, 16, 26, 16)
        background = rounded(if (on) accent else card, 30f)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { rightMargin = 8 }
    }
}
