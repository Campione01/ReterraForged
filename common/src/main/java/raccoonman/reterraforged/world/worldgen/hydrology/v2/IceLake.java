package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierBasins.Floor;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierIce.*;

/** Water owns the shoreline. The ice and its dry bed can recede together. */
final class IceLake {
    /** A missing station at the shaft or the open tunnel. It has a rim to protect, unlike a rejected floor. */
    static final double OPENING = Double.NEGATIVE_INFINITY;
    private static final int REACH = 136, NORMAL = 7;
    private final int w, h, x0, z0, seed;
    private final GlacierPlan.Valley valley;
    private final double[] x, z, arc;
    private final double end;
    private final int[] site, squared;
    private final double[] start;

    IceLake(GlacierPlan.Valley valley, int seed, double[] x, double[] z, double[] arc) {
        w = (valley.width() - 1) * valley.step();
        h = (valley.height() - 1) * valley.step();
        x0 = valley.x();
        z0 = valley.z();
        this.valley = valley;
        this.seed = seed;
        this.x = x;
        this.z = z;
        this.arc = arc;
        end = arc[arc.length - 1];
        site = new int[h];
        squared = new int[h];
        start = new double[h];
    }

    private static final class Shore {
        int left = Integer.MAX_VALUE, top = Integer.MAX_VALUE, right, bottom;
        boolean front;
    }

    static boolean front(long col, double remaining, double across) {
        return has(col, TUNNEL) || Math.abs(remaining) <= 55 && Math.abs(across) <= 55;
    }

    /** Offset and shade are no longer needed by the moraine and snow passes. All distances cross tile boundaries. */
    void shape(long[] ice, int[] lakes, double[] along, double[] distance, byte[] protection, SolveControl control) {
        shape(ice, lakes, along, distance, protection, control, null);
    }

