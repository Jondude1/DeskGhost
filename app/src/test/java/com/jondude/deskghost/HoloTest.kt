package com.jondude.deskghost

import org.junit.Assert.*
import org.junit.Test

class HoloTest {
    @Test fun asksAreRecognised() {
        assertEquals("a dragon", Brain.hologramAsk("show me a hologram of a dragon")?.removePrefix("a ")?.let { "a $it" })
        assertEquals("the solar system", Brain.hologramAsk("atlas make a hologram of the solar system")?.let { "the $it" }?.replace("the the", "the"))
        assertEquals("dragon", Brain.hologramAsk("show me a dragon hologram"))
        assertEquals("", Brain.hologramAsk("show that hologram again"))
        assertNotNull(Brain.hologramAsk("show me a hologram"))
        assertNull(Brain.hologramAsk("what time is it"))
        assertTrue(Brain.local("show me a hologram of a dragon") is Reply.Hologram)
        assertNull((Brain.local("show me a hologram of a dragon") as Reply.Hologram).subject.takeIf { it.isNullOrBlank() })
    }

    @Test fun commonShapesBuildLocally() {
        for (s in listOf("the solar system", "earth", "dna", "an atom", "a cube", "a pyramid", "a donut", "a house", "a sphere")) {
            val m = Holo.builtin(s)
            assertNotNull(s, m)
            assertTrue(s, m!!.parts.size >= 3)
        }
        assertNull(Holo.builtin("a dragon"))
    }

    @Test fun parsesAndClampsAModelReply() {
        val raw = "Sure!\n```json\n{\"title\":\"Tiny\",\"parts\":[{\"pts\":[[0,0,0],[5,-9,0.5]]},{\"pts\":[[0,0,0],[1,1,1],[0,1,0]],\"closed\":true},[[0,0,0],[0.2,0.2,0.2]]],\"labels\":[{\"t\":\"top\",\"p\":[0,-1,0]}]}\n```"
        val m = Holo.parse(raw)!!
        assertEquals("Tiny", m.title)
        assertEquals(3, m.parts.size)
        assertEquals(1f, m.parts[0].pts[1][0], 0f)
        assertEquals(-1f, m.parts[0].pts[1][1], 0f)
        assertTrue(m.parts[1].closed)
        assertEquals(1, m.labels.size)
    }

    @Test fun rejectsJunk() {
        assertNull(Holo.parse("I can't draw that"))
        assertNull(Holo.parse("{\"parts\":[{\"pts\":[[0,0,0],[1,1,1]]}]}"))
        assertNull(Holo.parse("{broken"))
    }
}
