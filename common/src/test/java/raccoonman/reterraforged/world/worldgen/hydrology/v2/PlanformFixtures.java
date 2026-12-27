package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Fixtures of increment 5c part 1, the planform engine (Planform, PlanformStream and the hook in ChannelNetwork).
 * Hand-drawn lines on small lattices, as data; the synthetic island of GateFixtures for the parity and thread lines.
 * Run: java PlanformFixtures (exit code 1 when a line fails). Mutants: lab\v2-r5\r5c\tools\mutants-5c.json.
 */
public final class PlanformFixtures {
    private static final List<String> failures = new ArrayList<>();
    private static int passed;

    /** The stage on the synthetic island (GateFixtures island, seed 7), default parameters, migration 1: every stream array,
     * relict and cutoff (digest below). */
    static final String PINNED_ISLAND_PLANFORM = "6a1c9697409fa2e1255e72793bdd83ff0172d5ffc93cf44395a8c6658f576e49";

    static final double SPACING = 8.0;
    static final double W = 10.0;
    /** The neck limit at width 10: max(1.2 x 10, 10 + 2.5). */
    static final double NECK = 12.5;
    /** The clip of a relict against the line at width 10: half the widest drawn band (12.5) + its bank zone + own half width + 1. */
    static final double CLIP = 0.5 * 12.5 + 0.75 * 12.5 + 0.5 * W + 1.0;

    /** The circle of the hand-drawn loop (radius 30 above two limbs 40 long), limb top to limb top, for limbs 11 and 16 apart. */
    static final double[] LOOP_11 = { -11.561, 41.809, -17.108, 44.848, -21.895, 48.982, -25.708, 54.029, -28.379, 59.763, -29.788,
        65.929, -29.873, 72.253, -28.630, 78.455, -26.114, 84.258, -22.438, 89.405, -17.764, 93.667, -12.300, 96.854, -6.290, 98.825,
        0.000, 99.492, 6.290, 98.825, 12.300, 96.854, 17.764, 93.667, 22.438, 89.405, 26.114, 84.258, 28.630, 78.455, 29.873, 72.253,
        29.788, 65.929, 28.379, 59.763, 25.708, 54.029, 21.895, 48.982, 17.108, 44.848, 11.561, 41.809 };
    static final double LOOP_11_LENGTH = 257.1;
    static final double[] LOOP_16 = { -13.722, 42.236, -18.868, 45.590, -23.223, 49.922, -26.604, 55.050, -28.871, 60.759, -29.926,
        66.811, -29.727, 72.950, -28.282, 78.921, -25.651, 84.471, -21.944, 89.370, -17.317, 93.411, -11.965, 96.424, -6.110, 98.285,
        0.000, 98.914, 6.110, 98.285, 11.965, 96.424, 17.317, 93.411, 21.944, 89.370, 25.651, 84.471, 28.282, 78.921, 29.727, 72.950,
        29.926, 66.811, 28.871, 60.759, 26.604, 55.050, 23.223, 49.922, 18.868, 45.590, 13.722, 42.236 };

