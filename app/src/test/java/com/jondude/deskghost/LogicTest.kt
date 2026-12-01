package com.jondude.deskghost

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import kotlin.random.Random

class LogicTest {
    private fun at(day: Int, h: Int, m: Int, s: Int = 0) = LocalDateTime.of(2026, 12, day, h, m, s) // Dec 1 2026 is a Tuesday

    @Test fun dayArcFollowsTheWorkday() {
        assertEquals(DayPhase.ASLEEP, DayArc.phase(at(1, 8, 4, 59)))
        assertEquals(DayPhase.WAKING, DayArc.phase(at(1, 8, 5)))
        assertEquals(DayPhase.AWAKE, DayArc.phase(at(1, 8, 6, 1)))
        assertEquals(DayPhase.AWAKE, DayArc.phase(at(1, 16, 57, 59)))
        assertEquals(DayPhase.WINDING_DOWN, DayArc.phase(at(1, 16, 58)))
        assertEquals(DayPhase.ASLEEP, DayArc.phase(at(1, 17, 0)))
        assertEquals(DayPhase.ASLEEP, DayArc.phase(at(5, 12, 0))) // Saturday
    }

    @Test fun edgesOfTheDay() {
        assertTrue(DayArc.stirring(at(1, 8, 4, 30)))
        assertFalse(DayArc.stirring(at(1, 8, 5, 30)))
        assertTrue(DayArc.yawny(at(1, 16, 54)))
        assertFalse(DayArc.yawny(at(1, 16, 50)))
        assertTrue(DayArc.earlyWakeWindow(at(1, 7, 45)))
        assertFalse(DayArc.earlyWakeWindow(at(5, 7, 45)))
    }

    @Test fun energyDipsMidAfternoon() {
        assertTrue(DayArc.energy(at(1, 11, 30)) > DayArc.energy(at(1, 15, 0)))
        assertTrue(DayArc.energy(at(1, 15, 45)) > DayArc.energy(at(1, 15, 0)))
        assertTrue(DayArc.energy(at(1, 16, 58)) < 0.5f)
    }

    @Test fun morningCardOncePerDay() {
        assertTrue(DayArc.morningCardDue(at(1, 8, 5, 10), ""))
        assertFalse(DayArc.morningCardDue(at(1, 8, 5, 10), "2026-12-01"))
        assertFalse(DayArc.morningCardDue(at(1, 13, 0), ""))
    }

    @Test fun aBangStartlesThenHabituates() {
        val s = SoundSense()
        repeat(300) { s.feed(200.0) }
        assertEquals(SoundEvent.STARTLE, s.feed(9000.0))
        repeat(40) { s.feed(200.0) }
        val second = s.feed(9000.0)
        repeat(40) { s.feed(200.0) }
        val third = s.feed(9000.0)
        repeat(40) { s.feed(200.0) }
        val fourth = s.feed(9000.0)
        // After a few bangs it stops flinching at the same noise.
        assertTrue(listOf(second, third, fourth).any { it != SoundEvent.STARTLE })
    }

    @Test fun steadySoundIsMusic() {
        val s = SoundSense()
        repeat(300) { s.feed(200.0) }
        val events = (0 until 80).map { s.feed(if (it % 2 == 0) 1200.0 else 1000.0) }
        assertTrue(events.contains(SoundEvent.MUSIC))
    }

    @Test fun quietRoomIsEmpty() {
        val s = SoundSense()
        repeat(20 * 60 * 10 + 5) { s.feed(150.0) }
        assertTrue(s.roomEmpty)
        s.feed(5000.0)
        assertFalse(s.roomEmpty)
    }

    @Test fun localCommands() {
        assertTrue(Brain.local("do a trick") is Reply.DoTrick)
        assertEquals(Trick.WINK, (Brain.local("Atlas wink at me") as Reply.DoTrick).trick)
        assertEquals(Trick.CROSS, (Brain.local("cross your eyes") as Reply.DoTrick).trick)
        assertEquals(Trick.SPIRAL, (Brain.local("get dizzy") as Reply.DoTrick).trick)
        assertEquals(Reply.Cheer, Brain.local("thanks Atlas"))
        assertEquals(Reply.Update, Brain.local("update"))
        assertNull(Brain.local("what's on my calendar this afternoon"))
        assertTrue(Brain.wantsHermes("remember that the PDU ships Friday"))
        assertFalse(Brain.wantsHermes("how far is the moon"))
    }

    @Test fun replyParsing() {
        assertEquals("hi", Brain.parse("{\"choices\":[{\"message\":{\"content\":\" hi \"}}]}"))
        assertEquals("yo", Brain.parse("{\"reply\":\"yo\"}"))
        assertEquals("plain", Brain.parse("plain"))
    }

