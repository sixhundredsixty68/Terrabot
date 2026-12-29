package com.terrabot.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests use small hand-drawn pixel images as fixtures. They check the scanner's
 * geometry and safety rules; they say nothing about accuracy on real Terraria
 * screenshots, which has not been measured yet.
 */
class WorldScannerTest {

    private val sky = rgb(110, 170, 240)

    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    /** Image where each pixel's colour comes from [paint]. */
    private fun image(w: Int, h: Int, paint: (Int, Int) -> Int) =
        PixelImage(w, h, IntArray(w * h) { i -> paint(i % w, i / w) })

    /** Brown checker texture: high luminance variance, well lit. */
    private fun dirt(x: Int, y: Int) = if ((x / 2 + y / 2) % 2 == 0) rgb(200, 140, 80) else rgb(120, 70, 30)

    private val noMasks = WorldScanner(maskFractions = emptyList(), playerAreaTiles = null)

    // ---- coordinates ------------------------------------------------------

    @Test fun screenToTileAndBack() {
        val cal = GridCalibration(100f, 200f, 16f)
        assertEquals(TilePos(0, 0), cal.screenToTile(100f, 200f))
        assertEquals(TilePos(0, 0), cal.screenToTile(107.9f, 192.1f))   // still inside tile (0,0)
        assertEquals(TilePos(1, 0), cal.screenToTile(108.1f, 200f))     // crossed the right edge
        assertEquals(TilePos(-1, -1), cal.screenToTile(91f, 191f))
        assertEquals(TilePos(3, 2), cal.screenToTile(148f, 232f))
        assertEquals(148f to 232f, cal.tileCenter(TilePos(3, 2)))
        assertEquals(ScreenRect(140f, 224f, 156f, 240f), cal.tileRect(TilePos(3, 2)))
        // Round trip for a range of tiles.
        for (x in -5..5) for (y in -5..5) {
            val (cx, cy) = cal.tileCenter(TilePos(x, y))
            assertEquals(TilePos(x, y), cal.screenToTile(cx, cy))
        }
    }

    // ---- calibration ------------------------------------------------------

    @Test fun calibrationFromTwoTaps() {
        val r = GridCalibration.fromTaps(300f, 500f, 380f, 501f, 5)
        assertTrue(r is CalibrationResult.Ok)
        val cal = (r as CalibrationResult.Ok).calibration
        assertEquals(16f, cal.tilePx, 0.001f)
        assertEquals(TilePos(0, 0), cal.screenToTile(300f, 500f))
        assertEquals(TilePos(5, 0), cal.screenToTile(380f, 501f))
    }

    @Test fun calibrationRejectsBadInput() {
        assertTrue(GridCalibration.fromTaps(0f, 0f, 80f, 0f, 0) is CalibrationResult.Error)     // zero distance in tiles
        assertTrue(GridCalibration.fromTaps(0f, 0f, 10f, 0f, 5) is CalibrationResult.Error)     // 2 px tiles: too small
        assertTrue(GridCalibration.fromTaps(0f, 0f, 80f, 40f, 5) is CalibrationResult.Error)    // not on one row
        assertFalse(GridCalibration(0f, 0f, 2f).isValid)
        assertTrue(GridCalibration(0f, 0f, 16f).isValid)
    }

    // ---- unknown & partially visible --------------------------------------

    @Test fun partialEdgeTilesAreUnknown() {
        // 70x50 px, 16 px tiles, tile (0,0) centred at (8,8): column 4 and row 3 are cut by the edge.
        val r = noMasks.scan(image(70, 50) { _, _ -> sky }, GridCalibration(8f, 8f, 16f))
        assertEquals(5, r.width); assertEquals(4, r.height)
        assertEquals(UnknownReason.PARTIAL, r.reading(4, 0)!!.reason)
        assertEquals(UnknownReason.PARTIAL, r.reading(0, 3)!!.reason)
        assertEquals(TileKind.UNKNOWN, r.reading(4, 0)!!.kind)
        assertEquals(TileKind.EMPTY, r.reading(1, 1)!!.kind)
    }

    @Test fun darkTilesAreUnknownNotEmpty() {
        val r = noMasks.scan(image(64, 64) { _, _ -> rgb(5, 5, 8) }, GridCalibration(8f, 8f, 16f))
        assertTrue(r.readings.all { it.kind == TileKind.UNKNOWN && it.reason == UnknownReason.DARK })
    }

