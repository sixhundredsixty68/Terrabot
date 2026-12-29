package com.terrabot.bridge

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/**
 * Tests for the AI architect's parsing, validation and revision loop.
 * The scripted LlmClient below is a TEST DOUBLE: it replays fixed strings so the loop can be
 * checked without a network. The app itself only ever talks to the real configured provider.
 */
class ArchitectTest {

    private val cabinRows = listOf(
        "..RRRRRRRR..",
        ".RRRRRRRRRR.",
        "############",
        "#WWWWWWWWWW#",
        ".WGGWTWWGGW.",
        "DWGGWWWWGGWD",
        ".WWcWtWWWWW.",
        "############"
    )

    private fun json(rows: List<String>, width: Int = rows[0].length, height: Int = rows.size, name: String = "Test House") =
        JSONObject().put("name", name).put("description", "d").put("width", width).put("height", height)
            .put("rows", JSONArray(rows))
            .put("rooms", JSONArray().put(JSONObject().put("name", "Main").put("x", 1).put("y", 3)
                .put("width", minOf(width - 2, 10)).put("height", 4)))
            .toString()

    /** A shaft through the roof and ceiling at column 5 opens the room to the sky. */
    private fun leaky() = cabinRows.mapIndexed { r, row ->
        if (r <= 2) row.substring(0, 5) + "." + row.substring(6) else row }

    private fun design(rows: List<String>) = DesignParser.parse(json(rows))

    private fun errors(rows: List<String>, snap: WorldSnapshot? = null) = DesignValidator().validate(design(rows), snap).errors

    // ---- parsing -----------------------------------------------------------

    @Test fun parsesPlainJson() {
        val d = DesignParser.parse(json(cabinRows))
        assertEquals("Test House", d.name); assertEquals(12, d.width); assertEquals(8, d.height)
        assertEquals(cabinRows, d.rows); assertEquals(1, d.rooms.size); assertEquals("Main", d.rooms[0].name)
    }

    @Test fun parsesFencedJsonWithProse() {
        val raw = "Sure! Here is your house:\n```json\n${json(cabinRows)}\n```\nEnjoy."
        assertEquals(cabinRows, DesignParser.parse(raw).rows)
    }

    @Test fun acceptsWholeNumberDoubles() {
        val raw = json(cabinRows).replace("\"width\":12", "\"width\":12.0")
        assertEquals(12, DesignParser.parse(raw).width)
    }

    @Test fun roundTripsThroughJson() {
        val d = design(cabinRows)
        assertEquals(d, DesignParser.parse(DesignParser.toJson(d)))
    }

    private fun assertParseFails(raw: String) {
        try { DesignParser.parse(raw); fail("expected DesignParseException for: $raw") } catch (e: DesignParseException) { }
    }

    @Test fun rejectsInvalidResponses() {
        assertParseFails("I cannot help with that.")
        assertParseFails("{ not json ")
        assertParseFails("""{"name":"x","width":5,"height":5}""")                       // no rows
        assertParseFails("""{"name":"x","width":5,"height":1,"rows":[]}""")             // empty rows
        assertParseFails("""{"name":"x","width":5,"height":1,"rows":[12345]}""")        // non-string row
        assertParseFails("""{"name":"x","height":1,"rows":["#####"]}""")                // no width
        assertParseFails("""{"name":"x","width":"five","height":1,"rows":["#####"]}""") // width not a number
        assertParseFails("""{"name":"x","width":5.5,"height":1,"rows":["#####"]}""")    // fractional
        assertParseFails("""{"name":"x","width":5,"height":1,"rows":["#####"],"rooms":["oops"]}""")
    }

    // ---- validation: structure & housing ------------------------------------

    @Test fun builtInBlueprintsPassHousingRules() {
        for (bp in Blueprints.all) {
            val e = errors(bp.rows)
            assertTrue("${bp.name}: $e", e.isEmpty())
        }
    }

    @Test fun rejectsWrongRowLengthAndIllegalCharacters() {
        val rows = cabinRows.toMutableList().apply { this[3] = "#WWWWWWWWW#"; this[4] = ".WGGWTWWGGX." }
        val e = errors(rows)
        assertTrue(e.any { "row 3 has 11 characters" in it })
        assertTrue(e.any { "not in the legend" in it })
    }

    @Test fun rejectsTooLarge() {
        val big = List(16) { "#".repeat(24) }
        assertTrue(errors(big).any { "maximum is" in it })
    }

