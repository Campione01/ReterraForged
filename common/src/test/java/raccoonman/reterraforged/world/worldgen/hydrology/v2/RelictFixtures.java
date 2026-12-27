package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Fixtures of revision 5c, part 2: relict reaches in the stored form and the read layer, the asymmetric banks of a bend
 * and the lake strip. Hand-drawn vectors on the flat stored forms of {@link GateFixtures}, and the synthetic island for
 * the stored form the solver builds. Every line has a mutant in tools\mutants-5c2.json of the 5c lab lane.
 */
public final class RelictFixtures {
    private static int passed;
    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        long t0 = System.nanoTime();
        parameters();
        wetted();
        dryReaches();
        vectorRules();
        bend();
        lakeStrip();
        island();
        System.out.println(passed + " passed, " + failures.size() + " failed in " + String.format(Locale.ROOT, "%.1f", (System.nanoTime() - t0) / 1e9) + " s");
        for (String f : failures) System.out.println("FAILED: " + f);
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    static void report(String name, boolean ok, String detail) {
        System.out.println((ok ? "PASS " : "FAIL ") + name + (detail.isEmpty() ? "" : "  [" + detail + "]"));
        if (ok) passed++;
        else failures.add(name);
    }

    static String f(String fmt, Object... a) {
        return String.format(Locale.ROOT, fmt, a);
    }

    /** A hand-drawn reach with one depth on all its vertices. */
    static GateFixtures.Drawn deep(GateFixtures.Drawn d, double depth) {
        for (double[] p : d.v) p[4] = depth;
        return d;
    }

    /** The drawn streams as vectors with relict kinds: kind[s] 0 for active streams (first), parent[s] the stream a relict
     * came from. Closed relicts end closed; an open branch joins its parent. */
    static ChannelVectors vectors(StoredForm f, byte[] kind, int[] parent, GateFixtures.Drawn... streams) {
        ChannelVectors v = GateFixtures.drawnVectors(f, streams);
        int m = streams.length;
        int[] receiving = new int[m];
        byte[] end = new byte[m];
        float[] age = new float[m];
        for (int s = 0; s < m; s++) {
            boolean relict = kind[s] != ChannelVectors.KIND_ACTIVE;
            boolean open = kind[s] == ChannelVectors.KIND_OPEN_BRANCH;
            receiving[s] = open ? parent[s] : -1;
            end[s] = !relict ? ChannelVectors.END_OCEAN : open ? ChannelVectors.END_JOIN : ChannelVectors.END_CLOSED;
            age[s] = relict ? 0.1f : 0f;
        }
        return ChannelVectors.of(v.start, v.x, v.z, v.water, v.depth, v.width, v.order, receiving, end, kind, parent, age, v.lakeLevel,
            v.lakeNodes, v.indexOriginX, v.indexOriginZ, v.cellsX, v.cellsZ, v.cellStart, v.cellSegment);
    }

    static final byte A = ChannelVectors.KIND_ACTIVE;

    // The reaches of the first form: an active river along z = 600, an oxbow of three legs north of it, a wetland with
    // water, a dry wetland, a paleochannel whose stored level stands above the ground (so a rule that read it would show).
    static GateFixtures.Drawn river() {
        return new GateFixtures.Drawn().at(200, 600, 100.0, 10).to(800, 600, 99.4, 10, 4.0);
    }

    static GateFixtures.Drawn oxbow() {
        return new GateFixtures.Drawn().at(440, 560, 99.0, 10).to(440, 480, 99.0, 10, 4.0).to(560, 480, 99.0, 10, 4.0).to(560, 560, 99.0, 10, 4.0);
    }

    static GateFixtures.Drawn wetland(double depth, double z) {
        return deep(new GateFixtures.Drawn().at(250, z, 99.3, 8).to(330, z, 99.3, 8, 4.0), depth);
    }

    static GateFixtures.Drawn paleo() {
        return deep(new GateFixtures.Drawn().at(650, 520, 105.0, 10).to(760, 520, 105.0, 10, 4.0), 1.5);
    }

