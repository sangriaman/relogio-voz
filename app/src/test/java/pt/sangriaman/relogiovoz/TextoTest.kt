package pt.sangriaman.relogiovoz

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Limpeza do texto ouvido e números ditos por extenso. */
class TextoTest {

    @Test
    fun `tira acentos, pontuacao e maiusculas`() {
        assertEquals("poe a radio comercial", Txt.norm("Põe a Rádio Comercial!"))
        assertEquals("acorda me as sete", Txt.norm("Acorda-me às sete."))
        assertEquals(listOf("que", "horas", "sao"), Txt.tokens("  Que horas   são? "))
    }

    @Test
    fun `numeros simples`() {
        assertEquals(2, PtNumbers.value("dois"))
        assertEquals(2, PtNumbers.value("duas"))
        assertEquals(16, PtNumbers.value("dezasseis"))
        assertEquals(7, PtNumbers.value("7"))
        assertNull(PtNumbers.value("gato"))
    }

    @Test
    fun `numeros compostos`() {
        fun n(s: String) = PtNumbers.first(Txt.tokens(s))?.first
        assertEquals(25, n("vinte e cinco"))
        assertEquals(31, n("trinta e um"))
        assertEquals(120, n("cento e vinte"))
        assertEquals(10, n("temporizador de dez minutos"))
        // "sete e meia" lê o 7; o "e meia" é tratado pelo alarme
        assertEquals(7, n("sete e meia"))
        assertNull(n("sem numeros aqui"))
    }

    @Test
    fun `primeiro numero devolve a posicao`() {
        val r = PtNumbers.first(Txt.tokens("alarme para as vinte e duas"))!!
        assertEquals(22, r.first)
        assertEquals(3, r.second)
        assertEquals(6, r.third)
    }
}