    @Test fun faceEngineRunsThroughEverything() {
        val e = FaceEngine(Random(1))
        var t = 1_000_000L
        for (trick in Trick.values()) { e.perform(trick, t); repeat(300) { t += 16; e.tick(t) } }
        e.phase = DayPhase.ASLEEP
        val f = e.tick(t + 16)
        assertTrue(f.zzz)
        assertEquals(0f, f.left.open, 0.001f)
        e.busy = Mood.LISTENING
        assertTrue(e.tick(t + 32).left.open > 0.5f) // it answers even when asleep
    }

    @Test fun cardsGetPicturesAndCleanText() {
        val raw = "The **Eiffel Tower** is 330 m tall.\nhttps://upload.example.org/eiffel.jpg"
        assertEquals("https://upload.example.org/eiffel.jpg", Brain.imageIn("{}", raw))
        assertEquals("The Eiffel Tower is 330 m tall.", Brain.tidy(raw))
        assertEquals("https://x.org/a.png", Brain.imageIn("{\"image\":\"https://x.org/a.png\"}", "hi"))
        assertNull(Brain.imageIn("{}", "no pictures here"))
        assertEquals(Reply.Flip, Brain.local("flip the screen"))
        assertNull(Brain.local("flip a coin for me please"))
        assertEquals(Reply.Cancel, Brain.local("never mind"))
        assertEquals(Reply.Cancel, Brain.local("Cancel."))
    }

    @Test fun cardsStayFiveToTenSeconds() {
        assertEquals(5L, CardPanel.secondsFor(Card("", "Yes.")))
        assertEquals(10L, CardPanel.secondsFor(Card("t", (1..80).joinToString(" ") { "word" })))
    }
}

class PresenceTest {
    @Test fun arrivesOnTwoStrongSightingsAndLeavesWhenQuiet() {
        val p = PresenceTracker()
        assertEquals(PresenceTracker.State.UNKNOWN, p.state)
        assertEquals(PresenceTracker.Change.NONE, p.seen(-65, 0))
        assertEquals(PresenceTracker.Change.ARRIVED, p.seen(-66, 1000))
        assertEquals(PresenceTracker.State.HERE, p.state)
        assertEquals(PresenceTracker.Change.NONE, p.tick(60_000))
        assertEquals(PresenceTracker.Change.LEFT, p.tick(1000 + PresenceTracker.GONE_MS + 1))
        assertEquals(PresenceTracker.State.AWAY, p.state)
        assertTrue(p.awayFor(400_000) > 300_000)
    }

    @Test fun aPassingPhoneAcrossTheRoomDoesNotCount() {
        val p = PresenceTracker()
        repeat(10) { assertEquals(PresenceTracker.Change.NONE, p.seen(-92, it * 1000L)) }
        assertEquals(PresenceTracker.State.AWAY, p.state)
    }

    @Test fun oneNoisyReadingDoesNotKickHimOut() {
        val p = PresenceTracker()
        p.seen(-60, 0); p.seen(-60, 1000)
        assertEquals(PresenceTracker.Change.NONE, p.seen(-99, 2000)) // smoothed, so one dip is ignored
        assertEquals(PresenceTracker.State.HERE, p.state)
    }
}

class VoiceTextTest {
    @Test fun cardTextIsCleanedForSpeaking() {
        assertEquals("It's 42 degrees and cloudy. High 45 degrees.", Voice.spoken("It's 42°F and cloudy.\nHigh 45°."))
        assertEquals("An F-18 Hornet.", Voice.spoken("**An F-18 Hornet.** https://x.com/a.jpg"))
    }

    @Test fun longAnswersSplitIntoSentences() {
        assertEquals(listOf("It's 3.5 miles.", "Want more?", "Okay"), Voice.sentences("It's 3.5 miles. Want more? Okay"))
    }
}

class OfficeSensesTest {
    private val now = LocalDateTime.of(2026, 12, 1, 12, 45)
    private fun hm(r: Reminder?) = java.time.Instant.ofEpochMilli(r!!.at).atZone(java.time.ZoneId.systemDefault()).toLocalTime().toString()