    boolean shape(long[] ice, int[] lakes, double[] along, double[] distance, byte[] protection, SolveControl control,
                  Floor floor) {
        var shores = new Int2ObjectOpenHashMap<Shore>();
        int[] faces = {-1, 1, -w, w};
        for (int j = 1; j < h - 1; j++) {
            control.check();
            for (int i = j * w + 1; i < (j + 1) * w - 1; i++) {
                int lake = lakes[i];
                if ((lake & 65535) == 0) continue;
                for (int face : faces) {
                    int p = i + face;
                    if (ice[p] == 0) continue;
                    Shore s = shores.get(lake);
                    if (s == null) shores.put(lake, s = new Shore());
                    int a = i % w;
                    s.left = Math.min(s.left, a);
                    s.right = Math.max(s.right, a);
                    s.top = Math.min(s.top, j);
                    s.bottom = Math.max(s.bottom, j);
                    if (front(ice[p], end - along[p], distance[p])) s.front = true;
                }
            }
        }
        if (shores.isEmpty()) return false;
        // The lateral offsets are spent. Use their plane as a queue before computing distances.
        // Follow overlapping caps as GlacierSupport does. The far abutment of a chain can be
        // the tunnel's only support even when it lies beyond the tunnel's own collar.
        int count = 0;
        for (int i = 0; i < ice.length; i++) {
            protection[i] = 8;
            if (has(ice[i], TUNNEL)) {
                protection[i] = 0;
                distance[count++] = i;
            }
        }
        for (int head = 0; head < count; head++) {
            int i = (int) distance[head];
            int low = has(ice[i], BRIDGE) ? roof(ice[i]) - CAP_BLOCKS + 1 : base(ice[i]);
            for (int face : faces) {
                int p = i + face;
                if (protection[p] != 0 && has(ice[p], BRIDGE)
                        && low <= roof(ice[p]) && roof(ice[i]) >= roof(ice[p]) - CAP_BLOCKS + 1) {
                    protection[p] = 0;
                    distance[count++] = p;
                }
            }
        }
        for (int i = 0; i < ice.length; i++) {
            if (protection[i] != 0 && along[i] != OPENING) continue;
            int a = i % w, b = i / w;
            for (int dz = Math.max(-7, -b); dz <= Math.min(7, h - 1 - b); dz++) {
                for (int dx = Math.max(-7, -a); dx <= Math.min(7, w - 1 - a); dx++) {
                    int p = i + dz * w + dx;
                    protection[p] = (byte) Math.min(protection[p], Math.max(Math.abs(dx), Math.abs(dz)));
                }
            }
        }
        // Store proposed thicknesses in the unused high halves of dry samples. Every lake sees the original roof.
        for (var entry : shores.int2ObjectEntrySet()) {
            int lake = entry.getIntKey();
            Shore s = entry.getValue();
            int radius = s.front ? 25 : REACH;
            int left = Math.max(0, s.left - radius), top = Math.max(0, s.top - radius);
            int right = Math.min(w - 1, s.right + radius), bottom = Math.min(h - 1, s.bottom + radius);
            distances(lakes, lake, distance, left, top, right, bottom, control);
            for (int j = top; j <= bottom; j++) {
                control.check();
                for (int k = left; k <= right; k++) {
                    int i = j * w + k;
                    if (ice[i] == 0 || protection[i] <= 2 || distance[i] >= radius) continue;
                    int depth = roof(ice[i]) - rock(ice[i]);
                    int limit = limit(s.front, lake >> 16, k, j, along[i], distance, ice[i]);
                    if (limit >= depth && !(depth == 1 && distance[i] == 1)) continue;
                    int kept = (int) Math.round(depth - (depth - limit) * ShoreCurve.fade(2 - protection[i], 6));
                    if (lakes[i] == 0 || kept < lakes[i] >>> 16) lakes[i] = kept << 16;
                }
            }
        }
        for (int i = 0; i < ice.length; i++) {
            if (ice[i] == 0 || lakes[i] == 0) continue;
            // On a thin divide keep the higher of the two seals, even if the lower lake set the cap.
            int kept = lakes[i] >>> 16;
            for (int face : faces) {
                int wet = lakes[i + face];
                if ((wet & 65535) != 0) kept = Math.max(kept, (wet >> 16) - rock(ice[i]));
            }
            ice[i] = lower(ice[i], kept);
        }
        // Only after the broad slopes are finished do we know which neighbours are bare rubble.
        for (int j = 1; j < h - 1; j++) {
            control.check();
            for (int i = j * w + 1; i < (j + 1) * w - 1; i++) {
                if ((lakes[i] & 65535) == 0) continue;
                for (int face : faces) trimTip(ice, lakes, protection, faces, i + face);
            }
        }
        if (floor == null || shores.values().stream().allMatch(s -> s.front)) return false;
        banks(ice, lakes, along, distance, protection, control, shores, floor, faces);
        return true;
    }

