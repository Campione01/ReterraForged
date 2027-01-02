package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Column;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;

/** The solid crest of a surveyed river bank can move down to its highest adjacent water seal. */
final class BankContacts {
    private static final int SIZE = BlockPages.SIDE, RUN = 10, SPAN = SIZE + 2 * RUN;
    private static final long CRESTS = (1L << (SPAN - 1)) - 2; // Leave the two outside columns for neighbours.
    private static final int DRY = Integer.MIN_VALUE, HELD = DRY + 1, SHORE = DRY + 2, UNKNOWN = DRY + 3, CHANNEL = DRY + 4;
    private final BlockSample water = new BlockSample();
    private final BlockPages.Contact survey = new BlockPages.Contact();
    private final int[] streams = new int[3 * SPAN];
    private final Patch[] patches;
    private final int[] wet = new int[SPAN * SPAN];

    private static final class Patch {
        Object reader;
        RillPlan plan;
        int x, z;
        final byte[] distance = new byte[SIZE * SIZE];
        final int[] seal = new int[SIZE * SIZE];
    }

    private BankContacts(BlockSample out) {
        patches = new Patch[Math.max(4, SideSteps.rowSize(out) / 4 + 1)];
    }

    static boolean place(FluvialReader r, int x, int z, double base, Column row, BlockSample out, RillPlan plan) {
        if (r.adaptiveFacts.blockFacts().columns.isEmpty()) return false;
        boolean exact = row != null && row.overridesPlacement();
        if (exact && (row.wet() != WetKind.DRY || row.solidTopY() <= out.height || out.lake >= 0)) return false;
        double roof = exact ? row.solidTopY() : Math.min(out.sideRoof, out.height + out.sideCut);
        if (roof <= out.height) return false;
        if (out.contacts == null) out.contacts = new BankContacts(out);
        Patch patch = out.contacts.patch(r, x, z, plan, out.rockTile);
        int at = (z & (SIZE - 1)) * SIZE + (x & (SIZE - 1));
        int distance = patch.distance[at];
        if (distance == 0 || !exact && distance == RUN * RUN) return false;
        double top = out.height;
        if (distance < RUN * RUN) {
            top = roof - Planform.smooth(Math.sqrt(distance) / RUN) * (roof - top);
        }
        if (exact) {
            int seal = patch.seal[at];
            if (seal != DRY) {
                double bank = Math.max(seal, out.bankFloor);
                int q = out.ringSegment >= 0 ? out.ringSegment : out.bankSegment;
                if (q >= 0) {
                    double t = ChannelBanks.parameterOn(r.v, q, x, z);
                    bank = Math.max(bank, RiverSection.bankTop(r, q, t, x, z, r.sectionLevel(q, t), out.height));
                }
                top = Math.max(top, bank);
                if (top >= roof) return false;
                out.floor = bank;
                out.absolute = true;
            }
            out.sideRoof = roof;
            out.sideCut = roof - top;
        } else {
            out.sideCut -= top - out.height;
        }
        out.relative += top - out.height;
        out.height = top;
        out.correction = top - base;
        if (r.rp.riverTable) RiverBand.apply(out);
        return exact;
    }

    private Patch patch(FluvialReader r, int x, int z, RillPlan plan, StoredForm.Tile hint) {
        int left = x & -SIZE, north = z & -SIZE;
        int slot = Math.floorMod(left / SIZE + 2 * (north / SIZE), patches.length);
        Patch p = patches[slot];
        if (p == null) patches[slot] = p = new Patch();
        if (p.reader != r.identity || p.plan != plan || p.x != left || p.z != north) {
            p.reader = null;
            build(p, r, left, north, plan, hint);
            p.x = left;
            p.z = north;
            p.plan = plan;
            p.reader = r.identity;
        }
        return p;
    }

