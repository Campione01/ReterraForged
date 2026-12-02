package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.Locale;
import java.util.Map;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.SpillCases.Terrain;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.SpillCases.require;

/**
 * The outlet rounds of the belt restoration on the production path: {@link BeltRestoration#limitOutlets} with the
 * stored reader and the stitched spill. The lattice has one node per block and the eroded ground is the block
 * base, so the planed form reads the eroded ground exactly and the restored lift reads through the B-spline.
 * Every result is checked against the whole-area oracle of {@link SpillCases}.
 */
public final class D238BeltFixtures {
    private static final float SEA = 0;
    private static final float LIMIT = 4;

    public static void main(String[] args) {
        plateau();
        fringe();
        shallowLift();
        twoRounds();
        offTheRaster();
        chain();
        liftedSea();
        liftedInlet();
        sunkenFloor();
        raiseAtOne();
        raiseAtTwelve();
        coastalRaise();
        removalRaise();
        lowerPlaned();
    }

    private static final class World implements TerraceDrainage.HeightSource {
        final int sizeX, sizeZ;
        final float[] eroded, lifted;
        /** What the planed form reads below the eroded ground. Zero unless a case breaks the contract on purpose. */
        final float[] below;
        /**
         * What a planed node reads above the eroded ground, as a floor does. A node that carries restored
         * ground has lost it, and has it again when its lift is gone.
         */
        final float[] floor;
        final ReadParameters read = new ReadParameters();
        ErosionState state;
        BeltRestoration restoration;
        StoredForm under, uncapped, capped;

        World(int edge, float background) {
            this(edge, edge, background);
        }

        World(int sizeX, int sizeZ, float background) {
            this.sizeX = sizeX;
            this.sizeZ = sizeZ;
            eroded = new float[sizeX * sizeZ];
            lifted = new float[sizeX * sizeZ];
            below = new float[sizeX * sizeZ];
            floor = new float[sizeX * sizeZ];
            Arrays.fill(eroded, background);
            Arrays.fill(lifted, background);
        }

        int at(int x, int z) {
            return z * sizeX + x;
        }

        void ground(int x, int z, float height) {
            eroded[at(x, z)] = height;
            lifted[at(x, z)] = height;
        }

        void lift(int x, int z, float by) {
            lifted[at(x, z)] = eroded[at(x, z)] + by;
        }

        @Override
        public float height(int x, int z) {
            return x < 0 || z < 0 || x >= sizeX || z >= sizeZ ? Float.NaN : eroded[at(x, z)];
        }

        /** Runs the outlet rounds on the restored ground. */
        void limit() {
            int n = sizeX * sizeZ;
            byte[] land = new byte[n];
            Arrays.fill(land, (byte) 1);
            float[] one = new float[n];
            Arrays.fill(one, 1.0f);
            state = new ErosionState(new Lattice(sizeX, sizeZ, 1.0), eroded.clone(), land, one, one, SEA);
            restoration = BeltRestoration.of(state, lifted);
            under = pack(null);
            uncapped = pack(restoration);
            float[] elevation = new float[n];
            Arrays.fill(elevation, 30.0f);
            byte[] kind = new byte[n];
            Arrays.fill(kind, HydrologyInput.LAND);
            var in = new HydrologyInput(0, 0, 1, sizeX, sizeZ, SEA, elevation, kind, land, one, one,
                ErosionParameters.builder().set("threads", "2").build(), new ChannelNetwork.Parameters(), read,
                SolveControl.NONE).withBlockBase(new TerraceDrainage.BlockBase(0, 0, this));
            capped = restoration.limitOutlets(under, () -> pack(restoration), in, state, null, null, null);
        }

        /** The stored form as the solver packs it: the planed nodes, or with the restored nodes on top. */
        StoredForm pack(BeltRestoration lift) {
            int n = sizeX * sizeZ;
            var header = new StoredForm.Header(0, 0, 1, sizeX, sizeZ, SEA, read);
            float[] dz = new float[n];
            byte[] flags = new byte[n], flags2 = lift == null ? null : new byte[n];
            for (int i = 0; i < n; i++) {
                int planed = StoredForm.OWNED;
                byte kind = lift == null ? 0 : lift.changed[i];
                flags[i] = (byte) (kind == 0 ? planed : BeltRestoration.flags(planed, kind));
                if (kind != 0) flags2[i] = (byte) StoredForm.ENTRENCHED;
                else dz[i] = floor[i];
                if (lift == null) dz[i] -= below[i];
            }
            float[] zFinal = lift == null ? state.finalElevation() : lift.surface;
            var tiles = StoredForm.buildTiles(header, dz, zFinal, flags, new short[n], new byte[n], null, flags2, null,
                lift == null ? null : state.z0);
            float[] f = new float[0];
            int[] i = new int[0];
            return new StoredForm(header, tiles, ChannelVectors.of(new int[]{0}, f, f, f, f, f, i, i, new byte[0], f, i,
                0, 0, 1, 1, new int[2], i));
        }

        /** The ground and water of a form as the game reads them. */
        Terrain surface(StoredForm form) {
            var reader = new FluvialReader(form.header, form.source(), form.vectors);
            // The oracle reads the whole rectangle. Its grid only has to span it with square panels.
            int stride = gcd(sizeX - 1, sizeZ - 1);
            var out = new Terrain(new RegionalSpill.Grid(0, 0, stride, (sizeX - 1) / stride, (sizeZ - 1) / stride), 0);
            var block = new BlockSample();
            for (int z = 0; z < sizeZ; z++) {
                for (int x = 0; x < sizeX; x++) {
                    reader.sample(x, z, height(x, z), block);
                    require(block.owned, "an unowned column in the fixture world");
                    if (Double.isNaN(block.water)) out.dry(out.at(x, z), (float) block.height);
                    else out.wet(out.at(x, z), (float) block.height, (float) block.water);
                }
            }
            return out;
        }

        private static int gcd(int a, int b) {
            return b == 0 ? a : gcd(b, a % b);
        }
    }