    @Test fun remindersUnderstandWorkTimes() {
        val r = Reminders.parse("Remind me at 2 to call Andrew", now)
        assertEquals("14:00", hm(r)); assertEquals("Call Andrew", r!!.what)
        assertEquals("14:30", hm(Reminders.parse("remind me to send the quote at 2:30 p.m.", now)))
        assertEquals("Send the quote", Reminders.parse("remind me to send the quote at 2:30 p.m.", now)!!.what)
        assertEquals("13:05", hm(Reminders.parse("remind me in 20 minutes to stretch", now)))
        assertEquals("13:45", hm(Reminders.parse("remind me in an hour about lunch", now)))
        assertEquals(0L, Reminders.parse("remind me to call mom", now)!!.at)
        assertNull(Reminders.parse("what time is it", now))
        val list = listOf(Reminder(5, "x"), Reminder(9, "y", true, 7))
        assertEquals(list, Reminders.load(Reminders.save(list)))
    }

    @Test fun reminderCommandsBeatTricks() {
        assertTrue(Brain.local("remind me at 3 to stretch", now) is Reply.Remind)
        assertTrue(Brain.local("done", now) is Reply.Done)
        assertTrue(Brain.local("snooze", now) is Reply.Snooze)
    }

    @Test fun aKnockIsATapAndAJostleIsAShake() {
        val m = MotionSense()
        var t = 0L
        repeat(50) { m.feed(9.81f, t); t += 20 }
        m.feed(12f, t); t += 20
        var got = MotionSense.Bump.NONE
        repeat(40) { val b = m.feed(9.81f, t); if (b != MotionSense.Bump.NONE) got = b; t += 20 }
        assertEquals(MotionSense.Bump.TAP, got)
        t += 1000; got = MotionSense.Bump.NONE
        repeat(40) { i -> val b = m.feed(if (i % 5 == 0) 16f else 9.81f, t); if (b != MotionSense.Bump.NONE) got = b; t += 20 }
        assertEquals(MotionSense.Bump.SHAKE, got)
    }

    @Test fun lightsOutAndBackOn() {
        val l = LightSense()
        var t = 0L
        repeat(300) { l.feed(40f, t); t += 1000 }
        repeat(30) { assertEquals(LightSense.Change.NONE, l.feed(2f, t)); t += 1000 }
        var c = LightSense.Change.NONE
        repeat(30) { l.feed(2f, t).let { if (it != LightSense.Change.NONE) c = it }; t += 1000 }
        assertEquals(LightSense.Change.DARK, c)
        c = LightSense.Change.NONE
        repeat(5) { l.feed(38f, t).let { if (it != LightSense.Change.NONE) c = it }; t += 1000 }
        assertEquals(LightSense.Change.LIGHT, c)
        val dim = LightSense() // a sensor that never sees real light stays out of it
        repeat(200) { assertEquals(LightSense.Change.NONE, dim.feed(1f, it * 1000L)) }
    }
}

class MomentsTest {
    @Test fun plannerSpacesThingsOutAndVaries() {
        val p = MomentPlanner(Random(7))
        assertFalse(p.due(0, "d1")) // first call just schedules, 12–25 min out
        assertTrue(p.nextAt in 12 * 60_000L..25 * 60_000L)
        assertTrue(p.due(p.nextAt, "d1"))
        var last: MomentKind? = null
        var checkins = 0
        repeat(MomentPlanner.DAILY_CAP) {
            val k = p.pick(canAsk = true)
            assertTrue(k != last); last = k
            if (k == MomentKind.CHECKIN) checkins++
            val before = p.nextAt
            p.did(k, before)
            assertTrue(p.nextAt - before in 20 * 60_000L..55 * 60_000L)
        }
        assertTrue(checkins <= 2)
        assertFalse(p.due(Long.MAX_VALUE / 2, "d1")) // capped for the day
        assertTrue(p.due(Long.MAX_VALUE / 2, "d2")) // a new day resets it
        repeat(30) { assertTrue(p.pick(canAsk = false) != MomentKind.CHECKIN) }
    }

    @Test fun drawingsAreParsedSafely() {
        val o = Moments.jsonIn("Sure! ```json\n{\"title\":\"I drew you a cat\",\"strokes\":[[[10,10],[20,20],[30,10]],[[40,40],[50,50],[60,40],[70,70],[80,60]],[[1,2]]]}\n```")!!
        val s = Moments.strokes(o.getJSONArray("strokes"))!!
        assertEquals(2, s.size) // the one-point stroke is dropped
        assertNull(Moments.strokes(org.json.JSONArray("[[[1,1],[2,2]]]")))
        assertNull(Moments.jsonIn("no json here"))
    }

    @Test fun remarksFitTheMoment() {
        val m = Moments.remark(130, java.time.DayOfWeek.TUESDAY, 10, 0.9f, null, null, Random(1))!!
        assertTrue(m.title.isNotBlank())
        val snow = (1..20).map { Moments.remark(5, java.time.DayOfWeek.TUESDAY, 10, 0.9f, "Light snow", "Overcast", Random(it))!! }
        assertTrue(snow.any { it.title == "Look outside" })
    }

