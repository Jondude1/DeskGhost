package com.jondude.deskghost

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchTest {

    // ───────── What Jon said ─────────

    @Test fun startsResearchFromPlainAsks() {
        assertEquals(Research.Ask.Start("quiet mechanical keyboards"),
            Research.classify("Atlas, research quiet mechanical keyboards", reportOpen = false, canRetry = false))
        assertEquals(Research.Ask.Start("Zigbee door locks"),
            Research.classify("Can you look into Zigbee door locks for me?", false, false))
        assertEquals(Research.Ask.Start("the best standing desks under 500 dollars"),
            Research.classify("do some research on the best standing desks under 500 dollars", false, false))
        assertEquals(Research.Ask.Start("solar chargers"), Research.classify("dig deeper into solar chargers", false, false))
    }

    @Test fun vagueOrUnrelatedIsNotResearch() {
        assertNull(Research.classify("research it", false, false))
        assertNull(Research.classify("what's the weather", false, false))
        assertNull(Research.classify("tell me a joke", false, false))
        assertNull(Research.classify("", false, false))
        // Retry only counts when something is waiting.
        assertNull(Research.classify("try again", false, canRetry = false))
        assertEquals(Research.Ask.Retry, Research.classify("Atlas, try again", false, canRetry = true))
    }

    @Test fun statusAndShow() {
        val s = Research.classify("is the keyboard research done?", false, false)
        assertTrue(s is Research.Ask.Status)
        assertEquals("keyboard", (s as Research.Ask.Status).about)
        assertTrue(Research.classify("how's the research going", false, false) is Research.Ask.Status)
        assertTrue(Research.classify("is my report on standing desks ready", false, false) is Research.Ask.Status)
        assertTrue(Research.classify("show me the report", false, false) is Research.Ask.Show)
        assertTrue(Research.classify("what did you find", false, false) is Research.Ask.Show)
    }

    @Test fun followUpsOnlyWhileAReportIsOpen() {
        val q = "what about the quietest one?"
        assertNull(Research.classify(q, reportOpen = false, canRetry = false))
        assertEquals(Research.Ask.FollowUp("what about the quietest one"), Research.classify(q, reportOpen = true, canRetry = false))
        assertTrue(Research.classify("update the report with prices in Canada", true, false) is Research.Ask.FollowUp)
        // Local things still go to the desk even with a report up.
        assertNull(Research.classify("what time is it", reportOpen = true, canRetry = false))
        assertNull(Research.classify("is it cold out", reportOpen = true, canRetry = false))
        // A brand-new ask is a new job, not a follow-up.
        assertTrue(Research.classify("research robot vacuums", reportOpen = true, canRetry = false) is Research.Ask.Start)
    }

    // ───────── Reading the hub ─────────

    @Test fun readsAWorkingJob() {
        val j = Research.parseJob(JSONObject("""{"job_id":"abc","state":"working","stage":"Reading","sources":7,"blocks":2,"report":null,"error":null}"""))!!
        assertEquals("abc", j.id)
        assertEquals(Research.State.WORKING, j.state)
        assertEquals("Reading", j.stage)
        assertEquals(7, j.sources)
        assertEquals(2, j.blocks)
        assertNull(j.report)
        assertEquals("", j.error)
        assertEquals(2, Research.stageIndex(j.stage))
    }

    @Test fun lenientAboutShapes() {
        val j = Research.parseJob(JSONObject("""{"id":"x1","status":"completed","sources":[{},{},{}],"blocks":"4","started":1765000000}"""), fallbackTopic = "desks")!!
        assertEquals(Research.State.DONE, j.state)
        assertEquals(3, j.sources)
        assertEquals(4, j.blocks)
        assertEquals("desks", j.topic)
        assertEquals(1_765_000_000_000L, j.startedAt)
        assertNull(Research.parseJob(JSONObject("""{"state":"working"}""")))
        assertEquals("fb", Research.parseJob(JSONObject("{}"), fallbackId = "fb")!!.id)
        // A report with no state means it's done.
        assertEquals(Research.State.DONE, Research.parseJob(JSONObject("""{"job_id":"r","report":{"title":"T","summary":"S."}}"""))!!.state)
        assertEquals(Research.State.FAILED, Research.parseJob(JSONObject("""{"job_id":"f","state":"failed","error":"search quota"}"""))!!.state)
    }

    @Test fun parsesJobLists() {
        assertEquals(2, Research.parseJobs("""[{"job_id":"a"},{"job_id":"b"}]""").size)
        assertEquals(1, Research.parseJobs("""{"jobs":[{"job_id":"a"}]}""").size)
        assertTrue(Research.parseJobs("not json").isEmpty())
    }

    @Test fun readsAFullReport() {
        val spec = JSONObject("""
          {"title":"Quiet keyboards","summary":"The **Keychron Q1** is the quietest. Two others are close.",
           "blocks":[
             {"type":"key_points","title":"Key points","args":{"items":["Lubed switches help","O-rings help less"]}},
             {"type":"chart","title":"Loudness","args":{"data":[{"label":"Q1","value":38},{"label":"K2","value":"44 dB"}],"unit":"dB"}},
             {"type":"image","title":"The Q1","args":{"url":"https://example.com/q1.jpg","caption":"Q1 in walnut"}},
             {"type":"mystery","title":"Notes","args":{"text":"Plain words survive."}},
             {"type":"sources","args":{"items":[{"title":"RTINGS","url":"https://www.rtings.com/k"},"https://example.com/a"]}}
           ],
           "sources":[{"title":"Dup","url":"https://www.rtings.com/k"},{"url":"https://other.org/x"}]}
        """.trimIndent())
        val r = Research.parseReport(spec)
        assertEquals("Quiet keyboards", r.title)
        assertEquals("The Keychron Q1 is the quietest. Two others are close.", r.summary)
        val kinds = r.blocks.map { it.kind }
        assertEquals(listOf(Research.Block.Kind.LIST, Research.Block.Kind.CHART, Research.Block.Kind.IMAGE,
            Research.Block.Kind.TEXT, Research.Block.Kind.SOURCES), kinds)
        assertEquals(listOf("Q1" to 38.0, "K2" to 44.0), r.blocks[1].bars)
        assertEquals("dB", r.blocks[1].unit)
        assertEquals("https://example.com/q1.jpg", r.blocks[2].imageUrl)
        assertEquals("Q1 in walnut", r.blocks[2].text)
        // Sources come last, once each.
        val src = r.blocks.last().sources
        assertEquals(listOf("https://www.rtings.com/k", "https://example.com/a", "https://other.org/x"), src.map { it.url })
        assertEquals("example.com", src[1].title)
        assertEquals("other.org", src[2].title)
        assertEquals(src, r.sources)
    }

    @Test fun badSpecsDegradeToText() {
        val fromString = Research.parseReport("## Findings\nSome **plain** words. And more.")
        assertEquals(1, fromString.blocks.size)
        assertEquals(Research.Block.Kind.TEXT, fromString.blocks[0].kind)
        assertTrue(fromString.blocks[0].text.contains("Some plain words."))

        val textOnly = Research.parseReport(JSONObject("""{"title":"T","text":"First one. Second one. Third one."}"""))
        assertEquals("First one. Second one.", textOnly.summary)
        assertEquals(Research.Block.Kind.TEXT, textOnly.blocks.single().kind)

        // A chart with no numbers falls back to its words; an image with no link and no words is dropped.
        val r = Research.parseReport(JSONObject("""{"title":"T","blocks":[{"type":"chart","args":{"text":"No data yet."}},{"type":"image","args":{}}]}"""))
        assertEquals(listOf(Research.Block.Kind.TEXT), r.blocks.map { it.kind })
        assertEquals("No data yet.", r.summary)
    }

    @Test fun plainStripsMarkdown() {
        assertEquals("see RTINGS for more", Research.plain("see [RTINGS](https://rtings.com) for **more**"))
        assertEquals("• one\n• two", Research.plain("- one\n* two"))
        assertEquals("example.com", Research.hostOf("www.example.com"))
        assertEquals("example.com", Research.hostOf("https://www.example.com/a/b"))
    }

    // ───────── Picking and saying ─────────

    private fun job(id: String, topic: String, state: Research.State = Research.State.WORKING) =
        Research.Job(id, topic, state, "Searching", 3, 1, null, "", startedAt = 1_000L)

    @Test fun picksByTopicElseNewest() {
        val jobs = listOf(job("n", "robot vacuums"), job("o", "quiet keyboards"))
        assertEquals("o", Research.pick(jobs, "keyboard")!!.id)
        assertEquals("n", Research.pick(jobs, "")!!.id)
        assertEquals("n", Research.pick(jobs, "zebras")!!.id)
        assertNull(Research.pick(emptyList(), "x"))
    }

    @Test fun linesAreShortAndPlain() {
        val w = job("a", "quiet keyboards")
        assertEquals("Not yet. On quiet keyboards it's searching, 3 sources read, 1 block built, 2 minutes in.",
            Research.statusLine(w, 1_000L + 2 * 60_000 + 5_000))
        assertEquals("Not yet. On quiet keyboards it's searching, 3 sources read, 1 block built.", Research.statusLine(w, 1_000L))
        val done = w.copy(state = Research.State.DONE, report = Research.Report("Quiet keyboards", "The Q1 wins. Others trail.", emptyList()))
        assertEquals("Yes, the report on quiet keyboards is ready.", Research.statusLine(done, 0))
        assertEquals("Your report on quiet keyboards is ready. The short version: The Q1 wins.", Research.doneLine(done))
        assertEquals("The research on quiet keyboards didn't finish: search quota.",
            Research.failedLine(w.copy(state = Research.State.FAILED, error = "search quota.")))
        assertEquals("The research on quiet keyboards was stopped.", Research.failedLine(w.copy(state = Research.State.CANCELLED)))
        assertEquals("1:05", Research.elapsed(65_000))
        val long = Research.shortTopic("the best quiet mechanical keyboards for an open office with lots of people around")
        assertTrue(long.length <= 61 && long.endsWith("…"))
    }

    @Test fun stagesLightInOrder() {
        assertEquals(0, Research.stageIndex("Planning"))
        assertEquals(1, Research.stageIndex("Searching"))
        assertEquals(2, Research.stageIndex("Reading"))
        assertEquals(3, Research.stageIndex("Building the report"))
        assertEquals(4, Research.stageIndex("anything", Research.State.DONE))
        assertEquals(-1, Research.stageIndex("pondering"))
    }

    @Test fun trackedJobsSurviveARestart() {
        val list = listOf(Research.Tracked("a", "keyboards", 5L, told = true, updateOf = "z"), Research.Tracked("b", "desks", 6L))
        val back = Research.loadTracked(Research.saveTracked(list))
        assertEquals(list, back)
        assertTrue(Research.loadTracked("garbage").isEmpty())
        assertEquals(12, Research.loadTracked(Research.saveTracked((1..20).map { Research.Tracked("$it", "t", it.toLong()) })).size)
        assertNotNull(back.firstOrNull { it.updateOf == "z" })
        assertFalse(back[1].told)
    }

    // ───────── The Nexus research service (lifeos_server.py, port 8766) ─────────

    /** A job view exactly as the service sends it from GET /research/{id} once it's done. */
    private val serviceView = JSONObject("""
      {"id":"r7","job_id":"r7","topic":"quiet keyboards","follow_up":"","base":"","title":"Quiet mechanical keyboards",
       "state":"done","stage":"Done","sources":9,"blocks":5,"summary":"The **Keychron Q1** is the quietest [1]. Two others are close [2, 3].",
       "error":"","note":"Research/Quiet mechanical keyboards.md","started":1765000000.25,"updated":1765000300.0,"finished":1765000300.0,
       "stages":["Planning","Searching","Reading","Building the report","Done"],
       "report":{"need":"quiet keyboards","title":"Quiet mechanical keyboards","kind":"research",
         "summary":"The **Keychron Q1** is the quietest [1]. Two others are close [2, 3].",
         "blocks":[
           {"type":"text","title":"Key points","text":"- Lubed switches help most [1]\n- O-rings help less [2]"},
           {"type":"text","title":"Why it's quiet","text":"Gasket mounts soak up the clack [3]."},
           {"type":"chart","title":"Loudness","kind":"bar","labels":["Q1","K2"],"values":[38.0,44.0],"unit":"dB"},
           {"type":"chart","title":"Price over time","kind":"line","labels":["2023","2024","2025"],"values":[199,179,169],"unit":"$"},
           {"type":"numbers","title":"By the numbers","items":[
             {"label":"Quietest","value":"38","unit":"dB","note":"typing test [1]"},
             {"label":"Price","value":"169","unit":"$","note":""},
             {"label":"Share","value":"12","unit":"%","note":""}]},
           {"type":"image","title":"The Q1","url":"https://example.com/q1.jpg","caption":"Q1 in walnut"},
           {"type":"sources","title":"Sources","items":[{"title":"RTINGS","url":"https://www.rtings.com/k"},{"title":"Keychron","url":"https://keychron.com/q1"}]}]}}
    """.trimIndent())

    @Test fun readsTheServiceJobView() {
        val j = Research.parseJob(serviceView)!!
        assertEquals("r7", j.id)
        assertEquals(Research.State.DONE, j.state)
        assertEquals("Quiet mechanical keyboards", j.title)
        assertEquals("Quiet mechanical keyboards", j.shown)
        assertEquals("", j.followUp)
        assertEquals(1_765_000_000_250L, j.startedAt)
        assertEquals(9, j.sources)
        val r = j.report!!
        assertEquals("Quiet mechanical keyboards", r.title)
        assertEquals(
            listOf(Research.Block.Kind.LIST, Research.Block.Kind.TEXT, Research.Block.Kind.CHART, Research.Block.Kind.CHART,
                Research.Block.Kind.FIGURES, Research.Block.Kind.IMAGE, Research.Block.Kind.SOURCES),
            r.blocks.map { it.kind })
        // Key points arrive as "- " lines in a text block and are drawn as a list, citations kept.
        assertEquals(listOf("Lubed switches help most [1]", "O-rings help less [2]"), r.blocks[0].items)
        assertEquals(listOf("Q1" to 38.0, "K2" to 44.0), r.blocks[2].bars)
        assertFalse(r.blocks[2].line)
        assertTrue(r.blocks[3].line)
        assertEquals("$", r.blocks[3].unit)
        assertEquals(listOf("38 dB", "$169", "12%"), r.blocks[4].figures.map { it.value })
        assertEquals("typing test [1]", r.blocks[4].figures[0].note)
        assertEquals(listOf("RTINGS", "Keychron"), r.blocks.last().sources.map { it.title })
    }

    @Test fun aFollowUpJobShowsWhatWasAsked() {
        val j = Research.parseJob(JSONObject("""{"id":"r8","topic":"quiet keyboards","follow_up":"what about wireless ones?","base":"r7","title":null,"state":"working","stage":"Searching","sources":2,"blocks":0,"started":1765001000}"""))!!
        assertEquals("what about wireless ones?", j.followUp)
        assertEquals("r7", j.base)
        assertEquals("", j.title)
        assertEquals("what about wireless ones?", j.shown)
        assertEquals(1, Research.stageIndex(j.stage))
        assertEquals(1, Research.parseJobs("""{"jobs":[{"id":"r8","topic":"t","state":"working"}]}""").size)
    }

    @Test fun citationsAreFoundAndStrippedForSpeech() {
        val s = "The Q1 is quietest [1]. Two others are close [2, 3] and cheap [4-6]."
        assertEquals("The Q1 is quietest. Two others are close and cheap.", Research.stripCites(s))
        assertEquals(listOf("1", "2,3", "4-6"), Research.cites(s).map { it.second })
        val first = Research.cites(s).first().first
        assertEquals(" [1]", s.substring(first.first, first.last + 1))
        assertTrue(Research.cites("No marks here, [x] or [].").isEmpty())
        val done = Research.doneLine(Research.parseJob(serviceView)!!)
        assertFalse(done.contains("["))
        assertTrue(done.contains("The Keychron Q1 is the quietest."))
    }

    @Test fun plainBulletsStayTextUnlessTheyAreAllBullets() {
        val mixed = Research.parseBlock(JSONObject("""{"type":"text","text":"Intro line.\n- one\n- two"}"""))!!
        assertEquals(Research.Block.Kind.TEXT, mixed.kind)
        val one = Research.parseBlock(JSONObject("""{"type":"text","text":"- only one"}"""))!!
        assertEquals(Research.Block.Kind.TEXT, one.kind)
        assertNull(Research.parseBlock(JSONObject("""{"type":"numbers","items":[{"note":"no label"}]}""")))
    }

    @Test fun stoppingResearch() {
        assertEquals(Research.Ask.Cancel(""), Research.classify("stop the research", reportOpen = false, canRetry = false))
        assertEquals(Research.Ask.Cancel("keyboard"), Research.classify("Atlas, cancel the keyboard research", reportOpen = false, canRetry = false))
        assertTrue(Research.classify("cancel the research on desks", reportOpen = true, canRetry = false) is Research.Ask.Cancel)
        assertNull(Research.classify("stop the music", reportOpen = false, canRetry = false))
    }

    @Test fun refusalsInPlainWords() {
        assertTrue(Research.refusedLine(403, "only your own devices on your tailnet can use this").contains("one of your devices"))
        assertTrue(Research.refusedLine(409, "That report hasn't finished yet.").contains("still being written"))
        assertTrue(Research.refusedLine(404, "That report isn't on Nexus any more.").contains("isn't on Nexus"))
        assertEquals("Nexus turned that down: What should I research?", Research.refusedLine(400, "What should I research?"))
        assertEquals("Nexus turned the research down (500).", Research.refusedLine(500, ""))
    }
}