    /**
     * A world whose lattice has one node per so many blocks and whose block base is given per block. Its planed
     * valley nodes are floodplain, over which the reader holds a floor. A node that carries restored ground
     * has no floor, so a low lift there reads into whatever the base has below the floor.
     */
    private static final class Trenched implements TerraceDrainage.HeightSource {
        final int nx, nz, spacing, bx, bz;
        final float[] eroded, lifted, base;
        /** Extra datum height on nodes that were eroded before the planed surface. */
        final float[] erosion;
        final boolean[] plain;
        final ReadParameters read = new ReadParameters();
        ErosionState state;
        BeltRestoration restoration;
        StoredForm under, uncapped, capped;

        Trenched(int nx, int nz, int spacing, float background) {
            this.nx = nx;
            this.nz = nz;
            this.spacing = spacing;
            bx = (nx - 1) * spacing + 1;
            bz = (nz - 1) * spacing + 1;
            eroded = new float[nx * nz];
            lifted = new float[nx * nz];
            erosion = new float[nx * nz];
            plain = new boolean[nx * nz];
            base = new float[bx * bz];
            Arrays.fill(eroded, background);
            Arrays.fill(lifted, background);
        }

        int at(int i, int j) {
            return j * nx + i;
        }

        /** A valley node: floodplain at the given height. */
        void valley(int i, int j, float height) {
            eroded[at(i, j)] = height;
            lifted[at(i, j)] = height;
            plain[at(i, j)] = true;
        }

        void sea(int i, int j) {
            eroded[at(i, j)] = -1;
            lifted[at(i, j)] = -1;
        }

        /** The base as the bilinear surface of the eroded nodes, which the planed form reads, with a trench cut into it. */
        void cut(int x0, int x1, int z0, int z1, float depth) {
            for (int z = 0; z < bz; z++) {
                for (int x = 0; x < bx; x++) {
                    int i = Math.min(nx - 2, x / spacing), j = Math.min(nz - 2, z / spacing);
                    double u = (x - i * spacing) / (double) spacing, v = (z - j * spacing) / (double) spacing;
                    double h = (1 - u) * (1 - v) * eroded[at(i, j)] + u * (1 - v) * eroded[at(i + 1, j)]
                        + (1 - u) * v * eroded[at(i, j + 1)] + u * v * eroded[at(i + 1, j + 1)];
                    if (x >= x0 && x <= x1 && z >= z0 && z <= z1) h -= depth;
                    base[z * bx + x] = (float) h;
                }
            }
        }

        @Override
        public float height(int x, int z) {
            return x < 0 || z < 0 || x >= bx || z >= bz ? Float.NaN : base[z * bx + x];
        }

        void limit() {
            int n = nx * nz;
            byte[] land = new byte[n];
            Arrays.fill(land, (byte) 1);
            float[] one = new float[n];
            Arrays.fill(one, 1.0f);
            float[] datum = eroded.clone();
            for (int i = 0; i < n; i++) datum[i] += erosion[i];
            state = new ErosionState(new Lattice(nx, nz, spacing), datum, land, one, one, SEA);
            System.arraycopy(eroded, 0, state.z, 0, n);
            restoration = BeltRestoration.of(state, lifted);
            under = pack(null);
            uncapped = pack(restoration);
            float[] elevation = new float[n];
            Arrays.fill(elevation, 30.0f);
            byte[] kind = new byte[n];
            Arrays.fill(kind, HydrologyInput.LAND);
            var in = new HydrologyInput(0, 0, spacing, nx, nz, SEA, elevation, kind, land, one, one,
                ErosionParameters.builder().set("threads", "2").build(), new ChannelNetwork.Parameters(), read,
                SolveControl.NONE).withBlockBase(new TerraceDrainage.BlockBase(0, 0, this));
            capped = restoration.limitOutlets(under, () -> pack(restoration), in, state, null, null, null);
        }

        StoredForm pack(BeltRestoration lift) {
            int n = nx * nz;
            var header = new StoredForm.Header(0, 0, spacing, nx, nz, SEA, read);
            float[] dz = new float[n];
            byte[] flags = new byte[n], flags2 = lift == null ? null : new byte[n];
            for (int i = 0; i < n; i++) {
                int planed = StoredForm.OWNED | (plain[i] ? StoredForm.FLOODPLAIN : 0);
                byte kind = lift == null ? 0 : lift.changed[i];
                flags[i] = (byte) (kind == 0 ? planed : BeltRestoration.flags(planed, kind));
                if (kind != 0) flags2[i] = (byte) StoredForm.ENTRENCHED;
                dz[i] = -erosion[i];
            }
            float[] zFinal = lift == null ? state.finalElevation() : lift.surface;
            var tiles = StoredForm.buildTiles(header, dz, zFinal, flags, new short[n], new byte[n], null, flags2, null,
                lift == null ? null : state.z0);
            float[] f = new float[0];
            int[] i = new int[0];
            return new StoredForm(header, tiles, ChannelVectors.of(new int[]{0}, f, f, f, f, f, i, i, new byte[0], f, i,
                0, 0, 1, 1, new int[2], i));
        }

        /** The ground and water of a form as the game reads them. An unowned column reads the base. */
        Terrain surface(StoredForm form) {
            var reader = new FluvialReader(form.header, form.source(), form.vectors);
            int stride = World.gcd(bx - 1, bz - 1);
            var out = new Terrain(new RegionalSpill.Grid(0, 0, stride, (bx - 1) / stride, (bz - 1) / stride), 0);
            var block = new BlockSample();
            for (int z = 0; z < bz; z++) {
                for (int x = 0; x < bx; x++) {
                    reader.sample(x, z, height(x, z), block);
                    if (!block.owned) out.dry(out.at(x, z), height(x, z));
                    else if (Double.isNaN(block.water)) out.dry(out.at(x, z), (float) block.height);
                    else out.wet(out.at(x, z), (float) block.height, (float) block.water);
                }
            }
            return out;
        }
    }