    @Test fun momentCommands() {
        assertTrue(Brain.local("draw me something") == Reply.DoMoment(MomentKind.DRAWING))
        assertTrue(Brain.local("tell me a joke") == Reply.DoMoment(MomentKind.JOKE))
        assertTrue(Brain.local("surprise me") == Reply.DoMoment(null))
        assertTrue(Brain.local("shh") is Reply.Hush)
    }
}

class LifeTest {
    @Test fun diaryReadsNaturally() {
        val d = DayLog("2026-12-01", listOf("a fox", "a lighthouse"), jokes = 2, laughs = 1, longestSitMs = 3 * 3_600_000L)
        assertEquals("Today I drew a fox and a lighthouse, told you 2 jokes (you laughed at one), and watched you sit 3 hours straight. Same time tomorrow.",
            Diary.text(d, java.time.DayOfWeek.TUESDAY))
        assertEquals("Quiet one today. Have a good weekend.", Diary.text(DayLog(), java.time.DayOfWeek.FRIDAY))
        assertEquals(d, DayLog.parse(d.json()))
        val h = Diary.handoff(d.copy(hereMs = 6 * 3_600_000L, laughedAt = "Why did the PDU…", answer = "it asked \"How's the day going?\" and he said \"long\""))
        assertTrue(h.contains("6 hours") && h.contains("laughed") && h.contains("long"))
    }

    @Test fun curiosityCountsDaysAndResetsWeekly() {
        val mon = java.time.LocalDate.of(2026, 11, 30)
        val c = Curiosity(Curiosity.weekOf(mon), "deep-sea squid", 1, mon.toString())
        assertEquals(1, c.dayFor(mon))
        assertEquals(2, c.dayFor(mon.plusDays(1)))
        assertEquals(1, c.dayFor(mon.plusDays(7)))
        assertEquals(c, Curiosity.parse(c.json()))
    }

    @Test fun dressedForTheSeason() {
        assertTrue(Seasons.look(java.time.LocalDate.of(2026, 12, 25), false).hat)
        assertTrue(Seasons.look(java.time.LocalDate.of(2026, 12, 3), false).snow)
        assertFalse(Seasons.look(java.time.LocalDate.of(2026, 6, 3), false).snow)
        assertTrue(Seasons.look(java.time.LocalDate.of(2026, 6, 3), true).snow)
        assertTrue(Seasons.look(java.time.LocalDate.of(2026, 10, 31), false).eyeColor != null)
    }

    @Test fun sketchesRoundTripAndDreamsHaveSomething() {
        val art = listOf(floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f, 7f, 8f), floatArrayOf(10f, 10f, 20f, 20f, 30f, 30f, 40f, 40f))
        val back = Sketches.load(Sketches.save(listOf("a fox" to art)))
        assertEquals("a fox", back[0].first); assertEquals(2, back[0].second.size)
        assertEquals("a fox", Sketches.subject("I drew you a fox!"))
        assertTrue(Doodles.BUILT_IN.size >= 3)
    }
}

class StarkTest {
    private fun frames(d: SnapDetector, list: List<Pair<Double, Double>>, t0: Long): Pair<List<Int>, Long> {
        var t = t0; val out = mutableListOf<Int>()
        for ((e, hf) in list) { t += 10; d.feed(e, hf, t).let { if (it != 0) out += it } }
        return out to t
    }
    private val room = List(100) { 200.0 * 200 to 0.1 }
    private val snap = listOf(3000.0 * 3000 to 0.45, 600.0 * 600 to 0.3, 250.0 * 250 to 0.1)
    private val quiet = List(80) { 200.0 * 200 to 0.1 }

    @Test fun snapsAreCounted() {
        val d = SnapDetector()
        var (o, t) = frames(d, room, 0)
        assertTrue(o.isEmpty())
        val gap = List(25) { 200.0 * 200 to 0.1 }
        val one = frames(d, snap + quiet, t); assertEquals(listOf(1), one.first); t = one.second
        val two = frames(d, snap + gap + snap + quiet, t); assertEquals(listOf(2), two.first); t = two.second
        val three = frames(d, snap + gap + snap + gap + snap + quiet, t); assertEquals(listOf(3), three.first)
    }

    @Test fun talkingIsNotASnap() {
        val d = SnapDetector()
        val (_, t) = frames(d, room, 0)
        // Loud but dark and drawn out, like a voice.
        val voice = List(40) { 3000.0 * 3000 to 0.08 }
        assertTrue(frames(d, voice + quiet, t).first.isEmpty())
        // Loud and bright but long, like a crash that keeps ringing: no.
        val ring = List(15) { 3000.0 * 3000 to 0.5 }
        assertTrue(frames(d, ring + quiet, t + 2000).first.isEmpty())
    }

