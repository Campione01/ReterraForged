package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierPlan.Valley;

// Trough and face flux adapted from GlacierGrids.java and IceFlow.java, 3027b503, MIT, FreeTerraForged Contributors.
/** Wears one branching trough. Flux through a face is taken from the higher ice surface and credited once. */
final class ValleyIce {
    /** Blocks of ice that hold at a margin. */
    static final double FRONT = 24;

    private final IceCatchment basin;
    private final int w, step;
    private final float[] bed, load;
    private final int[] active;
    private int count, branches;

    private ValleyIce(IceCatchment basin) {
        this.basin = basin;
        w = basin.w;
        step = basin.step;
        bed = basin.rock.clone();
        load = new float[bed.length];
        active = new int[bed.length];
    }

    static Valley flow(IceCatchment basin, SolveControl control) {
        var valley = new ValleyIce(basin);
        valley.wear();
        float[] ice = valley.move(control);
        return valley.connected(ice);
    }

    private void wear() {
        var b = basin;
        double minimum = Math.clamp(b.mass[b.toe] * 0.018, 4, 20);
        double thickness = 0.55 + 0.9 * b.settings.thickness();
        for (int i : b.order) {
            if (i < 0) break;
            if (b.distance[i] < 0 || b.mass[i] < minimum * 0.25) continue;
            double flux = Math.sqrt(Math.min(1, b.mass[i] / b.mass[b.toe]));
            double spread = ShoreCurve.fade(minimum * 0.25 - b.mass[i], minimum * 1.65);
            double nose = ShoreCurve.fade(-b.distance[i] - 15, 86);
            int px = b.x + i % w * step, pz = b.z + i / w * step;
            double bend = ShoreCurve.noise(b.domain.seed() ^ 0x527, px, pz, 137);
            double radius = (28 + 62 * flux + 22 * b.snow[i]) * (1 + 0.17 * bend) * (0.55 + 0.45 * spread);
            double depth = (10 + 25 * flux + 9 * b.snow[i]) * thickness * spread * nose;
            if (depth < 0.1) continue;
            int n = b.down[i];
            if (i != b.toe && b.trunk[n] != i && b.mass[i] >= minimum * 3) ++branches;
            abrade(i, radius, depth);
        }
        for (int i = 0; i < bed.length; ++i) {
            if (load[i] > 0) active[count++] = i;
        }
    }

    private void abrade(int centre, double radius, double depth) {
        var b = basin;
        int cells = (int) Math.ceil(radius / step);
        int cx = centre % w, cz = centre / w;
        double top = b.rock[centre];
        for (int z = Math.max(1, cz - cells); z <= Math.min(w - 2, cz + cells); ++z) {
            for (int x = Math.max(1, cx - cells); x <= Math.min(w - 2, cx + cells); ++x) {
                int i = z * w + x;
                if (!b.allowed[i]) continue;
                double u = (x - cx) * step / radius, v = (z - cz) * step / radius;
                double r2 = u * u + v * v;
                if (r2 >= 1) continue;
                double margin = ShoreCurve.fade(-b.margin(i), 120);
                double share = (1 - r2 * r2) * margin;
                double wear = depth * b.wear[i] * share;
                // The floor rounds into the walls. A high rib can stand through two arms.
                double floor = Math.max(b.domain.sea() + 5, top - wear * 0.64 + r2 * depth * 0.82);
                double remaining = Math.max(b.rock[i] - wear, Math.min(b.rock[i], floor));
                bed[i] = Math.min(bed[i], (float) remaining);
                double above = Math.max(0, b.rock[i] - top);
                load[i] = Math.max(load[i], (float) ((depth * (1 - r2) - 0.55 * above) * margin));
            }
        }
    }

    private float[] move(SolveControl control) {
        float[] ice = load.clone();
        double[] change = new double[bed.length];
        double dt = 0.18 * step * step / 640;
        // The stable tick grows with the square of the spacing. Snow must fall for the same time on every lattice.
        int ticks = Math.ceilDiv(560 * 12 * 12, step * step);
        int[] rim = rim();
        for (int tick = 0; tick < ticks; ++tick) {
            if ((tick & 31) == 0) control.check();
            for (int i : rim) change[i] -= spill(i, ice[i], dt);
            for (int p = 0; p < count; ++p) {
                int i = active[p];
                exchange(i, i + 1, ice, change, dt);
                exchange(i, i + w, ice, change, dt);
            }
            for (int p = 0; p < count; ++p) {
                int i = active[p];
                // Fresh snowfall on the shoulders, ablation at the snout and on exposed edges.
                double gain = basin.snow[i] * Math.min(1, load[i] / 9) * 0.68;
                double melt = (1 - Math.min(1, basin.distance[i] < 0 ? load[i] / 12 : basin.distance[i] / 150))
                    * (0.9 + (1 - basin.settings.reach()));
                ice[i] = (float) Math.max(0, ice[i] + change[i] + dt * (gain - melt));
                change[i] = 0;
            }
        }
        return ice;
    }