    /**
     * Runs the outlet rounds and returns the most a column stands above both the restored ground before the
     * rounds and the planed ground, and the columns that keep more than a block of lift, of which the guard
     * must leave the given number: with no tolerance it would take more. The measures are printed before they
     * are judged.
     */
    private static float[] released(String name, Trenched w, int least) {
        w.limit();
        Terrain planed = w.surface(w.under), before = w.surface(w.uncapped), after = w.surface(w.capped);
        float worst = 0;
        int above = 0, lifted = 0, kept = 0, ax = -1, az = -1;
        for (int z = 0; z < w.bz; z++) {
            for (int x = 0; x < w.bx; x++) {
                int p = after.at(x, z);
                if (planed.type[p] != SpillCases.DRY || before.type[p] != SpillCases.DRY || after.type[p] != SpillCases.DRY) continue;
                if (before.ground[p] > planed.ground[p] + 1) lifted++;
                if (after.ground[p] > planed.ground[p] + 1) kept++;
                float raise = after.ground[p] - Math.max(before.ground[p], planed.ground[p]);
                if (raise > 1e-3f) above++;
                if (raise > worst) {
                    worst = raise;
                    ax = x;
                    az = z;
                }
            }
        }
        var r = w.restoration;
        System.out.printf(Locale.ROOT, "D257 RAISE %s | above both=%.4f at (%d,%d) on %d columns | lifted before=%d after=%d | "
            + "released=%d rounds=%d nodes without lift=%d of %d booked=%.4f guarded=%d%n", name, worst, ax, az, above, lifted,
            kept, r.outletsReleased, r.outletRounds, r.nodesWithoutLift, r.retractedNodes, r.largestRaise, r.raiseColumns);
        require(kept >= least, name + ": the guard takes more lift than the tolerance asks for | columns that keep more "
            + "than a block=" + kept + " of " + lifted);
        require(r.outletsReleased > 0 && r.outletsLeft == 0 && !r.outletLiftCleared && r.outletsRemovedFor == 0,
            name + ": the trench is released and the rounds end by themselves | " + r.asMap(1));
        float deepest = deepestNew(planed, after);
        require(deepest <= LIMIT, name + ": the restored ground still closes a hollow " + deepest + " deep");
        require(worst <= 0.25f + 1e-3f, name + ": a column stands " + worst + " above both forms at (" + ax + "," + az
            + ") | columns above both=" + above);
        require(r.largestRaise <= 0.25 + 1e-3 && r.largestRaise >= worst - 1e-3,
            name + ": the raise booked bounds the raise measured | booked=" + r.largestRaise + " measured=" + worst);
        require(r.raiseColumns > 0, name + ": no column stood above both, so the case does not reach the guard");
        return new float[]{worst, above, lifted, kept, r.outletsReleased, r.outletRounds, r.raiseColumns};
    }

    /**
     * A floodplain valley to the sea. The block base has a trench along it that the lattice does not have, as a
     * tile filter can cut one. The planed floor buries the trench. The restoration lifts the trench nodes by
     * half a block downstream of the split, which takes their floor away: the columns read into the trench,
     * below a spill level that did not rise, and are released. Upstream of the split the trench nodes are
     * lifted high, and the taper leaves lift on them beside the supports that are planed nodes again. A column
     * on both would stand above both the restored and the planed ground. The rounds take the supports of
     * such a column too, until none stands more than a quarter block above both.
     *
     * One node per 12 blocks, as in production: a trench 16 deep, the valley sides lifted by 16, the trench
     * nodes upstream by 64. Without the guard a column stands 0.74 above both, and 14,070 of the 34,347 lifted
     * columns keep more than a block. The guard takes the supports along the trench in five passes and leaves
     * 10,830: it follows the columns that stand above both and stops at ground below the restored one. A
     * guard without the tolerance of a quarter block would leave 9,990.
     */
    private static void raiseAtTwelve() {
        var w = new Trenched(41, 33, 12, 200);
        for (int j = 12; j <= 20; j++) {
            for (int i = 3; i <= 36; i++) w.valley(i, j, 50);
            for (int i = 37; i <= 39; i++) w.sea(i, j);
        }
        w.cut(96, 372, 186, 198, 16);
        for (int j = 12; j <= 20; j++) {
            for (int i = 8; i <= 31; i++) {
                boolean bed = j >= 15 && j <= 17;
                w.lifted[w.at(i, j)] = 50 + (bed ? (i >= 20 ? 0.5f : 64) : 16);
            }
        }
        float[] m = released("raise at spacing 12", w, 10500);
        System.out.printf(Locale.ROOT, "PASS D257 the raise guard at the production spacing | above both=%.3f on %.0f "
            + "columns, lifted before=%.0f after=%.0f released=%.0f rounds=%.0f guarded=%.0f%n", m[0], m[1], m[2], m[3], m[4],
            m[5], m[6]);
    }

    /**
     * The same valley with one node per block: a trench 6 deep, the valley sides not lifted, the trench nodes
     * upstream of the split by 32. Without the guard a column stands 1.19 above both. With it the lifted
     * nodes are so few that the releases of the later rounds take them all.
     */
    private static void raiseAtOne() {
        var w = new Trenched(65, 65, 1, 200);
        for (int z = 28; z <= 36; z++) {
            for (int x = 5; x <= 60; x++) w.valley(x, z, 50);
            for (int x = 61; x <= 62; x++) w.sea(x, z);
        }
        w.cut(20, 40, 31, 33, 6);
        for (int z = 31; z <= 33; z++) {
            for (int x = 20; x <= 40; x++) w.lifted[w.at(x, z)] = 50 + (x >= 30 ? 0.5f : 32);
        }
        float[] m = released("raise at spacing 1", w, 0);
        System.out.printf(Locale.ROOT, "PASS D257 the raise guard at one node per block | above both=%.3f on %.0f "
            + "columns, lifted before=%.0f after=%.0f released=%.0f rounds=%.0f guarded=%.0f%n", m[0], m[1], m[2], m[3], m[4],
            m[5], m[6]);
    }

