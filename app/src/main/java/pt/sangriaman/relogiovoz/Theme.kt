package pt.sangriaman.relogiovoz

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity

/** Vista do assistente no ecrã inicial (o coelhinho ou o avatar do Spartan). */
interface Mood {
    /** idle, listening, thinking, speaking */
    var mode: String
}

/**
 * Aspeto do relógio. "tricky": o coelhinho em fundo turquesa (relógio da Sofia).
 * "spartan": avatar escolhido pelo dono num HUD preto e verde, com base no
 * DESIGN.md da NVIDIA (awesome-design-md): fundo preto, verde #76b900 como único
 * destaque, cantos retos (2 px) e pequenos quadrados verdes a marcar os mosaicos.
 */
data class Palette(
    val spartan: Boolean,
    val background: Int,
    val text: Int,
    val bubble: Int,
    val tClock: Int,
    val tWeather: Int,
    val tMusic: Int,
    val tRadio: Int,
    val tTalk: Int,
    val talkText: Int,
    val tApps: Int,
    val tAlarm: Int,
    val tBar: Int,
    val nightClock: Int,
    val nightText: Int,
    val settings: Int,
    val accent: Int,
    val hairline: Int,
)

object Theme {
    const val TRICKY = "tricky"
    const val SPARTAN = "spartan"

    fun isSpartan(c: Context) = Prefs.theme(c) == SPARTAN

    // tokens do DESIGN.md da NVIDIA
    val GREEN = Color.rgb(0x76, 0xB9, 0x00)
    private val GREEN_DARK = Color.rgb(0x3F, 0x85, 0x00)
    private val ELEVATED = Color.rgb(0x1A, 0x1A, 0x1A)
    private val HAIRLINE = Color.rgb(0x5E, 0x5E, 0x5E)

    fun palette(c: Context): Palette = if (isSpartan(c)) Palette(
        spartan = true,
        background = Color.BLACK,
        text = Color.WHITE,
        bubble = ELEVATED,
        tClock = ELEVATED,
        tWeather = ELEVATED,
        tMusic = ELEVATED,
        tRadio = ELEVATED,
        tTalk = GREEN,
        talkText = Color.BLACK,
        tApps = ELEVATED,
        tAlarm = ELEVATED,
        tBar = ELEVATED,
        nightClock = GREEN_DARK,
        nightText = Color.rgb(0x2A, 0x5A, 0x00),
        settings = ELEVATED,
        accent = GREEN,
        hairline = HAIRLINE,
    ) else Palette(
        spartan = false,
        background = Color.rgb(48, 196, 190),
        text = Color.WHITE,
        bubble = Color.argb(110, 0, 70, 75),
        // cores dos mosaicos, ao estilo do Windows Phone
        tClock = Color.rgb(0, 104, 108),
        tWeather = Color.rgb(240, 150, 9),
        tMusic = Color.rgb(162, 0, 255),
        tRadio = Color.rgb(229, 20, 0),
        tTalk = Color.rgb(27, 161, 226),
        talkText = Color.WHITE,
        tApps = Color.rgb(51, 153, 51),
        tAlarm = Color.rgb(216, 0, 115),
        tBar = Color.argb(120, 0, 70, 75),
        nightClock = Color.rgb(0, 120, 125),
        nightText = Color.rgb(0, 90, 95),
        settings = Color.rgb(0, 110, 112),
        accent = Color.WHITE,
        hairline = Color.TRANSPARENT,
    )

    /**
     * Fundo de um mosaico. No Tricky é uma cor lisa; no Spartan é um retângulo
     * escuro com contorno fino e um quadrado verde no canto superior esquerdo.
     */
    fun tile(p: Palette, color: Int, density: Float, mark: Boolean = true): Drawable {
        if (!p.spartan) return GradientDrawable().apply { setColor(color) }
        val base = GradientDrawable().apply {
            setColor(color)
            cornerRadius = 2f * density
            if (color != GREEN) setStroke(density.toInt().coerceAtLeast(1), p.hairline)
        }
        if (color == GREEN || !mark) return base
        val square = GradientDrawable().apply { setColor(GREEN) }
        val size = (6 * density).toInt()
        return LayerDrawable(arrayOf(base, square)).apply {
            setLayerSize(1, size, size)
            setLayerGravity(1, Gravity.TOP or Gravity.START)
        }
    }

    /** Opções do mosaico Música (a última abre o teclado). */
    fun musicPresets(c: Context): Array<String> {
        // lista própria definida em ⚙ (separada por vírgulas)
        val custom = Prefs.get(c, "music_presets").split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val base = when {
            custom.isNotEmpty() -> custom
            isSpartan(c) -> listOf("Músicas do momento", "Rap tuga", "Rock", "Bandas sonoras de jogos", "Lo-fi para estudar")
            else -> listOf("Êxitos do momento", "Pop português", "Taylor Swift", "Olivia Rodrigo", "Música para dançar", "Lo-fi para estudar")
        }
        return (base + "✏️ Escrever…").toTypedArray()
    }
}
