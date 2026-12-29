package com.terrabot.bridge

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/*
 * World Scanner (Mission 2).
 *
 * Turns ONE screenshot of Terraria into a grid of tile classifications and then
 * into the WorldSnapshot that HousePlanner reads.
 *
 * This file is pure Kotlin (no Android imports) so all of it is unit-tested on the JVM.
 *
 * Honest scope:
 *  - Classification is colour/texture heuristics on screen pixels. It does NOT know
 *    Terraria's tile IDs and cannot reliably tell every block, wall or liquid apart.
 *  - EMPTY is only reported for smooth, bright, sky-blue tiles (daytime surface sky).
 *    Underground backgrounds, caves and anything ambiguous stay UNKNOWN.
 *  - Coordinates are RELATIVE to the calibrated reference tile (0,0) in this one
 *    screenshot. They are not Terraria's absolute world coordinates, and they become
 *    invalid as soon as the camera moves.
 *  - Player position and hotbar contents are not detected yet, so they are reported
 *    as unknown (player = null, every hotbar slot Unknown).
 */

// ---------------------------------------------------------------------------
// Pixels
// ---------------------------------------------------------------------------

/** A screenshot as ARGB ints, row-major (same layout as Android's Bitmap.getPixels). */
class PixelImage(val width: Int, val height: Int, val argb: IntArray) {
    init { require(argb.size == width * height) { "Pixel count ${argb.size} != $width x $height" } }
    fun at(x: Int, y: Int): Int = argb[y * width + x]
}

/** A rectangle in screen pixels, [left, right) x [top, bottom). */
data class ScreenRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun intersects(o: ScreenRect) = left < o.right && o.left < right && top < o.bottom && o.top < bottom
}

// ---------------------------------------------------------------------------
// Grid calibration and coordinate conversion
// ---------------------------------------------------------------------------

/**
 * Maps screen pixels to tiles. Tile (0,0) is the tile whose CENTRE is at
 * (refCenterX, refCenterY). x grows right, y grows down, like Terraria.
 * The builder overlay's calibration (centre of the house's bottom-left tile + tile size)
 * is exactly this, so the scanner reuses it instead of asking for a second calibration.
 */
data class GridCalibration(val refCenterX: Float, val refCenterY: Float, val tilePx: Float) {

    val isValid: Boolean get() = tilePx in MIN_TILE_PX..MAX_TILE_PX &&
        refCenterX.isFinite() && refCenterY.isFinite()

    fun screenToTile(sx: Float, sy: Float): TilePos = TilePos(
        floor((sx - refCenterX) / tilePx + 0.5f).toInt(),
        floor((sy - refCenterY) / tilePx + 0.5f).toInt()
    )

    fun tileCenter(t: TilePos): Pair<Float, Float> =
        (refCenterX + t.x * tilePx) to (refCenterY + t.y * tilePx)

    fun tileRect(t: TilePos): ScreenRect {
        val (cx, cy) = tileCenter(t); val h = tilePx / 2f
        return ScreenRect(cx - h, cy - h, cx + h, cy + h)
    }

    fun shifted(dx: Float, dy: Float) = copy(refCenterX = refCenterX + dx, refCenterY = refCenterY + dy)

    companion object {
        const val MIN_TILE_PX = 6f
        const val MAX_TILE_PX = 256f

        /**
         * Calibrate from two taps on tile centres on the same row, [tilesApart] tiles apart
         * (the builder's calibration uses 5). The first tap becomes tile (0,0).
         */
        fun fromTaps(x0: Float, y0: Float, x1: Float, y1: Float, tilesApart: Int): CalibrationResult {
            if (tilesApart <= 0) return CalibrationResult.Error("tilesApart must be positive")
            val dx = x1 - x0; val dy = y1 - y0
            val tile = abs(dx) / tilesApart
            if (tile < MIN_TILE_PX || tile > MAX_TILE_PX)
                return CalibrationResult.Error("Tile size ${"%.1f".format(tile)} px is outside $MIN_TILE_PX..$MAX_TILE_PX px")
            if (abs(dy) > tile / 2f)
                return CalibrationResult.Error("The two taps are not on the same row (vertical gap ${"%.1f".format(abs(dy))} px)")
            if (abs(hypot(dx, dy) / tilesApart - tile) > tile * 0.1f)
                return CalibrationResult.Error("Taps are not level enough")
            return CalibrationResult.Ok(GridCalibration(x0, y0, tile))
        }
    }
}