    /**
     * The spacing-12 coastal release. Its only deep new pocket is in the plain. Four lattice columns to
     * the east the taper changes a still-restored bank, where the sea-level rule can turn a small
     * negative raw read into a half-block dry height. The witness shares no support with the release.
     */
    private static void coastalRaise() {
        var w = new Trenched(25, 18, 12, 50);
        for (int j = 0; j < w.nz; j++) {
            for (int i = 0; i <= 10; i++) w.valley(i, j, 50);
            for (int i = 11; i < w.nx; i++) {
                w.eroded[w.at(i, j)] = -2;
                w.lifted[w.at(i, j)] = -2;
            }
        }
        for (int j = 7; j <= 10; j++) {
            for (int i = 7; i <= 10; i++) w.lifted[w.at(i, j)] = 50.5f;
            for (int i = 11; i <= 14; i++) {
                w.valley(i, j, 0.25f);
                int node = w.at(i, j);
                w.erosion[node] = 1;
                w.lifted[node] += i % 2 == 0 ? 0.1875f : 0.21875f;
            }
        }
        for (int z = 0; z < w.bz; z++) {
            Arrays.fill(w.base, z * w.bx, z * w.bx + 132, 49);
            Arrays.fill(w.base, z * w.bx + 132, (z + 1) * w.bx, -2);
        }
        w.base[102 * w.bx + 102] = 41;
        w.base[102 * w.bx + 150] = 0.861f;
        boundedCoast("coastal taper", "PASS D260 the raise guard reads still-restored coastal supports", w, 150, 102, false);
    }

    /** The wet-inlet case without a route, with a low bank just beyond its removal. */
    private static void removalRaise() {
        var w = new Trenched(65, 65, 1, 200);
        for (int z = 30; z <= 34; z++) {
            for (int x = 20; x <= 60; x++) w.sea(x, z);
        }
        for (int z = 0; z < w.nz; z++) {
            if (z >= 26 && z <= 38) {
                for (int x = 16; x <= 39; x++) w.lifted[w.at(x, z)] += 1.5f;
            }
            for (int x = 40; x <= 49; x++) w.lifted[w.at(x, z)] += 10;
        }
        for (int z = 11; z <= 14; z++) {
            for (int x = 29; x <= 32; x++) {
                w.valley(x, z, 0.25f);
                int node = w.at(x, z);
                w.erosion[node] = 1;
                w.lifted[node] += z == 12 ? 0.1875f : 0.21875f;
            }
        }
        w.cut(0, 0, 0, 0, 0);
        for (int z = 7; z <= 13; z++) Arrays.fill(w.base, z * w.bx + 27, z * w.bx + 34, -2);
        w.base[12 * w.bx + 30] = 0.865f;
        boundedCoast("removal raise", "PASS D260 the raise guard bounds a removal", w, 30, 12, true);
    }

    private static void boundedCoast(String name, String marker, Trenched w, int x, int z, boolean removal) {
        w.limit();
        Terrain planed = w.surface(w.under), before = w.surface(w.uncapped), after = w.surface(w.capped);
        float worst = 0;
        for (int p = 0; p < after.ground.length; p++) {
            if (after.type[p] == SpillCases.DRY && before.type[p] == SpillCases.DRY && planed.type[p] == SpillCases.DRY) {
                worst = Math.max(worst, after.ground[p] - Math.max(planed.ground[p], before.ground[p]));
            }
        }
        int p = after.at(x, z);
        float a = planed.ground[p], b = before.ground[p], c = after.ground[p];
        var book = w.restoration.asMap(1);
        int guarded = (int) book.get("outletRaiseColumns");
        double booked = (double) book.get("outletLargestRaise");
        System.out.printf(Locale.ROOT, "D260 RAISE %s | planed=%.4f first=%.4f after=%.4f max=%.4f "
            + "guarded=%d booked=%.4f released=%d removed=%d%n", name, a, b, c, worst, guarded, booked,
            w.restoration.outletsReleased, w.restoration.outletsRemovedFor);
        require(planed.type[p] == SpillCases.DRY && before.type[p] == SpillCases.DRY && after.type[p] == SpillCases.DRY
            && Math.abs(a - 0.115f) < 0.006f && Math.abs(b - 0.063f) < 0.006f,
            name + ": the witness is dry and starts near sea level");
        require((removal ? w.restoration.outletsRemovedFor : w.restoration.outletsReleased) > 0
            && w.restoration.outletsLeft == 0 && !w.restoration.outletLiftCleared,
            name + ": the outlet step ran and its confirming measure passed | " + book);
        require(c - Math.max(a, b) <= 0.25f && worst <= 0.25f,
            name + ": a dry column exceeds the raise bound | witness=" + c + " max=" + worst);
        require(guarded > 0 && booked <= 0.25 && booked >= worst - 1e-6,
            name + ": the raise guard books its interventions and residual raise | " + book);
        System.out.printf(Locale.ROOT, "%s | planed=%.4f first=%.4f after=%.4f max=%.4f guarded=%d booked=%.4f%n",
            marker, a, b, c, worst, guarded, booked);
    }

    /**
     * The deepest closure that the later surface made in ground that drained before or stood under water,
     * or grew in an old hollow by more than the closure depth. The outlet rounds must leave none deeper
     * than the limit.
     */
    private static float deepestNew(Terrain before, Terrain after) {
        float[] old = SpillCases.oracle(before), now = SpillCases.oracle(after);
        float worst = 0;
        for (int p = 0; p < now.length; p++) {
            if (after.type[p] != SpillCases.DRY) continue;
            // A column that was not dry before had no hollow, as the join counts it.
            float was = before.type[p] == SpillCases.DRY ? old[p] - before.ground[p] : 0, is = now[p] - after.ground[p];
            if (was > 0.5f && is - was <= 0.5f) continue;
            worst = Math.max(worst, is);
        }
        return worst;
    }

