package com.mediaviewer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class JsonTest {
    @Test
    fun valuesOfEveryKind() {
        assertEquals(mapOf("a" to listOf(1.0, "x\"\n", true, null), "b" to mapOf<String, Any?>()), Json.parse("""{"a": [1, "x\"\n", true, null], "b": {}}"""))
        assertEquals("→", Json.parse("\"\\u2192\""))
        assertEquals(-1.5e3, Json.parse(" -1.5e3 "))
        assertNull(Json.parse("""{"a": 1} trailing"""))
        assertNull(Json.parse("""{"a": }"""))
        assertNull(Json.parse("""[1, 2"""))
        assertNull(Json.parse("nul"))
        assertNull(Json.parse(""))
    }

    // The docker ps cases, from the flat reader this one replaced.
    @Test
    fun dockerPsObjects() {
        assertEquals(mapOf("a" to "x\"y\\z\n", "b" to 12.0, "c" to true, "d" to null), Json.parse("""{"a":"x\"y\\z\n","b":12,"c":true,"d":null}"""))
        assertEquals(mapOf("a" to "→", "b" to mapOf("x" to listOf(1.0, "}")), "c" to 1.0), Json.parse("""{ "a" : "\u2192", "b": {"x": [1, "}"]}, "c": 1 }"""))
        assertEquals(emptyMap<String, Any?>(), Json.parse("{}"))
        assertNull(Json.parse("""{"a":"x"} trailing"""))
        assertNull(Json.parse("""{"a":}"""))
        assertNull(Json.parse("""{"a":"open"""))
        assertNull(Json.parse("not json"))
    }
}