    static double uneven(double x, double z) {
        return 98.0 + (((int) x * 31 + (int) z * 17) & 7) * 0.5;
    }

    static void parameters() {
        ReadParameters rp = ReadParameters.stored();
        boolean off = !rp.asMap().containsKey("bendAsymmetry") && !rp.asMap().containsKey("lakeStrip") && rp.asMap().size() == 23;
        rp.set("bendAsymmetry", "0.5").set("lakeStrip", "2");
        boolean on = Double.valueOf(0.5).equals(rp.asMap().get("bendAsymmetry")) && Double.valueOf(2.0).equals(rp.asMap().get("lakeStrip"))
            && rp.asMap().size() == 25 && rp.copy().bendAsymmetry == 0.5 && rp.copy().lakeStrip == 2.0;
        report("read parameters: bendAsymmetry and lakeStrip are listed only when set", off && on, rp.asMap().size() + " listed when set");
        StoredForm flat = GateFixtures.flatForm(0, null, 0.0, 0f);
        int refused = 0;
        for (String[] bad : new String[][] { { "bendAsymmetry", "1.5" }, { "bendAsymmetry", "-0.1" }, { "lakeStrip", "9" }, { "lakeStrip", "-1" } }) {
            try {
                GateFixtures.readerWith(flat, flat.vectors, bad[0], bad[1]);
            } catch (IllegalArgumentException e) {
                refused++;
            }
        }
        report("read parameters: values outside their range are refused", refused == 4, refused + " of 4 refused");
    }

    static void wetted() {
        StoredForm flat = GateFixtures.flatForm(0, null, 0.0, 0f);
        ChannelVectors v = vectors(flat, new byte[] { A, ChannelVectors.KIND_OXBOW, ChannelVectors.KIND_WETLAND }, new int[] { -1, 0, 0 }, river(), oxbow(),
            wetland(1.0, 520));
        FluvialReader r = GateFixtures.readerWith(flat, v);
        BlockSample s = new BlockSample();
        int oxbowBlocks = 0, wrong = 0;
        double shallowest = Double.MAX_VALUE, deepest = 0.0;
        for (int z = 460; z <= 580; z++) {
            for (int x = 420; x <= 580; x++) {
                r.sample(x, z, 101.0, s);
                if (s.landform != BlockSample.OXBOW) continue;
                oxbowBlocks++;
                if ((float) s.water != 99.0f || s.relict != 1 || s.stream != 1 || s.height != s.bed || !s.absolute) wrong++;
                shallowest = Math.min(shallowest, s.water - s.bed);
                deepest = Math.max(deepest, s.water - s.bed);
            }
        }
        r.sample(500, 480, 101.0, s);
        boolean centre = s.landform == BlockSample.OXBOW && (float) s.water == 99.0f;
        report("oxbow: the blocks of its band are OXBOW at its one level, with its relict id", centre && oxbowBlocks > 2000 && wrong == 0,
            oxbowBlocks + " blocks, " + wrong + " off");
        double centreDepth = s.water - s.bed;
        report("oxbow: the bed lies under the level by the stored depth at the centre, one block at the edge",
            Math.abs(centreDepth - 2.0) < 0.05 && shallowest >= 1.0 - 1e-9 && shallowest < 1.5 && deepest <= 2.0 + 1e-9,
            f("centre %.3f, shallowest %.3f, deepest %.3f", centreDepth, shallowest, deepest));
        r.sample(200, 520, 101.0, s);
        boolean away = s.relict == -1 && Double.isNaN(s.water);
        r.sample(400, 600, 101.0, s);
        report("an active channel block has no relict id", away && s.landform == BlockSample.CHANNEL && s.relict == -1 && s.stream == 0, "");

        int wetlandBlocks = 0, wetlandWrong = 0;
        for (int z = 505; z <= 535; z++) {
            for (int x = 240; x <= 340; x++) {
                r.sample(x, z, 101.0, s);
                if (s.landform != BlockSample.WETLAND) continue;
                wetlandBlocks++;
                if ((float) s.water != 99.3f || Math.abs(s.water - s.bed - 1.0) > 1e-9 || s.relict != 2) wetlandWrong++;
            }
        }
        report("wetland in a closed hollow: one block of water", wetlandBlocks > 400 && wetlandWrong == 0, wetlandBlocks + " blocks, " + wetlandWrong + " off");

        // sealed on uneven ground (98 .. 101.5 around water at 99 to 100): no dry 4-neighbour of relict water lies below it
        int pairs = 0, dips = 0;
        double worst = 0.0;
        int x0 = 230, z0 = 440, n = 360, m = 150;
        double[] h = new double[n * m];
        double[] wl = new double[n * m];
        byte[] cls = new byte[n * m];
        for (int j = 0; j < m; j++) {
            for (int i = 0; i < n; i++) {
                r.sample(x0 + i, z0 + j, uneven(x0 + i, z0 + j), s);
                h[j * n + i] = s.height;
                wl[j * n + i] = s.water;
                cls[j * n + i] = s.landform;
            }
        }
        for (int j = 0; j < m; j++) {
            for (int i = 0; i < n; i++) {
                int q = j * n + i;
                if (cls[q] != BlockSample.OXBOW && cls[q] != BlockSample.WETLAND) continue;
                for (int k = 0; k < 4; k++) {
                    int ii = i + (k == 0 ? 1 : k == 1 ? -1 : 0);
                    int jj = j + (k == 2 ? 1 : k == 3 ? -1 : 0);
                    if (ii < 0 || jj < 0 || ii >= n || jj >= m) continue;
                    int e = jj * n + ii;
                    if (!Double.isNaN(wl[e])) continue;
                    pairs++;
                    if (h[e] < wl[q] - 1e-9) {
                        dips++;
                        worst = Math.max(worst, wl[q] - h[e]);
                    }
                }
            }
        }
        report("relict water is sealed: no dry 4-neighbour below it on uneven ground", pairs > 600 && dips == 0, pairs + " pairs, " + dips
            + " below, worst " + f("%.3f", worst));
    }