    private static int raised(Terrain before, Terrain after) {
        int count = 0;
        for (int p = 0; p < before.ground.length; p++) {
            if (before.type[p] == SpillCases.DRY && after.type[p] == SpillCases.DRY && after.ground[p] > before.ground[p] + 1e-4f) count++;
        }
        return count;
    }

    private static void confirmed(String name, World w, Terrain planed, Terrain left) {
        var r = w.restoration;
        require(r.outletsLeft == 0 && !r.outletLiftCleared, name + ": the rounds must end by themselves | " + r.asMap(1));
        float deepest = deepestNew(planed, left);
        require(deepest <= LIMIT, name + ": the restored ground still closes a hollow " + deepest + " deep");
    }

    /**
     * A plain at 60 with a valley five columns wide at 50 that falls to the sea. The restoration lifts the
     * plain and the valley by 40 and leaves the head of the valley, which the lifted valley then closes.
     */
    private static void plateau() {
        var w = new World(129, 60);
        for (int z = 62; z <= 66; z++) {
            for (int x = 5; x <= 123; x++) w.ground(x, z, 50);
            for (int x = 124; x <= 126; x++) w.ground(x, z, -1);
        }
        for (int z = 8; z <= 120; z++) {
            for (int x = 1; x <= 120; x++) {
                if (z < 62 || z > 66 || x < 5 || x > 15) w.lift(x, z, 40);
            }
        }
        w.limit();
        Terrain planed = w.surface(w.under), before = w.surface(w.uncapped), after = w.surface(w.capped);
        require(deepestNew(planed, before) > 30, "the lifted valley must close its head");
        confirmed("plateau", w, planed, after);
        var r = w.restoration;
        require(r.outletRounds == 2 && r.outletWholeRounds == 0 && r.outletsRemovedFor == 0 && r.outletsBlocked == 0
            && r.outletsUnresolved == 0, "plateau: one retraction and one confirming measure | " + r.asMap(1));
        require(raised(before, after) == 0, "plateau: a retraction raised a column");
        // The restored ground beside the reopened valley rises no steeper than the slope limit. The sides of
        // the eroded valley itself are not restored ground.
        float steepest = 0;
        int ramp = 0;
        for (int z = 9; z < 119; z++) {
            for (int x = 20; x < 110; x++) {
                int p = after.at(x, z);
                if (w.eroded[w.at(x, z)] != 60 || !(after.ground[p] > 60.5f)) continue;
                for (int q : new int[]{after.at(x + 1, z), after.at(x, z + 1)}) {
                    if (w.eroded[q] != 60 || !(after.ground[q] > 60.5f)) continue;
                    steepest = Math.max(steepest, Math.abs(after.ground[q] - after.ground[p]));
                    if (after.ground[p] < 99) ramp++;
                }
            }
        }
        require(ramp > 1000 && steepest <= 0.75f, "plateau: the sides of the cut stand steeper than the slope limit | steepest="
            + steepest + " ramp=" + ramp);
        System.out.printf(Locale.ROOT, "PASS D238 belt outlet through a lifted plateau | rounds=%d retracted=%d largest=%.2f "
            + "steepest=%.3f raised=0%n", r.outletRounds, r.retractedNodes, r.largestRetraction, steepest);
    }

    /**
     * A valley between two plains lifted by 40. South of row 44 the lift is a quarter of a block, as at the
     * fringe of a restoration. The slope rule reaches that fringe from the retracted valley and takes its
     * lift, but a node that only the taper lowers keeps one raster step of it and stays restored ground.
     * Only the supports of the route are planed nodes again.
     */
    private static void fringe() {
        var w = new World(65, 60);
        for (int z = 30; z <= 34; z++) {
            for (int x = 5; x <= 60; x++) w.ground(x, z, 50);
            for (int x = 61; x <= 62; x++) w.ground(x, z, -1);
        }
        for (int z = 0; z < 65; z++) {
            for (int x = 1; x <= 58; x++) {
                if (z < 30 || z > 34 || x < 5 || x > 15) w.lift(x, z, z > 44 ? 0.25f : 40);
            }
        }
        w.limit();
        Terrain planed = w.surface(w.under), before = w.surface(w.uncapped), after = w.surface(w.capped);
        require(deepestNew(planed, before) > 30, "the lifted valley must close its head");
        confirmed("fringe", w, planed, after);
        require(raised(before, after) == 0, "fringe: a retraction raised a column");
        var r = w.restoration;
        int route = w.at(40, 32), beside = w.at(40, 50);
        float left = after.ground[after.at(40, 50)] - 60;
        require(r.changed[route] == 0 && r.changed[beside] != 0 && left > 0 && left < 0.1f,
            "fringe: a node beside a support stays restored ground | route=" + r.changed[route] + " beside="
                + r.changed[beside] + " lift left=" + left);
        System.out.printf(Locale.ROOT, "PASS D238 the taper leaves a raster step of lift at the fringe | lift left=%.4f "
            + "without lift=%d of %d%n", left, r.nodesWithoutLift, r.retractedNodes);
    }

