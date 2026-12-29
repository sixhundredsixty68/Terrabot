package com.terrabot.bridge

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/*
 * Mission 3: structured house designs produced by the AI architect, plus the
 * parser and the validator. Pure Kotlin + org.json, unit-tested on the JVM.
 *
 * A design is a character grid using the SAME legend as Blueprints.kt, so a valid
 * design converts straight into a Blueprint and reuses Blueprints.layers (build order)
 * and HousePlanner (site, support and material checks):
 *   '#' main block (walls, floors)   'R' roof block     'W' background wall
 *   'G' glass wall (window)           'D' door (middle of a 3-tall gap)
 *   'P' platform / stair step         'T' torch          'c' chair (bottom tile)
 *   't' table (bottom-middle tile)    '.' nothing
 */

data class DesignRoom(val name: String, val x: Int, val y: Int, val width: Int, val height: Int)

data class ArchitectDesign(
    val name: String,
    val description: String,
    val width: Int,
    val height: Int,
    /** Top row first, each exactly [width] characters. */
    val rows: List<String>,
    val rooms: List<DesignRoom>,
    val notes: String = ""
) {
    fun toBlueprint() = Blueprint(name, rows)
    fun at(r: Int, c: Int): Char = rows.getOrNull(r)?.getOrNull(c) ?: '.'
    fun count(ch: Char) = rows.sumOf { row -> row.count { it == ch } }
}

class DesignParseException(message: String) : Exception(message)

object DesignParser {
    val LEGEND = setOf('#', 'R', 'W', 'G', 'D', 'P', 'T', 'c', 't', '.')

    /** Accepts raw model output: plain JSON, or JSON inside ``` fences / surrounded by text. */
    fun parse(raw: String): ArchitectDesign {
        val json = extractJson(raw)
        val o = try { JSONObject(json) } catch (e: JSONException) {
            throw DesignParseException("Response is not valid JSON: ${e.message}")
        }
        val rowsArr = o.optJSONArray("rows") ?: throw DesignParseException("Missing \"rows\" array")
        val rows = (0 until rowsArr.length()).map {
            val v = rowsArr.opt(it)
            v as? String ?: throw DesignParseException("rows[$it] is not a string")
        }
        if (rows.isEmpty()) throw DesignParseException("\"rows\" is empty")
        val width = intField(o, "width")
        val height = intField(o, "height")
        val rooms = ArrayList<DesignRoom>()
        o.optJSONArray("rooms")?.let { arr ->
            for (i in 0 until arr.length()) {
                val r = arr.optJSONObject(i) ?: throw DesignParseException("rooms[$i] is not an object")
                rooms += DesignRoom(
                    r.optString("name", "Room ${i + 1}"),
                    intField(r, "x", "rooms[$i]"), intField(r, "y", "rooms[$i]"),
                    intField(r, "width", "rooms[$i]"), intField(r, "height", "rooms[$i]")
                )
            }
        }
        return ArchitectDesign(
            name = o.optString("name", "").ifBlank { "AI design" }.take(40),
            description = o.optString("description", "").take(400),
            width = width, height = height, rows = rows, rooms = rooms,
            notes = o.optString("notes", "").take(400)
        )
    }

    fun extractJson(raw: String): String {
        val text = raw.trim()
        val fence = Regex("```(?:json)?\\s*([\\s\\S]*?)```").find(text)
        val body = fence?.groupValues?.get(1)?.trim() ?: text
        val start = body.indexOf('{'); val end = body.lastIndexOf('}')
        if (start < 0 || end <= start) throw DesignParseException("No JSON object found in the response")
        return body.substring(start, end + 1)
    }

    private fun intField(o: JSONObject, key: String, where: String = "design"): Int {
        if (!o.has(key)) throw DesignParseException("$where: missing \"$key\"")
        val v = o.get(key)
        return when (v) {
            is Int -> v
            is Number -> { val d = v.toDouble(); if (d % 1.0 == 0.0 && kotlin.math.abs(d) < 10_000) d.toInt()
                else throw DesignParseException("$where: \"$key\" is not a whole number") }
            else -> throw DesignParseException("$where: \"$key\" is not a number")
        }
    }

    fun toJson(d: ArchitectDesign): String = JSONObject().apply {
        put("name", d.name); put("description", d.description)
        put("width", d.width); put("height", d.height)
        put("rows", JSONArray(d.rows))
        put("rooms", JSONArray(d.rooms.map {
            JSONObject().put("name", it.name).put("x", it.x).put("y", it.y).put("width", it.width).put("height", it.height)
        }))
        put("notes", d.notes)
    }.toString()
}