sealed class CalibrationResult {
    data class Ok(val calibration: GridCalibration) : CalibrationResult()
    data class Error(val message: String) : CalibrationResult()
}

// ---------------------------------------------------------------------------
// Tile classification
// ---------------------------------------------------------------------------

enum class UnknownReason {
    /** Tile is cut by the screen edge. */
    PARTIAL,
    /** Covered by game UI (hotbar, joystick, buttons) according to the masks. */
    HIDDEN_BY_UI,
    /** Probably covered by the player sprite (camera keeps the player near the centre). */
    PLAYER_AREA,
    /** Too dark to see (unlit area). */
    DARK,
    /** The tile's quarters disagree: half-hidden, slope, or grid misaligned. */
    MIXED,
    /** A guess exists but its confidence is below the threshold. */
    LOW_CONFIDENCE,
    /** Nothing matched. */
    AMBIGUOUS
}

data class TileReading(
    val pos: TilePos,
    /** The classifier's best guess, kept for the preview even when it is not trusted. */
    val candidate: TileKind,
    val confidence: Double,
    /** What goes into the WorldSnapshot. UNKNOWN unless candidate is trusted. */
    val kind: TileKind,
    val reason: UnknownReason?
)

/** Pixel statistics of the inner part of one tile. */
data class TileStats(
    val meanR: Double, val meanG: Double, val meanB: Double,
    val lumMean: Double, val lumStd: Double,
    val quarterLumSpread: Double,
    val hue: Double, val sat: Double, val value: Double
)

/**
 * Conservative colour/texture rules. Every rule has a fixed confidence; the scanner
 * only trusts a candidate whose confidence is >= its threshold.
 * These rules have NOT been validated against real Terraria 1.4.4.9.6 screenshots yet.
 */
object TileClassifier {
    const val CONF_SKY = 0.80
    const val CONF_LAVA = 0.75
    const val CONF_SOLID = 0.65
    const val CONF_WATER = 0.50
    const val CONF_WALL = 0.45

    fun stats(img: PixelImage, rect: ScreenRect, inset: Float = 0.2f): TileStats? {
        val w = rect.right - rect.left; val h = rect.bottom - rect.top
        val l = max(0, (rect.left + w * inset).toInt()); val r = min(img.width, (rect.right - w * inset).toInt())
        val t = max(0, (rect.top + h * inset).toInt()); val b = min(img.height, (rect.bottom - h * inset).toInt())
        if (r - l < 2 || b - t < 2) return null
        var n = 0; var sr = 0.0; var sg = 0.0; var sb = 0.0; var sl = 0.0; var sl2 = 0.0
        val midX = (l + r) / 2; val midY = (t + b) / 2
        val qSum = DoubleArray(4); val qN = IntArray(4)
        for (y in t until b) for (x in l until r) {
            val p = img.at(x, y)
            val cr = (p shr 16) and 0xFF; val cg = (p shr 8) and 0xFF; val cb = p and 0xFF
            val lum = 0.299 * cr + 0.587 * cg + 0.114 * cb
            sr += cr; sg += cg; sb += cb; sl += lum; sl2 += lum * lum; n++
            val q = (if (x < midX) 0 else 1) + (if (y < midY) 0 else 2)
            qSum[q] += lum; qN[q]++
        }
        val mean = sl / n
        val std = sqrt(max(0.0, sl2 / n - mean * mean))
        val qMeans = (0 until 4).filter { qN[it] > 0 }.map { qSum[it] / qN[it] }
        val spread = (qMeans.maxOrNull() ?: 0.0) - (qMeans.minOrNull() ?: 0.0)
        val mr = sr / n; val mg = sg / n; val mb = sb / n
        val (hue, sat, v) = hsv(mr, mg, mb)
        return TileStats(mr, mg, mb, mean, std, spread, hue, sat, v)
    }