    static void dryReaches() {
        StoredForm flat = GateFixtures.flatForm(0, null, 0.0, 0f);
        byte[] kinds = { A, ChannelVectors.KIND_WETLAND, ChannelVectors.KIND_PALEOCHANNEL };
        ChannelVectors v = vectors(flat, kinds, new int[] { -1, 0, 0 }, river(), wetland(0.0, 480), paleo());
        ChannelVectors bare = vectors(flat, new byte[] { A }, new int[] { -1 }, river());
        FluvialReader r = GateFixtures.readerWith(flat, v);
        FluvialReader plain = GateFixtures.readerWith(flat, bare);
        BlockSample s = new BlockSample();
        BlockSample t = new BlockSample();
        int dryBlocks = 0, dryWrong = 0;
        for (int z = 470; z <= 490; z++) {
            for (int x = 240; x <= 340; x++) {
                r.sample(x, z, 101.0, s);
                if (s.landform != BlockSample.WETLAND) continue;
                dryBlocks++;
                if (!Double.isNaN(s.water) || s.height != 101.0 || s.correction != 0.0 || s.absolute || s.relict != 1) dryWrong++;
            }
        }
        report("dry wetland: no water, the ground as it is, the surface class", dryBlocks > 400 && dryWrong == 0, dryBlocks + " blocks, " + dryWrong + " off");

        r.sample(700, 520, 101.0, s);
        double centre = 101.0 - s.height;
        boolean grooved = s.landform == BlockSample.PALEOCHANNEL && Double.isNaN(s.water) && s.relict == 2 && !s.absolute;
        r.sample(700, 524, 101.0, s);
        double side = 101.0 - s.height;
        boolean sideOk = s.landform == BlockSample.PALEOCHANNEL && Double.isNaN(s.water);
        r.sample(700, 526, 101.0, s);
        boolean outside = s.height == 101.0 && s.landform != BlockSample.PALEOCHANNEL && s.relict == -1;
        // depth x (1 - nd^2)^2 at nd = 0.8
        report("paleochannel: a groove without water, the stored depth at the centre, nothing at the band's edge",
            grooved && sideOk && outside && Math.abs(centre - 1.5) < 1e-9 && Math.abs(side - 1.5 * 0.36 * 0.36) < 1e-9,
            f("centre %.4f, 4 blocks out %.4f", centre, side));

        // On uneven ground below the paleochannel's stored level: outside the two bands every block reads as without them.
        int differ = 0, inBand = 0, checked = 0;
        for (int z = 450; z <= 560; z++) {
            for (int x = 230; x <= 780; x++) {
                double base = uneven(x, z);
                r.sample(x, z, base, s);
                plain.sample(x, z, base, t);
                checked++;
                if (s.relict >= 0) {
                    inBand++;
                    if (!Double.isNaN(s.water) || s.height > t.height) differ++;
                    continue;
                }
                if (s.height != t.height || s.landform != t.landform || Double.compare(s.water, t.water) != 0 || Double.compare(s.floor, t.floor) != 0) differ++;
            }
        }
        report("a dry relict reach gives no water, floor, side or ring", differ == 0 && inBand > 1500, checked + " blocks, " + inBand + " in the bands, "
            + differ + " differ");
    }

