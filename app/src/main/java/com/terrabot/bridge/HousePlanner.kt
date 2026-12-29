package com.terrabot.bridge

/*
 * House Planner Core (Mission 1).
 *
 * A deterministic, side-effect-free planning engine. It takes a WorldSnapshot
 * (tiles + hotbar, produced by a future scanner), picks a site and a blueprint
 * from Blueprints.kt, and turns it into an ordered list of build operations.
 *
 * What it does NOT do (later milestones): read the real Terraria world, move a
 * character, or tap the screen. Nothing here produces or assumes world data;
 * if the snapshot is missing information, the planner refuses.
 *
 * Coordinates: x grows to the right, y grows DOWN (Terraria's convention).
 * A site's anchor is the blueprint's bottom-left tile in world coordinates.
 */

// ---------------------------------------------------------------------------
// World model
// ---------------------------------------------------------------------------

/** What occupies a single world tile, as reported by a scanner. */
enum class TileKind {
    /** Air: no block, no background wall, no liquid. */
    EMPTY,
    /** A foreground block (dirt, stone, wood, furniture...). */
    SOLID,
    /** No foreground block, but a background wall is present. */
    WALL,
    /** Water, lava, honey or shimmer. */
    LIQUID,
    /** The scanner could not tell. Never treated as empty. */
    UNKNOWN
}

/** Roles a hotbar item can play. Matches the slot map documented in Blueprints.kt. */
enum class MaterialRole(val defaultSlot: Int) {
    MAIN_BLOCK(1), ROOF_BLOCK(2), BACKGROUND_WALL(3), GLASS_WALL(4),
    DOOR(5), TORCH(6), CHAIR(7), TABLE(8), PLATFORM(9);

    companion object {
        fun forSlot(slot: Int): MaterialRole? = values().firstOrNull { it.defaultSlot == slot }
    }
}

/** Contents of one hotbar slot. */
sealed class HotbarSlot {
    /** The scanner could not read this slot. */
    object Unknown : HotbarSlot()
    /** The slot is known to be empty. */
    object Empty : HotbarSlot()
    /** A recognised building material (role) and how many are stacked. */
    data class Material(val role: MaterialRole, val count: Int, val itemName: String? = null) : HotbarSlot()
    /** Something that is not a building material (sword, pickaxe...). */
    data class Other(val itemName: String? = null) : HotbarSlot()
}

/**
 * A rectangular scan of the world around the player plus the hotbar.
 *
 * @param originX world x of tiles[0]
 * @param originY world y of tiles[0]
 * @param tiles   row-major, size == width * height
 * @param hotbar  slot 1 is index 0. Terraria mobile shows 10 slots.
 * @param player  the player's tile position if known (feet), else null
 * @param complete set by the scanner: false if the scan was interrupted or partial
 */
class WorldSnapshot(
    val originX: Int,
    val originY: Int,
    val width: Int,
    val height: Int,
    private val tiles: List<TileKind>,
    val hotbar: List<HotbarSlot>,
    val player: TilePos? = null,
    val complete: Boolean = true
) {
    val isWellFormed: Boolean
        get() = width > 0 && height > 0 && tiles.size == width * height

    fun contains(x: Int, y: Int): Boolean =
        x >= originX && y >= originY && x < originX + width && y < originY + height

    /** Out-of-range or malformed reads are UNKNOWN, never EMPTY. */
    fun tile(x: Int, y: Int): TileKind {
        if (!isWellFormed || !contains(x, y)) return TileKind.UNKNOWN
        return tiles[(y - originY) * width + (x - originX)]
    }

    /** 1-based slot access; missing slots are Unknown. */
    fun slot(number: Int): HotbarSlot = hotbar.getOrNull(number - 1) ?: HotbarSlot.Unknown
}

data class TilePos(val x: Int, val y: Int)

// ---------------------------------------------------------------------------
// Plan output
// ---------------------------------------------------------------------------

sealed class BuildOperation {
    abstract val index: Int

    /** Switch the active hotbar slot (the real slot found in the snapshot). */
    data class SelectSlot(override val index: Int, val slot: Int, val role: MaterialRole, val layer: String) : BuildOperation()