    /** Returns (candidate, confidence, reason-if-unknown). */
    fun classify(s: TileStats): Triple<TileKind, Double, UnknownReason?> {
        if (s.lumMean < 18) return Triple(TileKind.UNKNOWN, 0.0, UnknownReason.DARK)
        if (s.quarterLumSpread > 45) return Triple(TileKind.UNKNOWN, 0.0, UnknownReason.MIXED)
        val skyHue = s.hue in 185.0..235.0
        // Daytime sky: smooth, bright, moderately saturated blue.
        if (skyHue && s.sat in 0.20..0.85 && s.value > 0.55 && s.lumStd < 5)
            return Triple(TileKind.EMPTY, CONF_SKY, null)
        // Lava: bright saturated orange/red.
        if (s.hue <= 40.0 && s.sat > 0.6 && s.value > 0.75 && s.lumStd < 30)
            return Triple(TileKind.LIQUID, CONF_LAVA, null)
        // Water: darker saturated blue. Easily confused with sky or walls, so low confidence.
        if (s.hue in 190.0..245.0 && s.sat > 0.5 && s.value in 0.25..0.6 && s.lumStd < 12)
            return Triple(TileKind.LIQUID, CONF_WATER, null)
        // Textured and well lit: probably a foreground block.
        if (s.lumStd >= 14 && s.value > 0.35) return Triple(TileKind.SOLID, CONF_SOLID, null)
        // Textured but dim: background walls are drawn darker than blocks, but so is
        // a block in shadow. Low confidence on purpose.
        if (s.lumStd >= 8 && s.value in 0.12..0.35) return Triple(TileKind.WALL, CONF_WALL, null)
        return Triple(TileKind.UNKNOWN, 0.0, UnknownReason.AMBIGUOUS)
    }

    private fun hsv(r: Double, g: Double, b: Double): Triple<Double, Double, Double> {
        val rn = r / 255; val gn = g / 255; val bn = b / 255
        val mx = maxOf(rn, gn, bn); val mn = minOf(rn, gn, bn); val d = mx - mn
        val h = when {
            d == 0.0 -> 0.0
            mx == rn -> 60 * (((gn - bn) / d).mod(6.0))
            mx == gn -> 60 * ((bn - rn) / d + 2)
            else -> 60 * ((rn - gn) / d + 4)
        }
        return Triple(h, if (mx == 0.0) 0.0 else d / mx, mx)
    }
}

// ---------------------------------------------------------------------------
// Scanner
// ---------------------------------------------------------------------------

data class ScanResult(
    val calibration: GridCalibration,
    val imageWidth: Int,
    val imageHeight: Int,
    val originX: Int,
    val originY: Int,
    val width: Int,
    val height: Int,
    /** Row-major, size width*height. Empty when the scan could not run. */
    val readings: List<TileReading>,
    val complete: Boolean,
    val issues: List<String>,
    val masks: List<ScreenRect>
) {
    fun reading(x: Int, y: Int): TileReading? {
        val i = (y - originY) * width + (x - originX)
        return if (x in originX until originX + width && y in originY until originY + height) readings.getOrNull(i) else null
    }

    fun count(kind: TileKind) = readings.count { it.kind == kind }

    /**
     * The WorldSnapshot for HousePlanner. Player and hotbar are not detected yet, so the
     * player is null and every hotbar slot is Unknown: the planner will refuse to build
     * (HOTBAR_UNREADABLE) instead of guessing.
     */
    fun toSnapshot(hotbar: List<HotbarSlot> = List(HousePlanner.HOTBAR_SIZE) { HotbarSlot.Unknown }): WorldSnapshot = WorldSnapshot(
        originX = originX, originY = originY, width = width, height = height,
        tiles = readings.map { it.kind },
        hotbar = hotbar,
        player = null,
        complete = complete && readings.size == width * height && readings.isNotEmpty()
    )
}

/**
 * @param minConfidence a candidate below this is stored as UNKNOWN (LOW_CONFIDENCE).
 * @param maskFractions screen regions covered by Terraria mobile's UI, as fractions of the
 *        screen (left, top, right, bottom). Defaults are rough guesses for the default
 *        landscape layout and should be adjusted once checked against real screenshots.
 * @param playerAreaTiles width/height in tiles of the area at the screen centre treated as
 *        possibly covered by the player (null = don't mask).
 */