    private void exchange(int i, int n, float[] ice, double[] change, double dt) {
        if (load[n] == 0) return;
        double slope = (bed[i] + ice[i] - bed[n] - ice[n]) / step;
        double moved = Math.clamp(flux(slope > 0 ? ice[i] : ice[n], slope, dt), -ice[n] * 0.2, ice[i] * 0.2);
        change[i] -= moved;
        change[n] += moved;
    }

    private double flux(double h, double slope, double dt) {
        double h2 = h * h;
        double mobility = 0.0004 * h2 * h2 * h * slope * slope + 0.12 * h2 * Math.abs(slope);
        return Math.min(640, mobility) * slope * dt / step;
    }

    private int[] rim() {
        int[] nodes = new int[count];
        int found = 0;
        for (int p = 0; p < count; ++p) {
            int i = active[p];
            if (load[i - 1] == 0 || load[i + 1] == 0 || load[i - w] == 0 || load[i + w] == 0) nodes[found++] = i;
        }
        return Arrays.copyOf(nodes, found);
    }

    /** What stands higher than one front above the bare ground beside it flows over the rim and is lost below. */
    private double spill(int i, float ice, double dt) {
        double lost = 0, surface = bed[i] + ice;
        for (int k = 0; k < 8; k += 2) {
            int n = i + basin.grid.offset[k];
            if (load[n] > 0) continue;
            float ground = basin.rock[n];
            double h = surface - Math.max(bed[i], ground) - FRONT;
            if (h > 0) lost += Math.min(ice * 0.2, flux(h, (surface - ground) / step, dt));
        }
        return lost;
    }

    private Valley connected(float[] ice) {
        int seed = -1;
        for (int i = basin.toe; i >= 0; i = basin.trunk[i]) {
            if (ice[i] >= 1) {
                seed = i;
                break;
            }
        }
        if (seed < 0) return null;
        int first = 0, last = 1;
        int left = w, right = 0, top = w, bottom = 0;
        boolean[] keep = new boolean[ice.length];
        keep[seed] = true;
        active[0] = seed;
        while (first < last) {
            int i = active[first++];
            left = Math.min(left, i % w);
            right = Math.max(right, i % w);
            top = Math.min(top, i / w);
            bottom = Math.max(bottom, i / w);
            for (int k = 0; k < 8; k += 2) {
                int n = i + basin.grid.offset[k];
                if (ice[n] >= 1 && !keep[n]) {
                    keep[n] = true;
                    active[last++] = n;
                }
            }
        }
        if ((long) last * step * step < 60000) return null;
        int length = 0;
        for (int i = seed; i >= 0; i = basin.trunk[i]) if (keep[i]) active[length++] = i;
        if (length < 2) return null;
        // The cubic carries a node two cells out, and the survey leaves out the outermost cell.
        left = Math.max(0, left - 3);
        top = Math.max(0, top - 3);
        int width = Math.min(w, right + 4) - left, height = Math.min(w, bottom + 4) - top;
        float[] rock = new float[width * height], floor = new float[rock.length], roof = new float[rock.length];
        int[] axis = new int[length];
        for (int a = 0; a < length; a++) {
            int i = active[a];
            axis[length - a - 1] = (i / w - top) * width + i % w - left;
        }
        for (int p = 0; p < rock.length; ++p) {
            int i = (top + p / width) * w + left + p % width;
            rock[p] = basin.rock[i];
            floor[p] = keep[i] ? bed[i] : rock[p];
            roof[p] = keep[i] ? bed[i] + ice[i] : rock[p];
        }
        int confluence = 0;
        double strongest = 0;
        for (int j = 1; j + 1 < length; j++) {
            int i = active[j];
            int alongX = active[j - 1] % w - active[j + 1] % w;
            int alongZ = active[j - 1] / w - active[j + 1] / w;
            for (int k = 0; k < 8; k++) {
                int n = i + basin.grid.offset[k];
                if (basin.down[n] != i || basin.trunk[i] == n || !keep[n]) continue;
                int cross = alongX * Lattice.DZ[k] - alongZ * Lattice.DX[k];
                if (cross == 0 || basin.mass[n] <= strongest) continue;
                strongest = basin.mass[n];
                confluence = Integer.signum(cross) * (length - 1 - j);
            }
        }
        return new Valley(basin.x + left * step, basin.z + top * step, width, height, step,
            rock, floor, roof, axis, branches, basin.mass[basin.toe], confluence);
    }
}