    static void vectorRules() {
        StoredForm flat = GateFixtures.flatForm(0, null, 0.0, 0f);
        int refused = 0;
        String[] names = { "a relict listed before an active stream", "a relict with two levels", "a closed relict with a receiving stream",
            "a relict whose parent is a relict", "kind without parent and age" };
        for (int c = 0; c < names.length; c++) {
            try {
                if (c == 0) vectors(flat, new byte[] { ChannelVectors.KIND_OXBOW, A }, new int[] { 1, -1 }, oxbow(), river());
                if (c == 1) {
                    GateFixtures.Drawn two = oxbow();
                    two.v.get(3)[2] = 98.5;
                    vectors(flat, new byte[] { A, ChannelVectors.KIND_OXBOW }, new int[] { -1, 0 }, river(), two);
                }
                if (c == 2) {
                    ChannelVectors v = vectors(flat, new byte[] { A, ChannelVectors.KIND_OXBOW }, new int[] { -1, 0 }, river(), oxbow());
                    ChannelVectors.of(v.start, v.x, v.z, v.water, v.depth, v.width, v.order, new int[] { -1, 0 }, v.end, v.kind, v.parent, v.age,
                        v.lakeLevel, v.lakeNodes, v.indexOriginX, v.indexOriginZ, v.cellsX, v.cellsZ, v.cellStart, v.cellSegment);
                }
                if (c == 3) {
                    vectors(flat, new byte[] { A, ChannelVectors.KIND_OXBOW, ChannelVectors.KIND_WETLAND }, new int[] { -1, 0, 1 }, river(), oxbow(),
                        wetland(1.0, 520));
                }
                if (c == 4) {
                    ChannelVectors v = vectors(flat, new byte[] { A, ChannelVectors.KIND_OXBOW }, new int[] { -1, 0 }, river(), oxbow());
                    ChannelVectors.of(v.start, v.x, v.z, v.water, v.depth, v.width, v.order, v.receiving, v.end, v.kind, null, null, v.lakeLevel,
                        v.lakeNodes, v.indexOriginX, v.indexOriginZ, v.cellsX, v.cellsZ, v.cellStart, v.cellSegment);
                }
            } catch (IllegalArgumentException e) {
                refused++;
            }
        }
        report("vectors: relict arrays that break their rules are refused", refused == names.length, refused + " of " + names.length);
    }

    // ------------------------------------------------------------------------------------------------------- bend