    /**
     * An old hollow three blocks deep behind a sill. The restoration lifts the sill and the valley below it
     * by a block and a half, which deepens the hollow beyond the limit. A lift this low returns over four
     * nodes beside the retracted supports: the slope limit alone would let it return in three.
     */
    private static void shallowLift() {
        var w = new World(65, 200);
        // The hollow is five rows wide. Its sill and the valley below it are 25 rows wide.
        for (int z = 20; z <= 44; z++) {
            if (z >= 30 && z <= 34) {
                for (int x = 5; x <= 15; x++) w.ground(x, z, 50);
            }
            for (int x = 16; x <= 17; x++) w.ground(x, z, 53);
            for (int x = 18; x <= 58; x++) w.ground(x, z, 50);
            for (int x = 59; x <= 61; x++) w.ground(x, z, -1);
        }
        // The lift does not depend on the row, so no row reads a weaker lift than its nodes carry.
        for (int z = 0; z < 65; z++) {
            for (int x = 16; x <= 55; x++) w.lift(x, z, 1.5f);
        }
        w.limit();
        Terrain planed = w.surface(w.under), before = w.surface(w.uncapped), after = w.surface(w.capped);
        require(deepestNew(planed, before) > LIMIT, "the lifted sill must deepen the old hollow beyond the limit");
        confirmed("shallow lift", w, planed, after);
        require(raised(before, after) == 0, "shallow lift: a retraction raised a column");
        // Along the sill, the last row that reads no lift lies one row inside the supports of the route. The
        // node three beside the supports keeps three quarters of its lift, and from the fourth on all of it.
        int last = -1;
        for (int z = 20; z <= 44; z++) {
            if (after.ground[after.at(17, z)] - 53 < 0.01f) last = z;
        }
        require(last >= 29 && last <= 38, "shallow lift: the sill must lose its lift on the route | last row=" + last);
        float three = after.ground[after.at(17, last + 4)] - 53, beyond = after.ground[after.at(17, last + 6)] - 53;
        require(Math.abs(beyond - 1.5f) < 0.05f && three > 1.0f && three < 1.25f,
            "shallow lift: the lift returns over four nodes | three nodes beside=" + three + " beyond=" + beyond);
        System.out.printf(Locale.ROOT, "PASS D238 a low lift returns over four nodes beside a retraction | rounds=%d three=%.3f "
            + "beyond=%.3f%n", w.restoration.outletRounds, three, beyond);
    }

    /** An old hollow two blocks deep whose floor is lifted by 10, from the given column on, and whose valley by 40. */
    private static World liftedHollow(int from) {
        var w = new World(65, 200);
        for (int z = 30; z <= 34; z++) {
            for (int x = 5; x <= 15; x++) w.ground(x, z, 50);
            for (int x = 16; x <= 18; x++) w.ground(x, z, 52);
            for (int x = 19; x <= 60; x++) w.ground(x, z, 50);
            for (int x = 61; x <= 62; x++) w.ground(x, z, -1);
        }
        for (int z = 0; z < 65; z++) {
            for (int x = from; x <= 15; x++) w.lift(x, z, 10);
            for (int x = 16; x <= 58; x++) w.lift(x, z, 40);
        }
        return w;
    }

    /**
     * The floor of the old hollow is lifted from the edge of the world, so it reads 60 everywhere. The first
     * round keeps the lifted floor and retracts the valley to it. That takes the floor beside the sill down,
     * so the second round retracts the route to the old spill level: the share kept then scales the share
     * kept before, and the valley stands at the old spill level, not at the planed ground.
     */
    private static void twoRounds() {
        var w = liftedHollow(0);
        w.limit();
        Terrain planed = w.surface(w.under), before = w.surface(w.uncapped), after = w.surface(w.capped);
        require(deepestNew(planed, before) > 30, "the lifted valley must deepen the old hollow");
        confirmed("two rounds", w, planed, after);
        require(raised(before, after) == 0, "two rounds: a retraction raised a column");
        var r = w.restoration;
        // The routes run along the first row of the valley, so the row after it has all its supports on them.
        float valley = after.ground[after.at(35, 31)];
        require(r.outletRounds == 3 && Math.abs(valley - 52) < 0.01f,
            "two rounds: the valley keeps a twentieth of its lift and stands at the old spill level | rounds="
                + r.outletRounds + " valley=" + valley);
        System.out.printf(Locale.ROOT, "PASS D238 a second retraction scales the share kept by the first | rounds=3 valley=%.3f%n",
            valley);
    }

    /**
     * The same hollow with its floor lifted from its own first column. That column reads the lift blurred to
     * 58.33, the lowest ceiling of the hollow, which lies between two steps of the stored raster. The nodes
     * scaled to it round up, their columns stand above the limit, and the second pass takes all lift from
     * their supports: the route is the planed valley again after one retraction.
     */
    private static void offTheRaster() {
        var w = liftedHollow(5);
        w.limit();
        Terrain planed = w.surface(w.under), before = w.surface(w.uncapped), after = w.surface(w.capped);
        confirmed("off the raster", w, planed, after);
        require(raised(before, after) == 0, "off the raster: a retraction raised a column");
        var r = w.restoration;
        float valley = after.ground[after.at(35, 31)];
        require(r.outletRounds == 2 && valley == 50.0f && r.outletsBlocked == 0 && r.nodesWithoutLift > 0,
            "off the raster: the second pass takes the lift of a column that rounds above its limit | rounds="
                + r.outletRounds + " valley=" + valley + " " + r.asMap(1));
        System.out.printf(Locale.ROOT, "PASS D238 a limit between two raster steps ends in the second pass | rounds=2 valley=%.3f "
            + "without lift=%d of %d%n", valley, r.nodesWithoutLift, r.retractedNodes);
    }

