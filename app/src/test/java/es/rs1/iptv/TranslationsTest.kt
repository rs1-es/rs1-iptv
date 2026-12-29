package es.rs1.iptv

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** Each language must have all the texts, with the same placeholders (%s, %d) as English. */
class TranslationsTest {
    private val res = File("src/main/res")

    private fun texts(folder: String): Map<String, String> {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(res, "$folder/strings.xml")).getElementsByTagName("string")
        return (0 until nodes.length).map { nodes.item(it) as Element }
            .filter { it.getAttribute("translatable") != "false" }
            .associate { it.getAttribute("name") to it.textContent }
    }

    private fun gaps(text: String) = Regex("%(\\d\\$)?[sd]").findAll(text).map { it.value }.sorted().toList()

    @Test
    fun allLanguagesAreComplete() {
        val base = texts("values")
        val languages = res.list().orEmpty().filter { it.startsWith("values-") && File(res, "$it/strings.xml").exists() }
        assertEquals(Settings.LANGUAGES.toSet(), languages.map { it.removePrefix("values-") }.toSet() + "en")
        for (folder in languages) {
            val texts = texts(folder)
            assertEquals(folder, base.keys, texts.keys)
            assertEquals(folder.removePrefix("values-"), texts["locale"])
            for ((name, text) in base) assertEquals("$folder/$name", gaps(text), gaps(texts.getValue(name)))
        }
        val config = File(res, "xml/locales_config.xml").readText()
        assertTrue(Settings.LANGUAGES.all { "\"$it\"" in config })
    }
}