    /** West to east along z = 300, a half circle of radius 30 to the left (toward +z) about (300, 330), back west along z = 360. */
    static GateFixtures.Drawn hairpin() {
        GateFixtures.Drawn d = new GateFixtures.Drawn().at(100, 300, 100.0, 10).to(300, 300, 99.98, 10, 4.0);
        for (int i = 1; i <= 24; i++) {
            double a = -0.5 * Math.PI + Math.PI * i / 24.0;
            d.v.add(new double[] { 300.0 + 30.0 * Math.cos(a), 330.0 + 30.0 * Math.sin(a), 99.98, 10.0, 2.0 });
        }
        return d.to(100, 360, 99.96, 10, 4.0);
    }

    static void bend() {
        StoredForm flat = GateFixtures.flatForm(0, null, 0.0, 0f);
        ChannelVectors v = GateFixtures.drawnVectors(flat, hairpin());
        FluvialReader even = GateFixtures.readerWith(flat, v);
        FluvialReader lean = GateFixtures.readerWith(flat, v, "bendAsymmetry", "1");
        BlockSample s = new BlockSample();
        BlockSample t = new BlockSample();
        // the apex of the bend is (330, 330): outer bank east of x = 335, inner bank west of x = 325; 6 blocks from each edge
        lean.sample(341, 330, 110.0, s);
        double outer = s.height;
        lean.sample(319, 330, 110.0, s);
        double inner = s.height;
        even.sample(341, 330, 110.0, s);
        double outerEven = s.height;
        even.sample(319, 330, 110.0, s);
        double innerEven = s.height;
        report("bend: the outer bank stands steeper than the inner, each against revision 5a", outer > outerEven + 1.0 && inner < innerEven - 1.0
            && outer > inner + 3.0, f("6 blocks from the water: outer %.2f (5a %.2f), inner %.2f (5a %.2f)", outer, outerEven, inner, innerEven));
        int differ = 0, checked = 0;
        for (int z = 270; z <= 330; z++) {
            for (int x = 130; x <= 240; x++) {
                if (z > 318 && z < 342) continue;
                lean.sample(x, z, 110.0, s);
                even.sample(x, z, 110.0, t);
                checked++;
                if (s.height != t.height || Double.compare(s.water, t.water) != 0 || s.sideCut != t.sideCut) differ++;
            }
        }
        report("bend: a straight reach is revision 5a on both banks", differ == 0 && checked > 4000, checked + " blocks, " + differ + " differ");
        int water = 0, floors = 0, sides = 0;
        for (int z = 280; z <= 380; z++) {
            for (int x = 270; x <= 360; x++) {
                lean.sample(x, z, 110.0, s);
                even.sample(x, z, 110.0, t);
                if (Double.compare(s.water, t.water) != 0 || Double.compare(s.bed, t.bed) != 0 || s.landform != t.landform) water++;
                if (Double.compare(s.floor, t.floor) != 0) floors++;
                if (s.sideCut != t.sideCut) sides++;
            }
        }
        report("bend: water, beds and bank floors are as without the asymmetry", water == 0 && floors == 0 && sides > 500, water + " water, " + floors
            + " floors differ; the side differs on " + sides + " blocks");
    }

    // ------------------------------------------------------------------------------------------------------- lake strip

    /** The world's ground of the lake form: the lake's bed under its outline, land at 102 around it. */
    static double lakeGround(int x, int z) {
        return x >= 318 && x <= 482 && z >= 318 && z <= 482 ? 96.0 : 102.0;
    }