class WorldScanner(
    private val minConfidence: Double = 0.6,
    private val maskFractions: List<ScreenRect> = DEFAULT_UI_MASKS,
    private val playerAreaTiles: Pair<Int, Int>? = 3 to 4
) {
    fun uiMasks(w: Int, h: Int): List<ScreenRect> =
        maskFractions.map { ScreenRect(it.left * w, it.top * h, it.right * w, it.bottom * h) }

    fun playerMask(w: Int, h: Int, cal: GridCalibration): ScreenRect? = playerAreaTiles?.let { (tw, th) ->
        val cx = w / 2f; val cy = h / 2f
        ScreenRect(cx - tw * cal.tilePx / 2f, cy - th * cal.tilePx / 2f, cx + tw * cal.tilePx / 2f, cy + th * cal.tilePx / 2f)
    }

    fun scan(img: PixelImage?, cal: GridCalibration): ScanResult {
        val issues = ArrayList<String>()
        if (img == null || img.width <= 0 || img.height <= 0) {
            issues += "No screenshot."
            return ScanResult(cal, 0, 0, 0, 0, 0, 0, emptyList(), false, issues, emptyList())
        }
        if (!cal.isValid) {
            issues += "Calibration invalid (tile ${cal.tilePx} px)."
            return ScanResult(cal, img.width, img.height, 0, 0, 0, 0, emptyList(), false, issues, emptyList())
        }
        // Every tile that is at least partly on screen (edge tiles are marked PARTIAL).
        val topLeft = cal.screenToTile(0f, 0f)
        val bottomRight = cal.screenToTile(img.width - 0.01f, img.height - 0.01f)
        val x0 = topLeft.x; val y0 = topLeft.y
        val w = bottomRight.x - x0 + 1; val h = bottomRight.y - y0 + 1
        val ui = uiMasks(img.width, img.height)
        val player = playerMask(img.width, img.height, cal)
        val masks = ui + listOfNotNull(player)
        val out = ArrayList<TileReading>(w * h)
        for (ty in y0 until y0 + h) for (tx in x0 until x0 + w) {
            val pos = TilePos(tx, ty)
            val r = cal.tileRect(pos)
            val fullyOnScreen = r.left >= 0f && r.top >= 0f && r.right <= img.width && r.bottom <= img.height
            out += when {
                !fullyOnScreen -> unknown(pos, UnknownReason.PARTIAL)
                ui.any { it.intersects(r) } -> unknown(pos, UnknownReason.HIDDEN_BY_UI)
                player != null && player.intersects(r) -> unknown(pos, UnknownReason.PLAYER_AREA)
                else -> classify(img, pos, r)
            }
        }
        val full = out.count { it.reason != UnknownReason.PARTIAL }
        var complete = true
        if (full == 0) { complete = false; issues += "No tile is fully on screen." }
        issues += "Player position not detected (not implemented)."
        issues += "Hotbar not read (not implemented); planner will refuse on materials."
        return ScanResult(cal, img.width, img.height, x0, y0, w, h, out, complete, issues, masks)
    }

    private fun unknown(p: TilePos, reason: UnknownReason) = TileReading(p, TileKind.UNKNOWN, 0.0, TileKind.UNKNOWN, reason)

    private fun classify(img: PixelImage, p: TilePos, r: ScreenRect): TileReading {
        val s = TileClassifier.stats(img, r) ?: return unknown(p, UnknownReason.AMBIGUOUS)
        val (cand, conf, reason) = TileClassifier.classify(s)
        return when {
            cand == TileKind.UNKNOWN -> TileReading(p, cand, conf, TileKind.UNKNOWN, reason ?: UnknownReason.AMBIGUOUS)
            conf < minConfidence -> TileReading(p, cand, conf, TileKind.UNKNOWN, UnknownReason.LOW_CONFIDENCE)
            else -> TileReading(p, cand, conf, cand, null)
        }
    }

    companion object {
        /** Rough guesses for Terraria mobile's default landscape HUD, as screen fractions. */
        val DEFAULT_UI_MASKS = listOf(
            ScreenRect(0.00f, 0.00f, 0.60f, 0.16f), // hotbar + buffs (top-left)
            ScreenRect(0.80f, 0.00f, 1.00f, 0.30f), // minimap / health / mana (top-right)
            ScreenRect(0.00f, 0.55f, 0.30f, 1.00f), // movement joystick (bottom-left)
            ScreenRect(0.70f, 0.50f, 1.00f, 1.00f)  // action buttons (bottom-right)
        )
    }
}
