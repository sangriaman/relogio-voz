package pt.sangriaman.relogiovoz

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File

/** Aspeto (Tricky ou Spartan), rotina, cidade, Home Assistant e atualização da app. */
class SettingsActivity : Activity() {

    companion object {
        private const val PICK_IMAGE = 7
        const val UPDATE_URL =
            "https://github.com/sangriaman/relogio-voz/releases/download/latest/relogio-voz.apk"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var imageInfo: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 16, 24, 16)
            setBackgroundColor(Theme.palette(this@SettingsActivity).settings)
        }

        // --- aspeto
        box.addView(label("Aspeto do relógio"))
        val themes = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val rTricky = RadioButton(this).apply { text = "Tricky (coelhinho)"; setTextColor(Color.WHITE); id = View.generateViewId() }
        val rSpartan = RadioButton(this).apply { text = "Spartan (soldado)"; setTextColor(Color.WHITE); id = View.generateViewId() }
        themes.addView(rTricky)
        themes.addView(rSpartan)
        themes.check(if (Theme.isSpartan(this)) rSpartan.id else rTricky.id)
        box.addView(themes)
        val assistant = field(box, "Nome do assistente (vazio = Tricky ou Spartan, conforme o aspeto)", Prefs.get(this, "assistant"))

        imageInfo = label(imageText())
        box.addView(imageInfo)
        val imageRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        imageRow.addView(Button(this).apply {
            text = "Escolher imagem"
            isAllCaps = false
            setOnClickListener {
                val pick = Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("image/*")
                try { startActivityForResult(pick, PICK_IMAGE) } catch (_: Exception) {
                    Toast.makeText(this@SettingsActivity, "Não há app para escolher imagens", Toast.LENGTH_LONG).show()
                }
            }
        })
        imageRow.addView(Button(this).apply {
            text = "Tirar imagem"
            isAllCaps = false
            setOnClickListener {
                Prefs.avatarFile(this@SettingsActivity).delete()
                Prefs.touchUi(this@SettingsActivity)
                imageInfo.text = imageText()
            }
        })
        box.addView(imageRow)

        val child = field(box, "Nome da criança (para o bom dia e a boa noite)", Prefs.childName(this))
        val gender = field(box, "A criança é menino ou menina? (escreve \"menino\" ou \"menina\")", if (Prefs.childGender(this) == "f") "menina" else "menino")
        val bed = field(box, "Hora de deitar (modo noite e boa noite), ex.: 21:30", Prefs.bedTime(this))
        val wakeup = field(box, "Hora de acordar nos dias úteis (sem despertador ao fim de semana e feriados), ex.: 07:30", Prefs.wakeTime(this))
        val screenOff = field(box, "Apagar o ecrã a partir das (até de manhã), ex.: 23:00; \"não\" para nunca", Prefs.get(this, "screen_off").ifBlank { "23:00" })
        val city = field(box, "Cidade para a meteorologia", Prefs.city(this))
        val pitch = field(box, "Tom da voz (1.45 = coelhinho, 1 = normal, 0.9 = grave, 0 = sem efeito)", if (Prefs.bunnyVoice(this)) Prefs.bunnyPitch(this).toString() else "0")
        val haUrl = field(box, "Endereço do Home Assistant", Prefs.haUrl(this))
        val spotifyName = field(box, "Nome do relógio no YouTube e no YouTube Music (em «Escolher dispositivo»). Escreve \"não\" para não aparecer", if (Prefs.spotifyEnabled(this)) Prefs.spotifyName(this) else "não")
        val presets = field(box, "Opções do mosaico Música, separadas por vírgulas (vazio = sugestões da app)", Prefs.get(this, "music_presets"))
        val musicApp = field(box, "App do mosaico Música (nome do pacote; vazio = InterTune ou YouTube Music, a primeira instalada)", Prefs.get(this, "music_app"))
        val buttons = field(box, "Botões da casa no ecrã inicial (nomes separados por vírgulas)", Prefs.homeButtons(this).joinToString(", "))
        val haToken = field(box, "Token do Home Assistant (perfil → Segurança → Tokens de longa duração)", Prefs.haToken(this), password = true)

        box.addView(Button(this).apply {
            text = "Guardar"
            setOnClickListener {
                val oldDefault = Prefs.defaultPitch(this@SettingsActivity)
                val newTheme = if (themes.checkedRadioButtonId == rSpartan.id) Theme.SPARTAN else Theme.TRICKY
                val themeChanged = newTheme != Prefs.theme(this@SettingsActivity)
                Prefs.save(this@SettingsActivity, "theme", newTheme)
                Prefs.save(this@SettingsActivity, "assistant", assistant.text.toString().trim())
                Prefs.save(this@SettingsActivity, "city", city.text.toString().trim())
                var pv = pitch.text.toString().replace(',', '.').trim().toFloatOrNull() ?: Prefs.defaultPitch(this@SettingsActivity)
                // ao mudar de aspeto com o tom de origem, passa para o tom do novo aspeto
                if (themeChanged && pv == oldDefault) pv = if (newTheme == Theme.SPARTAN) 1f else 1.45f
                Prefs.save(this@SettingsActivity, "bunny", if (pv <= 0f) "nao" else "sim")
                if (pv > 0f) Prefs.save(this@SettingsActivity, "bunny_pitch", pv.toString())
                val oldSpotify = Prefs.spotifyName(this@SettingsActivity)
                Prefs.save(this@SettingsActivity, "child", child.text.toString().trim())
                val g = Txt.norm(gender.text.toString())
                Prefs.save(this@SettingsActivity, "child_gender", if (g.startsWith("menina") || g.startsWith("f")) "f" else if (g.isBlank()) "" else "m")
                Prefs.save(this@SettingsActivity, "bed", bed.text.toString().trim())
                Prefs.save(this@SettingsActivity, "wakeup", wakeup.text.toString().trim())
                Prefs.save(this@SettingsActivity, "screen_off", screenOff.text.toString().trim())
                Prefs.save(this@SettingsActivity, "ha_url", haUrl.text.toString().trim())
                Prefs.save(this@SettingsActivity, "ha_token", haToken.text.toString().trim())
                Prefs.save(this@SettingsActivity, "home_buttons", buttons.text.toString().trim())
                Prefs.save(this@SettingsActivity, "music_app", musicApp.text.toString().trim())
                Prefs.save(this@SettingsActivity, "music_presets", presets.text.toString().trim())
                val sp = spotifyName.text.toString().trim()
                val spOff = Txt.norm(sp) == "nao"
                // se o campo ficou com o nome automático, guardar vazio (assim segue o nome e o género)
                val spAuto = sp.isBlank() || sp == oldSpotify && oldSpotify.startsWith("Relógio d")
                if (!spOff) Prefs.save(this@SettingsActivity, "spotify_name", if (spAuto) "" else sp)
                val spChanged = spOff != !Prefs.spotifyEnabled(this@SettingsActivity) ||
                    (!spOff && Prefs.spotifyName(this@SettingsActivity) != oldSpotify)
                Prefs.save(this@SettingsActivity, "spotify_on", if (spOff) "nao" else "sim")
                if (spChanged) {
                    val ctx = applicationContext
                    Thread { if (spOff) YtCast.stop() else YtCast.restart(ctx) }.start()
                }
                Prefs.touchUi(this@SettingsActivity)
                AssistantService.instance?.listenForWakeWord()
                Toast.makeText(this@SettingsActivity, "Guardado", Toast.LENGTH_SHORT).show()
                finish()
            }
        })

        val version = packageManager.getPackageInfo(packageName, 0).versionName
        box.addView(label("Versão instalada: $version"))
        box.addView(Button(this).apply {
            text = "Procurar atualização agora (é automática a cada 6 horas)"
            isAllCaps = false
            setOnClickListener { update(this) }
        })

        box.addView(Button(this).apply {
            text = "Enviar registo do YouTube (diagnóstico)"
            isAllCaps = false
            setOnClickListener {
                YtCast.report("enviado à mão nas definições")
                text = "Registo enviado ✔"
            }
        })

        box.addView(Button(this).apply {
            text = "Código para «Associar com código da TV» (YouTube)"
            isAllCaps = false
            setOnClickListener { b ->
                text = "A pedir código…"
                val ctx = applicationContext
                Thread {
                    val code = YtCast.pairingCode(ctx)
                    b.post {
                        text = "Código para «Associar com código da TV» (YouTube)"
                        android.app.AlertDialog.Builder(this@SettingsActivity)
                            .setTitle("Ligar o YouTube a este relógio")
                            .setMessage(
                                if (code != null) "No YouTube do telemóvel: Definições → Ver na TV → Associar com código da TV, e escreve:\n\n$code"
                                else "Ainda não consegui o código. Espera um minuto (o relógio tem de estar ligado à Internet) e tenta outra vez."
                            )
                            .setPositiveButton("OK", null)
                            .show()
                    }
                }.start()
            }
        })

        setContentView(ScrollView(this).apply { addView(box) })
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun imageText() =
        if (Prefs.avatarFile(this).exists()) "Imagem do Spartan: escolhida ✓" else "Imagem do Spartan: nenhuma"

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode != PICK_IMAGE || resultCode != RESULT_OK || uri == null) return
        scope.launch {
            val ok = withContext(Dispatchers.IO) { AvatarView.saveImage(this@SettingsActivity, uri) }
            if (ok) Prefs.touchUi(this@SettingsActivity)
            imageInfo.text = imageText()
            Toast.makeText(this@SettingsActivity, if (ok) "Imagem guardada" else "Não consegui abrir essa imagem", Toast.LENGTH_SHORT).show()
        }
    }

    private fun label(s: String) = TextView(this).apply {
        text = s
        setTextColor(Color.rgb(220, 250, 248))
        textSize = 13f
        setPadding(0, 14, 0, 2)
    }

    private fun field(box: LinearLayout, title: String, value: String, password: Boolean = false): EditText {
        box.addView(label(title))
        val e = EditText(this).apply {
            setText(value)
            setTextColor(Color.WHITE)
            isSingleLine = true
            if (password) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        box.addView(e)
        return e
    }

    private fun update(button: View) {
        button.isEnabled = false
        Toast.makeText(this, "A verificar…", Toast.LENGTH_SHORT).show()
        scope.launch {
            val msg = withContext(Dispatchers.IO) { Updater.checkAndInstall(this@SettingsActivity) }
            Toast.makeText(this@SettingsActivity, msg, Toast.LENGTH_LONG).show()
            button.isEnabled = true
        }
    }
}