// ---------------------------------------------------------------------------
// Validation
// ---------------------------------------------------------------------------

data class DesignLimits(
    val maxWidth: Int = 20,
    val maxHeight: Int = 14,
    /** Terraria: a valid NPC room counts at least 60 tiles including its frame. */
    val minRoomTiles: Int = 60,
    val maxRoomTiles: Int = 750
)

data class DesignValidation(
    val errors: List<String>,
    val warnings: List<String>,
    /** Null when no world data was provided. */
    val plan: PlanResult?,
    val worldChecked: Boolean
) {
    val ok get() = errors.isEmpty()
}

/**
 * Checks a design in three stages:
 *  1. Structure: size, legend, row lengths, rooms inside the grid.
 *  2. Terraria housing rules on the grid: door/chair/table placement, an enclosed room
 *     around the chair with background walls everywhere, light, size 60..750 tiles.
 *  3. World + materials, by reusing HousePlanner (never treats UNKNOWN as empty).
 */
class DesignValidator(private val limits: DesignLimits = DesignLimits()) {

    private val solid = setOf('#', 'R')
    private val support = setOf('#', 'R', 'P')
    private val wallLike = setOf('W', 'G', 'T', 'c', 't')

    fun validate(d: ArchitectDesign, snapshot: WorldSnapshot?): DesignValidation {
        val errors = ArrayList<String>(); val warnings = ArrayList<String>()
        structure(d, errors)
        if (errors.isEmpty()) housing(d, errors, warnings)
        if (errors.isNotEmpty() || snapshot == null) {
            if (snapshot == null) warnings += "No world scan given: site, ground support and materials were not checked."
            return DesignValidation(errors, warnings, null, false)
        }
        val bp = d.toBlueprint()
        val result = HousePlanner(blueprints = listOf(bp)).plan(snapshot, bp.name)
        if (result is PlanResult.Refused) {
            result.refusals.forEach { errors += "WORLD/${it.reason}: ${it.detail}" }
        }
        return DesignValidation(errors, warnings, result, true)
    }

    private fun structure(d: ArchitectDesign, errors: MutableList<String>) {
        if (d.height != d.rows.size) errors += "height is ${d.height} but there are ${d.rows.size} rows"
        d.rows.forEachIndexed { i, r ->
            if (r.length != d.width) errors += "row $i has ${r.length} characters, expected width ${d.width}"
            val bad = r.filter { it !in DesignParser.LEGEND }.toSet()
            if (bad.isNotEmpty()) errors += "row $i uses characters not in the legend: ${bad.joinToString("")}"
        }
        if (d.width < 5 || d.height < 5) errors += "design is too small (${d.width}x${d.height}), minimum 5x5"
        if (d.width > limits.maxWidth || d.height > limits.maxHeight)
            errors += "design is ${d.width}x${d.height}, maximum is ${limits.maxWidth}x${limits.maxHeight} (player reach)"
        d.rooms.forEach { r ->
            if (r.width <= 0 || r.height <= 0 || r.x < 0 || r.y < 0 || r.x + r.width > d.width || r.y + r.height > d.height)
                errors += "room \"${r.name}\" (${r.x},${r.y},${r.width}x${r.height}) is outside the grid"
        }
        if (d.rows.none { row -> row.any { it != '.' } }) errors += "design is empty"
    }

