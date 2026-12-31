package dev.lad.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LyricsRepositoryTest {
    private object JsonNullSentinel

    /**
     * Pure-JVM JSONObject stub that mirrors Android org.json.JSONObject's exact behavior,
     * including optString() returning "null" for JSON null values when isNull() is not checked.
     */
    private class StubJsonObject(private val fields: Map<String, Any?>) : JSONObject() {
        override fun isNull(name: String?): Boolean {
            if (name == null || !fields.containsKey(name)) return true
            val value = fields[name]
            return value == null || value === JsonNullSentinel
        }

        override fun optString(name: String?): String {
            if (name == null || !fields.containsKey(name)) return ""
            return when (val value = fields[name]) {
                null,
                JsonNullSentinel -> "null"
                else -> value.toString()
            }
        }

        override fun optDouble(name: String?, fallback: Double): Double {
            val value = fields[name]
            return when (value) {
                is Number -> value.toDouble()
                is String -> value.toDoubleOrNull() ?: fallback
                else -> fallback
            }
        }
    }

    @Test
    fun parseOnlineSanitizesJsonNullAndLiteralNullStrings() {
        val jsonNullItem =
            StubJsonObject(
                mapOf(
                    "trackName" to JsonNullSentinel,
                    "artistName" to null,
                    "albumName" to JsonNullSentinel,
                    "duration" to JsonNullSentinel,
                    "syncedLyrics" to JsonNullSentinel,
                )
            )
        val parsedNull = parseOnline(jsonNullItem)
        assertEquals("", parsedNull.title)
        assertEquals("", parsedNull.artist)
        assertEquals("", parsedNull.album)
        assertEquals(0, parsedNull.duration)
        assertEquals("", parsedNull.text)
        assertFalse(parsedNull.synced)

        val literalNullStrings =
            StubJsonObject(
                mapOf(
                    "trackName" to "null",
                    "artistName" to "null",
                    "albumName" to "null",
                    "duration" to 180.4,
                    "syncedLyrics" to "null",
                )
            )
        val parsedLiteral = parseOnline(literalNullStrings)
        assertEquals("", parsedLiteral.title)
        assertEquals("", parsedLiteral.artist)
        assertEquals("", parsedLiteral.album)
        assertEquals(180, parsedLiteral.duration)
        assertEquals("", parsedLiteral.text)
        assertFalse(parsedLiteral.synced)
    }

    @Test
    fun parseOnlineRejectsWhitespaceOnlyAndMissingSyncedLyrics() {
        val blankSynced =
            StubJsonObject(
                mapOf(
                    "trackName" to "Midnight",
                    "artistName" to "Riff",
                    "albumName" to "Sessions",
                    "duration" to 215.9,
                    "syncedLyrics" to "   \n\t  ",
                )
            )
        val parsed = parseOnline(blankSynced)
        assertEquals("Midnight", parsed.title)
        assertEquals("Riff", parsed.artist)
        assertEquals("Sessions", parsed.album)
        assertEquals(215, parsed.duration)
        assertEquals("", parsed.text)
        assertFalse(parsed.synced)

        val missingAll = StubJsonObject(emptyMap())
        val empty = parseOnline(missingAll)
        assertEquals("", empty.title)
        assertEquals("", empty.artist)
        assertEquals("", empty.album)
        assertEquals(0, empty.duration)
        assertEquals("", empty.text)
        assertFalse(empty.synced)
    }

    @Test
    fun parseOnlinePreservesValidSyncedLyricsAndNonNullStrings() {
        val valid =
            StubJsonObject(
                mapOf(
                    "trackName" to "Null",
                    "artistName" to "Artist",
                    "albumName" to JsonNullSentinel,
                    "duration" to 242.7,
                    "syncedLyrics" to "[00:01.00]First line\n[00:05.50]Second line",
                )
            )
        val parsed = parseOnline(valid)
        assertEquals("Null", parsed.title)
        assertEquals("Artist", parsed.artist)
        assertEquals("", parsed.album)
        assertEquals(242, parsed.duration)
        assertEquals("[00:01.00]First line\n[00:05.50]Second line", parsed.text)
        assertTrue(parsed.synced)
    }
}
