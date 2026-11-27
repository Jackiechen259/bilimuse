package com.bilimuse.app.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LyricsModelsTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun prefsReadLegacyNumericPinIdAsString() {
        val raw = """
            {"offsetMs":500,"offsetMode":"manual","pinSource":"lrclib","pinId":42,"v":1}
        """.trimIndent()
        val prefs = json.decodeFromString(LyricsPrefs.serializer(), raw)
        assertEquals("42", prefs.pinId)
    }

    @Test
    fun prefsNullPinIdStaysNull() {
        val prefs = json.decodeFromString(
            LyricsPrefs.serializer(),
            """{"pinSource":null,"pinId":null,"v":2}""",
        )
        assertNull(prefs.pinId)
    }

    @Test
    fun candidateIdIsString() {
        val candidate = LyricsCandidate(
            source = "qq",
            id = "001HGu5r2X2t6f",
            track = "夜航星",
        )
        assertEquals("qq", candidate.source)
        assertEquals("001HGu5r2X2t6f", candidate.id)
    }
}
