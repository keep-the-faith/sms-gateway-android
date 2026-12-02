package pro.ktf.smsgateway.inbound

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KeywordParserTest {
    private val stop = setOf("STOP")
    private val start = setOf("START")

    private fun parse(body: String, stopWords: Set<String> = stop, startWords: Set<String> = start) =
        KeywordParser.parse(body, stopWords, startWords)

    @Test
    fun `STOP variants`() {
        listOf("STOP", "stop", "Stop", "  stop  ", "STOP.", "stop!", "Stop merci", "\"STOP\"", "STOP\nplease", "...stop").forEach {
            assertEquals(it, Keyword(KeywordType.STOP, "STOP"), parse(it))
        }
    }

    @Test
    fun `START variants`() {
        listOf("START", "start", "Start !", "start, thanks").forEach {
            assertEquals(it, Keyword(KeywordType.START, "START"), parse(it))
        }
    }

    @Test
    fun `only the first word counts, everything else is ignored`() {
        listOf("", "   ", "Please stop", "STOPP", "STO P", "ST0P", "Hello", "❤️", "non stop", "restart").forEach {
            assertNull(it, parse(it))
        }
    }

    @Test
    fun `accents are removed, on messages and on configured keywords`() {
        val stopWords = setOf("STOP", "arrêt", "DÉSINSCRIRE")
        assertEquals(Keyword(KeywordType.STOP, "ARRET"), parse("Arrêt", stopWords))
        assertEquals(Keyword(KeywordType.STOP, "ARRET"), parse("ARRET", stopWords))
        assertEquals(Keyword(KeywordType.STOP, "DESINSCRIRE"), parse("désinscrire svp", stopWords))
        assertEquals("ARRET", KeywordParser.normalize(" arrêt. "))
    }

    @Test
    fun `STOP wins when a word is in both lists`() {
        assertEquals(KeywordType.STOP, parse("fin", setOf("FIN"), setOf("fin"))?.type)
    }
}