    // The moraine and the arch are finished. Keep the original dry floor in the station plane.
    // Read only the missing part of the shore, including the water beyond the ice footprint.
    private void banks(long[] ice, int[] lakes, double[] ground, double[] d, byte[] kind, SolveControl control,
                       Int2ObjectOpenHashMap<Shore> shores, Floor floor, int[] faces) {
        for (int i = 0; i < ice.length; i++) {
            boolean free = kind[i] == 8;
            kind[i] = 0;
            ground[i] = !free ? Double.NaN : ice[i] == 0 ? OPENING : rock(ice[i]);
            if ((lakes[i] & 65535) == 0) lakes[i] = 0;
        }
        // Follow a reach beyond the first survey box if its water is still level.
        while (extend(lakes, ground, d, kind, control, shores, floor, faces)) control.check();
        for (var entry : shores.int2ObjectEntrySet()) {
            Shore s = entry.getValue();
            if (s.front) continue;
            int lake = entry.getIntKey(), level = lake >> 16;
            int left = Math.max(2, s.left - RUN), top = Math.max(2, s.top - RUN);
            int right = Math.min(w - 3, s.right + RUN), bottom = Math.min(h - 3, s.bottom + RUN);
            distances(lakes, lake, d, left, top, right, bottom, control);
            int refused = 0, changed = 0;
            for (int j = top; j <= bottom; j++) {
                control.check();
                for (int i = j * w + left; i <= j * w + right; i++) {
                    if (d[i] > RUN || !Double.isFinite(ground[i]) || kind[i] != 0) continue;
                    long col = ice[i];
                    int old = col == 0 ? (int) Math.floor(ground[i]) : roof(col);
                    if (old - level < 6) continue;
                    int y = bank(old, level, d[i], i, ground, kind);
                    if (y >= old) continue;
                    if (!sealed(lakes, kind, i, old, y)) {
                        refused++;
                        continue;
                    }
                    if (col != 0 && retainsIce(col, y, i)) ice[i] = lower(col, y - rock(col));
                    else ice[i] = pack(y - 1, y, y, ANDESITE, BARE);
                    changed++;
                }
            }
            if (Boolean.getBoolean("rtf.fluvial.publicationMetrics")) {
                System.err.println("RTF_ICE_SHORE lake=" + ((lake & 65535) - 1) + " lowered=" + changed + " refused=" + refused);
            }
        }
    }

    // Match GlacierBlocks.layer at the deepest remaining block. A single layer becomes a mineral cap.
    private boolean retainsIce(long col, int top, int i) {
        if (top <= rock(col) + 1) return false;
        int depth = top - base(col);
        double limit = coverDepth(col, 1.0);
        if (limit == 0 || depth >= limit) return true;
        return depth > coverDepth(col, lens(x0 + i % w, z0 + i / w));
    }

    private boolean extend(int[] lakes, double[] ground, double[] d, byte[] kind, SolveControl control,
                           Int2ObjectOpenHashMap<Shore> shores, Floor floor, int[] faces) {
        boolean read = false;
        for (var entry : shores.int2ObjectEntrySet()) {
            Shore s = entry.getValue();
            if (s.front) continue;
            int halo = RUN + BUMP;
            int left = Math.max(1, s.left - halo), top = Math.max(1, s.top - halo);
            int right = Math.min(w - 2, s.right + halo), bottom = Math.min(h - 2, s.bottom + halo);
            distances(lakes, entry.getIntKey(), d, left, top, right, bottom, control);
            for (int j = top; j <= bottom; j++) {
                control.check();
                for (int i = j * w + left; i <= j * w + right; i++) {
                    if (d[i] <= halo && kind[i] == 0 && lakes[i] == 0 && ground[i] == OPENING) {
                        kind[i] = Floor.FRINGE;
                        read = true;
                    }
                }
            }
        }
        if (read) floor.read(x0, z0, w, kind, ground);
        int tail = 0;
        boolean expanded = false;
        for (int i = 0; i < lakes.length; i++) {
            if (kind[i] == Floor.FRINGE) kind[i] = 0;
            if (kind[i] == Floor.LAKE && lakes[i] == 0) {
                lakes[i] = (int) ground[i];
                Shore s = shores.get(lakes[i]);
                expanded |= s != null && !s.front;
            }
            if (kind[i] == Floor.CHANNEL || kind[i] == Floor.SEAL) lakes[i] = (int) ground[i] << 16;
            if ((lakes[i] & 65535) == 0) continue;
            kind[i] = Floor.LAKE;
            ground[i] = lakes[i];
            Shore s = shores.get(lakes[i]);
            if (s != null && !s.front) d[tail++] = i;
        }
        // A channel belongs to this shore only up to the first change of water block.
        for (int head = 0; head < tail; head++) {
            int i = (int) d[head];
            Shore s = shores.get(lakes[i]);
            int a = i % w, b = i / w;
            expanded |= a < s.left || a > s.right || b < s.top || b > s.bottom;
            s.left = Math.min(s.left, a);
            s.right = Math.max(s.right, a);
            s.top = Math.min(s.top, b);
            s.bottom = Math.max(s.bottom, b);
            for (int face : faces) {
                int p = i + face;
                if (kind[p] != Floor.CHANNEL || lakes[p] >> 16 != lakes[i] >> 16) continue;
                expanded = true;
                kind[p] = Floor.LAKE;
                lakes[p] = lakes[i];
                ground[p] = lakes[i];
                d[tail++] = p;
            }
        }
        return expanded;
    }

