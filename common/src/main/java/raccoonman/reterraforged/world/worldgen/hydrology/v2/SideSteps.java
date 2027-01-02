package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.lang.ref.WeakReference;
import java.util.BitSet;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

/** The original terrain and the provisional cut on each side of a dry face. */
public final class SideSteps {
    private static final int LIMIT = 4;
    private static final int SHAFT = 5;
    static final int BANK = 10;
    private static final int ROOM = 7;
    private static final int EMPTY = Integer.MIN_VALUE;
    private BlockSample neighbour;
    private Cell terrain;
    private Heightmap map;
    private WeakReference<Columns> source;
    private long[] locations;
    private int[] profiles;
    private Cell[] cells;
    private BitSet changed, banks, softBanks;
    private IntArrayList isolated;
    private IntArrayList lakeLips;
    private long[] shaped;
    private BitSet possible;
    private int next, west, lastShoulder = -1;
    private boolean dress;
    private boolean barFront;
    private RiverBluffs bluffs;
    private LakeBasin.Held[] lakes;
    private int minX, minZ, size, index;
    private double units;

    private SideSteps() {}

    /** Unlifted placement and rill for a neighbour. Returns its reader, or null outside the overlay. */
    @FunctionalInterface
    public interface Columns {
        FluvialReader sample(Heightmap land, Cell cell, int x, int z, BlockSample out);
    }

    public static boolean snowy(Cell cell) {
        return cell.biome == BiomeType.TUNDRA || cell.biome == BiomeType.ALPINE || cell.biome == BiomeType.COLD_STEPPE;
    }

    /** Tile composition already supplies all four neighbours. Read them after the last column. */
    public static SideSteps tile(Object scratch, Cell[] cells, int size, int x, int z, Levels levels) {
        SideSteps steps = tile(scratch, cells, size, x, z, levels.worldHeight);
        if (steps != null) {
            steps.dress = levels.riverFaceCover;
            steps.barFront = levels.barFront;
        }
        return steps;
    }

    public static SideSteps tile(Object scratch, Cell[] cells, int size, int x, int z, int units) {
        if (!(scratch instanceof BlockSample out)) return null;
        SideSteps steps = new SideSteps();
        steps.minX = x;
        steps.minZ = z;
        steps.size = size;
        steps.units = units;
        steps.cells = cells;
        out.steps = steps;
        return steps;
    }

    /** The overlay's float world coordinates can lose a block beyond 2^24. */
    public void column(int index) {
        this.index = index;
    }

    // A tile is read in rows. Keep every touched square across the next seven rows.
    static int rowSize(BlockSample out) {
        return out.steps == null || out.steps.cells == null ? 0 : out.steps.size / ChannelWindow.SQUARE + 2;
    }

    LakeBasin.Held[] lakeRow() {
        if (cells == null) return null;
        if (lakes == null) lakes = LakeBasin.row(size);
        return lakes;
    }

    // A scratch may outlive the overlay. Its cached pages depend on every island in the overlay.
    private static SideSteps points(BlockSample out, Heightmap map, Columns source) {
        SideSteps steps = out.steps;
        if (steps == null || steps.map != map || !steps.source.refersTo(source)) {
            out.steps = steps = new SideSteps();
            steps.source = new WeakReference<>(source);
            steps.map = map;
            steps.units = map.levels().worldHeight;
        }
        return steps;
    }

    public static void place(Columns source, int x, int z, double raw, RillPlan rills, BlockSample out, Heightmap land) {
        if (!shoulder(out) || rills != null && !rills.isEmpty() && out.rillAt(rills, x, z) != null) return;
        if (out.steps != null && out.steps.cells != null) {
            out.steps.record(out);
        } else if (land != null) {
            points(out, land, source).fit(source, x, z, raw, out);
        }
    }

    static boolean dresses(BlockSample out) {
        SideSteps steps = out.steps;
        return steps != null && steps.cells != null ? steps.dress
            : out.terrainSource != null && out.terrainSource.levels().riverFaceCover;
    }

    static boolean barFront(BlockSample out) {
        SideSteps steps = out.steps;
        return steps != null && steps.cells != null ? steps.barFront
            : out.terrainSource != null ? out.terrainSource.levels().barFront : out.barFront;
    }