    public static void main(String[] args) throws Exception {
        long t0 = System.nanoTime();
        parameterNames();
        loops();
        shortClips();
        straight();
        wall();
        otherStream();
        refusedCutoff();
        junction();
        freePlain();
        untouched();
        handover();
        island();
        System.out.println(passed + " passed, " + failures.size() + " failed in "
            + String.format(Locale.ROOT, "%.1f", (System.nanoTime() - t0) / 1e9) + " s");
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

    // ------------------------------------------------------------------------------------------------------- helpers

    /** A small lattice with its fields; origin 0, 0. */
    static final class Ground {
        final int width, height;
        final float[] terrain;
        final byte[] flags;
        final float[] rock;
        final float[] rain;
        Planform.Field field;

        Ground(int width, int height, float level) {
            this.width = width;
            this.height = height;
            int n = width * height;
            terrain = new float[n];
            flags = new byte[n];
            rock = new float[n];
            rain = new float[n];
            java.util.Arrays.fill(terrain, level);
            java.util.Arrays.fill(rock, 1f);
            java.util.Arrays.fill(rain, 1f);
        }

        /** Every node floor of stream 0, clear to the lattice edge. */
        Ground open() {
            int n = width * height;
            int[] owner = new int[n];
            float[] clear = new float[n];
            for (int i = 0; i < n; i++) {
                int x = i % width;
                int z = i / width;
                clear[i] = (float) (SPACING * Math.min(Math.min(x, width - 1 - x), Math.min(z, height - 1 - z)));
            }
            field = new Planform.Field(owner, clear);
            return this;
        }

        Planform.Run run(Planform.Parameters p, int streams, double[][] junctions) {
            return new Planform.Run(p, new ChannelNetwork.Parameters(), width, height, SPACING, 0.0, 0.0, terrain, flags, rock, rain, field,
                junctions == null ? new double[streams][0] : junctions);
        }

        double ground(double x, double z) {
            double u = x / SPACING;
            double v = z / SPACING;
            int iu = (int) Math.floor(u);
            int iv = (int) Math.floor(v);
            double a = u - iu;
            double b = v - iv;
            int n = iv * width + iu;
            double top = terrain[n] + a * (terrain[n + 1] - terrain[n]);
            double bottom = terrain[n + width] + a * (terrain[n + width + 1] - terrain[n + width]);
            return top + b * (bottom - top);
        }

        int node(double x, double z) {
            return (int) Math.floor(z / SPACING + 0.5) * width + (int) Math.floor(x / SPACING + 0.5);
        }
    }

    /** The drawn rows of a polyline (x, z pairs): vertices every 2.5 blocks, level falling by slope per block, width w. */
    static double[][] rows(double[] xz, double w, double level, double slope) {
        int m = xz.length / 2;
        double[] arc = new double[m];
        for (int i = 1; i < m; i++) arc[i] = arc[i - 1] + Math.hypot(xz[2 * i] - xz[2 * i - 2], xz[2 * i + 1] - xz[2 * i - 1]);
        int n = (int) Math.floor(arc[m - 1] / 2.5) + 1;
        double[][] d = new double[6][n];
        double area = (w / 0.008) * (w / 0.008);
        int seg = 0;
        for (int q = 0; q < n; q++) {
            double s = q * 2.5;
            while (seg < m - 2 && arc[seg + 1] < s) seg++;
            double t = (s - arc[seg]) / (arc[seg + 1] - arc[seg]);
            d[0][q] = xz[2 * seg] + t * (xz[2 * seg + 2] - xz[2 * seg]);
            d[1][q] = xz[2 * seg + 1] + t * (xz[2 * seg + 3] - xz[2 * seg + 1]);
            d[2][q] = level - slope * s;
            d[3][q] = area;
            d[4][q] = 1.0;
            d[5][q] = s / SPACING;
        }
        return d;
    }

    /** A wave along x from x0 over length: wavelength 11 widths x (1 +- 0.3), amplitude amp widths x (1 +- 0.4), tapered at both ends. */
    static double[] wave(double x0, double z0, double length, double w, double amp) {
        int m = (int) (length / 2.5) + 1;
        double[] xz = new double[2 * m];
        double phase = 0.0;
        for (int q = 0; q < m; q++) {
            double x = x0 + q * 2.5;
            double lambda = 11.0 * w * (1.0 + 0.3 * (2.0 * ValueNoise.along(7, x / (2.5 * 11.0 * w)) - 1.0));
            double a = amp * w * (1.0 + 0.4 * (2.0 * ValueNoise.along(8, x / (2.0 * 11.0 * w)) - 1.0));
            phase += 2.5 / lambda;
            double fr = phase - Math.floor(phase);
            double wv = fr < 0.5 ? 16.0 * fr * (0.5 - fr) : -16.0 * (fr - 0.5) * (1.0 - fr);
            double taper = Planform.smooth(Math.min(q, m - 1 - q) * 2.5 / (6.0 * w));
            xz[2 * q] = x;
            xz[2 * q + 1] = z0 + a * wv * taper;
        }
        return xz;
    }

    static double[][] straightAxis(double[][] d, double z0) {
        double[][] a = new double[6][];
        for (int r = 0; r < 6; r++) a[r] = d[r].clone();
        java.util.Arrays.fill(a[1], z0);
        return a;
    }

    static double length(double[] x, double[] z) {
        double sum = 0.0;
        for (int q = 1; q < x.length; q++) sum += Math.hypot(x[q] - x[q - 1], z[q] - z[q - 1]);
        return sum;
    }

    static double[] toDouble(float[] a) {
        double[] b = new double[a.length];
        for (int i = 0; i < a.length; i++) b[i] = a[i];
        return b;
    }

    static double[] toDouble(double[] a) {
        return a;
    }

    /** Largest curvature of a line by the circle through the points 5 blocks of arc either side of each vertex. */
    static double sharpest(double[][] out) {
        double[] arc = ChannelNetwork.arc(out);
        double worst = 0.0;
        for (int q = 0; q < out[0].length; q++) {
            int a = ChannelNetwork.atOrBefore(arc, arc[q] - 5.0);
            int b = ChannelNetwork.atOrAfter(arc, arc[q] + 5.0);
            if (arc[q] - arc[a] < 4.0 || arc[b] - arc[q] < 4.0) continue;
            worst = Math.max(worst, Math.abs(ChannelNetwork.menger(out[0], out[1], a, q, b)));
        }
        return worst;
    }

    /** Largest curvature (circle through the points 5 blocks of arc either side) at the vertices of out that are not vertices
     * of the drawn line d and lie within reach blocks of line of one that is. */
    static double sharpestAtJoins(double[][] out, double[][] d, double reach) {
        java.util.HashSet<Long> drawn = new java.util.HashSet<>();
        for (int q = 0; q < d[0].length; q++) drawn.add(Double.doubleToLongBits(d[0][q]) * 31L + Double.doubleToLongBits(d[1][q]));
        int m = out[0].length;
        boolean[] fixed = new boolean[m];
        for (int q = 0; q < m; q++) fixed[q] = drawn.contains(Double.doubleToLongBits(out[0][q]) * 31L + Double.doubleToLongBits(out[1][q]));
        double[] arc = ChannelNetwork.arc(out);
        double worst = 0.0;
        for (int q = 0; q < m; q++) {
            if (fixed[q]) continue;
            boolean near = false;
            for (int o = q - 1; o >= 0 && arc[q] - arc[o] < reach && !near; o--) near = fixed[o];
            for (int o = q + 1; o < m && arc[o] - arc[q] < reach && !near; o++) near = fixed[o];
            if (!near) continue;
            int a = ChannelNetwork.atOrBefore(arc, arc[q] - 5.0);
            int b = ChannelNetwork.atOrAfter(arc, arc[q] + 5.0);
            if (arc[q] - arc[a] < 4.0 || arc[b] - arc[q] < 4.0) continue;
            worst = Math.max(worst, Math.abs(ChannelNetwork.menger(out[0], out[1], a, q, b)));
        }
        return worst;
    }

    static int rises(double[][] v) {
        int r = 0;
        for (int q = 1; q < v[2].length; q++) if (v[2][q] > v[2][q - 1]) r++;
        return r;
    }

    /** Proper crossings between segments of one polyline that are not neighbours. */
    static int crossings(double[] x, double[] z) {
        int n = x.length;
        int count = 0;
        for (int i = 0; i + 1 < n; i++) {
            for (int j = i + 2; j + 1 < n; j++) {
                if (Math.abs(x[i] - x[j]) > 64.0 && Math.abs(x[i + 1] - x[j]) > 64.0) continue;
                if (PlanformGeometry.segmentsCross(x[i], z[i], x[i + 1], z[i + 1], x[j], z[j], x[j + 1], z[j + 1])) count++;
            }
        }
        return count;
    }

    /** Distance from a point to the nearest vertex of a polyline. */
    static double toVertices(double px, double pz, double[] x, double[] z) {
        double best = Double.MAX_VALUE;
        for (int q = 0; q < x.length; q++) best = Math.min(best, Math.hypot(x[q] - px, z[q] - pz));
        return best;
    }

    /** Distance from a point to a polyline. */
    static double toLine(double px, double pz, double[] x, double[] z) {
        double best = Double.MAX_VALUE;
        for (int q = 0; q + 1 < x.length; q++) {
            double ex = x[q + 1] - x[q];
            double ez = z[q + 1] - z[q];
            double len2 = ex * ex + ez * ez;
            double t = len2 > 0.0 ? Math.max(0.0, Math.min(1.0, ((px - x[q]) * ex + (pz - z[q]) * ez) / len2)) : 0.0;
            best = Math.min(best, Math.hypot(x[q] + t * ex - px, z[q] + t * ez - pz));
        }
        return best;
    }

    static Planform.Parameters on(String... kv) {
        Planform.Parameters p = new Planform.Parameters();
        p.migration = 1.0;
        for (int i = 0; i < kv.length; i += 2) p.set(kv[i], kv[i + 1]);
        return p;
    }

    // ------------------------------------------------------------------------------------------------------- lines

    static void parameterNames() {
        Planform.Parameters p = new Planform.Parameters();
        boolean ok = !p.active();
        Planform.Parameters q = new Planform.Parameters();
        int changed = 0;
        for (java.util.Map.Entry<String, Object> e : p.asMap().entrySet()) {
            double v = ((Number) e.getValue()).doubleValue();
            q.set(e.getKey(), String.valueOf(v + 1.0));
            if (!q.asMap().get(e.getKey()).equals(p.asMap().get(e.getKey()))) changed++;
        }
        report("parameters: off by default; every listed name can be set", ok && changed == p.asMap().size(), changed + " of " + p.asMap().size());
        ChannelNetwork.Parameters np = new ChannelNetwork.Parameters();
        int before = np.asMap().size();
        np.set("planform.migration", "1");
        report("parameters: the network lists them as planform.<name> only when they are given",
            np.planform != null && np.planform.migration == 1.0 && np.asMap().size() == before + np.planform.asMap().size()
                && np.asMap().containsKey("planform.iterations"), before + " -> " + np.asMap().size());
    }

    /** The hand-drawn loop: from the west along z = Z0, up the left limb, round the circle, down the right limb, on to the east. */
    static final double LX = 520.0;
    static final double LZ = 160.0;

    static double[] loopLine(double gap, double[] circle) {
        double[] xz = new double[2 * (4 + circle.length / 2 + 2)];
        int o = 0;
        xz[o++] = LX - 440.0;
        xz[o++] = LZ;
        xz[o++] = LX - gap / 2;
        xz[o++] = LZ;
        xz[o++] = LX - gap / 2;
        xz[o++] = LZ + 40.0;
        for (int i = 0; i < circle.length; i += 2) {
            xz[o++] = LX + circle[i];
            xz[o++] = LZ + circle[i + 1];
        }
        xz[o++] = LX + gap / 2;
        xz[o++] = LZ + 40.0;
        xz[o++] = LX + gap / 2;
        xz[o++] = LZ;
        xz[o++] = LX + 440.0;
        xz[o++] = LZ;
        return xz;
    }

    static void loops() {
        double[] line = loopLine(11.0, LOOP_11);
        double[][] d = rows(line, W, 100.0, 0.001);
        Ground g = new Ground(131, 60, 101f).open();
        // rate 0: nothing migrates; the first neck search (iteration 4 of 40) meets the neck as drawn
        Planform.Parameters p = on("rate", "0", "iterations", "40", "relictLife", "4");
        Planform.Run run = g.run(p, 1, null);
        double[][] out = run.evolve(0, 1, d, d);
        Planform.StreamResult r = run.results[0];
        report("neck under the limit: one cutoff", r.cutoffs.size() == 1 && !r.reverted, r.cutoffs.size() + " cutoffs");
        if (r.cutoffs.size() != 1) return;
        Planform.Cutoff c = r.cutoffs.get(0);
        boolean named = Math.abs(c.x0 - (LX - 5.5)) < 1.0 && c.z0 > LZ - 1.0 && c.z0 < LZ + 14.0 && Math.abs(c.x1 - (LX + 5.5)) < 1.0
            && c.z1 > LZ - 1.0 && c.z1 < LZ + 14.0 && c.neck >= 11.0 - 1e-9 && c.neck < NECK && c.iteration == 4 && c.stream == 0 && c.index == 0
            && c.bypassed > LOOP_11_LENGTH - 30.0 && c.bypassed < LOOP_11_LENGTH + 2.0 && c.drop > 0.2 && c.drop < 0.3 && c.width == W;
        report("neck under the limit: the record names the neck, the length bypassed and the fall",
            named, f("neck %.2f at %.1f,%.1f - %.1f,%.1f, bypassed %.1f, drop %.3f, iteration %d", c.neck, c.x0 - LX, c.z0 - LZ, c.x1 - LX, c.z1 - LZ,
                c.bypassed, c.drop, c.iteration));
        // whole: every point of the drawn loop above the neck lies on the stored loop; the stored loop runs neck point to neck point
        double worst = 0.0;
        for (int q = 0; q < d[0].length; q++) {
            if (d[1][q] > LZ + 16.0) worst = Math.max(worst, toLine(d[0][q], d[1][q], c.loopX, c.loopZ));
        }
        int last = c.loopX.length - 1;
        boolean whole = worst < 2.5 && c.loopX[0] == c.x0 && c.loopZ[0] == c.z0 && c.loopX[last] == c.x1 && c.loopZ[last] == c.z1
            && Math.abs(length(c.loopX, c.loopZ) - c.bypassed) < 1e-9;
        report("neck under the limit: the loop is stored whole, neck point to neck point", whole, f("drawn loop within %.2f of the stored one, %d vertices",
            worst, c.loopX.length));
        double highest = 0.0;
        for (int q = 0; q < out[0].length; q++) highest = Math.max(highest, out[1][q] - LZ);
        double lost = length(d[0], d[1]) - length(out[0], out[1]);
        report("neck under the limit: the line takes the shortcut", highest < 16.0 && lost > c.bypassed - c.neck - 12.0 && lost < c.bypassed,
            f("highest point %.1f above the valley line, %.1f shorter", highest, lost));
        report("neck under the limit: levels never rise along the new line", rises(out) == 0 && out[2][0] == d[2][0]
            && out[2][out[2].length - 1] == d[2][d[2].length - 1], rises(out) + " rises");
        oxbow(g, r, out, c, "oxbow lake", Planform.OXBOW, 0.225);

        // the same loop under other skies and ages
        float[] wet = g.rain.clone();
        java.util.Arrays.fill(g.rain, 0.5f);
        Planform.Run semi = g.run(p, 1, null);
        semi.evolve(0, 1, d, d);
        Planform.StreamResult rs = semi.results[0];
        boolean wetland = rs.relicts.size() == 1 && rs.relicts.get(0).kind == Planform.WETLAND;
        if (wetland) for (double depth : rs.relicts.get(0).depth) wetland &= depth == 1.0;
        report("relict classes: half the rain makes the same loop a wetland, one block of water", wetland,
            rs.relicts.isEmpty() ? "none" : Planform.KIND_NAMES[rs.relicts.get(0).kind]);
        java.util.Arrays.fill(g.rain, 0.25f);
        Planform.Run arid = g.run(p, 1, null);
        arid.evolve(0, 1, d, d);
        Planform.StreamResult ra = arid.results[0];
        boolean dry = ra.relicts.size() == 1 && ra.relicts.get(0).kind == Planform.PALEOCHANNEL;
        double groove = Math.max(1.0, Math.min(2.0, 0.5 * (1.0 + 0.35 * Math.sqrt(W))));
        if (dry) for (double depth : ra.relicts.get(0).depth) dry &= Math.abs(depth - groove) < 1e-12;
        report("relict classes: a quarter of the rain makes it a dry paleochannel with a groove of half the depth", dry,
            ra.relicts.isEmpty() ? "none" : Planform.KIND_NAMES[ra.relicts.get(0).kind] + f(", groove %.4f", groove));
        System.arraycopy(wet, 0, g.rain, 0, wet.length);
        Planform.Run old = g.run(on("rate", "0", "iterations", "40"), 1, null);
        old.evolve(0, 1, d, d);
        report("relict classes: a loop older than the relict life leaves no relict, its record stays",
            old.results[0].relicts.isEmpty() && old.results[0].cutoffs.size() == 1, old.results[0].relicts.size() + " relicts, "
                + old.results[0].cutoffs.size() + " cutoffs");
        Planform.Run young = g.run(on("rate", "0", "iterations", "4"), 1, null);
        double[][] yo = young.evolve(0, 1, d, d);
        Planform.StreamResult ry = young.results[0];
        boolean open = ry.relicts.size() == 1 && ry.relicts.get(0).kind == Planform.OPEN_BRANCH && ry.relicts.get(0).joinVertex >= 0;
        String detail = ry.relicts.isEmpty() ? "none" : Planform.KIND_NAMES[ry.relicts.get(0).kind];
        if (open) {
            Planform.Relict b = ry.relicts.get(0);
            int e = b.x.length - 1;
            open = b.x[e] == yo[0][b.joinVertex] && b.z[e] == yo[1][b.joinVertex] && b.level == yo[2][b.joinVertex]
                && toVertices(b.x[0], b.z[0], yo[0], yo[1]) >= CLIP && b.age == 0.0;
            detail += f(", joins vertex %d at %.1f,%.1f level %.4f, upstream end %.1f from the line", b.joinVertex, b.x[e] - LX, b.z[e] - LZ, b.level,
                toVertices(b.x[0], b.z[0], yo[0], yo[1]));
        }
        report("relict classes: a loop cut in the last iterations is an open branch joined to a vertex of the line at its level", open, detail);

        // a hollow under the top of the loop: the oxbow may not stand above its lowest bank
        Ground h = new Ground(131, 60, 101f).open();
        for (int j = 30; j <= 34; j++) for (int i = 62; i <= 68; i++) h.terrain[j * h.width + i] = 99.9f;
        Planform.Run low = h.run(p, 1, null);
        low.evolve(0, 1, d, d);
        Planform.StreamResult rl = low.results[0];
        boolean lowered = rl.relicts.size() == 1 && rl.cutoffs.size() == 1;
        detail = rl.relicts.size() + " relicts";
        if (lowered) {
            Planform.Relict b = rl.relicts.get(0);
            double lowest = lowestBank(h, b);
            lowered = b.level < rl.cutoffs.get(0).level && Math.abs(b.level - (lowest - 1.0)) < 1e-9 && lowest < 100.0;
            detail = f("level %.4f, neck level %.4f, lowest bank %.4f", b.level, rl.cutoffs.get(0).level, lowest);
        }
        report("relict water: an oxbow is lowered to its lowest bank less the freeboard", lowered, detail);

        // a wetland over a deeper hollow: the ground does not hold it near its level, so it is no closed hollow (Q9)
        Ground h2 = new Ground(131, 60, 101f).open();
        for (int j = 30; j <= 34; j++) for (int i = 62; i <= 68; i++) h2.terrain[j * h2.width + i] = 98.5f;
        java.util.Arrays.fill(h2.rain, 0.5f);
        Planform.Run marsh = h2.run(p, 1, null);
        marsh.evolve(0, 1, d, d);
        Planform.StreamResult rm = marsh.results[0];
        boolean dryMarsh = rm.relicts.size() == 1 && rm.relicts.get(0).kind == Planform.WETLAND
            && rm.cutoffs.get(0).level - rm.relicts.get(0).level > 1.0;
        if (dryMarsh) for (double depth : rm.relicts.get(0).depth) dryMarsh &= depth == 0.0;
        report("relict classes: a wetland the ground no longer holds near its level is dry", dryMarsh, rm.relicts.isEmpty() ? "none"
            : Planform.KIND_NAMES[rm.relicts.get(0).kind] + f(", lowered %.3f, depth %.1f", rm.cutoffs.get(0).level - rm.relicts.get(0).level,
                rm.relicts.get(0).depth[0]));

        // a lake over the right side of the loop: no relict vertex on a lake node
        Ground k = new Ground(131, 60, 101f).open();
        for (int j = 27; j <= 30; j++) for (int i = 66; i <= 70; i++) k.flags[j * k.width + i] = NodeFlags.LAKE;
        Planform.Parameters p3 = p.copy();
        p3.relictMinWidths = 3.0;
        Planform.Run lake = k.run(p3, 1, null);
        lake.evolve(0, 1, d, d);
        Planform.StreamResult rk = lake.results[0];
        int onLake = 0, vertices = 0;
        for (Planform.Relict b : rk.relicts) {
            for (int q = 0; q < b.x.length; q++, vertices++) if ((k.flags[k.node(b.x[q], b.z[q])] & NodeFlags.LAKE) != 0) onLake++;
        }
        report("relict water: no relict on lake nodes (the loop is cut in two around the lake)", rk.relicts.size() == 2 && onLake == 0 && vertices > 40,
            rk.relicts.size() + " pieces, " + vertices + " vertices, " + onLake + " on lake nodes");

        // the pieces under ten widths (the default limit) are stubs: dropped, the others kept as they are
        Planform.Run lake10 = k.run(p, 1, null);
        lake10.evolve(0, 1, d, d);
        int shortPieces = 0, longPieces = 0;
        String lengths = "";
        for (Planform.Relict b : rk.relicts) {
            double len = length(toDouble(b.x), toDouble(b.z));
            lengths += f(" %.1f", len);
            if (len < 10.0 * W) shortPieces++;
            else longPieces++;
        }
        boolean dropped = shortPieces >= 1 && lake10.results[0].relicts.size() == longPieces && lake10.results[0].cutoffs.size() == 1;
        for (Planform.Relict b : lake10.results[0].relicts) dropped &= length(toDouble(b.x), toDouble(b.z)) >= 10.0 * W;
        report("relict water: a piece under ten widths is dropped", dropped, "pieces at a limit of 3 widths:" + lengths + "; kept at 10: "
            + lake10.results[0].relicts.size());

        // the same loop with its limbs 16 apart
        double[][] wide = rows(loopLine(16.0, LOOP_16), W, 100.0, 0.001);
        Planform.Run far = g.run(p, 1, null);
        double[][] fo = far.evolve(0, 1, wide, wide);
        double top = 0.0;
        for (int q = 0; q < fo[0].length; q++) top = Math.max(top, fo[1][q] - LZ);
        report("neck above the limit: no cutoff, no relict, the loop stays", far.results[0].cutoffs.isEmpty() && far.results[0].relicts.isEmpty()
            && top > 97.0 && Math.abs(length(fo[0], fo[1]) - length(wide[0], wide[1])) < 15.0, f("highest point %.1f, length %.1f against %.1f", top,
            length(fo[0], fo[1]), length(wide[0], wide[1])));
    }

    static double lowestBank(Ground g, Planform.Relict b) {
        double lowest = Double.MAX_VALUE;
        int n = b.x.length;
        for (int q = 0; q < n; q++) {
            int a = Math.max(0, q - 1);
            int e = Math.min(n - 1, q + 1);
            double tx = b.x[e] - b.x[a];
            double tz = b.z[e] - b.z[a];
            double tl = Math.hypot(tx, tz);
            double edge = 0.5 * b.width[q] + 1.0;
            lowest = Math.min(lowest, g.ground(b.x[q], b.z[q]));
            lowest = Math.min(lowest, g.ground(b.x[q] - tz / tl * edge, b.z[q] + tx / tl * edge));
            lowest = Math.min(lowest, g.ground(b.x[q] + tz / tl * edge, b.z[q] - tx / tl * edge));
        }
        return lowest;
    }

    static void oxbow(Ground g, Planform.StreamResult r, double[][] out, Planform.Cutoff c, String name, byte kind, double fill) {
        boolean one = r.relicts.size() == 1;
        report("relict: one oxbow lake with its record", one && r.relicts.get(0).kind == kind && r.relicts.get(0).cutoff == c.index
            && r.relicts.get(0).stream == c.stream && Math.abs(r.relicts.get(0).age - 0.9) < 1e-12 && Math.abs(r.relicts.get(0).fill - fill) < 1e-12
            && r.relicts.get(0).joinVertex == -1, one ? Planform.KIND_NAMES[r.relicts.get(0).kind] + f(", age %.2f, fill %.3f", r.relicts.get(0).age,
            r.relicts.get(0).fill) : r.relicts.size() + " relicts");
        if (!one) return;
        Planform.Relict b = r.relicts.get(0);
        report("relict water: flat, at the level of the downstream neck point at the cut", b.level == c.level, f("%.4f", b.level));
        double nearest = Double.MAX_VALUE;
        for (int q = 0; q < b.x.length; q++) nearest = Math.min(nearest, toVertices(b.x[q], b.z[q], out[0], out[1]));
        double clip = CLIP;
        report("relict water: clipped against the active band, the rest of the loop kept", nearest >= clip && nearest < clip + 3.0
            && b.length > LOOP_11_LENGTH - 2.0 * (clip + 10.0) && b.length < LOOP_11_LENGTH - 2.0 * (clip - 14.0),
            f("nearest vertex %.2f from the line (limit %.1f), length %.1f", nearest, clip, b.length));
        double depth = 1.0 + 0.35 * Math.sqrt(W);
        boolean bed = true;
        for (int q = 0; q < b.x.length; q++) bed &= Math.abs(b.depth[q] - depth) < 1e-12 && b.width[q] == W;
        report("relict water: bed and water under the ground beside them", bed && b.level + 1.0 <= lowestBank(g, b) + 1e-9,
            f("depth %.4f, lowest bank %.4f over level %.4f", depth, lowestBank(g, b), b.level));
    }

    // ----------------------------------------------------------------------------------------------------- short clips

    static boolean[] clipped(int n, int a, int b) {
        boolean[] keep = new boolean[n];
        java.util.Arrays.fill(keep, true);
        for (int q = a; q <= b; q++) keep[q] = false;
        return keep;
    }

    /** The kept runs of a loop, "first-last first-last". */
    static String kept(boolean[] keep) {
        StringBuilder sb = new StringBuilder();
        for (int q = 0; q < keep.length; q++) {
            if (!keep[q]) continue;
            int a = q;
            while (q + 1 < keep.length && keep[q + 1]) q++;
            sb.append(sb.length() > 0 ? " " : "").append(a).append("-").append(q);
        }
        return sb.toString();
    }

    /** A loop that leaves the line at LX, runs east above it and dips to d blocks above it at LX + 100. */
    static double[] dipLine(double d) {
        double[] rel = { -440, 0, -5.5, 0, -5.5, 40, -20, 60, -20, 110, 150, 110, 150, 62, 100, d, 50, 62, 20, 62, 5.5, 40, 5.5, 0, 440, 0 };
        double[] xz = new double[rel.length];
        for (int i = 0; i < rel.length; i += 2) {
            xz[i] = LX + rel[i];
            xz[i + 1] = LZ + rel[i + 1];
        }
        return xz;
    }

    /** Ground between the bands of two pieces of one loop: the end of the first to the start of the second. */
    static double bandGap(Planform.Relict a, Planform.Relict b) {
        int e = a.x.length - 1;
        return Math.hypot(b.x[0] - a.x[e], b.z[0] - a.z[e]) - 0.5 * (a.width[e] + b.width[0]);
    }

    static void shortClips() {
        int n = 41;
        double[] x = new double[n], z = new double[n], w = new double[n];
        for (int q = 0; q < n; q++) {
            x[q] = 2.5 * q;
            w[q] = W;
        }
        boolean[] soft = new boolean[n];
        for (int q = 20; q <= 23; q++) soft[q] = true;
        boolean[] keep = clipped(n, 20, 22);
        PlanformRelicts.shortClips(keep, soft.clone(), x, z, w, 2.5);
        report("short clip: three clipped vertices in a band 10 wide do not split the loop", kept(keep).equals("0-40"), kept(keep));
        keep = clipped(n, 20, 23);
        PlanformRelicts.shortClips(keep, soft.clone(), x, z, w, 2.5);
        report("short clip: four clipped vertices split it, a spacing of ground between the bands", kept(keep).equals("0-19 24-40"), kept(keep));
        keep = clipped(n, 20, 22);
        boolean[] hard = soft.clone();
        hard[21] = false;
        PlanformRelicts.shortClips(keep, hard, x, z, w, 2.5);
        report("short clip: with a vertex that cannot be kept the clip is widened downstream to the band width", kept(keep).equals("0-19 24-40"), kept(keep));

        Planform.Parameters p = on("rate", "0", "iterations", "40", "relictLife", "4");
        Ground g = new Ground(131, 60, 101f).open();
        double[][] shallow = rows(dipLine(17.5), W, 100.0, 0.001);
        Planform.Run run = g.run(p, 1, null);
        double[][] out = run.evolve(0, 1, shallow, shallow);
        Planform.StreamResult r = run.results[0];
        int inside = 0;
        double nearest = Double.MAX_VALUE;
        for (Planform.Relict b : r.relicts) {
            for (int q = 0; q < b.x.length; q++) {
                double dist = toVertices(b.x[q], b.z[q], out[0], out[1]);
                nearest = Math.min(nearest, dist);
                if (dist < CLIP) inside++;
            }
        }
        report("relict water: a loop that dips into the bank zone of the line for less than a band width stays one piece",
            r.cutoffs.size() == 1 && r.relicts.size() == 1 && inside >= 1 && inside <= 8 && nearest > CLIP - 0.5 * (W + 2.5),
            f("%d cutoffs, %d pieces, %d vertices inside the clip distance %.2f, nearest %.2f", r.cutoffs.size(), r.relicts.size(), inside, CLIP, nearest));

        // the same loop dipping deeper; half the rain and lower ground under its second half
        Ground g2 = new Ground(131, 60, 101f).open();
        for (int j = 24; j <= 29; j++) {
            for (int i = 66; i <= 76; i++) {
                g2.rain[j * g2.width + i] = 0.5f;
                g2.terrain[j * g2.width + i] = 99.7f;
            }
        }
        double[][] deep = rows(dipLine(14.0), W, 100.0, 0.001);
        Planform.Run run2 = g2.run(p, 1, null);
        run2.evolve(0, 1, deep, deep);
        Planform.StreamResult r2 = run2.results[0];
        boolean separated = r2.cutoffs.size() == 1 && r2.relicts.size() == 2;
        String detail = r2.cutoffs.size() + " cutoffs, " + r2.relicts.size() + " pieces";
        if (separated) {
            Planform.Relict a = r2.relicts.get(0), b = r2.relicts.get(1);
            separated = a.kind == Planform.OXBOW && b.kind == Planform.WETLAND && b.level < a.level - 0.1 && bandGap(a, b) >= 2.5;
            detail = f("%s at %.3f and %s at %.3f, %.2f blocks of ground between their bands", Planform.KIND_NAMES[a.kind], a.level, Planform.KIND_NAMES[b.kind], b.level,
                bandGap(a, b));
        }
        report("relict water: a loop that dips into it for longer is two pieces with ground between, each with its own class and level", separated, detail);

        // one lake node under the top of the loop of loops(): a clip that cannot be undone
        Ground k = new Ground(131, 60, 101f).open();
        k.flags[32 * k.width + 65] = NodeFlags.LAKE;
        Planform.Parameters p3 = p.copy();
        p3.relictMinWidths = 3.0;
        double[][] d = rows(loopLine(11.0, LOOP_11), W, 100.0, 0.001);
        Planform.Run lake = k.run(p3, 1, null);
        lake.evolve(0, 1, d, d);
        Planform.StreamResult rk = lake.results[0];
        int onLake = 0;
        for (Planform.Relict b : rk.relicts) for (int q = 0; q < b.x.length; q++) if ((k.flags[k.node(b.x[q], b.z[q])] & NodeFlags.LAKE) != 0) onLake++;
        double gap = rk.relicts.size() == 2 ? bandGap(rk.relicts.get(0), rk.relicts.get(1)) : Double.NaN;
        report("relict water: one lake node under a loop leaves two pieces with a spacing of ground between their bands",
            rk.relicts.size() == 2 && onLake == 0 && gap >= 2.5 && gap < 5.5, f("%d pieces, %d vertices on the lake node, %.2f blocks between the bands",
                rk.relicts.size(), onLake, gap));

        // two loops on one line; the upstream one points a tip at the body of the downstream (younger) one
        double[] rel = { -440, 0, -5.5, 0, -5.5, 40, -20, 60, -20, 110, 130, 110, 140, 85, TIP, 70, 140, 55, 100, 62, 20, 62, 5.5, 40, 5.5, 0, 194.5, 0, 194.5, 40 };
        double[] two = new double[rel.length + LOOP_11.length + 6];
        int o = 0;
        for (int i = 0; i < rel.length; i += 2) {
            two[o++] = LX + rel[i];
            two[o++] = LZ + rel[i + 1];
        }
        for (int i = 0; i < LOOP_11.length; i += 2) {
            two[o++] = LX + 200.0 + LOOP_11[i];
            two[o++] = LZ + LOOP_11[i + 1];
        }
        double[] tail = { 205.5, 40, 205.5, 0, 440, 0 };
        for (int i = 0; i < tail.length; i += 2) {
            two[o++] = LX + tail[i];
            two[o++] = LZ + tail[i + 1];
        }
        double[][] dd = rows(two, W, 100.0, 0.001);
        Planform.Run pair = g.run(p, 1, null);
        pair.evolve(0, 1, dd, dd);
        Planform.StreamResult rp = pair.results[0];
        List<Planform.Relict> first = new ArrayList<>(), second = new ArrayList<>();
        for (Planform.Relict b : rp.relicts) (b.cutoff == 0 ? first : second).add(b);
        double apart = Double.MAX_VALUE;
        for (Planform.Relict a : first) {
            for (Planform.Relict b : second) {
                for (int q = 0; q < a.x.length; q++) apart = Math.min(apart, toVertices(a.x[q], a.z[q], toDouble(b.x), toDouble(b.z)));
            }
        }
        double between = first.size() == 2 ? bandGap(first.get(0), first.get(1)) : Double.NaN;
        // the clip against a relict at width 10: half its band + its bank zone + own half width + 1
        report("relict water: a loop that passes the bank zone of a younger relict for less than a band width is cut there, a spacing of ground between the pieces",
            rp.cutoffs.size() == 2 && first.size() == 2 && second.size() == 1 && apart >= 18.5 && between >= 2.5 && between < 5.5,
            f("%d cutoffs, pieces %d and %d, the first loop no nearer than %.2f to the second, %.2f blocks between its pieces", rp.cutoffs.size(), first.size(),
                second.size(), apart, between));
    }

    /** Where the tip of the first of the two loops stands, blocks east of its neck (the second loop's body is at 170). */
    static final double TIP = 156.0;

    static void straight() {
        double[] xz = { 80.0, 160.0, 1400.0, 160.0 };
        double[][] d = rows(xz, W, 100.0, 0.001);
        Ground g = new Ground(190, 41, 101f).open();
        Planform.Run run = g.run(on(), 1, null);
        double[][] out = run.evolve(0, 1, d, d);
        double off = 0.0;
        for (int q = 0; q < out[0].length; q++) off = Math.max(off, Math.abs(out[1][q] - 160.0));
        Planform.StreamResult r = run.results[0];
        report("a straight line does not move", r.evolved && r.windows == 1 && off == 0.0 && r.cutoffs.isEmpty() && r.movedLength == 0.0
            && Math.abs(length(out[0], out[1]) - 1320.0) < 1e-9, f("largest offset %.3g over %d vertices", off, out[0].length));
    }

    static void wall() {
        // floor 60 either side of z = 320, a wall 12 high beyond; the stream path along z = 320
        int width = 240, height = 81;
        Ground g = new Ground(width, height, 101f);
        for (int j = 0; j < height; j++) {
            if (Math.abs(j * SPACING - 320.0) > 60.0) for (int i = 0; i < width; i++) g.terrain[j * width + i] = 113f;
        }
        int[][] paths = { new int[width - 2] };
        double[][] levels = { new double[width - 2] };
        float[] area = new float[width * height];
        java.util.Arrays.fill(area, (float) ((W / 0.008) * (W / 0.008)));
        for (int i = 1; i < width - 1; i++) {
            paths[0][i - 1] = 40 * width + i;
            levels[0][i - 1] = 100.0;
        }
        Planform.Parameters p = on();
        g.field = Planform.field(paths, levels, width, height, SPACING, area, g.terrain, g.flags, p, new ChannelNetwork.Parameters());
        // rows 33 .. 47 are floor (|z - 320| <= 56), rows 32 and 48 wall: the clearance is 64 - |z - 320| on every floor node
        boolean exact = true;
        for (int j = 1; j < height - 1; j++) {
            float want = (float) Math.max(0.0, 64.0 - Math.abs(j * SPACING - 320.0));
            for (int i = 20; i < width - 20; i++) exact &= g.field.clear[j * width + i] == want && g.field.owner[j * width + i] == (Math.abs(j - 40) <= 20 ? 0 : -1);
        }
        report("field: the clearance of a floor node is its distance to the wall; the corridor is 16 widths", exact,
            f("row 40: %.1f, row 46: %.1f, row 48: %.1f", g.field.clear[40 * width + 100], g.field.clear[46 * width + 100], g.field.clear[48 * width + 100]));
        double[][] d = rows(wave(80.0, 320.0, 1700.0, W, 0.6), W, 100.0, 0.0);
        double[][] axis = straightAxis(d, 320.0);
        Planform.Run run = g.run(p, 1, null);
        double[][] out = run.evolve(0, 1, axis, d);
        double far = 0.0, before = 0.0;
        for (int q = 0; q < out[0].length; q++) far = Math.max(far, Math.abs(out[1][q] - 320.0));
        for (int q = 0; q < d[0].length; q++) before = Math.max(before, Math.abs(d[1][q] - 320.0));
        double sin = length(out[0], out[1]) / 1700.0;
        // the outer edge of the bank zone (half band 5 + bank zone 7.5) may come up to the first wall row at 64, not beyond
        report("wall: the line deforms against it", far > 35.0 && far > 2.0 * before && sin > 1.25, f("farthest %.2f from the valley line (drawn %.2f), sinuosity %.3f",
            far, before, sin));
        report("wall: the bank zone never leaves the floor", far <= 64.0 - 12.5 + 1e-6 && !run.results[0].reverted, f("farthest %.4f, limit %.1f", far, 64.0 - 12.5));
        report("wall: levels never rise, the line does not cross itself", rises(out) == 0 && crossings(out[0], out[1]) == 0, rises(out) + " rises, "
            + crossings(out[0], out[1]) + " crossings, " + run.results[0].cutoffs.size() + " cutoffs");
    }

    static void otherStream() {
        // two streams 96 apart on open ground: each owns the nodes nearer to its path (ties to the lower index)
        int width = 240, height = 81;
        Ground g = new Ground(width, height, 101f);
        int[][] paths = { new int[width - 2], new int[width - 2] };
        double[][] levels = { new double[width - 2], new double[width - 2] };
        float[] area = new float[width * height];
        java.util.Arrays.fill(area, (float) ((W / 0.008) * (W / 0.008)));
        for (int i = 1; i < width - 1; i++) {
            paths[0][i - 1] = 34 * width + i;
            paths[1][i - 1] = 46 * width + i;
            levels[0][i - 1] = 100.0;
            levels[1][i - 1] = 100.0;
        }
        Planform.Parameters p = on();
        g.field = Planform.field(paths, levels, width, height, SPACING, area, g.terrain, g.flags, p, new ChannelNetwork.Parameters());
        boolean cells = true;
        for (int j = 16; j <= 64; j++) {
            for (int i = 20; i < width - 20; i++) {
                int want = j <= 40 ? 0 : 1;
                cells &= g.field.owner[j * width + i] == want;
                // the clearance toward the other stream: one link from the first node of the other cell
                if (j >= 35 && j <= 40) cells &= g.field.clear[j * width + i] == (float) ((41 - j) * SPACING);
            }
        }
        report("field: a node belongs to the stream whose path is nearest, ties to the lower index", cells,
            "row 40 owner " + g.field.owner[40 * width + 100] + ", row 41 owner " + g.field.owner[41 * width + 100] + f(", clearance row 38 %.1f",
                g.field.clear[38 * width + 100]));
        double[][] d = rows(wave(80.0, 272.0, 1700.0, W, 0.6), W, 100.0, 0.0);
        Planform.Run run = g.run(p, 2, null);
        double[][] out = run.evolve(0, 1, straightAxis(d, 272.0), d);
        double toward = 0.0;
        for (int q = 0; q < out[0].length; q++) toward = Math.max(toward, out[1][q] - 272.0);
        // the cell ends between rows 40 and 41 (z 320 .. 328): clearance 0 at z = 328, so the centre stays 12.5 short of it
        report("other stream: the line and its bank zone stay in the cell of its own stream", toward <= 328.0 - 272.0 - 12.5 + 1e-6 && toward > 25.0,
            f("farthest toward the other stream %.4f, limit %.1f", toward, 328.0 - 272.0 - 12.5));
    }

    static void refusedCutoff() {
        // a hairpin of one stream: two wavy reaches 44 apart, joined far to the east; the fall limit of a cutoff is below zero, so none is allowed
        double[] a = wave(120.0, 300.0, 900.0, W, 0.6);
        double[] b = wave(120.0, 344.0, 900.0, W, 0.6);
        int m = a.length / 2;
        double[] xz = new double[2 * (2 * m + 9)];
        int o = 0;
        for (int q = 0; q < m; q++) {
            xz[o++] = a[2 * q];
            xz[o++] = a[2 * q + 1];
        }
        double[] turn = { 1040.0, 300.6, 1056.8, 305.9, 1066.0, 313.0, 1071.0, 322.0, 1066.0, 331.0, 1056.8, 338.1, 1040.0, 343.4 };
        for (int q = 0; q < turn.length; q++) xz[o++] = turn[q];
        for (int q = m - 1; q >= 0; q--) {
            xz[o++] = b[2 * q];
            xz[o++] = b[2 * q + 1];
        }
        double[][] d = rows(java.util.Arrays.copyOf(xz, o), W, 100.0, 0.002);
        Ground g = new Ground(160, 81, 101f).open();
        Planform.Parameters p = on("cutoffMaxDrop", "-1");
        Planform.Run run = g.run(p, 1, null);
        double[][] out = run.evolve(0, 1, d, d);
        Planform.StreamResult r = run.results[0];
        int half = out[0].length / 2;
        double nearest = Double.MAX_VALUE;
        for (int i = 0; i < half - 60; i++) {
            for (int j = half + 60; j < out[0].length; j++) {
                if (Math.abs(out[0][i] - out[0][j]) > 40.0) continue;
                nearest = Math.min(nearest, Math.hypot(out[0][i] - out[0][j], out[1][i] - out[1][j]));
            }
        }
        report("refused cutoff: the two reaches are held apart", r.cutoffs.isEmpty() && r.held > 0 && !r.reverted && nearest > 6.0 && nearest < 22.0,
            f("nearest %.2f, most vertices held %d, %d cutoffs", nearest, r.held, r.cutoffs.size()));
        report("refused cutoff: the line does not cross itself, levels never rise", crossings(out[0], out[1]) == 0 && rises(out) == 0,
            crossings(out[0], out[1]) + " crossings, " + rises(out) + " rises");
    }

    static void junction() {
        double[][] d = rows(wave(80.0, 320.0, 1700.0, W, 0.6), W, 100.0, 0.001);
        Ground g = new Ground(240, 81, 101f).open();
        // a tributary joins at node position 110 of the chain (param 110: x about 960)
        double at = 110.0;
        Planform.Run run = g.run(on(), 1, new double[][] { { at } });
        double[][] out = run.evolve(0, 1, straightAxis(d, 320.0), d);
        int kept = 0, wanted = 0;
        int o = 0;
        for (int q = 0; q < d[0].length; q++) {
            if (d[5][q] < at - 1.0 || d[5][q] > at + 3.0) continue;
            wanted++;
            while (o < out[0].length && out[5][o] < d[5][q]) o++;
            if (o < out[0].length && out[0][o] == d[0][q] && out[1][o] == d[1][q] && out[2][o] == d[2][q] && out[5][o] == d[5][q]) kept++;
        }
        Planform.StreamResult r = run.results[0];
        report("junction: the vertices a tributary may join are handed on as they were drawn", wanted > 10 && kept == wanted && r.windows == 2,
            kept + " of " + wanted + " vertices, " + r.windows + " windows");
        // with a window limit shorter than the pinned stretch, only the pins keep it in place
        Planform.Parameters low = on();
        low.minWindowWavelengths = 0.25;
        Planform.Run run2 = g.run(low, 1, new double[][] { { at } });
        double[][] out2 = run2.evolve(0, 1, straightAxis(d, 320.0), d);
        int kept2 = 0;
        o = 0;
        for (int q = 0; q < d[0].length; q++) {
            if (d[5][q] < at - 1.0 || d[5][q] > at + 3.0) continue;
            while (o < out2[0].length && out2[5][o] < d[5][q]) o++;
            if (o < out2[0].length && out2[0][o] == d[0][q] && out2[1][o] == d[1][q] && out2[2][o] == d[2][q] && out2[5][o] == d[5][q]) kept2++;
        }
        report("junction: the pinned vertices stay whatever the shortest window", kept2 == wanted && run2.results[0].windows == 2,
            kept2 + " of " + wanted + " vertices, " + run2.results[0].windows + " windows");
        Planform.Parameters loose = on();
        loose.joinWidths = 0.0;
        double[][] out0 = g.run(loose, 1, new double[][] { { at } }).evolve(0, 1, straightAxis(d, 320.0), d);
        double bendOn = sharpestAtJoins(out, d, 1.5 * W) * W;
        double bendOff = sharpestAtJoins(out0, d, 1.5 * W) * W;
        report("join: the line leaves its anchors along the drawn line", bendOn < 0.5 && bendOff > bendOn + 0.1,
            f("sharpest bend, width / radius: %.3f, without the rule %.3f", bendOn, bendOff));
        report("junction: the line moves on both sides of it", r.movedLength > 600.0 && length(out[0], out[1]) > 1.1 * length(d[0], d[1])
            && rises(out) == 0, f("moved %.0f blocks of line, length %.0f against %.0f", r.movedLength, length(out[0], out[1]), length(d[0], d[1])));
    }

    static void freePlain() {
        double[][] d = rows(wave(80.0, 1040.0, 2400.0, W, 0.6), W, 100.0, 0.001);
        Ground g = new Ground(320, 261, 101f).open();
        for (int i = 0; i < g.terrain.length; i++) g.terrain[i] = (float) (101.0 - 0.001 * ((i % g.width) * SPACING - 80.0));
        Planform.Run run = g.run(on("iterations", "960"), 1, null);
        double[][] out = run.evolve(0, 1, straightAxis(d, 1040.0), d);
        Planform.StreamResult r = run.results[0];
        double sin = length(out[0], out[1]) / 2400.0;
        report("free plain: bends grow and necks cut", sin > 1.6 && r.cutoffs.size() >= 3 && !r.reverted, f("sinuosity %.3f, %d cutoffs, %d relicts",
            sin, r.cutoffs.size(), r.relicts.size()));
        boolean records = true;
        double gap = Double.MAX_VALUE;
        for (Planform.Relict b : r.relicts) {
            records &= b.cutoff >= 0 && b.cutoff < r.cutoffs.size() && b.age < 0.3 && b.x.length >= 2;
            if (b.kind == Planform.OPEN_BRANCH) continue;
            for (int q = 0; q < b.x.length; q++) gap = Math.min(gap, toVertices(b.x[q], b.z[q], out[0], out[1]));
        }
        report("free plain: every relict has its cutoff record and keeps clear of the line", records && !r.relicts.isEmpty() && gap >= CLIP,
            f("%d relicts, nearest %.2f from the line", r.relicts.size(), gap));
        report("free plain: levels never rise, the line does not cross itself", rises(out) == 0 && crossings(out[0], out[1]) == 0, rises(out)
            + " rises, " + crossings(out[0], out[1]) + " crossings");
        // bends: the circle through the points 5 blocks of arc either side, one sample per vertex
        int tight = 0, samples = 0;
        double[] arc = ChannelNetwork.arc(out);
        for (int q = 0; q < out[0].length; q++) {
            int a = ChannelNetwork.atOrBefore(arc, arc[q] - 5.0);
            int b = ChannelNetwork.atOrAfter(arc, arc[q] + 5.0);
            if (arc[q] - arc[a] < 4.0 || arc[b] - arc[q] < 4.0) continue;
            samples++;
            double k = Math.abs(ChannelNetwork.menger(out[0], out[1], a, q, b));
            if (k > 1.0 / (1.5 * W)) tight++;
        }
        report("free plain: bends tighter than 1.5 widths are rare", tight * 200 < samples, tight + " of " + samples + " vertices");
    }

    static void untouched() {
        double[] xz = wave(80.0, 320.0, 1700.0, W, 0.6);
        Ground g = new Ground(240, 81, 101f).open();
        double[][] d = rows(xz, W, 100.0, 0.001);
        Planform.Parameters off = new Planform.Parameters();
        report("migration 0: the drawn rows are handed on untouched", g.run(off, 1, null).evolve(0, 1, d, d) == d, "");
        Planform.Run idle = g.run(off, 1, null);
        idle.evolve(0, 1, d, d);
        report("migration 0: no window is opened", idle.results[0] == null || (!idle.results[0].evolved && idle.results[0].windows == 0),
            idle.results[0] == null ? "no result" : idle.results[0].windows + " windows");
        int[] levels = ChannelNetwork.buildLevels(new int[] { -1, 0, 1, 0, -1, 2 });
        report("parallel geometry: a stream is built one level after the stream it joins",
            java.util.Arrays.equals(levels, new int[] { 0, 1, 2, 1, 0, 3 }), java.util.Arrays.toString(levels));
        double[][] steep = rows(xz, W, 200.0, 0.03);
        report("a steep reach stays as drawn", g.run(on(), 1, null).evolve(0, 1, steep, steep) == steep, "slope 0.03");
        java.util.Arrays.fill(g.rock, 0.25f);
        report("a reach in hard rock stays as drawn", g.run(on(), 1, null).evolve(0, 1, d, d) == d, "erodibility 0.25");
        java.util.Arrays.fill(g.rock, 1f);
        double[][] narrow = rows(xz, 3.5, 100.0, 0.001);
        report("a narrow stream stays as drawn", g.run(on(), 1, null).evolve(0, 1, narrow, narrow) == narrow, "width 3.5");
        // a floor 3 widths wide: clear only within 16 blocks of z = 320
        Ground tight = new Ground(240, 81, 101f);
        int[] owner = new int[240 * 81];
        float[] clear = new float[240 * 81];
        for (int i = 0; i < clear.length; i++) clear[i] = (float) Math.max(0.0, 24.0 - Math.abs((i / 240) * SPACING - 320.0));
        tight.field = new Planform.Field(owner, clear);
        double[][] calm = rows(wave(80.0, 320.0, 1700.0, W, 0.2), W, 100.0, 0.001);
        report("a reach short of room stays as drawn", tight.run(on(), 1, null).evolve(0, 1, calm, calm) == calm, "floor 3 widths across");
        // bends of 5 widths wavelength: too short to grow, the bend model would only smooth them away
        double[][] ripple = rows(wave(80.0, 320.0, 1700.0, 4.5, 0.8), W, 100.0, 0.001);
        Planform.Run kept = g.run(on(), 1, null);
        double[][] same = kept.evolve(0, 1, straightAxis(ripple, 320.0), ripple);
        report("a window that would only lose its bends is handed on as drawn", same == ripple && kept.results[0].keptAsDrawn == 1
            && kept.results[0].cutoffs.isEmpty(), kept.results[0].keptAsDrawn + " windows kept as drawn");
        double[][] moved = g.run(on(), 1, null).evolve(0, 1, d, d);
        report("the same reach with room, gentle, in soft rock, 10 wide does move", moved != d && length(moved[0], moved[1]) > 1.1 * length(d[0], d[1]),
            f("length %.0f against %.0f", length(moved[0], moved[1]), length(d[0], d[1])));
    }

    // ----------------------------------------------------------------------------------------------------- hand-over

    /** Nodes within radius of (x, z): { how many, how many of them not in the mask }. */
    static int[] around(Planform.Run run, Ground g, double x, double z, double radius) {
        int near = 0, missing = 0;
        for (int v = (int) Math.ceil((z - radius) / SPACING); v <= (int) Math.floor((z + radius) / SPACING); v++) {
            for (int u = (int) Math.ceil((x - radius) / SPACING); u <= (int) Math.floor((x + radius) / SPACING); u++) {
                if (u < 0 || v < 0 || u >= g.width || v >= g.height) continue;
                if (Math.hypot(u * SPACING - x, v * SPACING - z) > radius) continue;
                near++;
                if (run.swept[v * g.width + u] == 0) missing++;
            }
        }
        return new int[] { near, missing };
    }

    static void handover() {
        // the run of the free plain: the mask against the handed-on line and against the loops the cutoffs bypassed
        double[][] d = rows(wave(80.0, 1040.0, 2400.0, W, 0.6), W, 100.0, 0.001);
        Ground g = new Ground(320, 261, 101f).open();
        for (int i = 0; i < g.terrain.length; i++) g.terrain[i] = (float) (101.0 - 0.001 * ((i % g.width) * SPACING - 80.0));
        Planform.Run run = g.run(on("iterations", "960"), 1, null);
        double[][] out = run.evolve(0, 1, straightAxis(d, 1040.0), d);
        Planform.StreamResult r = run.results[0];
        int marked = 0;
        for (byte b : run.swept) marked += b;
        int near = 0, missing = 0;
        for (double[] w : r.windowInfo) {
            for (int q = (int) w[2]; q <= (int) w[3]; q++) {
                int[] a = around(run, g, out[0][q], out[1][q], 0.5 * W);
                near += a[0];
                missing += a[1];
            }
        }
        report("hand-over: every node within half the band of a handed-on window is in the swept mask", near > 200 && missing == 0 && marked > near / 4,
            missing + " of " + near + " node visits missing; " + marked + " nodes marked");
        int loopNear = 0, loopMissing = 0;
        for (Planform.Cutoff c : r.cutoffs) {
            for (int q = 0; q < c.loopX.length; q++) {
                int[] a = around(run, g, c.loopX[q], c.loopZ[q], 0.5 * W);
                loopNear += a[0];
                loopMissing += a[1];
            }
        }
        report("hand-over: the mask holds the loops the cutoffs bypassed", r.cutoffs.size() >= 3 && loopNear > 50 && loopMissing == 0,
            loopMissing + " of " + loopNear + " node visits missing on " + r.cutoffs.size() + " loops");
        // a straight line keeps its drawing: no rows, no mark
        double[][] flat = rows(new double[] { 80.0, 160.0, 1400.0, 160.0 }, W, 100.0, 0.001);
        Planform.Run still = new Ground(190, 41, 101f).open().run(on(), 1, null);
        still.evolve(0, 1, flat, flat);
        int stillMarks = 0;
        for (byte b : still.swept) stillMarks += b;
        report("hand-over: an evolved stream hands on its rows, a stream that keeps its drawing none and no mark",
            r.line == out && still.results[0].line == null && stillMarks == 0, stillMarks + " marks beside the straight line");
        // two windows either side of a pinned junction: ripples that only lose their bends (kept as drawn), then bends that grow
        double[] first = wave(80.0, 320.0, 850.0, 4.5, 0.8);
        double[] second = wave(930.0, 320.0, 850.0, W, 0.6);
        double[] both = new double[first.length + second.length - 2];
        System.arraycopy(first, 0, both, 0, first.length);
        System.arraycopy(second, 2, both, first.length, second.length - 2);
        double[][] two = rows(both, W, 100.0, 0.001);
        int pin = 0;
        for (int q = 0; q < two[0].length; q++) if (Math.abs(two[0][q] - 930.0) < Math.abs(two[0][pin] - 930.0)) pin = q;
        Ground g2 = new Ground(240, 81, 101f).open();
        Planform.Run mixed = g2.run(on(), 1, new double[][] { { two[5][pin] } });
        double[][] out2 = mixed.evolve(0, 1, straightAxis(two, 320.0), two);
        int before = 0, after = 0;
        for (int i = 0; i < mixed.swept.length; i++) {
            if (mixed.swept[i] == 0) continue;
            if ((i % g2.width) * SPACING < 900.0) before++;
            else after++;
        }
        Planform.StreamResult rm = mixed.results[0];
        report("hand-over: a window handed on as drawn leaves no mark", rm.windows == 2 && rm.keptAsDrawn == 1 && out2 != two && before == 0 && after > 50,
            rm.windows + " windows, " + rm.keptAsDrawn + " kept as drawn; marks beside it " + before + ", beside the evolved window " + after);
        // two streams: the drawn crests of stream 0 come within the mask's reach of the other stream's cell
        int width = 240, height = 81;
        Ground g3 = new Ground(width, height, 101f);
        int[][] paths = { new int[width - 2], new int[width - 2] };
        double[][] levels = { new double[width - 2], new double[width - 2] };
        float[] area = new float[width * height];
        java.util.Arrays.fill(area, (float) ((W / 0.008) * (W / 0.008)));
        for (int i = 1; i < width - 1; i++) {
            paths[0][i - 1] = 34 * width + i;
            paths[1][i - 1] = 46 * width + i;
            levels[0][i - 1] = 100.0;
            levels[1][i - 1] = 100.0;
        }
        Planform.Parameters p = on();
        g3.field = Planform.field(paths, levels, width, height, SPACING, area, g3.terrain, g3.flags, p, new ChannelNetwork.Parameters());
        double[][] close = rows(wave(80.0, 304.0, 1700.0, W, 1.3), W, 100.0, 0.0);
        double crest = 0.0;
        for (int q = 0; q < close[0].length; q++) crest = Math.max(crest, close[1][q]);
        Planform.Run pair = g3.run(p, 2, null);
        pair.evolve(0, 1, straightAxis(close, 304.0), close);
        int own = 0, foreign = 0;
        for (int i = 0; i < pair.swept.length; i++) {
            if (pair.swept[i] == 0) continue;
            if (g3.field.owner[i] == 0) own++;
            else foreign++;
        }
        // row 41 (z = 328) is the first row of the other cell; the mask reaches half the band and half a spacing: 9 blocks
        report("hand-over: only nodes of the stream's own cell are marked", pair.results[0].evolved && own > 100 && foreign == 0 && crest > 328.0 - 9.0,
            own + " own nodes, " + foreign + " of another cell; drawn crest at z " + f("%.1f", crest) + "; windows " + pair.results[0].windows + ", kept as drawn " + pair.results[0].keptAsDrawn + ", reverted " + pair.results[0].reverted);
    }

    // ------------------------------------------------------------------------------------------------------- island

    static String digest(ChannelNetwork net) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        ByteBuffer bb = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        for (ChannelNetwork.Stream s : net.streams) {
            for (double[] a : new double[][] { s.x, s.z, s.water, s.bed, s.width }) put(md, bb, a);
        }
        for (Planform.Relict r : net.relicts) {
            put(md, bb, new double[] { r.stream, r.cutoff, r.kind, r.joinVertex, r.age, r.fill, r.level });
            for (double[] a : new double[][] { r.x, r.z, r.width, r.depth }) put(md, bb, a);
        }
        for (Planform.Cutoff c : net.cutoffs) {
            put(md, bb, new double[] { c.stream, c.iteration, c.x0, c.z0, c.x1, c.z1, c.neck, c.bypassed, c.drop, c.level });
            put(md, bb, c.loopX);
            put(md, bb, c.loopZ);
        }
        StringBuilder sb = new StringBuilder();
        for (byte x : md.digest()) sb.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
        return sb.toString();
    }