    private static final int RUN = 40, BUMP = 3;

    // A rib stands higher at the water and recovers the hillside sooner than a rubble apron.
    private int bank(int old, int level, double distance, int i, double[] ground, byte[] kind) {
        int a = i % w, b = i / w, px = x0 + a, pz = z0 + b;
        double grade = GlacierSurface.rockGrade(valley, a, b);
        double across = a >= BUMP && a < w - BUMP ? bump(ground, kind, i, BUMP) : 0;
        double along = b >= BUMP && b < h - BUMP ? bump(ground, kind, i, w * BUMP) : 0;
        // A ridge can be level along its length. Count its prominence once, even at a peak.
        double high = Math.max(0, Math.max(across, along)), low = Math.min(0, Math.min(across, along));
        double bump = Math.clamp(high + low, -3, 3);
        return old - (int) Math.round(LakeBank.lowering(seed, px, pz, grade, old - level, distance, bump, RUN));
    }

    // Opposite dry samples cancel a uniform grade. The survey plane never contains a previous cut.
    private static double bump(double[] ground, byte[] kind, int i, int step) {
        if (kind[i - step] != 0 || kind[i + step] != 0) return 0;
        double mean = (ground[i - step] + ground[i + step]) * 0.5;
        return Double.isFinite(mean) ? ground[i] - mean : 0;
    }

    private boolean sealed(int[] lakes, byte[] kind, int i, int old, int top) {
        for (int j = i - w; j <= i + w; j += w) {
            for (int p = j - 1; p <= j + 1; p++) {
                if ((kind[p] == Floor.LAKE || kind[p] == Floor.CHANNEL || kind[p] == Floor.SEAL)
                        && (top <= lakes[p] >> 16 || old - (lakes[p] >> 16) < 6)) return false;
            }
        }
        return true;
    }

    static long lower(long col, int depth) {
        int rock = rock(col), top = Math.min(roof(col), rock + depth);
        if (top == rock + 1) {
            int stone = cover(col) >= GRAVEL ? cover(col) : ANDESITE;
            return pack(rock, top, top, stone, DEBRIS);
        }
        if (top == roof(col)) return col;
        int flags = flags(col);
        if (top - base(col) < BRIDGE_FLOOR_DEPTH) flags &= ~BRIDGE;
        return pack(rock, base(col), top, cover(col), flags);
    }

    private static boolean hasIce(long col) {
        return col != 0 && (roof(col) > rock(col) + 1 || cover(col) < GRAVEL);
    }

    // Removing a tip can make only its sole ice neighbour narrow. Follow that neighbour
    // immediately, even against the scan direction. A rubble cap never counts as support.
    private static void trimTip(long[] ice, int[] lakes, byte[] protection, int[] faces, int i) {
        while (i >= 0 && protection[i] > 2 && hasIce(ice[i])) {
            int next = -1;
            int level = Integer.MIN_VALUE;
            for (int face : faces) {
                int p = i + face;
                if ((lakes[p] & 65535) != 0) {
                    level = Math.max(level, lakes[p] >> 16);
                } else if (hasIce(ice[p])) {
                    if (next >= 0) return;
                    next = p;
                }
            }
            if (level == Integer.MIN_VALUE) return;
            int seal = Math.max(1, level - rock(ice[i]));
            ice[i] = lower(ice[i], seal);
            if (seal > 1) return;
            i = next;
        }
    }