    @Test fun statusHeadlineAndCommand() {
        val ok = listOf(Sys("Hermes", "online", Sys.State.OK), Sys("Home", "up", Sys.State.OK))
        assertEquals("ALL SYSTEMS NOMINAL", Status.headline(ok))
        assertEquals("1 NEEDS ATTENTION", Status.headline(ok + Sys("Athena", "1 down", Sys.State.WARN)))
        assertTrue(Brain.local("status report") is Reply.Status)
        assertTrue(Brain.local("run diagnostics") is Reply.Status)
        val a = Status.athenaSys(Net.Res(200, """{"containers":[{"name":"hermes","status":"Up 3 days"},{"name":"piped-nginx","status":"Exited (1)"}],"updated":5}"""), true)
        assertEquals(Sys.State.WARN, a.state); assertTrue(a.detail.contains("1 down"))
    }
}

class ScreensaverTest {
    private fun ctx(t: java.time.LocalDateTime, wx: String? = null, down: Boolean = false, lively: Boolean = false) = SceneContext(t, wx, down, lively)

    @org.junit.Test fun neverRepeatsTheLastTwo() {
        val r = kotlin.random.Random(1)
        val recent = ArrayList<Scene>()
        repeat(200) {
            val s = ScenePicker.pick(ctx(java.time.LocalDateTime.of(2026, 12, 1, 14, 0)), recent, r)
            org.junit.Assert.assertFalse(s in recent.takeLast(2))
            recent += s
        }
        org.junit.Assert.assertTrue(recent.toSet().size == Scene.values().size)
    }

    @org.junit.Test fun weightsFollowTheMoment() {
        val dec = java.time.LocalDateTime.of(2026, 12, 3, 15, 30)
        val w = ScenePicker.weights(ctx(dec, "snow", down = true))
        org.junit.Assert.assertEquals(Scene.NETWORK, w.maxByOrNull { it.value }!!.key)
        org.junit.Assert.assertTrue(w.getValue(Scene.WEATHER) > w.getValue(Scene.GLOBE))
        org.junit.Assert.assertTrue(w.getValue(Scene.COUNTDOWN) > 2.0)
        val june = ScenePicker.weights(ctx(java.time.LocalDateTime.of(2026, 6, 3, 10, 0)))
        org.junit.Assert.assertTrue(june.getValue(Scene.SKY) < 1.0)
    }

    @org.junit.Test fun countdownTargets() {
        val t = Countdown.next(java.time.LocalDateTime.of(2026, 12, 1, 14, 0))
        org.junit.Assert.assertEquals("Christmas", t.name); org.junit.Assert.assertTrue(t.tree)
        org.junit.Assert.assertEquals("New Year", Countdown.next(java.time.LocalDateTime.of(2026, 12, 26, 9, 0)).name)
        val wk = Countdown.next(java.time.LocalDateTime.of(2026, 3, 4, 9, 0)) // a Wednesday
        org.junit.Assert.assertEquals(java.time.DayOfWeek.FRIDAY, wk.at.dayOfWeek)
        org.junit.Assert.assertEquals("2 days", Countdown.words(java.time.LocalDateTime.of(2026, 3, 4, 9, 0), wk.at))
    }

    @org.junit.Test fun astronomyIsRoughlyRight() {
        // Sunset in Edinboro, early December: about 4:50 pm.
        val ss = Sky.sunset(java.time.LocalDate.of(2026, 12, 1))
        org.junit.Assert.assertEquals(16, ss.hour)
        org.junit.Assert.assertTrue(ss.minute in 40..59)
        // Polaris sits at about our latitude, due north.
        val (alt, az) = Sky.altAz(2.530, 89.26, java.time.ZonedDateTime.of(2026, 12, 2, 1, 0, 0, 0, java.time.ZoneOffset.UTC))
        org.junit.Assert.assertEquals(41.9, alt, 1.5)
        org.junit.Assert.assertTrue(az < 3 || az > 357)
        // Full moon of 2026-11-24 ≈ 0.5.
        org.junit.Assert.assertEquals(0.5, Sky.moonPhase(java.time.ZonedDateTime.of(2026, 11, 24, 14, 0, 0, 0, java.time.ZoneOffset.UTC)), 0.04)
        org.junit.Assert.assertEquals(500.0, ScreensaverView.haversine(41.874, -80.131, 41.874, -74.1), 30.0)
    }
}
