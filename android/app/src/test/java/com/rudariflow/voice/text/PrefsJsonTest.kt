package com.rudariflow.voice.text

import org.junit.Assert.assertEquals
import org.junit.Test

class PrefsJsonTest {
    @Test
    fun defaults() {
        val d = PrefsData()
        assertEquals("auto", d.language)
        assertEquals(true, d.autoStart)
        assertEquals(0, d.autoStopSeconds)
        assertEquals(false, d.switchBack) // the panel stays for the next dictation
        assertEquals(emptyList<String>(), d.dictionary)
        assertEquals(emptyList<Replacement>(), d.replacements)
    }

    @Test
    fun stringListRoundTripWithSpecialCharacters() {
        val list = listOf("GitHub", "Grüssen-Shop", "say \"hi\"", "back\\slash", "line\nbreak\ttab", "emoji 😀", "\u0001ctl", "")
        assertEquals(list, MiniJson.decodeStrings(MiniJson.encodeStrings(list)))
        assertEquals("[]", MiniJson.encodeStrings(emptyList()))
        assertEquals(emptyList<String>(), MiniJson.decodeStrings("[]"))
    }

    @Test
    fun replacementListRoundTrip() {
        val list = listOf(
            Replacement("meine Mail", "info@0ggi.ch"),
            Replacement("signature", "Best regards\noggi"),
            Replacement("price", "\$1 and \"\$2\" \\ {date}"),
        )
        assertEquals(list, MiniJson.decodeReplacements(MiniJson.encodeReplacements(list)))
    }

    @Test
    fun decodeIsLenient() {
        assertEquals(emptyList<String>(), MiniJson.decodeStrings(null))
        assertEquals(emptyList<String>(), MiniJson.decodeStrings("not json"))
        assertEquals(emptyList<String>(), MiniJson.decodeStrings("[\"a\""))
        assertEquals(listOf("a"), MiniJson.decodeStrings("[\"a\", 1, null]"))
        assertEquals(emptyList<Replacement>(), MiniJson.decodeReplacements("{\"from\":\"a\"}"))
        assertEquals(
            listOf(Replacement("a", "b")),
            MiniJson.decodeReplacements(" [ {\"to\":\"b\", \"from\":\"a\", \"x\":[1,2,{\"y\":true}]}, {\"from\":\"c\"} ] "),
        )
        assertEquals(listOf("Aé"), MiniJson.decodeStrings("[\"A\\u00e9\"]"))
    }
}