    private fun housing(d: ArchitectDesign, errors: MutableList<String>, warnings: MutableList<String>) {
        val h = d.height; val w = d.width
        // Bottom row must be a floor that the planner can rest on the ground.
        if (d.rows[h - 1].none { it == '#' || it == 'R' }) errors += "bottom row ${h - 1} must contain floor blocks ('#')"

        // Door: 'D' marks the middle of a 3-tall gap with a solid block above and below.
        val doorCells = HashSet<Pair<Int, Int>>()
        var doors = 0
        for (r in 0 until h) for (c in 0 until w) if (d.at(r, c) == 'D') {
            doors++
            doorCells += (r - 1) to c; doorCells += r to c; doorCells += (r + 1) to c
            if (d.at(r - 1, c) != '.' || d.at(r + 1, c) != '.')
                errors += "door at row $r col $c: the cells directly above and below must be '.' (the door is 3 tiles tall)"
            if (d.at(r - 2, c) !in solid || d.at(r + 2, c) !in solid)
                errors += "door at row $r col $c needs a solid block ('#' or 'R') 2 rows above and 2 rows below"
        }
        if (doors == 0) errors += "no door ('D')"

        // Chair: 1x2, marker is the bottom tile, needs something to stand on.
        val chairs = cells(d, 'c')
        if (chairs.isEmpty()) errors += "no chair ('c')"
        chairs.forEach { (r, c) ->
            if (d.at(r - 1, c) !in wallLike) errors += "chair at row $r col $c: the tile above must be free background wall"
            if (d.at(r + 1, c) !in support) errors += "chair at row $r col $c must stand on '#', 'R' or 'P'"
        }
        // Table: 3x2, marker is bottom-middle.
        val tables = cells(d, 't')
        if (tables.isEmpty()) errors += "no table ('t')"
        tables.forEach { (r, c) ->
            for (dc in -1..1) {
                if (d.at(r, c + dc) !in wallLike || d.at(r - 1, c + dc) !in wallLike)
                    errors += "table at row $r col $c needs free background wall in its 3x2 area (cols ${c - 1}..${c + 1}, rows ${r - 1}..$r)"
                if (d.at(r + 1, c + dc) !in support)
                    errors += "table at row $r col $c must stand on 3 support tiles in row ${r + 1}"
            }
        }
        if (cells(d, 'T').isEmpty()) errors += "no light source ('T')"
        if (errors.isNotEmpty()) return

        // Enclosed room: flood fill from the first chair through non-blocking tiles.
        val blocking = { r: Int, c: Int -> d.at(r, c) in support || (r to c) in doorCells }
        val start = chairs.first()
        val region = HashSet<Pair<Int, Int>>()
        val stack = ArrayDeque<Pair<Int, Int>>().apply { add(start) }
        var leaks = false
        while (stack.isNotEmpty()) {
            val p = stack.removeLast()
            val (r, c) = p
            if (r < 0 || c < 0 || r >= h || c >= w) { leaks = true; continue }
            if (p in region || blocking(r, c)) continue
            region += p
            if (region.size > limits.maxRoomTiles) break
            stack.add((r - 1) to c); stack.add((r + 1) to c); stack.add(r to (c - 1)); stack.add(r to (c + 1))
        }
        if (leaks) { errors += "the room around the chair is not enclosed: open gap reaches the edge of the design"; return }
        val missingWall = region.filter { (r, c) -> d.at(r, c) !in wallLike }
        if (missingWall.isNotEmpty())
            errors += "room has ${missingWall.size} tile(s) without background wall, e.g. row ${missingWall.first().first} col ${missingWall.first().second}"
        val frame = HashSet<Pair<Int, Int>>()
        region.forEach { (r, c) -> for (dr in -1..1) for (dc in -1..1) {
            val q = (r + dr) to (c + dc); if (q !in region) frame += q } }
        val total = region.size + frame.size
        if (total < limits.minRoomTiles) errors += "room is $total tiles including its frame; Terraria needs at least ${limits.minRoomTiles}"
        if (total > limits.maxRoomTiles) errors += "room is larger than ${limits.maxRoomTiles} tiles"
        if (region.none { (r, c) -> d.at(r, c) == 'T' }) errors += "the torch is not inside the chair's room"
        if (region.none { (r, c) -> d.at(r, c) == 't' }) errors += "the table is not inside the chair's room"
        if (frame.none { it in doorCells } && region.none { (r, c) -> d.at(r - 1, c) == 'P' || d.at(r + 1, c) == 'P' })
            errors += "the chair's room has no door or platform entrance in its frame"
        if (d.count('R') == 0) warnings += "no roof blocks ('R')"
        if (d.count('G') == 0) warnings += "no windows ('G')"
    }

    private fun cells(d: ArchitectDesign, ch: Char) =
        (0 until d.height).flatMap { r -> (0 until d.width).filter { d.at(r, it) == ch }.map { r to it } }

    /** Tile-by-tile operations in design coordinates (row 0 = top), in builder layer order. */
    fun relativeOperations(d: ArchitectDesign): List<String> {
        val out = ArrayList<String>()
        for (layer in Blueprints.layers(d.toBlueprint())) {
            out += "select slot ${layer.slot} (${layer.name})"
            layer.cells.forEach { (r, c) -> out += "  place row $r col $c" }
        }
        return out
    }
}