    /** Place the selected item at a world tile. */
    data class Place(
        override val index: Int,
        val x: Int, val y: Int,
        val role: MaterialRole,
        val layer: String,
        val blueprintRow: Int, val blueprintCol: Int
    ) : BuildOperation()
}

data class HousePlan(
    val blueprint: Blueprint,
    /** World position of the blueprint's bottom-left tile. */
    val anchor: TilePos,
    /** Suggested tile for the player's feet while building (middle of the floor, one row above it). */
    val standTile: TilePos,
    /** Items consumed per role. */
    val materials: Map<MaterialRole, Int>,
    /** Role -> hotbar slot actually holding it. */
    val slotFor: Map<MaterialRole, Int>,
    val operations: List<BuildOperation>,
    val supportRatio: Double
)

enum class RefusalReason {
    SNAPSHOT_INCOMPLETE,
    SNAPSHOT_MALFORMED,
    HOTBAR_UNREADABLE,
    MISSING_MATERIALS,
    NO_SUITABLE_SITE,
    UNKNOWN_BLUEPRINT,
    NO_BLUEPRINTS
}

data class Refusal(val reason: RefusalReason, val detail: String)

sealed class PlanResult {
    data class Ready(val plan: HousePlan) : PlanResult()
    data class Refused(val refusals: List<Refusal>) : PlanResult()
}

/** Why one candidate site was rejected (useful for debugging a future scanner). */
enum class SiteProblem { UNKNOWN_TILE, OBSTRUCTED, LIQUID, EXISTING_WALL, OUT_OF_SCAN, WEAK_SUPPORT, OUT_OF_REACH }

data class SiteCheck(val anchor: TilePos, val ok: Boolean, val problems: Set<SiteProblem>, val supportRatio: Double)

// ---------------------------------------------------------------------------
// Planner
// ---------------------------------------------------------------------------

/**
 * @param minSupportRatio share of floor tiles that must sit on a SOLID tile directly below.
 *        Both floor corners must always be supported.
 * @param reach optional reach box (tiles from standTile). Null = not checked, because the
 *        exact reach on Terraria Android 1.4.4.9.6 has not been measured yet.
 */