    @Test fun halfSkyHalfBlockIsMixedUnknown() {
        // Tile (1,1) spans x 16..32; left half sky, right half bright block.
        val img = image(64, 64) { x, _ -> if (x < 24) sky else rgb(250, 240, 220) }
        val t = noMasks.scan(img, GridCalibration(8f, 8f, 16f)).reading(1, 1)!!
        assertEquals(TileKind.UNKNOWN, t.kind)
        assertEquals(UnknownReason.MIXED, t.reason)
    }

    @Test fun lowConfidenceGuessStaysUnknown() {
        // Dim texture looks like a background wall, but WALL confidence is below the threshold.
        val img = image(64, 64) { x, y -> if ((x / 2 + y / 2) % 2 == 0) rgb(70, 50, 60) else rgb(40, 28, 34) }
        val t = noMasks.scan(img, GridCalibration(8f, 8f, 16f)).reading(1, 1)!!
        assertEquals(TileKind.WALL, t.candidate)
        assertEquals(TileKind.UNKNOWN, t.kind)
        assertEquals(UnknownReason.LOW_CONFIDENCE, t.reason)
    }

    @Test fun uiMaskAndPlayerAreaAreUnknown() {
        val scanner = WorldScanner(maskFractions = listOf(ScreenRect(0f, 0f, 0.5f, 0.25f)), playerAreaTiles = 1 to 1)
        val r = scanner.scan(image(128, 128) { _, _ -> sky }, GridCalibration(8f, 8f, 16f))
        assertEquals(UnknownReason.HIDDEN_BY_UI, r.reading(0, 0)!!.reason)
        // Screen centre (64,64) is the corner of tiles (3,3)/(4,4); a 1x1 player box touches them.
        assertEquals(UnknownReason.PLAYER_AREA, r.reading(3, 3)!!.reason)
        assertEquals(TileKind.EMPTY, r.reading(6, 1)!!.kind)
    }

    @Test fun classifiesSkyAndTexturedBlock() {
        val img = image(64, 64) { x, y -> if (y >= 32) dirt(x, y) else sky }
        val r = noMasks.scan(img, GridCalibration(8f, 8f, 16f))
        assertEquals(TileKind.EMPTY, r.reading(1, 0)!!.kind)
        assertEquals(TileKind.SOLID, r.reading(1, 2)!!.kind)
    }

    // ---- incomplete scans --------------------------------------------------

    @Test fun missingScreenshotIsIncomplete() {
        val r = noMasks.scan(null, GridCalibration(8f, 8f, 16f))
        assertFalse(r.complete)
        assertFalse(r.toSnapshot().complete)
    }

    @Test fun invalidCalibrationIsIncomplete() {
        val r = noMasks.scan(image(64, 64) { _, _ -> sky }, GridCalibration(8f, 8f, 1f))
        assertFalse(r.complete)
        assertTrue(r.readings.isEmpty())
    }

    @Test fun tilesBiggerThanScreenIsIncomplete() {
        val r = noMasks.scan(image(20, 20) { _, _ -> sky }, GridCalibration(10f, 10f, 40f))
        assertFalse(r.complete)
        assertTrue(r.readings.all { it.reason == UnknownReason.PARTIAL })
    }

    // ---- WorldSnapshot creation -------------------------------------------

    @Test fun snapshotMatchesScan() {
        val img = image(64, 64) { x, y -> if (y >= 32) dirt(x, y) else sky }
        val r = noMasks.scan(img, GridCalibration(24f, 24f, 16f))   // tile (0,0) centred at (24,24)
        val snap = r.toSnapshot()
        assertEquals(-1, snap.originX); assertEquals(-1, snap.originY)
        assertEquals(4, snap.width); assertEquals(4, snap.height)
        assertTrue(snap.isWellFormed)
        assertTrue(snap.complete)
        assertNull(snap.player)
        assertEquals(HousePlanner.HOTBAR_SIZE, snap.hotbar.size)
        assertTrue(snap.hotbar.all { it == HotbarSlot.Unknown })
        for (y in -1..2) for (x in -1..2) assertEquals(r.reading(x, y)!!.kind, snap.tile(x, y))
        assertEquals(TileKind.UNKNOWN, snap.tile(10, 10)) // outside the scan
    }

    @Test fun plannerRefusesScanBecauseHotbarIsUnread() {
        val img = image(64, 64) { x, y -> if (y >= 32) dirt(x, y) else sky }
        val res = HousePlanner().plan(noMasks.scan(img, GridCalibration(8f, 8f, 16f)).toSnapshot())
        assertTrue(res is PlanResult.Refused)
        assertTrue((res as PlanResult.Refused).refusals.any { it.reason == RefusalReason.HOTBAR_UNREADABLE })
    }
}