    // The halo only anchors the ramp. Only the core stores a seal, so a
    // neighbour first seen from outside can wait for a core request before
    // projecting onto a river. Both sides need the exact lake and rill test.
    private void build(Patch p, FluvialReader r, int left, int north, RillPlan plan, StoredForm.Tile hint) {
        Arrays.fill(p.distance, (byte) (RUN * RUN));
        Arrays.fill(p.seal, DRY);
        Arrays.fill(wet, UNKNOWN);
        Arrays.fill(streams, 0, 2 * SPAN, UNKNOWN);
        var facts = r.adaptiveFacts.blockFacts();
        BlockPages pages = facts.columns instanceof BlockPages packed ? packed : null;
        for (int dz = 1 - RUN; dz < SIZE + RUN - 1; dz++) {
            int next = (dz + RUN + 1) % 3 * SPAN;
            Arrays.fill(streams, next, next + SPAN, UNKNOWN);
            int z = north + dz;
            long row = pages == null ? CRESTS : pages.bankRow(left, z, RUN) & CRESTS;
            for (; row != 0; row &= row - 1) {
                int dx = Long.numberOfTrailingZeros(row) - RUN, x = left + dx;
                survey.read(facts, x, z);
                if (survey.wet != WetKind.DRY) continue;
                if (fixed(r, x, z, dx + RUN, dz + RUN) || plan != null && !plan.isEmpty() && plan.at(x, z) != null) {
                    hold(p, dx, dz);
                    continue;
                }
                int index = (dz + RUN) * SPAN + dx + RUN;
                wet[index] = DRY; // A surveyed dry crest with no rill gives the same answer to its neighbours.
                int crest = DRY;
                boolean core = dx >= 0 && dx < SIZE && dz >= 0 && dz < SIZE;
                for (int k = 0; k < 8; k++) {
                    int a = FluvialReader.OFFSET_X[k], b = FluvialReader.OFFSET_Z[k];
                    int i = index + b * SPAN + a;
                    int y = wet[i];
                    if (y == UNKNOWN) wet[i] = y = water(r, x + a, z + b, plan, hint);
                    if (y == SHORE) {
                        crest = HELD;
                        break;
                    }
                    if (core) {
                        if (y == CHANNEL) {
                            double level = LakeSpill.channel(r, x + a, z + b, water);
                            wet[i] = y = Double.isFinite(level) ? 1 + (int) Math.floor((float) level) : DRY;
                        }
                        if (y > crest) crest = y;
                    }
                }
                if (crest == HELD) hold(p, dx, dz);
                else if (core) p.seal[dz * SIZE + dx] = crest;
            }
        }
    }

    private static void hold(Patch p, int x, int z) {
        for (int b = Math.max(0, z - RUN + 1); b < Math.min(SIZE, z + RUN); b++) {
            int row = b * SIZE, dz = (b - z) * (b - z);
            for (int a = Math.max(0, x - RUN + 1); a < Math.min(SIZE, x + RUN); a++) {
                int d = dz + (a - x) * (a - x);
                if (d < p.distance[row + a]) p.distance[row + a] = (byte) d;
            }
        }
    }

    private boolean fixed(FluvialReader r, int x, int z, int col, int row) {
        switch (survey.material) {
            case TERRACE_GRAVEL, DRY_PALEOCHANNEL, OXBOW_WETLAND, WETLAND_MUD, BEDROCK_GORGE_WALL -> { return true; }
            default -> { }
        }
        if (!survey.section) return false;
        long q = survey.geometry;
        if (q < 0 || q >= r.streamAt.length) return true;
        // The eight faces of adjacent crests overlap. Keep the stream of
        // each projection only until the last crest in its three rows.
        for (int k = 0; k < 8; k++) {
            int a = FluvialReader.OFFSET_X[k], b = FluvialReader.OFFSET_Z[k];
            int i = (row + b) % 3 * SPAN + col + a;
            int stream = streams[i];
            if (stream == UNKNOWN) {
                streams[i] = stream = Double.isFinite(LakeSpill.channel(r, x + a, z + b, water))
                    ? r.streamAt[water.waterSegment] : DRY;
            }
            if (stream == r.streamAt[(int) q]) return false;
        }
        return true;
    }

    private int water(FluvialReader r, int x, int z, RillPlan plan, StoredForm.Tile hint) {
        survey.read(r.adaptiveFacts.blockFacts(), x, z);
        if (survey.wet != null && survey.wet != WetKind.DRY) {
            return survey.wet == WetKind.LAKE ? SHORE : survey.top + 1;
        }
        if (plan != null && !plan.isEmpty()) {
            var point = plan.at(x, z);
            if (point != null && point.isWet()) return SHORE;
        }
        if (survey.wet != null) return DRY;
        return lake(r, x, z, plan, hint) ? SHORE : CHANNEL;
    }

    private boolean lake(FluvialReader r, int x, int z, RillPlan plan, StoredForm.Tile hint) {
        if (r.v.lakeCount == 0) return false;
        if (!r.rp.lakeEnds) return r.shoreAt(x, z) != null || LakeColumns.lakeAt(r, x, z, hint) >= 0;
        int u = (int) Math.floor((x - r.h.originX) * r.invSpacing);
        int v = (int) Math.floor((z - r.h.originZ) * r.invSpacing);
        if (u < 0 || v < 0 || u >= r.h.width || v >= r.h.height) return false;
        int tx = u / StoredForm.TILE, tz = v / StoredForm.TILE;
        var t = hint != null && hint.tx == tx && hint.tz == tz ? hint : r.tiles.tile(tx, tz);
        if (t == null) return false;
        boolean led = false;
        if (LakeOutline.on(r.rp)) {
            LakeOutline line = LakeOutline.at(r, t, x, z, plan, water);
            if (line == null) return false;
            if (!line.guarded) return line.out < 0 || line.beyond();
            led = line.led(r.rp);
        }
        int at = (v % StoredForm.TILE + StoredForm.APRON_LO - 1) * StoredForm.EDGE
               + u % StoredForm.TILE + StoredForm.APRON_LO - 1;
        if (!led && !LakeBasin.near(r, t, at, RasterStencil.footprintFlags(t.flags, at, water)) && r.shoreAt(x, z) == null) return false;
        LakeBasin.locate(r, t, x, z, plan, water);
        return water.basin.lake[water.basinCell] != 0;
    }
}