    /** The bank is measured after exact floors and rills, before any shoulder can move. */
    public static boolean bluff(FluvialReader r, int x, int z, Columns source, BlockSample out, Cell c) {
        boolean bank = r.rp.valleySides && RiverBluffs.bank(out, c, dresses(out));
        SideSteps steps = out.steps;
        if (steps != null && steps.cells != null) {
            if (bank) {
                if (steps.banks == null) steps.banks = new BitSet(steps.size * steps.size);
                steps.banks.set(steps.index);
                if (r.rp.softWaters) {
                    if (steps.softBanks == null) steps.softBanks = new BitSet(steps.size * steps.size);
                    steps.softBanks.set(steps.index);
                }
            }
            if (!r.rp.softWaters || !out.owned) return false;
            if (out.lake >= 0 && r.rp.gradedFills && out.absolute && out.stream < 0
                    && c.fluvialLandform == FluvialLandform.BANK && c.fluvialRill == null && Double.isNaN(out.water)) {
                if (steps.lakeLips == null) steps.lakeLips = new IntArrayList();
                steps.lakeLips.add(steps.index);
            }
            steps.rememberGround(out, c, bank);
            return c.erosionMask && Double.isNaN(out.water)
                && out.seal == Double.NEGATIVE_INFINITY && c.fluvialRill == null && c.fluvialBlock == null
                && c.fluvialLandform != FluvialLandform.SEA && c.height * (float) steps.units >= r.h.seaLevel
                && steps.isolatedLock();
        }
        if (!bank || out.terrainSource == null) return false;
        steps = points(out, out.terrainSource, source);
        if (steps.bluffs == null) steps.bluffs = RiverBluffs.points(out.terrainSource);
        return steps.bluffs.place(source, c, x, z, out);
    }

    // A lone absolute floor can miss the lift its four neighbours got from the
    // filters. The mask is final at fill, but their placed heights are not.
    private boolean isolatedLock() {
        int p = index;
        if (p < size || p >= size * (size - 1) || p % size == 0 || p % size == size - 1) return false;
        if (cells[p - size].erosionMask || cells[p + size].erosionMask
                || cells[p - 1].erosionMask || cells[p + 1].erosionMask) return false;
        if (isolated == null) isolated = new IntArrayList(4);
        isolated.add(p);
        return true;
    }

    private static float dryHeight(Cell c) {
        return c.fluvialRill != null || c.fluvialLandform == FluvialLandform.SEA || FluvialLandform.holdsWater(c.fluvialLandform)
            ? Float.NEGATIVE_INFINITY : c.height;
    }

    // No two candidates share a face, so each reads the same rim in either order.
    private void fillPockets() {
        for (int i = 0; i < isolated.size(); i++) {
            int p = isolated.getInt(i);
            float rim = Math.min(Math.min(dryHeight(cells[p - 1]), dryHeight(cells[p + 1])),
                Math.min(dryHeight(cells[p - size]), dryHeight(cells[p + size])));
            if (rim > cells[p].height) cells[p].height = rim;
        }
    }

    // The west face was just placed. A bluff can still lower this centre and a
    // shoulder can raise the west face. Keep those cases, gaps and rill beds for
    // the final heights. An isolated lift stops at or below each neighbour.
    private void rememberGround(BlockSample out, Cell c, boolean bank) {
        int top = (int) (c.height * (float) units);
        boolean shoulder = lastShoulder == index;
        if ((index != next || west >= top + SHAFT || bank || shoulder)
                && out.seal == Double.NEGATIVE_INFINITY && c.fluvialBlock == null) {
            if (possible == null) possible = new BitSet(size * size);
            possible.set(index);
        }
        next = index + 1;
        west = shoulder || c.fluvialRill != null ? Integer.MAX_VALUE : top;
        // A nonzero correction can be smaller than one block. Compare the
        // actual floor with the input to the reader, after native erosion.
        if (out.correction != 0 && Double.isNaN(out.water) && c.fluvialRill == null
                && block(out.height - out.correction) != top) {
            recordChange(index);
        }
    }

    void recordChange(int p) {
        if (shaped == null) shaped = new long[(size * size + 63) >>> 6];
        shaped[p >>> 6] |= 1L << p;
    }

    private boolean shaped(int p) {
        return (shaped[p >>> 6] & (1L << p)) != 0;
    }