    @Test fun rejectsMissingFurnitureAndDoor() {
        val rows = cabinRows.map { it.replace('D', '#').replace('c', 'W').replace('t', 'W').replace('T', 'W') }
        val e = errors(rows)
        assertTrue(e.any { "no door" in it }); assertTrue(e.any { "no chair" in it })
        assertTrue(e.any { "no table" in it }); assertTrue(e.any { "no light" in it })
    }

    @Test fun rejectsLeakyRoom() {
        val rows = leaky()
        assertTrue(errors(rows).any { "not enclosed" in it })
    }

    @Test fun rejectsRoomWithoutBackgroundWall() {
        val rows = cabinRows.toMutableList().apply { this[3] = "#WWW...WWWW#" }
        assertTrue(errors(rows).any { "without background wall" in it })
    }

    @Test fun rejectsBadDoorFrame() {
        val rows = cabinRows.toMutableList().apply { this[3] = ".WWWWWWWWWW#" }  // no block 2 above the left door
        assertTrue(errors(rows).any { "door at row 5 col 0" in it })
    }

    @Test fun rejectsFloatingTable() {
        val rows = cabinRows.toMutableList().apply { this[7] = "#####...####" }  // no floor under the table
        assertTrue(errors(rows).any { "table at row 6" in it })
    }

    @Test fun relativePlanFollowsBuilderLayerOrder() {
        val ops = DesignValidator().relativeOperations(design(cabinRows))
        assertTrue(ops.first().startsWith("select slot 1 (Floor)"))
        assertEquals(Blueprints.layers(Blueprint("x", cabinRows)).sumOf { it.cells.size }, ops.count { it.startsWith("  place") })
    }

    // ---- validation: world + materials --------------------------------------

    private val w = 30; private val h = 16; private val ground = 12
    private fun world(edit: (MutableList<TileKind>) -> Unit = {}) =
        MutableList(w * h) { i -> if (i / w >= ground) TileKind.SOLID else TileKind.EMPTY }.also(edit)
    private fun plenty() = MaterialRole.values().associateWith { 999 }
    private fun snap(tiles: List<TileKind>, mats: Map<MaterialRole, Int>?) = WorldSnapshot(0, 0, w, h, tiles,
        mats?.let { ArchitectAgent.declaredHotbar(it) } ?: List(10) { HotbarSlot.Unknown })

    @Test fun validDesignGetsAWorldPlan() {
        val v = DesignValidator().validate(design(cabinRows), snap(world(), plenty()))
        assertTrue(v.errors.toString(), v.ok)
        assertTrue(v.worldChecked)
        assertTrue(v.plan is PlanResult.Ready)
    }

    @Test fun unknownTilesBlockTheDesign() {
        val tiles = world { t -> for (i in 0 until ground * w) t[i] = TileKind.UNKNOWN }
        val e = DesignValidator().validate(design(cabinRows), snap(tiles, plenty())).errors
        assertTrue(e.any { "NO_SUITABLE_SITE" in it })
    }

    @Test fun missingMaterialsBlockTheDesign() {
        val mats = plenty().toMutableMap().apply { this[MaterialRole.ROOF_BLOCK] = 3 }
        val e = DesignValidator().validate(design(cabinRows), snap(world(), mats)).errors
        assertTrue(e.any { "MISSING_MATERIALS" in it })
    }

    @Test fun undeclaredMaterialsBlockTheDesign() {
        val e = DesignValidator().validate(design(cabinRows), snap(world(), null)).errors
        assertTrue(e.any { "HOTBAR_UNREADABLE" in it })
    }

    @Test fun noWorldMeansNotWorldChecked() {
        val v = DesignValidator().validate(design(cabinRows), null)
        assertTrue(v.ok); assertFalse(v.worldChecked); assertNull(v.plan)
        assertTrue(v.warnings.any { "No world scan" in it })
    }

    // ---- agent loop ---------------------------------------------------------

    private class ScriptedLlm(private val replies: List<String>) : LlmClient {
        val seen = ArrayList<List<ChatMessage>>()
        override fun complete(messages: List<ChatMessage>): String {
            seen += messages.toList()
            return replies.getOrElse(seen.size - 1) { replies.last() }
        }
    }

    @Test fun agentRevisesAfterValidationErrors() {
        val llm = ScriptedLlm(listOf(json(leaky()), json(cabinRows)))
        val r = ArchitectAgent(llm).design("a small cabin", null, plenty())
        assertTrue(r.message, r.success)
        assertEquals(2, r.attempts.size)
        val revision = llm.seen[1].last()
        assertEquals("user", revision.role)
        assertTrue(revision.content.contains("not enclosed"))
        assertTrue(llm.seen[0][1].content.contains("a small cabin"))
    }

