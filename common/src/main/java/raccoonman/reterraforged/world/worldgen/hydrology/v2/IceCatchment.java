package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierPlan.Domain;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierPlan.Ground;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierPlan.Head;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierPlan.Settings;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierPlan.Valley;

/** Local snow catchment. Pits route over their lowest pass for ice alone, without changing a water receiver. */
final class IceCatchment {
    final Domain domain;
    final Settings settings;
    final int x, z, step, w;
    final Lattice grid;
    final float[] rock, snow, wear, mass, distance;
    final int[] down, order, trunk;
    final boolean[] allowed;
    int toe, head;

    private IceCatchment(Domain d, Settings settings, Head source) {
        this.domain = d;
        this.settings = settings;
        step = d.step();
        int radius = (int) Math.ceil((1540 + 600 * settings.reach()) / step);
        x = source.x() - radius * step;
        z = source.z() - radius * step;
        w = 2 * radius + 1;
        grid = new Lattice(w, w, step);
        int n = grid.size;
        rock = new float[n];
        snow = new float[n];
        wear = new float[n];
        mass = new float[n];
        distance = new float[n];
        down = new int[n];
        order = new int[n];
        trunk = new int[n];
        allowed = new boolean[n];
    }

    static Valley solve(Domain d, Ground land, Settings settings, Head source, SolveControl control) {
        var basin = new IceCatchment(d, settings, source);
        basin.sample(land, source, control);
        basin.route(control);
        if (!basin.collect(source)) return null;
        return ValleyIce.flow(basin, control);
    }

    private void sample(Ground land, Head source, SolveControl control) {
        for (int j = 0; j < w; ++j) {
            if ((j & 15) == 0) control.check();
            int pz = z + j * step;
            for (int i = j * w; i < (j + 1) * w; ++i) {
                int px = x + i % w * step;
                rock[i] = (float) domain.sea();
                if (px < domain.x() || px > domain.lastX() || pz < domain.z() || pz > domain.lastZ()) continue;
                rock[i] = land.height(px, pz);
                if (rock[i] <= domain.sea() + 16 || grid.onBorder(i)) continue;
                var air = land.climate(px, pz);
                if (air.volcanic()) continue;
                allowed[i] = true;
                wear[i] = (float) (0.78 + 0.28 * Math.min(1.5, air.erosion()));
                double line = GlacierPlan.line(domain, settings, air);
                double from = Math.hypot(px - source.x(), pz - source.z());
                double share = ShoreCurve.fade(from - 1210, 670);
                snow[i] = (float) (share * (1 + 0.4 * air.moisture()) * Math.clamp((rock[i] - line) / 95, 0, 1));
            }
        }
    }

    private void route(SolveControl control) {
        float[] surface = rock.clone();
        float[] next = new float[grid.size];
        // The driver is valley relief across a body of moving ice. A single rough node is not its divide.
        int passes = Math.max(1, (int) Math.round(27.0 / step));
        for (int p = 0; p < passes; p++) {
            for (int i = 0; i < surface.length; i++) {
                next[i] = allowed[i] ? (surface[i] * 4 + surface[i - 1] + surface[i + 1]
                    + surface[i - w] + surface[i + w]) / 8 : surface[i];
            }
            float[] t = surface;
            surface = next;
            next = t;
        }
        NodeHeap heap = new NodeHeap(w * 8);
        Arrays.fill(down, -2);
        for (int i = 0; i < grid.size; ++i) {
            if (!allowed[i]) {
                down[i] = -1;
                if (grid.onBorder(i) || bordersLand(i)) heap.push(surface[i], i);
            }
        }
        int at = 0;
        while (!heap.isEmpty()) {
            if ((at & 4095) == 0) control.check();
            int i = heap.pop();
            if (allowed[i]) order[at++] = i;
            for (int k = 0; k < 8; ++k) {
                int n = i + grid.offset[k];
                if (n < 0 || n >= grid.size || down[n] != -2) continue;
                down[n] = i;
                surface[n] = Math.max(surface[n], surface[i]);
                heap.push(surface[n], n);
            }
        }
        Arrays.fill(order, at, order.length, -1);
        // On strict grades choose the steepest direction. Equal spill heights keep the flood predecessor.
        for (int p = 0; p < at; ++p) {
            int i = order[p];
            double slope = 0;
            for (int k = 0; k < 8; k++) {
                int n = i + grid.offset[k];
                double g = (surface[i] - surface[n]) * grid.inverseDistance[k];
                if (g > slope) {
                    slope = g;
                    down[i] = n;
                }
            }
        }
    }

