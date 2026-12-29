package com.terrabot.bridge

import android.graphics.Color

/**
 * Hotbar slot map (put these items in your hotbar):
 * 1 main block, 2 roof/accent block, 3 background wall, 4 glass wall,
 * 5 door, 6 torch, 7 chair, 8 table.
 *
 * Legend: '#' main block, 'R' roof block, 'W' wall, 'G' glass wall,
 * 'D' door (middle of the 3-tall gap), 'T' torch, 'c' chair (bottom tile),
 * 't' table (bottom-middle tile), 'P' platform / stair step (slot 9, used by AI designs), '.' empty.
 * Every design is a valid NPC house (walls, light, door, chair, table, 60+ tiles)
 * and fits inside the player's reach when standing in the middle of the floor.
 */
data class Blueprint(val name: String, val rows: List<String>) {
    val height get() = rows.size
    val width get() = rows.maxOf { it.length }
    fun at(r: Int, c: Int): Char = rows[r].getOrElse(c) { '.' }
}

data class Layer(val name: String, val slot: Int, val color: Int, val cells: List<Pair<Int, Int>>)

object Blueprints {
    val all = listOf(
        Blueprint("Gabled Cabin", listOf(
            "..RRRRRRRR..",
            ".RRRRRRRRRR.",
            "############",
            "#WWWWWWWWWW#",
            ".WGGWTWWGGW.",
            "DWGGWWWWGGWD",
            ".WWcWtWWWWW.",
            "############"
        )),
        Blueprint("Glass Villa", listOf(
            "RRRRRRRRRRRR",
            "#WWWWWWWWWW#",
            "#GGGWWWWGGG#",
            "#GGGWTWWGGG#",
            ".GGGWWWWGGG.",
            "DGGGWWWWGGGD",
            ".WWWWcWtWWW.",
            "RRRRRRRRRRRR"
        )),
        Blueprint("Castle Tower", listOf(
            "R.R.R.R.R",
            "RRRRRRRRR",
            "#WWWWWWW#",
            "#WGWWWGW#",
            ".WWWTWWW.",
            "DWWWWWWWD",
            ".WcWtWWW.",
            "#########"
        ))
    )

    /** Build order that keeps every tile supported. */
    fun layers(bp: Blueprint): List<Layer> {
        val h = bp.height
        fun collect(bottomUp: Boolean = true, pred: (Int, Int, Char) -> Boolean): List<Pair<Int, Int>> {
            val out = ArrayList<Pair<Int, Int>>()
            val rowsOrder = if (bottomUp) (h - 1 downTo 0) else (0 until h)
            for (r in rowsOrder) for (c in 0 until bp.width) if (pred(r, c, bp.at(r, c))) out += r to c
            return out
        }
        val wallLike = setOf('W', 'T', 'c', 't')
        return listOf(
            Layer("Floor", 1, Color.parseColor("#C08040"), collect { r, _, ch -> ch == '#' && r == h - 1 }),
            Layer("Back wall", 3, Color.parseColor("#7A5230"), collect { _, _, ch -> ch in wallLike }),
            Layer("Windows", 4, Color.parseColor("#7FD3F0"), collect { _, _, ch -> ch == 'G' }),
            Layer("Frame", 1, Color.parseColor("#C08040"), collect { r, _, ch -> ch == '#' && r != h - 1 }),
            Layer("Platforms / stairs", 9, Color.parseColor("#D7A86E"), collect { _, _, ch -> ch == 'P' }),
            Layer("Roof", 2, Color.parseColor("#B03A2E"), collect { _, _, ch -> ch == 'R' }),
            Layer("Door", 5, Color.parseColor("#E0B060"), collect { _, _, ch -> ch == 'D' }),
            Layer("Torch", 6, Color.parseColor("#FFD54F"), collect { _, _, ch -> ch == 'T' }),
            Layer("Chair", 7, Color.parseColor("#A1887F"), collect { _, _, ch -> ch == 'c' }),
            Layer("Table", 8, Color.parseColor("#8D6E63"), collect { _, _, ch -> ch == 't' })
        ).filter { it.cells.isNotEmpty() }
    }
}