    @Test fun agentRevisesAfterUnparseableReply() {
        val llm = ScriptedLlm(listOf("Here you go, a lovely house!", json(cabinRows)))
        val r = ArchitectAgent(llm).design("house", null, null)
        assertTrue(r.success)
        assertNotNull(r.attempts[0].parseError)
        assertTrue(llm.seen[1].last().content.contains("could not be parsed"))
    }

    @Test fun agentGivesUpAfterMaxAttempts() {
        val r = ArchitectAgent(ScriptedLlm(listOf("nope")), maxAttempts = 3).design("house", null, null)
        assertFalse(r.success); assertEquals(3, r.attempts.size)
    }

    @Test fun agentReportsRequestFailure() {
        val failing = object : LlmClient { override fun complete(messages: List<ChatMessage>): String = throw IOException("HTTP 401: bad key") }
        val r = ArchitectAgent(failing).design("house", null, null)
        assertFalse(r.success); assertTrue(r.message.contains("401"))
    }

    @Test fun promptContainsScanAndMaterials() {
        val agent = ArchitectAgent(ScriptedLlm(listOf("x")))
        val tiles = world { it[0] = TileKind.UNKNOWN; it[1] = TileKind.LIQUID; it[2] = TileKind.WALL }
        val p = agent.userPrompt("tower", snap(tiles, plenty()), mapOf(MaterialRole.DOOR to 2))
        assertTrue(p.contains("?~w...")); assertTrue(p.contains("DOOR: 2")); assertTrue(p.contains("MAIN_BLOCK: 0"))
    }

    // ---- provider clients (fake transport, no network) ----------------------

    @Test fun openAiClientParsesReplyAndSendsKey() {
        var sentUrl = ""; var sentHeaders = emptyMap<String, String>()
        val http = HttpTransport { url, headers, _, _ ->
            sentUrl = url; sentHeaders = headers
            200 to """{"choices":[{"message":{"role":"assistant","content":"hello"}}]}"""
        }
        val c = OpenAiCompatibleClient(ProviderConfig(ProviderKind.OPENAI_COMPATIBLE, "https://example.test/v1/", "m"), "k123", http)
        assertEquals("hello", c.complete(listOf(ChatMessage("user", "hi"))))
        assertEquals("https://example.test/v1/chat/completions", sentUrl)
        assertEquals("Bearer k123", sentHeaders["Authorization"])
    }

    @Test fun clientSurfacesApiErrors() {
        val http = HttpTransport { _, _, _, _ -> 401 to """{"error":{"message":"Invalid API key"}}""" }
        val c = OpenAiCompatibleClient(ProviderConfig(ProviderKind.OPENAI_COMPATIBLE, "https://x.test/v1", "m"), "bad", http)
        try { c.complete(listOf(ChatMessage("user", "hi"))); fail() } catch (e: IOException) {
            assertTrue(e.message!!.contains("Invalid API key"))
        }
    }

    @Test fun openAiClientWaitsOnFreeTierRateLimit() {
        var calls = 0; val slept = ArrayList<Long>()
        val http = HttpTransport { _, _, _, _ ->
            calls++
            if (calls == 1) 402 to """{"error":{"code":"FREE_LIMIT","message":"Free limit reached. Retry after 29s"}}"""
            else 200 to """{"choices":[{"message":{"content":"done"}}]}"""
        }
        val c = OpenAiCompatibleClient(ProviderConfig(ProviderKind.OPENAI_COMPATIBLE, ProviderConfig.FREE_POLLINATIONS_BASE, "openai"),
            "", http, sleeper = { slept += it })
        assertEquals("done", c.complete(listOf(ChatMessage("user", "hi"))))
        assertEquals(2, calls); assertEquals(listOf(31_000L), slept)
    }

    @Test fun geminiClientParsesReply() {
        var body = ""
        val http = HttpTransport { _, _, b, _ ->
            body = b
            200 to """{"candidates":[{"content":{"parts":[{"text":"{\"a\":"},{"text":"1}"}]}}]}"""
        }
        val c = GeminiClient(ProviderConfig(ProviderKind.GEMINI, "", "gemini-test"), "k", http)
        assertEquals("{\"a\":1}", c.complete(listOf(ChatMessage("system", "sys"), ChatMessage("user", "hi"))))
        assertTrue(body.contains("systemInstruction"))
    }
}