    // Intersect steep drops with the four faces of changed ground. A shaft
    // with several changed faces is still visited only once.
    private void fillShafts() {
        for (int p = possible.nextSetBit(size); p >= 0 && p < size * (size - 1); p = possible.nextSetBit(p + 1)) {
            int x = p % size;
            if (x == 0 || x == size - 1) continue;
            if (shaped(p - 1) || shaped(p + 1) || shaped(p - size) || shaped(p + size)) fillShaft(p);
        }
    }

    private float rimHeight(Cell c) {
        if (c.fluvialRill != null && !c.fluvialRill.isWet()) {
            int bed = c.fluvialRill.bedY();
            return (float) ((bed + (bed < 0 ? -0.5 : 0.5)) / units);
        }
        return dryHeight(c);
    }

    void fillShaft(int p) {
        Cell c = cells[p];
        int minimum = (int) (c.height * (float) units) + SHAFT;
        float left = rimHeight(cells[p - 1]);
        if ((int) (left * (float) units) < minimum) return;
        if (c.fluvialBlock != null || dryHeight(c) == Float.NEGATIVE_INFINITY) return;
        float rim = Math.min(Math.min(left, rimHeight(cells[p + 1])),
            Math.min(rimHeight(cells[p - size]), rimHeight(cells[p + size])));
        if ((int) (rim * (float) units) >= minimum) c.height = rim;
    }

    static boolean cut(BlockSample out) {
        return (out.shape & (ColumnComposer.VALLEY_SIDE | ColumnComposer.CREEK_SIDE)) != 0 && out.sideCut > 0
            && !Double.isFinite(out.water) && out.entrenched < 0 && out.relict < 0 && out.terraceLevel == 0
            && (out.exactColumn == null || !out.exactColumn.overridesPlacement());
    }

    private static boolean shoulder(BlockSample out) {
        return out.shoulderDistance > BANK && out.distanceToWater > BANK && !out.creekSide()
            && !Double.isFinite(out.floor) && cut(out);
    }

    private int block(double y) {
        return (int) ((float) (y / units) * (float) units);
    }

    // High half: immutable top after the seal, section and cut. Low half:
    // distance in whole blocks and the available lift above that particular top.
    private int column(BlockSample out) {
        int y = block(out.height);
        double top = Math.min(out.sideRoof, out.height + out.sideCut);
        int room = Math.clamp(block(top) - y, 0, LIMIT);
        return (y << 16) | (out.shoulderDistance << 3) | room;
    }

    private static int floor(int p) { return p >> 16; }
    private static int cap(int p) { return floor(p) + (p & ROOM); }
    private static int distance(int p) { return (p & 65535) >>> 3; }

    private void record(BlockSample out) {
        int value = column(out);
        if ((value & ROOM) == 0) return;
        if (changed == null) {
            changed = new BitSet(size * size);
            profiles = new int[size * size];
        }
        changed.set(index);
        lastShoulder = index;
        profiles[index] = value;
    }

    public static void finish(Object scratch) {
        if (scratch instanceof BlockSample out && out.steps != null && out.steps.cells != null) {
            SideSteps steps = out.steps;
            if (steps.banks != null) {
                RiverBluffs.tile(steps.cells, steps.banks, steps.softBanks, steps.dress, steps.size,
                    steps.minX, steps.minZ, (int) steps.units, steps);
            }
            if (steps.changed != null) steps.resolve();
            if (steps.isolated != null) steps.fillPockets();
            if (steps.shaped != null && steps.possible != null) steps.fillShafts();
            if (steps.lakeLips != null) {
                LakeSlots.close(steps.lakeLips, steps.cells, steps.size, steps.minX, steps.minZ, (int) steps.units, steps);
            }
            out.steps = null;
        }
    }

    private int height(Cell c) {
        if (c.fluvialRill != null) return c.fluvialRill.isWet() ? EMPTY : c.fluvialRill.bedY() << 16;
        return FluvialLandform.holdsWater(c.fluvialLandform) || c.fluvialLandform == FluvialLandform.SEA
            ? EMPTY : (int) (c.height * (float) units) << 16;
    }