    private static void put(MessageDigest md, ByteBuffer bb, double[] a) {
        bb.clear();
        bb.putLong(a.length);
        md.update(bb.array(), 0, 8);
        for (double v : a) {
            bb.clear();
            bb.putLong(Double.doubleToRawLongBits(v));
            md.update(bb.array(), 0, 8);
        }
    }

    static void island() throws Exception {
        SyntheticIsland island = new SyntheticIsland(7, GateFixtures.SEA, 3072.0, 3072.0, 2700.0);
        HydrologyInput in = GateFixtures.input(island, 1, false, null, null);
        HydrologySolver.Detailed base = HydrologySolver.solveDetailed(in, false);
        String baseDigest = digest(base.network);
        report("island: the core with the hook and no planform parameters gives the pinned island hash",
            GateFixtures.legacyHash(base.result.stored).equals(GateFixtures.PINNED_ISLAND), base.result.contentHash);
        HydrologyInput zero = GateFixtures.input(island, 1, false, null, null);
        zero.network.set("planform.migration", "0");
        HydrologySolver.Detailed off = HydrologySolver.solveDetailed(zero, false);
        report("island: migration 0 is the parity run, content hash and every stream array bit for bit",
            GateFixtures.legacyHash(off.result.stored).equals(GateFixtures.PINNED_ISLAND) && digest(off.network).equals(baseDigest) && off.network.planformRun == null
                && off.network.relicts.isEmpty(), off.result.contentHash);
        ChannelNetwork.Parameters np = GateFixtures.input(island, 1, false, null, null).network;
        np.set("planform.migration", "1");
        ChannelNetwork one = ChannelNetwork.extract(base.state, base.solve.routing, np, 0.0, 0.0, 1, null);
        ChannelNetwork many = ChannelNetwork.extract(base.state, base.solve.routing, np, 0.0, 0.0, 16, null);
        ChannelNetwork again = ChannelNetwork.extract(base.state, base.solve.routing, np, 0.0, 0.0, 16, null);
        String d1 = digest(one);
        int evolved = 0, windows = 0, reverted = 0;
        for (Planform.StreamResult r : one.planformRun.results) {
            if (r == null) continue;
            if (r.evolved) evolved++;
            if (r.reverted) reverted++;
            windows += r.windows;
        }
        System.out.println("INFO island with the stage: " + one.streams.size() + " streams, " + evolved + " evolved, " + windows + " windows, "
            + one.cutoffs.size() + " cutoffs, " + one.relicts.size() + " relicts, " + reverted + " reverted; digest " + d1);
        report("island: with the stage on, 1 thread = 16 threads = 16 threads again", evolved >= 3 && d1.equals(digest(many)) && d1.equals(digest(again))
            && !d1.equals(baseDigest), evolved + " streams evolved");
        report("island: the stage on = pinned", d1.equals(PINNED_ISLAND_PLANFORM), d1);
        int marks = 0, foreign = 0, lines = 0;
        boolean sameLines = true;
        for (int i = 0; i < one.planformRun.swept.length; i++) {
            if (one.planformRun.swept[i] == 0) continue;
            marks++;
            int o = one.planformRun.owner[i];
            if (o < 0 || one.planformRun.results[o] == null || one.planformRun.results[o].line == null) foreign++;
        }
        for (int k = 0; k < one.streams.size(); k++) {
            double[][] a = one.planformRun.results[k] == null ? null : one.planformRun.results[k].line;
            double[][] b = many.planformRun.results[k] == null ? null : many.planformRun.results[k].line;
            if (a != null) lines++;
            sameLines &= (a == null) == (b == null) && (a == null || (java.util.Arrays.equals(a[0], b[0]) && java.util.Arrays.equals(a[1], b[1])
                && java.util.Arrays.equals(a[5], b[5])));
        }
        report("island: the hand-over is the same at 1 and 16 threads; every marked node lies in the cell of a stream that hands on a line",
            marks > 100 && foreign == 0 && lines >= 3 && sameLines && java.util.Arrays.equals(one.planformRun.swept, many.planformRun.swept),
            marks + " nodes marked, " + lines + " lines handed on");
        int joined = 0, same = 0, tributaries = 0, rising = 0;
        for (int k = 0; k < one.streams.size(); k++) {
            ChannelNetwork.Stream s = one.streams.get(k);
            for (int q = 1; q < s.water.length; q++) if (s.water[q] > s.water[q - 1] || (float) s.water[q] > (float) s.water[q - 1]) rising++;
            if (s.receivingStream < 0) continue;
            tributaries++;
            ChannelNetwork.Stream r = one.streams.get(s.receivingStream);
            ChannelNetwork.Stream b = base.network.streams.get(k);
            int e = s.x.length - 1;
            for (int q = 0; q < r.x.length; q++) {
                if (r.x[q] == s.x[e] && r.z[q] == s.z[e] && r.water[q] == s.water[e]) {
                    joined++;
                    break;
                }
            }
            if (s.x[e] == b.x[b.x.length - 1] && s.z[e] == b.z[b.z.length - 1] && s.water[e] == b.water[b.water.length - 1]) same++;
        }
        report("island: every tributary ends on a vertex of its receiver at its level, the vertex it ends on without the stage",
            tributaries > 0 && joined == tributaries && same == tributaries, joined + " joined, " + same + " unchanged of " + tributaries);
        report("island: no level rises along any line", rising == 0 && reverted == 0, rising + " rises");
    }
}