    private int limit(boolean front, int level, int a, int b, double along, double[] d, long col) {
        int i = b * w + a;
        double nx = d[i - Math.min(a, NORMAL)] - d[i + Math.min(w - 1 - a, NORMAL)];
        double nz = d[i - Math.min(b, NORMAL) * w] - d[i + Math.min(h - 1 - b, NORMAL) * w];
        int j = Arrays.binarySearch(arc, along);
        j = Math.clamp(j < 0 ? -j - 1 : j, 1, arc.length - 1);
        double length = arc[j] - arc[j - 1];
        double east = (x[j] - x[j - 1]) / length, south = (z[j] - z[j - 1]) / length;
        double facing = (east * nx + south * nz) / Math.max(3, Math.hypot(nx, nz));
        int px = x0 + a, pz = z0 + b;
        double wave = ShoreCurve.noise(seed + 177, px, pz, 19);
        int depth = roof(col) - rock(col);
        if (front) {
            double side = Math.abs((pz - z[j]) * east - (px - x[j]) * south);
            double cliff = ShoreCurve.fade(0.32 - facing, 0.52) * ShoreCurve.fade(side - 55, 36)
                * ShoreCurve.fade(Math.abs(end - along) - 85, 55) * ShoreCurve.fade(3 - depth, 5);
            double back = ShoreCurve.fade(2.7 - d[i], 16 + 5 * wave);
            return Math.max(1, (int) Math.round(depth * (back + (1 - back) * cliff)));
        }
        double step = ShoreCurve.fade(0.55 - facing, 0.4) * ShoreCurve.fade(0.02 - wave, 0.65)
            * (3.7 + 1.4 * wave) * ShoreCurve.fade(d[i] - 20, 16);
        double relief = rock(col) - level;
        double slope = 0.42 * (d[i] - 0.5) + Math.min(1, d[i] / 12) * 1.45 * wave + step;
        double cap = Math.max(1, slope - Math.min(relief, 0) - 0.33 * Math.max(relief, 0));
        double join = Math.max(0, 6 - Math.abs(cap - depth));
        cap = Math.min(cap, depth) - join * join / 24;
        return Math.max(1, (int) Math.round(depth - (depth - cap) * ShoreCurve.fade(d[i] - REACH, 56)));
    }

    /** Row distances followed by the lower envelope of the squared distances in each column. */
    private void distances(int[] lakes, int lake, double[] d, int left, int top, int right, int bottom, SolveControl control) {
        left = Math.max(0, left - NORMAL);
        top = Math.max(0, top - NORMAL);
        right = Math.min(w - 1, right + NORMAL);
        bottom = Math.min(h - 1, bottom + NORMAL);
        for (int j = top; j <= bottom; j++) {
            control.check();
            int run = REACH + NORMAL;
            for (int i = j * w + left; i <= j * w + right; i++) {
                run = lakes[i] == lake ? 0 : run + 1;
                d[i] = run;
            }
            run = REACH + NORMAL;
            for (int i = j * w + right; i >= j * w + left; i--) {
                run = lakes[i] == lake ? 0 : run + 1;
                d[i] = Math.min(d[i], run);
            }
        }
        for (int a = left; a <= right; a++) {
            control.check();
            int count = 0;
            for (int j = top; j <= bottom; j++) {
                int run = (int) d[j * w + a];
                if (run > REACH + NORMAL) continue;
                int cost = run * run;
                double cut = Double.NEGATIVE_INFINITY;
                while (count > 0) {
                    int p = site[count - 1];
                    cut = (j + p + (cost - squared[count - 1]) / (double) (j - p)) * 0.5;
                    if (cut > start[count - 1]) break;
                    count--;
                }
                site[count] = j;
                squared[count] = cost;
                start[count++] = cut;
            }
            int k = 0;
            for (int j = top; j <= bottom; j++) {
                while (k + 1 < count && start[k + 1] <= j) k++;
                double dz = j - site[k];
                d[j * w + a] = count == 0 ? REACH + NORMAL : Math.sqrt(dz * dz + squared[k]);
            }
        }
    }
}