    private void resolve() {
        // The final shoreline can replace the column recorded during composition.
        for (int p = changed.nextSetBit(0); p >= 0; p = changed.nextSetBit(p + 1)) {
            int top = height(cells[p]);
            if (floor(top) != floor(profiles[p])) {
                profiles[p] = top;
                changed.clear(p);
            }
        }
        // A changed cell always reads back through its immutable profile.
        for (int p = changed.nextSetBit(0); p >= 0; p = changed.nextSetBit(p + 1)) {
            int start = floor(profiles[p]);
            int y = raised(null, minX + p % size, minZ + p / size, profiles[p], start);
            if (y > start) {
                cells[p].height = lifted(cells[p].height, y - start);
                // The shoulder was queued at placement only on marked, unsealed ground.
                if (possible != null && possible.get(p)) recordChange(p);
            }
        }
    }

    private int profile(Columns source, int x, int z) {
        if (cells != null) {
            int u = x - minX, v = z - minZ;
            if (u < 0 || v < 0 || u >= size || v >= size) return EMPTY;
            int p = v * size + u;
            if (profiles[p] == 0) profiles[p] = height(cells[p]);
            return profiles[p];
        }
        if (terrain == null) {
            terrain = new Cell();
            neighbour = new BlockSample();
            locations = new long[4096];
            profiles = new int[4096];
        }
        long key = ((long) x << 32) | Integer.toUnsignedLong(z);
        int i = (x & 63) | (z & 63) << 6;
        if (locations[i] == key && profiles[i] != 0) return profiles[i];
        int value = EMPTY;
        if (source.sample(map, terrain, x, z, neighbour) != null && neighbour.owned && !Double.isFinite(neighbour.water)) {
            var rill = terrain.fluvialRill;
            if (rill == null) value = shoulder(neighbour) ? column(neighbour) : block(neighbour.height) << 16;
            else if (!rill.isWet()) value = rill.bedY() << 16;
        }
        locations[i] = key;
        profiles[i] = value;
        return value;
    }

    // Only a proposed lift needs this check. The channel distance cannot see a
    // neighbouring rill, a displaced shore or water certified by a block survey.
    private boolean nearWater(Columns source, int x, int z) {
        for (int i = 0; FluvialReader.OFFSET_D[i] <= BANK; i++) {
            if (profile(source, x + FluvialReader.OFFSET_X[i], z + FluvialReader.OFFSET_Z[i]) == EMPTY) return true;
        }
        return false;
    }

    // Validate every dependency before offering any part of a ramp. Each further
    // top is four lower. A branch back towards the bank cancels the entire offer.
    private boolean fits(Columns source, int x, int z, int p, int y) {
        if (y > cap(p) || nearWater(source, x, z)) return false;
        for (int k = 0; k < 4; k++) {
            int u = x + FluvialReader.OFFSET_X[k], v = z + FluvialReader.OFFSET_Z[k];
            int q = profile(source, u, v);
            if (floor(q) >= y - LIMIT) continue;
            if (distance(q) < distance(p) || !fits(source, u, v, q, y - LIMIT)) return false;
        }
        return true;
    }

    // Work backwards from the requested point. A higher offer from a neighbour
    // has already passed fits for this point and for the rest of its chain.
    private int raised(Columns source, int x, int z, int p, int best) {
        for (int k = 0; k < 4 && best < cap(p); k++) {
            int u = x + FluvialReader.OFFSET_X[k], v = z + FluvialReader.OFFSET_Z[k];
            int q = profile(source, u, v);
            if (cap(q) <= best + LIMIT) continue;
            int target = floor(q) - LIMIT;
            if (target > best) {
                if (!fits(source, x, z, p, target)) continue;
                best = target;
            }
            if (distance(q) <= distance(p) && cap(q) > best + LIMIT && best < cap(p)) {
                best = raised(source, u, v, q, best + LIMIT) - LIMIT;
            }
        }
        return best;
    }

    private float lifted(float height, int rise) {
        return (float) (height + rise / units);
    }

    private void fit(Columns source, int x, int z, double raw, BlockSample out) {
        int p = column(out), start = floor(p);
        int result = raised(source, x, z, p, start);
        if (result <= start) return;
        // column() already limited the rise by both integer tops. Keep the same fraction as resolve().
        double lift = map.levels().bankProfiles
            ? lifted((float) (out.height / units), result - start) * units - out.height
            : Math.min(Math.min(out.sideRoof - out.height, out.sideCut), result - start);
        out.height += lift;
        out.sideCut = Math.max(0, out.sideCut - lift);
        out.correction = out.height - raw;
        out.relative += lift;
    }
}