    static void lakeStrip() {
        // lake nodes 40 .. 60 (blocks 320 .. 480) at level 100; a channel 5 lower along its east shore, half inside the outline;
        // a channel at the lake's level enters it from the west
        StoredForm form = GateFixtures.flatForm(0, new int[] { 40, 40, 60, 60 }, 96.0, 100f);
        GateFixtures.Drawn fall = new GateFixtures.Drawn().at(481, 300, 95.0, 8).to(481, 500, 94.9, 8, 4.0);
        GateFixtures.Drawn inflow = new GateFixtures.Drawn().at(200, 400, 100.0, 8).to(330, 400, 100.0, 8, 4.0);
        ChannelVectors v = GateFixtures.drawnVectors(form, fall, inflow);
        FluvialReader off = GateFixtures.readerWith(form, v);
        FluvialReader on = GateFixtures.readerWith(form, v, "lakeStrip", "2");
        int x0 = 455, z0 = 330, n = 45, m = 140;
        int[] beside = new int[2];
        int[] dips = new int[2];
        byte[][] cls = new byte[2][n * m];
        double[][] wl = new double[2][n * m];
        double[][] h = new double[2][n * m];
        BlockSample s = new BlockSample();
        for (int k = 0; k < 2; k++) {
            FluvialReader r = k == 0 ? off : on;
            for (int j = 0; j < m; j++) {
                for (int i = 0; i < n; i++) {
                    r.sample(x0 + i, z0 + j, lakeGround(x0 + i, z0 + j), s);
                    cls[k][j * n + i] = s.landform;
                    wl[k][j * n + i] = s.water;
                    h[k][j * n + i] = s.height;
                }
            }
            for (int j = 2; j < m - 2; j++) {
                for (int i = 2; i < n - 2; i++) {
                    int q = j * n + i;
                    if (!Double.isNaN(wl[k][q])) {
                        for (int d = 0; d < 4; d++) {
                            int e = q + (d == 0 ? 1 : d == 1 ? -1 : d == 2 ? n : -n);
                            if (Double.isNaN(wl[k][e]) && h[k][e] < wl[k][q] - 1e-9) dips[k]++;
                        }
                    }
                    if (cls[k][q] != BlockSample.LAKE) continue;
                    boolean near = false;
                    for (int dj = -2; dj <= 2 && !near; dj++) {
                        for (int di = -2; di <= 2 && !near; di++) {
                            if (di * di + dj * dj > 4) continue;
                            int e = (j + dj) * n + i + di;
                            near = cls[k][e] == BlockSample.CHANNEL && wl[k][e] < 100.0 - 1.0;
                        }
                    }
                    if (near) beside[k]++;
                }
            }
        }
        report("lake strip: no lake cell within two blocks of channel water more than a block lower", beside[0] > 100 && beside[1] == 0 && dips[1] == 0,
            beside[0] + " such lake cells without the rule, " + beside[1] + " with it; " + dips[1] + " dry neighbours below water");
        // along z = 400 from the west: lake, a dry sill of two blocks at the lake's level, the channel
        int first = -1;
        for (int x = 460; x < 495 && first < 0; x++) {
            on.sample(x, 400, lakeGround(x, 400), s);
            if (s.landform == BlockSample.CHANNEL) first = x;
        }
        boolean sill = first > 462;
        String detail = "channel from x " + first;
        if (sill) {
            on.sample(first, 400, lakeGround(first, 400), s);
            sill = Math.abs(s.water - 95.0) < 0.1;
            for (int x = first - 2; x < first; x++) {
                on.sample(x, 400, lakeGround(x, 400), s);
                sill &= Double.isNaN(s.water) && Math.abs(s.height - 100.0) < 1e-9 && s.absolute && s.lake == 0;
                detail += f(", x %d height %.3f", x, s.height);
            }
            on.sample(first - 3, 400, lakeGround(first - 3, 400), s);
            sill &= s.landform == BlockSample.LAKE && s.water == 100.0;
            off.sample(first - 1, 400, lakeGround(first - 1, 400), s);
            sill &= s.landform == BlockSample.LAKE;
        }
        report("lake strip: the sill is dry ground at the lake's level, two blocks wide", sill, detail);
        int differ = 0, lakeCells = 0;
        BlockSample t = new BlockSample();
        for (int z = 330; z <= 470; z++) {
            for (int x = 310; x <= 440; x++) {
                on.sample(x, z, lakeGround(x, z), s);
                off.sample(x, z, lakeGround(x, z), t);
                if (t.landform == BlockSample.LAKE) lakeCells++;
                if (s.landform != t.landform || Double.compare(s.water, t.water) != 0 || s.height != t.height) differ++;
            }
        }
        on.sample(326, 400, lakeGround(326, 400), s);
        report("lake strip: channel water at the lake's level and the rest of the lake are left as they are", differ == 0 && lakeCells > 10000
            && !Double.isNaN(s.water), lakeCells + " lake cells, " + differ + " blocks differ");
    }

