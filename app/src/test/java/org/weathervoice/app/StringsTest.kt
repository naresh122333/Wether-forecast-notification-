package org.weathervoice.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Every language must have every text, with the same blanks to fill in. */
class StringsTest {
    private fun read(folder: String): Map<String, String> {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/$folder/strings.xml")).getElementsByTagName("string")
        return (0 until nodes.length).map { nodes.item(it) }
            .filter { it.attributes.getNamedItem("translatable") == null }
            .associate { it.attributes.getNamedItem("name").nodeValue to it.textContent }
    }

    private fun blanks(s: String) = Regex("%\\d\\\$s").findAll(s).map { it.value }.toSet()

    @Test fun allLanguagesMatchEnglish() {
        val english = read("values")
        for (code in listOf("hi", "te", "ta", "kn", "ml", "mr", "bn")) {
            val other = read("values-$code")
            assertEquals(code, english.keys, other.keys)
            english.forEach { (key, text) ->
                assertEquals("$code/$key", blanks(text), blanks(other.getValue(key)))
                assertTrue("$code/$key is empty", other.getValue(key).isNotBlank())
            }
        }
    }
}
