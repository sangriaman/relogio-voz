package pt.sangriaman.relogiovoz

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Cada frase tem de ir parar à habilidade certa. Se uma alteração num "score"
 * roubar frases a outra habilidade, este teste falha antes de chegar aos relógios.
 */
class CerebroTest {

    private val brain = Brain()

    private fun skill(frase: String) = brain.pick(frase)?.javaClass?.simpleName

    @Test
    fun `horas e data`() {
        assertEquals("ClockSkill", skill("Que horas são?"))
        assertEquals("ClockSkill", skill("Que dia é hoje?"))
    }

    @Test
    fun `tempo`() {
        assertEquals("WeatherSkill", skill("Como está o tempo amanhã?"))
        assertEquals("WeatherSkill", skill("Vai chover hoje?"))
        assertEquals("WeatherSkill", skill("Qual é a temperatura em Braga?"))
    }

    @Test
    fun `temporizador e alarme`() {
        assertEquals("TimerSkill", skill("Temporizador de cinco minutos"))
        assertEquals("TimerSkill", skill("Quanto tempo falta no temporizador?"))
        assertEquals("AlarmSkill", skill("Acorda-me às sete e meia"))
        assertEquals("AlarmSkill", skill("Põe um alarme para as oito"))
    }

    @Test
    fun `musica e radio`() {
        assertEquals("MusicSkill", skill("Põe música da Xana Toc Toc"))
        assertEquals("MusicSkill", skill("Toca Panda e os Caricas"))
        assertEquals("MusicSkill", skill("Põe a rádio Comercial"))
    }

    @Test
    fun `controlos do som`() {
        assertEquals("MediaSkill", skill("Pára a música"))
        assertEquals("MediaSkill", skill("Aumenta o volume"))
        assertEquals("MediaSkill", skill("Música seguinte"))
    }

    @Test
    fun `pesquisa`() {
        assertEquals("SearchSkill", skill("Quem foi Luís de Camões?"))
        assertEquals("SearchSkill", skill("Pesquisa sobre dinossauros"))
    }

    @Test
    fun `casa`() {
        assertEquals("HomeSkill", skill("Liga a luz da sala"))
        assertEquals("HomeSkill", skill("Podes desligar o aquecedor, por favor?"))
        // "liga a rádio" é música, não a casa
        assertEquals("MusicSkill", skill("Liga a rádio Comercial"))
    }

    @Test
    fun `sem habilidade`() {
        assertNull(skill(""))
        assertNull(skill("bla bla bla"))
    }
}