    /**
     * Ten routes to the sea, 20 rows apart, between walls, each one row wide and lifted by 9, which reads as
     * 6. Every route but the first has a floor strip three rows from the route before it, behind a wall,
     * that drains down a channel of its own. A retraction lowers the ground beside it for 18 rows: the strip
     * of the next route, and nothing of the routes after that. The channel then closes the lowered strip,
     * so each round opens one hollow and makes the next: more measures than the ordinary rounds allow. The
     * later retractions are whole: they leave no lift on their routes, where an ordinary retraction keeps
     * the lift up to the limit. Every height is on the stored raster.
     */
    private static void chain() {
        int pockets = 9;
        var w = new World(257, 200);
        for (int k = 0; k <= pockets; k++) {
            int row = 10 + 20 * k;
            for (int x = k == 0 ? 30 : 60; x <= 240; x++) {
                // A sixteenth of a block down every 32 columns.
                w.ground(x, row, 50 - (x >> 5) / 16.0f);
                w.lift(x, row, 9);
            }
            for (int x = 241; x <= 250; x++) w.ground(x, row, 49.5f);
            for (int x = 251; x <= 253; x++) w.ground(x, row, -1);
            if (k == 0) {
                for (int x = 5; x < 30; x++) w.ground(x, row, 50.125f);
            } else {
                int strip = row - 17;
                for (int x = 60; x <= 120; x++) {
                    w.ground(x, strip, 50);
                    w.lift(x, strip, 9);
                }
                for (int z = strip + 1; z < row; z++) {
                    w.ground(60, z, 49.9375f);
                    w.lift(60, z, 9);
                }
            }
        }
        w.limit();
        Terrain planed = w.surface(w.under), before = w.surface(w.uncapped), after = w.surface(w.capped);
        confirmed("chain", w, planed, after);
        require(raised(before, after) == 0, "chain: a retraction raised a column");
        var r = w.restoration;
        // One measure for the head of the first route, one for every strip, and the confirming one.
        require(r.outletRounds == pockets + 2 && r.outletWholeRounds == r.outletRounds - 8
            && r.outletsRemovedFor == 0, "chain: more measures than the ordinary rounds, the later ones whole | " + r.asMap(1));
        // The most lift left on the second route, retracted in an ordinary round, and on the last, in a whole one.
        float early = 0, late = 0;
        for (int x = 100; x <= 230; x++) {
            early = Math.max(early, after.ground[after.at(x, 30)] - planed.ground[planed.at(x, 30)]);
            late = Math.max(late, after.ground[after.at(x, 10 + 20 * pockets)] - planed.ground[planed.at(x, 10 + 20 * pockets)]);
        }
        require(early > 0.05f && late < 0.005f, "chain: the last routes lose all their lift | early=" + early + " late=" + late);
        System.out.printf(Locale.ROOT, "PASS D238 a chain of hollows needs more rounds than the ordinary ones | rounds=%d whole=%d "
            + "early=%.3f late=%.3f%n", r.outletRounds, r.outletWholeRounds, early, late);
    }

    /**
     * The restoration lifts the sea columns the valley drained to, so its hollow has no route: the old way
     * out is dry ground now. The lift around the hollow goes, round by round, until the sea is back.
     */
    private static void liftedSea() {
        var w = new World(65, 200);
        for (int z = 30; z <= 34; z++) {
            for (int x = 5; x <= 38; x++) w.ground(x, z, 50);
            for (int x = 39; x <= 44; x++) w.ground(x, z, -1);
        }
        for (int z = 0; z < 65; z++) {
            for (int x = 16; x <= 44; x++) w.lift(x, z, 40);
        }
        w.limit();
        Terrain planed = w.surface(w.under), before = w.surface(w.uncapped), after = w.surface(w.capped);
        require(deepestNew(planed, before) > 30, "the lifted sea must close the valley");
        confirmed("lifted sea", w, planed, after);
        var r = w.restoration;
        require(r.outletsUnresolved > 0 && r.outletsRemovedFor > 0 && r.outletColumns == 0,
            "lifted sea: the hollow has no route, so the lift around it goes | " + r.asMap(1));
        require(after.type[after.at(41, 32)] == SpillCases.WET, "lifted sea: the sea is back");
        System.out.printf(Locale.ROOT, "PASS D238 a hollow without a route loses the lift around it | rounds=%d unresolved=%d "
            + "removedFor=%d%n", r.outletRounds, r.outletsUnresolved, r.outletsRemovedFor);
    }

    /**
     * A sea inlet five columns wide between high ground. The restoration lifts its mouth by ten blocks, on a
     * ridge across the whole world, and the floor behind the mouth by a block and a half. The floor then
     * stands dry, eight and a half blocks below the lifted mouth. Its columns were under the sea before, so
     * they had no hollow and count as open ground that the restoration closed. The water they drained to is
     * dry ground now, so they have no route: the lift around them goes and the sea is back. Beside the
     * removal the ridge stands on its slope of half a block per block.
     */
    private static void liftedInlet() {
        var w = new World(65, 200);
        for (int z = 30; z <= 34; z++) {
            for (int x = 20; x <= 60; x++) w.ground(x, z, -1);
        }
        for (int z = 0; z < 65; z++) {
            if (z >= 26 && z <= 38) {
                for (int x = 16; x <= 39; x++) w.lift(x, z, 1.5f);
            }
            for (int x = 40; x <= 49; x++) w.lift(x, z, 10);
        }
        w.limit();
        Terrain planed = w.surface(w.under), before = w.surface(w.uncapped), after = w.surface(w.capped);
        int floor = planed.at(30, 32);
        require(planed.type[floor] == SpillCases.WET && before.type[floor] == SpillCases.DRY
            && deepestNew(planed, before) > 8, "the lifted mouth must close the inlet floor it lifted dry | "
            + deepestNew(planed, before));
        confirmed("lifted inlet", w, planed, after);
        var r = w.restoration;
        require(r.outletsUnresolved > 0 && r.outletsRemovedFor == r.outletsUnresolved && r.outletColumns == 0
            && r.outletRounds == 2, "lifted inlet: the old sea has no route, so the lift around it goes | " + r.asMap(1));
        // The removal reaches 16 nodes from the inlet, to row 14. Row 5 lies nine nodes beyond it.
        float ridge = after.ground[after.at(45, 5)];
        require(after.type[floor] == SpillCases.WET && after.type[after.at(45, 32)] == SpillCases.WET
            && Math.abs(ridge - 204.5f) < 0.01f, "lifted inlet: the sea is back and the ridge beside the removal stands on its slope | ridge="
            + ridge);
        System.out.printf(Locale.ROOT, "PASS D244 a sea inlet lifted dry behind a restored rim is an origin | rounds=%d "
            + "unresolved=%d removedFor=%d%n", r.outletRounds, r.outletsUnresolved, r.outletsRemovedFor);
    }

