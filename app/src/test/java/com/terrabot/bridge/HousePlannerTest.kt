package com.terrabot.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Unit tests with hand-made test fixtures. These synthetic snapshots exist only
 * to exercise the planner's rules; they are not used anywhere in the app.
 */
class HousePlannerTest {

    private val w = 30
    private val h = 16
    private val groundY = 12 // rows >= groundY are solid ground

    private fun flatWorld(edit: (MutableList<TileKind>) -> Unit = {}): MutableList<TileKind> {
        val t = MutableList(w * h) { i -> if (i / w >= groundY) TileKind.SOLID else TileKind.EMPTY }
        edit(t); return t
    }

    private fun fullHotbar(count: Int = 999) = MaterialRole.values().map { HotbarSlot.Material(it, count) } +
        listOf(HotbarSlot.Other("Pickaxe"), HotbarSlot.Empty)

    private fun snap(tiles: List<TileKind>, hotbar: List<HotbarSlot> = fullHotbar(), complete: Boolean = true) =
        WorldSnapshot(0, 0, w, h, tiles, hotbar, player = TilePos(15, groundY - 1), complete = complete)

    private fun ready(r: PlanResult): HousePlan = when (r) {
        is PlanResult.Ready -> r.plan
        is PlanResult.Refused -> { fail("Expected a plan, got ${r.refusals}"); throw IllegalStateException() }
    }

    private fun reasons(r: PlanResult): Set<RefusalReason> = when (r) {
        is PlanResult.Ready -> { fail("Expected a refusal"); emptySet() }
        is PlanResult.Refused -> r.refusals.map { it.reason }.toSet()
    }

    @Test fun plansOnFlatGround() {
        val plan = ready(HousePlanner().plan(snap(flatWorld())))
        assertEquals(groundY - 1, plan.anchor.y)
        val places = plan.operations.filterIsInstance<BuildOperation.Place>()
        assertEquals(plan.materials.values.sum(), places.size)
        // Every placement is on a tile the snapshot said was EMPTY.
        val s = snap(flatWorld())
        assertTrue(places.all { s.tile(it.x, it.y) == TileKind.EMPTY })
        // First layer is the floor, using the slot that actually holds the main block.
        val first = plan.operations.first() as BuildOperation.SelectSlot
        assertEquals(MaterialRole.MAIN_BLOCK, first.role)
    }

    @Test fun refusesIncompleteSnapshot() {
        assertEquals(setOf(RefusalReason.SNAPSHOT_INCOMPLETE),
            reasons(HousePlanner().plan(snap(flatWorld(), complete = false))))
    }

    @Test fun refusesMalformedSnapshot() {
        val bad = WorldSnapshot(0, 0, w, h, listOf(TileKind.EMPTY), fullHotbar())
        assertEquals(setOf(RefusalReason.SNAPSHOT_MALFORMED), reasons(HousePlanner().plan(bad)))
    }

    @Test fun unknownTilesAreNeverEmpty() {
        val allUnknownAir = flatWorld { t -> for (i in 0 until groundY * w) t[i] = TileKind.UNKNOWN }
        assertTrue(RefusalReason.NO_SUITABLE_SITE in reasons(HousePlanner().plan(snap(allUnknownAir))))
    }

    @Test fun neverOverwritesWallsOrBlocks() {
        val built = flatWorld { t -> for (y in 0 until groundY) for (x in 0 until w)
            if (x % 6 == 0) t[y * w + x] = if (y % 2 == 0) TileKind.WALL else TileKind.SOLID }
        assertTrue(RefusalReason.NO_SUITABLE_SITE in reasons(HousePlanner().plan(snap(built))))
    }

    @Test fun refusesWithoutGroundSupport() {
        val noGround = MutableList(w * h) { TileKind.EMPTY }
        assertTrue(RefusalReason.NO_SUITABLE_SITE in reasons(HousePlanner().plan(snap(noGround))))
    }

    @Test fun refusesWhenMaterialsMissing() {
        val hotbar = fullHotbar().toMutableList().apply { this[4] = HotbarSlot.Empty } // no door
        assertTrue(RefusalReason.MISSING_MATERIALS in reasons(HousePlanner().plan(snap(flatWorld(), hotbar))))
    }

    @Test fun refusesWhenHotbarUnreadable() {
        val hotbar = fullHotbar().toMutableList().apply { this[4] = HotbarSlot.Unknown }
        assertTrue(RefusalReason.HOTBAR_UNREADABLE in reasons(HousePlanner().plan(snap(flatWorld(), hotbar))))
    }

    @Test fun usesRealSlotWhenItemsAreRearranged() {
        val hotbar = fullHotbar().toMutableList()
        val tmp = hotbar[0]; hotbar[0] = hotbar[9]; hotbar[9] = tmp   // main block now in slot 10
        val plan = ready(HousePlanner().plan(snap(flatWorld(), hotbar)))
        assertEquals(10, plan.slotFor[MaterialRole.MAIN_BLOCK])
    }

    @Test fun preferredBlueprintIsHonoured() {
        val plan = ready(HousePlanner().plan(snap(flatWorld()), "Castle Tower"))
        assertEquals("Castle Tower", plan.blueprint.name)
        assertEquals(setOf(RefusalReason.UNKNOWN_BLUEPRINT),
            reasons(HousePlanner().plan(snap(flatWorld()), "No Such House")))
    }

    @Test fun materialCountsMatchBlueprintLayers() {
        val planner = HousePlanner()
        for (bp in Blueprints.all) {
            val total = Blueprints.layers(bp).sumOf { it.cells.size }
            assertEquals(total, planner.requiredMaterials(bp).values.sum())
        }
    }
}