    // ------------------------------------------------------------------------------------------------------- island

    static void island() throws Exception {
        SyntheticIsland island = new SyntheticIsland(7, GateFixtures.SEA, 3072.0, 3072.0, 2700.0);
        HydrologyInput in = GateFixtures.input(island, 1, false, null, null);
        HydrologySolver.Detailed base = HydrologySolver.solveDetailed(in, false);
        report("island without the stage: no relict arrays, the pinned hash", base.result.stored.vectors.kind == null && base.result.stored.vectors.parent == null
            && base.result.stored.vectors.age == null && GateFixtures.legacyHash(base.result.stored).equals(GateFixtures.PINNED_ISLAND), base.result.contentHash);
        HydrologyInput aged = GateFixtures.input(island, 1, false, null, null);
        for (String[] kv : ISLAND_PLANFORM) aged.network.set(kv[0], kv[1]);
        HydrologySolver.Detailed d = HydrologySolver.solveDetailed(aged, false);
        ChannelVectors v = d.result.stored.vectors;
        ChannelNetwork net = d.network;
        int active = net.streams.size();
        int[] kinds = new int[5];
        boolean rules = v.kind != null && v.streamCount == active + net.relicts.size() && !net.relicts.isEmpty();
        String detail = "no relict";
        if (rules) {
            for (int s = 0; s < v.streamCount; s++) {
                kinds[v.kind[s]]++;
                boolean relict = s >= active;
                rules &= relict == (v.kind[s] != ChannelVectors.KIND_ACTIVE) && (relict ? v.parent[s] >= 0 && v.parent[s] < active : v.parent[s] == -1);
                if (!relict) continue;
                Planform.Relict rel = net.relicts.get(s - active);
                boolean open = v.kind[s] == ChannelVectors.KIND_OPEN_BRANCH;
                rules &= v.kind[s] == rel.kind && v.parent[s] == rel.stream && v.age[s] == (float) rel.age && v.order[s] == v.order[v.parent[s]]
                    && v.receiving[s] == (open ? v.parent[s] : -1) && v.end[s] == (open ? ChannelVectors.END_JOIN : ChannelVectors.END_CLOSED)
                    && v.start[s + 1] - v.start[s] >= 2;
                for (int q = v.start[s]; q < v.start[s + 1]; q++) rules &= v.water[q] == v.water[v.start[s]];
                if (!open) rules &= v.water[v.start[s]] == (float) rel.level;
                if (open) {
                    // the last vertex is a stored vertex of the parent, at the level the parent stores there
                    int last = v.start[s + 1] - 1;
                    boolean found = false;
                    for (int q = v.start[v.parent[s]]; q < v.start[v.parent[s] + 1]; q++) {
                        found |= v.x[q] == v.x[last] && v.z[q] == v.z[last] && v.water[q] == v.water[last];
                    }
                    rules &= found;
                }
            }
            detail = active + " active streams, relicts open / oxbow / wetland / paleochannel " + kinds[1] + " / " + kinds[2] + " / " + kinds[3] + " / "
                + kinds[4];
        }
        report("island with the stage: relict pieces are streams after the active ones, with kind, parent, age, one level, closed or joined", rules, detail);
        if (v.kind == null) return;
        String hash = d.result.contentHash;
        float[] age = v.age.clone();
        age[v.streamCount - 1] += 0.001f;
        int[] parent = v.parent.clone();
        byte[] kind = v.kind.clone();
        String otherAge;
        try {
            otherAge = ContentHash.of(new StoredForm(d.result.stored.header, d.result.stored.tiles, ChannelVectors.of(v.start, v.x, v.z, v.water,
                v.depth, v.width, v.order, v.receiving, v.end, kind, parent, age, v.lakeLevel, v.lakeNodes, v.indexOriginX, v.indexOriginZ, v.cellsX,
                v.cellsZ, v.cellStart, v.cellSegment)));
        } catch (IllegalArgumentException e) {
            // the vectors the solver built break the rules of their own stored form
            otherAge = hash;
        }
        report("content hash: covers the relict arrays", !hash.equals(otherAge) && hash.equals(ContentHash.of(d.result.stored)) && GateFixtures.legacyHash(d.result.stored).equals(PINNED_ISLAND_RELICTS),
            hash);
        // every wetted relict block of the island at its stream's level; none on a lake cell; no dry neighbour below it
        FluvialReader r = d.result.reader();
        BlockSample s = new BlockSample();
        BlockSample t = new BlockSample();
        int wet = 0, off = 0, dips = 0, grooves = 0, touching = 0;
        for (int st = active; st < v.streamCount; st++) {
            for (int q = v.start[st]; q < v.start[st + 1]; q++) {
                int bx = (int) Math.floor(v.x[q] + 0.5);
                int bz = (int) Math.floor(v.z[q] + 0.5);
                for (int dz = -8; dz <= 8; dz++) {
                    for (int dx = -8; dx <= 8; dx++) {
                        int x = bx + dx;
                        int z = bz + dz;
                        r.sample(x, z, island.height(x, z), s);
                        if (s.landform == BlockSample.PALEOCHANNEL) grooves++;
                        if (s.relict < 0 || Double.isNaN(s.water)) continue;
                        wet++;
                        if ((float) s.water != v.water[v.start[s.relict]]) off++;
                        for (int k = 0; k < 4; k++) {
                            int nx = x + (k == 0 ? 1 : k == 1 ? -1 : 0);
                            int nz = z + (k == 2 ? 1 : k == 3 ? -1 : 0);
                            r.sample(nx, nz, island.height(nx, nz), t);
                            if (Double.isNaN(t.water) && t.height < s.water - 1e-9) dips++;
                            if (!Double.isNaN(t.water) && t.relict >= 0 && t.relict != s.relict) touching++;
                        }
                    }
                }
            }
        }
        report("island with the stage: relict water at its one level, no dry neighbour below it", kinds[2] + kinds[3] + kinds[1] == 0 || (wet > 0 && off == 0
            && dips == 0), wet + " samples of relict water, " + off + " off level, " + dips + " dry neighbours below; " + grooves + " groove samples");
        int pairs = 0;
        double least = Double.MAX_VALUE;
        for (int q = 0; q + 1 < net.relicts.size(); q++) {
            Planform.Relict a = net.relicts.get(q), b = net.relicts.get(q + 1);
            if (a.stream != b.stream || a.cutoff != b.cutoff) continue;
            pairs++;
            int e = a.x.length - 1;
            least = Math.min(least, Math.hypot(b.x[0] - a.x[e], b.z[0] - a.z[e]) - 0.5 * (a.width[e] + b.width[0]));
        }
        report("island with the stage: the pieces of one loop keep a spacing of ground between their bands; no relict water beside the water of another relict",
            pairs > 0 && least >= 2.5 && touching == 0, pairs + " pairs of pieces, least ground between them " + f("%.2f", least) + "; " + touching
                + " samples of relict water with the water of another relict beside them");
    }

    /** Planform settings that make the fixture island cut loops (it is small and steep: the default leaves none). */
    static final String[][] ISLAND_PLANFORM = { { "planform.migration", "3" }, { "planform.roomSoft", "30" }, { "planform.relictLife", "4" },
        { "planform.oxbowFill", "0.05" }, { "planform.wetlandFill", "0.12" }, { "planform.openAge", "0.2" } };
    static final String PINNED_ISLAND_RELICTS = "b0e1f851e7465ba90fb9a22c21e067bce5afa48a5f77a077537f440c310b4628";
}