class HousePlanner(
    private val blueprints: List<Blueprint> = Blueprints.all,
    private val minSupportRatio: Double = 1.0,
    private val reach: Reach? = null
) {
    data class Reach(val horizontal: Int, val vertical: Int)

    companion object {
        /** Terraria mobile shows 10 hotbar slots; a snapshot with fewer leaves the rest Unknown. */
        const val HOTBAR_SIZE = 10
    }

    fun plan(snapshot: WorldSnapshot, preferredBlueprint: String? = null): PlanResult {
        // 1. Is the information trustworthy at all?
        if (!snapshot.isWellFormed) return refuse(RefusalReason.SNAPSHOT_MALFORMED,
            "Tile count does not match ${snapshot.width}x${snapshot.height}.")
        if (!snapshot.complete) return refuse(RefusalReason.SNAPSHOT_INCOMPLETE,
            "The scanner marked this snapshot as partial.")
        if (blueprints.isEmpty()) return refuse(RefusalReason.NO_BLUEPRINTS, "No blueprints available.")

        val ordered = if (preferredBlueprint == null) blueprints else {
            val pick = blueprints.firstOrNull { it.name.equals(preferredBlueprint, ignoreCase = true) }
                ?: return refuse(RefusalReason.UNKNOWN_BLUEPRINT, "No blueprint named \"$preferredBlueprint\".")
            listOf(pick)
        }

        // 2. Try blueprints in order; first one with materials AND a valid site wins.
        val refusals = ArrayList<Refusal>()
        for (bp in ordered) {
            val needed = requiredMaterials(bp)
            val slots = resolveSlots(snapshot, needed, refusals, bp.name) ?: continue
            val sites = findSites(snapshot, bp)
            val best = sites.filter { it.ok }.minWithOrNull(siteOrder(snapshot, bp))
            if (best == null) {
                val summary = sites.flatMap { it.problems }.groupingBy { it }.eachCount()
                refusals += Refusal(RefusalReason.NO_SUITABLE_SITE,
                    "${bp.name}: no clear, fully scanned, supported ${bp.width}x${bp.height} area" +
                        (if (summary.isEmpty()) " (scan too small)." else ". Rejections: $summary"))
                continue
            }
            return PlanResult.Ready(buildPlan(bp, best, needed, slots))
        }
        return PlanResult.Refused(refusals)
    }

    /** Items needed per role, derived from Blueprints.layers so the counts always match the build. */
    fun requiredMaterials(bp: Blueprint): Map<MaterialRole, Int> {
        val out = linkedMapOf<MaterialRole, Int>()
        for (layer in Blueprints.layers(bp)) {
            val role = MaterialRole.forSlot(layer.slot) ?: continue
            out[role] = (out[role] ?: 0) + layer.cells.size
        }
        return out
    }

    /** Finds which hotbar slot holds each needed role and checks the counts. */
    private fun resolveSlots(
        snapshot: WorldSnapshot, needed: Map<MaterialRole, Int>,
        refusals: MutableList<Refusal>, bpName: String
    ): Map<MaterialRole, Int>? {
        val have = HashMap<MaterialRole, Int>()     // total count
        val slotOf = HashMap<MaterialRole, Int>()   // slot with the biggest stack
        var unknownSlots = 0
        for (n in 1..maxOf(HOTBAR_SIZE, snapshot.hotbar.size)) {
            when (val s = snapshot.slot(n)) {
                is HotbarSlot.Unknown -> unknownSlots++
                is HotbarSlot.Material -> if (s.count > 0) {
                    have[s.role] = (have[s.role] ?: 0) + s.count
                    val cur = slotOf[s.role]
                    if (cur == null || (snapshot.slot(cur) as HotbarSlot.Material).count < s.count) slotOf[s.role] = n
                }
                else -> Unit
            }
        }
        val missing = needed.filter { (role, count) -> (have[role] ?: 0) < count }
        if (missing.isEmpty()) {
            // A single slot must hold enough, since the build never switches mid-layer.
            val short = needed.filter { (role, count) ->
                (snapshot.slot(slotOf.getValue(role)) as HotbarSlot.Material).count < count }
            if (short.isEmpty()) return needed.keys.associateWith { slotOf.getValue(it) }
            refusals += Refusal(RefusalReason.MISSING_MATERIALS,
                "$bpName: enough items in total but split across slots: " +
                    short.keys.joinToString { "${it.name} needs ${needed[it]} in one slot" })
            return null
        }
        if (unknownSlots > 0) {
            refusals += Refusal(RefusalReason.HOTBAR_UNREADABLE,
                "$bpName: $unknownSlots hotbar slot(s) unreadable, cannot confirm " +
                    missing.keys.joinToString { it.name })
        } else {
            refusals += Refusal(RefusalReason.MISSING_MATERIALS, "$bpName: missing " +
                missing.entries.joinToString { "${it.key.name} ${have[it.key] ?: 0}/${it.value}" })
        }
        return null
    }

    /**
     * Every world tile the house will occupy, including the parts of multi-tile
     * objects that the blueprint marks with a single character:
     * door 1x3 (marker = middle), chair 1x2 (marker = bottom), table 3x2 (marker = bottom-middle).
     */
    fun footprint(bp: Blueprint): Set<Pair<Int, Int>> {
        val cells = HashSet<Pair<Int, Int>>()
        for (r in 0 until bp.height) for (c in 0 until bp.width) {
            when (bp.at(r, c)) {
                '.' -> Unit
                'D' -> { cells += (r - 1) to c; cells += r to c; cells += (r + 1) to c }
                'c' -> { cells += (r - 1) to c; cells += r to c }
                't' -> for (dc in -1..1) { cells += (r - 1) to (c + dc); cells += r to (c + dc) }
                else -> cells += r to c
            }
        }
        return cells
    }

    /** Evaluates one anchor (bottom-left of the blueprint in world coordinates). */
    fun checkSite(snapshot: WorldSnapshot, bp: Blueprint, anchor: TilePos): SiteCheck {
        val problems = HashSet<SiteProblem>()
        val top = anchor.y - (bp.height - 1)

        for ((r, c) in footprint(bp)) {
            val x = anchor.x + c; val y = top + r
            if (!snapshot.contains(x, y)) { problems += SiteProblem.OUT_OF_SCAN; continue }
            when (snapshot.tile(x, y)) {
                TileKind.EMPTY -> Unit
                TileKind.UNKNOWN -> problems += SiteProblem.UNKNOWN_TILE
                TileKind.SOLID -> problems += SiteProblem.OBSTRUCTED
                TileKind.WALL -> problems += SiteProblem.EXISTING_WALL   // never overwrite a structure
                TileKind.LIQUID -> problems += SiteProblem.LIQUID
            }
        }

        // Ground support: the row directly under the bottom blueprint row.
        val bottom = bp.height - 1
        val floorCols = (0 until bp.width).filter { bp.at(bottom, it) != '.' }
        var supported = 0
        for (c in floorCols) {
            val x = anchor.x + c; val y = anchor.y + 1
            when (snapshot.tile(x, y)) {
                TileKind.SOLID -> supported++
                TileKind.UNKNOWN -> problems += if (snapshot.contains(x, y)) SiteProblem.UNKNOWN_TILE else SiteProblem.OUT_OF_SCAN
                else -> Unit
            }
        }
        val ratio = if (floorCols.isEmpty()) 0.0 else supported.toDouble() / floorCols.size
        val cornersOk = floorCols.isNotEmpty() &&
            snapshot.tile(anchor.x + floorCols.first(), anchor.y + 1) == TileKind.SOLID &&
            snapshot.tile(anchor.x + floorCols.last(), anchor.y + 1) == TileKind.SOLID
        if (ratio < minSupportRatio || !cornersOk) problems += SiteProblem.WEAK_SUPPORT

        reach?.let { rc ->
            val stand = standTile(bp, anchor)
            val far = footprint(bp).any { (r, c) ->
                kotlin.math.abs(anchor.x + c - stand.x) > rc.horizontal ||
                    kotlin.math.abs(top + r - stand.y) > rc.vertical
            }
            if (far) problems += SiteProblem.OUT_OF_REACH
        }
        return SiteCheck(anchor, problems.isEmpty(), problems, ratio)
    }

    /** Checks every anchor whose footprint fits inside the scan. */
    fun findSites(snapshot: WorldSnapshot, bp: Blueprint): List<SiteCheck> {
        val out = ArrayList<SiteCheck>()
        val minX = snapshot.originX
        val maxX = snapshot.originX + snapshot.width - bp.width
        // anchor.y needs bp.height-1 rows above it and one support row below it.
        val minY = snapshot.originY + bp.height - 1
        val maxY = snapshot.originY + snapshot.height - 2
        for (y in minY..maxY) for (x in minX..maxX) out += checkSite(snapshot, bp, TilePos(x, y))
        return out
    }

    /** Deterministic preference: closest to the player if known, then lowest y-row-major. */
    private fun siteOrder(snapshot: WorldSnapshot, bp: Blueprint): Comparator<SiteCheck> {
        val p = snapshot.player
        return compareBy<SiteCheck>(
            { s -> if (p == null) 0 else {
                val st = standTile(bp, s.anchor)
                kotlin.math.abs(st.x - p.x) + kotlin.math.abs(st.y - p.y) } },
            { -it.supportRatio },
            { it.anchor.y }, { it.anchor.x }
        )
    }

    fun standTile(bp: Blueprint, anchor: TilePos) = TilePos(anchor.x + bp.width / 2, anchor.y - 1)

    private fun buildPlan(bp: Blueprint, site: SiteCheck, needed: Map<MaterialRole, Int>, slots: Map<MaterialRole, Int>): HousePlan {
        val ops = ArrayList<BuildOperation>()
        val top = site.anchor.y - (bp.height - 1)
        for (layer in Blueprints.layers(bp)) {          // same order the overlay builder uses
            val role = MaterialRole.forSlot(layer.slot) ?: continue
            ops += BuildOperation.SelectSlot(ops.size, slots.getValue(role), role, layer.name)
            for ((r, c) in layer.cells) {
                ops += BuildOperation.Place(ops.size, site.anchor.x + c, top + r, role, layer.name, r, c)
            }
        }
        return HousePlan(bp, site.anchor, standTile(bp, site.anchor), needed, slots, ops, site.supportRatio)
    }

    private fun refuse(reason: RefusalReason, detail: String) =
        PlanResult.Refused(listOf(Refusal(reason, detail)))
}