    private boolean bordersLand(int i) {
        for (int offset : grid.offset) if (allowed[i + offset]) return true;
        return false;
    }

    private boolean collect(Head source) {
        double best = 0;
        double goal = 900 + 840 * settings.reach();
        Arrays.fill(trunk, -1);
        for (int p = order.length - 1; p >= 0; --p) {
            int i = order[p];
            if (i < 0) continue;
            mass[i] += snow[i] * (step * step / 256f);
            if (mass[i] <= 0) continue;
            int n = down[i];
            float hop = Math.abs(n - i) == 1 || Math.abs(n - i) == w ? step : (float) (step * Math.sqrt(2));
            if (allowed[n]) {
                mass[n] += mass[i];
                if (distance[i] + hop > distance[n]) {
                    distance[n] = distance[i] + hop;
                    trunk[n] = i;
                }
            }
            if (mass[i] < 34 || distance[i] < 700 || rock[i] > source.line() + 20 || margin(i) < 170) continue;
            double grade = (source.line() - rock[i]) / (130 + settings.reach() * 150);
            double delta = (distance[i] - goal) / (goal * 0.42);
            double fit = 1 / (1 + delta * delta + (grade - 0.7) * (grade - 0.7));
            double rank = Math.sqrt(mass[i]) * distance[i] * fit
                * (0.9 + 0.2 * ValueNoise.at(domain.seed(), (x + i % w * step) / 120.0, (z + i / w * step) / 120.0));
            if (rank > best) {
                best = rank;
                toe = i;
            }
        }
        if (best == 0) return false;
        head = toe;
        while (trunk[head] >= 0) head = trunk[head];
        if (rock[head] - rock[toe] < 115) return false;
        // D8 paths can run parallel for the entire width of a shallow trough.
        // Intercept all the ice crossing the same section, stopping at the first rib.
        Arrays.fill(distance, -1);
        int up = toe;
        for (int j = 0; j < 6 && trunk[up] >= 0; ++j) up = trunk[up];
        double dx = up % w - toe % w, dz = up / w - toe / w;
        double scale = Math.max(Math.abs(dx), Math.abs(dz));
        distance[toe] = 0;
        if (scale > 0) {
            intercept(-dz / scale, dx / scale);
            intercept(dz / scale, -dx / scale);
        }
        for (int i : order) {
            if (i < 0) break;
            if (distance[i] == 0) continue;
            int n = down[i];
            if (distance[n] >= 0 && mass[i] > 0) {
                distance[i] = distance[n] + (Math.abs(n - i) == 1 || Math.abs(n - i) == w ? step : step * 1.41421356f);
            }
        }
        return true;
    }

    private void intercept(double dx, double dz) {
        for (int j = 1; j * step * Math.hypot(dx, dz) <= 112; ++j) {
            int i = toe + (int) Math.round(j * dx) + w * (int) Math.round(j * dz);
            if (!allowed[i] || Math.abs(rock[i] - rock[toe]) > 18) break;
            if (mass[i] > 0) distance[i] = 0;
        }
    }

    int margin(int i) {
        return step * Math.min(Math.min(i % w, w - 1 - i % w), Math.min(i / w, w - 1 - i / w));
    }
}