    /**
     * Two sites in different spill panels, measured in the same round.
     *
     * West: a valley whose head the restored valley closes. It has a route, and the retraction opens it.
     *
     * East: a floor that the planed form reads six blocks above the lattice, drained by a valley at that
     * height. The restoration lifts its nodes by half a block. A node with restored ground is no floor, so
     * the columns read five and a half blocks lower than before, in a pit below a spill level that did not
     * rise. No rim can be retracted for them: their supports lose the lift and are planed floor again.
     *
     * The answer of the release must hold the panels of the retraction before it, or the next measure
     * takes the opened valley for closed. A mesa ten nodes from the floor keeps its lift: only the supports
     * of the sunken columns are given up, not their surroundings.
     */
    private static void sunkenFloor() {
        var w = new World(641, 65, 200);
        for (int z = 30; z <= 34; z++) {
            for (int x = 5; x <= 60; x++) w.ground(x, z, 50);
            for (int x = 61; x <= 62; x++) w.ground(x, z, -1);
        }
        for (int z = 0; z < 65; z++) {
            for (int x = 16; x <= 58; x++) w.lift(x, z, 40);
        }
        for (int z = 22; z <= 42; z++) {
            for (int x = 540; x <= 570; x++) {
                w.ground(x, z, 50);
                w.floor[w.at(x, z)] = 6;
                w.lift(x, z, 0.5f);
            }
        }
        for (int z = 30; z <= 34; z++) {
            for (int x = 571; x <= 600; x++) w.ground(x, z, 56);
            for (int x = 601; x <= 603; x++) w.ground(x, z, -1);
        }
        for (int z = 3; z <= 12; z++) {
            for (int x = 540; x <= 570; x++) w.lift(x, z, 3);
        }
        w.limit();
        Terrain planed = w.surface(w.under), before = w.surface(w.uncapped), after = w.surface(w.capped);
        int pit = planed.at(555, 32), head = planed.at(10, 32), mesa = planed.at(555, 8);
        require(planed.ground[pit] == 56.0f && before.ground[pit] == 50.5f, "the restored floor must read below the planed one | planed="
            + planed.ground[pit] + " restored=" + before.ground[pit]);
        float[] old = SpillCases.oracle(planed), closed = SpillCases.oracle(before);
        require(closed[pit] <= old[pit] && closed[pit] - before.ground[pit] > LIMIT && closed[head] - before.ground[head] > 30,
            "a pit below a spill level that did not rise, and a closed valley head | pit level " + old[pit] + " -> "
                + closed[pit] + " head depth=" + (closed[head] - before.ground[head]));
        confirmed("sunken floor", w, planed, after);
        var r = w.restoration;
        require(r.outletsReleased == 31 * 21 && r.outletsRemovedFor == 0 && r.outletsUnresolved == 0,
            "sunken floor: every column of the floor is released once, and no surroundings lose their lift | " + r.asMap(1));
        require(r.outletRounds == 2 && r.outletColumns > 0,
            "sunken floor: the measure after the release sees the retraction of its round and confirms | " + r.asMap(1));
        int different = 0;
        for (int z = 14; z <= 50; z++) {
            for (int x = 530; x <= 610; x++) {
                if (after.ground[after.at(x, z)] != planed.ground[planed.at(x, z)]) different++;
            }
        }
        require(different == 0 && after.ground[mesa] == before.ground[mesa] && before.ground[mesa] == 203.0f,
            "sunken floor: the released floor reads as planed and the mesa beside it keeps its lift | columns that differ="
                + different + " mesa=" + after.ground[mesa]);
        require(Math.abs(after.ground[after.at(35, 31)] - 50) < 0.01f, "sunken floor: the route of the valley head is open | "
            + after.ground[after.at(35, 31)]);
        System.out.printf(Locale.ROOT, "PASS D244 a floor sunk by the restoration is released in the round of a retraction | "
            + "rounds=%d released=%d limited=%d%n", r.outletRounds, r.outletsReleased, r.outletColumns);
    }

    /**
     * The planed form reads lower than the lattice says along the valley, as a floor or a band can make it.
     * One block lower: scaling the lift leaves the valley above its limit, and the second pass takes the
     * rest. Six blocks lower: no retraction opens the hollow, so the lift around it goes, then all of it,
     * and the stage reports the columns that stay closed.
     */
    private static void lowerPlaned() {
        var w = lowered(1);
        w.limit();
        Terrain after = w.surface(w.capped);
        var r = w.restoration;
        float valley = after.ground[after.at(30, 31)];
        require(r.outletsLeft == 0 && !r.outletLiftCleared && r.outletsBlocked == 0 && Math.abs(valley - 50) < 0.01f,
            "lower planed form: the second pass takes the lift that scaling left above the limit | valley=" + valley
                + " " + r.asMap(1));

        var broken = lowered(6);
        String report = null;
        try {
            broken.limit();
        } catch (IllegalStateException violation) {
            report = violation.getMessage();
        }
        r = broken.restoration;
        require(report != null && report.startsWith("Belt outlets: " + r.outletsLeft + " columns stay closed")
            && r.outletsLeft > 0 && r.outletLiftCleared && r.outletsBlocked > 0 && r.outletsRemovedFor > 0,
            "lower planed form: a hollow that no retraction opens is reported | " + report + " " + r.asMap(1));
        System.out.printf(Locale.ROOT, "PASS D238 the second pass, and a hollow no retraction opens | valley=%.3f blocked=%d "
            + "left=%d cleared=%b%n", valley, r.outletsBlocked, r.outletsLeft, r.outletLiftCleared);
    }

    /** An old hollow two blocks deep whose valley the planed form reads lower than the eroded lattice. */
    private static World lowered(float by) {
        var w = new World(65, 200);
        for (int z = 30; z <= 34; z++) {
            for (int x = 5; x <= 15; x++) w.ground(x, z, 50);
            for (int x = 16; x <= 18; x++) w.ground(x, z, 52);
            for (int x = 19; x <= 60; x++) w.ground(x, z, 49 + by);
            for (int x = 61; x <= 62; x++) w.ground(x, z, -1);
            for (int x = 19; x <= 60; x++) w.below[w.at(x, z)] = by;
        }
        for (int z = 0; z < 65; z++) {
            for (int x = 16; x <= 58; x++) w.lift(x, z, 40);
        }
        return w;
    }
}
