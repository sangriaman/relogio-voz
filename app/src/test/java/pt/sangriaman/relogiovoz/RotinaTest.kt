package pt.sangriaman.relogiovoz

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Feriados e férias: decidem se o despertador toca. */
class RotinaTest {

    private fun d(y: Int, m: Int, day: Int) = LocalDate.of(y, m, day)

    @Test
    fun `pascoa`() {
        assertEquals(d(2026, 4, 5), Holidays.easter(2026))
        assertEquals(d(2027, 3, 28), Holidays.easter(2027))
        assertEquals(d(2028, 4, 16), Holidays.easter(2028))
    }

    @Test
    fun `feriados fixos e moveis`() {
        assertTrue(Holidays.isHoliday(d(2026, 12, 1)))   // Restauração da Independência
        assertTrue(Holidays.isHoliday(d(2026, 12, 25)))  // Natal
        assertTrue(Holidays.isHoliday(d(2027, 6, 24)))   // S. João (Guimarães)
        assertTrue(Holidays.isHoliday(d(2027, 2, 9)))    // Carnaval 2027
        assertTrue(Holidays.isHoliday(d(2027, 3, 26)))   // Sexta-feira Santa 2027
        assertTrue(Holidays.isHoliday(d(2027, 5, 27)))   // Corpo de Deus 2027
        assertFalse(Holidays.isHoliday(d(2026, 12, 2)))
    }

    @Test
    fun `dias de escola`() {
        assertTrue(Routine.isSchoolDay(d(2026, 12, 2)))   // quarta-feira normal
        assertFalse(Routine.isSchoolDay(d(2026, 12, 5)))  // sábado
        assertFalse(Routine.isSchoolDay(d(2026, 12, 6)))  // domingo
        assertFalse(Routine.isSchoolDay(d(2026, 12, 8)))  // feriado
        assertFalse(Routine.isSchoolDay(d(2026, 12, 17))) // férias de Natal
        assertFalse(Routine.isSchoolDay(d(2027, 7, 15)))  // férias de verão
        assertTrue(Routine.isSchoolDay(d(2027, 1, 4)))    // regresso depois do Natal
    }
}
