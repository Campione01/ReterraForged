package raccoonman.reterraforged.world.worldgen.cell.terrain.volcano;

import java.util.Arrays;

import it.unimi.dsi.fastutil.longs.LongHeapPriorityQueue;
import raccoonman.reterraforged.world.worldgen.cell.Cell;

import static raccoonman.reterraforged.world.worldgen.cell.terrain.volcano.Massif.*;

/** Temporary, vent-local drainage. All lengths are blocks, area is in cells. */
final class Drainage {
    static final int PASSES = 24;
    private static final int SUBSTRATE_STEP = 4;
    private static final float FAN_GRADE = .1051f; // tan(6 degrees)
    private static final int UNSEEN = -2;
    private final Massif site, m;
    final int step, side;
    final int[] links, receiver;
    final float[] height, filled, rock;
    final LongHeapPriorityQueue front;
    private final int[] order, next, buckets;
    final byte[] deposits;
    private final float catchment;
    private final float[] original, floor, age, threshold, area, sediment;
    private final float[] east, south;
    private int count;

    Drainage(Massif site) {
        this.site = site;
        this.m = site.model;
        // Keep normal spacing between 16 and 32. Follow the footprint at either extreme of the slider.
        int min = Math.max(1, (int) Math.ceil(m.radius * Flank.EDGE / 116));
        int max = Math.max(min, Math.round(m.radius * Flank.EDGE / 100));
        step = Math.clamp(Math.clamp(Math.round(m.radius / 109), 16, 32), min, max);
        // Keep the catchment in the same units as the original erosion calibration.
        float length = step / (m.radius / 155);
        catchment = length * length;
        side = 2 * ((int) Math.ceil(Flank.EDGE * m.radius / step) + SUBSTRATE_STEP) + 1;
        int size = side * side;
        links = new int[]{1, side + 1, side, side - 1, -1, -side - 1, -side, 1 - side};
        east = new float[size];
        south = new float[size];
        height = new float[size];
        original = new float[size];
        floor = new float[size];
        rock = new float[size];
        age = new float[size];
        threshold = new float[size];
        filled = new float[size];
        area = new float[size];
        sediment = new float[size];
        order = new int[size];
        receiver = new int[size];
        next = new int[size];
        buckets = new int[8 * (int) (m.peak * 2 + 100) + 1];
        deposits = new byte[size];
        front = new LongHeapPriorityQueue(size);
    }

    Flank evolve(VolcanoField field) {
        Axis[] young = seedGround(field);
        LavaFlow[] flows = LavaFlow.eruptions(m);
        route();
        for (int j = 0; j < young.length; j++) {
            LavaFlow.olderLobes(this, m, young[j], m.vent.seed() + 815 + j * 10);
        }
        // Three short incision/slump steps per catchment update. Re-route at each eruption.
        for (int pass = 0; pass < PASSES; pass++) {
            if (pass % 3 == 0 && m.erosion > 0) route();
            for (var flow : flows) {
                if (flow.pass() == pass) {
                    if (pass % 3 != 0 || m.erosion == 0) route();
                    flow.emplace(this);
                    if (m.erosion > 0) route();
                }
            }
            if (m.erosion > 0) {
                incise(pass);
                deposit();
                relax();
            }
        }
        for (int i = 0; i < height.length; i++) height[i] -= original[i];
        return new Flank(site.vent, step, side, height, rock, deposits);
    }

    // Only routing uses this guide. At publication the exact native column is always the lower bound.
    private void substrate(VolcanoField field) {
        Cell scratch = new Cell();
        int stride = SUBSTRATE_STEP;
        for (int row = 0; row < side; row += stride) {
            for (int col = 0; col < side; col += stride) {
                filled[row * side + col] = field.sampleNative(site, scratch,
                    (col - side / 2) * step * site.scale, (row - side / 2) * step * site.scale) / site.scale;
            }
        }
    }

    private float nativeHeight(float x, float z) {
        float u = (side / 2 + x / step) / SUBSTRATE_STEP;
        float v = (side / 2 + z / step) / SUBSTRATE_STEP;
        int i = ((int) v * side + (int) u) * SUBSTRATE_STEP;
        float a = u - (int) u, b = v - (int) v;
        float top = filled[i] + a * (filled[i + SUBSTRATE_STEP] - filled[i]);
        i += SUBSTRATE_STEP * side;
        return top + b * (filled[i] + a * (filled[i + SUBSTRATE_STEP] - filled[i]) - top);
    }

    private Axis[] seedGround(VolcanoField field) {
        int seed = m.vent.seed();
        Axis old = m.outlet();
        Axis[] young = new Axis[roll(seed + 21) < .5f ? 2 : 3];
        for (int j = 0; j < young.length; j++) {
            young[j] = new Axis(roll(seed + 5) + .14f + .72f * (j + roll(seed + 120 + j)) / young.length);
        }
        substrate(field);
        for (int i = 0; i < height.length; i++) {
            float u = (i % side - side / 2) * step, v = (i / side - side / 2) * step;
            // Locate each node on the warped grid used by the reader. Fall, slump and spread use these distances.
            if (distance(u, v) > Flank.EDGE * m.radius + 2 * step) continue;
            float x = u, z = v;
            for (int j = 0; j < 3; j++) {
                float a = u - step * Flank.shift(x, z, seed + 45, step);
                z = v - step * Flank.shift(x, z, seed + 46, step);
                x = a;
            }
            east[i] = x;
            south[i] = z;
            float r = distance(x, z);
            if (r > Flank.EDGE * m.radius + step) continue;
            float nativeY = nativeHeight(x, z);
            sediment[i] = nativeY;
            float y = VolcanoField.bed(m, x, z, nativeY);
            float guide = 6 * wave(x, z, seed + 102, .0025f) + 4 * wave(x, z, seed + 103, .0062f)
                + 2.8f * wave(x, z, seed + 104, .015f);
            guide *= Math.min(1, m.peak / 460);
            // The guide appears on both sides of the final subtraction. Only its influence on routing remains.
            original[i] = height[i] = y + guide;
            floor[i] = Math.max(0, nativeY + guide);
            if (r == 0) continue;
            float exposure = .80f + .65f * smooth(.61f, .94f, old.along(x, z) / r);
            float sheltered = 0;
            for (int j = 0; j < young.length; j++) {
                float fresh = smooth(.77f, .962f, young[j].along(x, z) / r);
                exposure *= 1 - fresh * (1 - .16f * roll(seed + 130 + j));
                sheltered = Math.max(sheltered, fresh);
            }
            // Broad sectors follow individual ash falls. Harder beds crop out across them.
            float sector = wave(x / r, z / r, seed + 106, 1.32f);
            float bed = wave(x, z, seed + 107, .00125f) + .38f * wave(x, z, seed + 108, .0028f);
            float weak = smooth(-.57f, .62f, .74f * sector + .61f * bed);
            threshold[i] = 11 + 116 * (1 - weak) * (1 - weak) + 65 * (1 - Math.min(1, exposure));
            float drop = m.peak - y;
            float head = 80 + 40 * sector;
            float mature = smooth(head - 24, head + 28, drop);
            float ash = wave(x, z, seed + 210, .0042f) + .45f * wave(x, z, seed + 211, .011f);
            height[i] += (1.35f + 2.6f * sheltered) * ash * smooth(0, 45, y - nativeY) * smooth(0, 90, drop);
            age[i] = exposure * m.erosion * (.22f + .88f * weak) * m.transition(x, z, r) * mature
                * smooth(0, 32, y - nativeY) * (1 - smooth(.91f, Flank.EDGE, r / m.radius));
            deposits[i] = (byte) Math.round(10 * exposure);
        }
        // Ash collects in valley bottoms. Leave steep older rock above it, irrespective of azimuth.
        for (int i = 2 * side; i < height.length - 2 * side; i++) {
            float gap = height[i] - floor[i];
            if (sediment[i] <= 0 || gap <= 0) continue;
            float gradient = distance(sediment[i + 1] - sediment[i - 1], sediment[i + side] - sediment[i - side]) / (2 * step);
            float ledge = smooth(8, 60, sediment[i]) * smooth(.12f, .63f, gradient);
            float cover = gap / (gap + 76 * ledge * (1 - smooth(50, 245, gap)));
            height[i] -= gap * (1 - cover);
            age[i] *= cover;
        }
        return young;
    }

    // The saddle is ordered in eighths of a block. A flat follows its first parent, including
    // ties within one bucket. Neither routing nor incision needs a heap entry per visited node.
    private void push(int i, int to, int level) {
        receiver[i] = to;
        int bucket = Math.min(buckets.length - 1, Math.max(level, (int) (8 * height[i])));
        filled[i] = bucket;
        next[i] = buckets[bucket];
        buckets[bucket] = i;
    }

    private void route() {
        Arrays.fill(receiver, UNSEEN);
        count = 0;
        for (int i = 0; i < height.length; i++) {
            if (height[i] <= 0) {
                receiver[i] = -1;
                continue;
            }
            for (int link : links) {
                if (height[i + link] <= 0) {
                    push(i, -1, 0);
                    break;
                }
            }
        }
        for (int level = 0; level < buckets.length; level++) {
            while (buckets[level] != 0) {
                int i = buckets[level];
                buckets[level] = next[i];
                order[count++] = i;
                area[i] = catchment;
                float best = 0;
                for (int link : links) {
                    int j = i + link;
                    if (receiver[j] == UNSEEN) {
                        push(j, i, level);
                    } else if (receiver[i] >= 0 && level > filled[j]) {
                        float fall = (level - filled[j]) / distanceTo(i, j);
                        if (fall > best) {
                            best = fall;
                            receiver[i] = j;
                        }
                    }
                }
            }
        }
        for (int p = count - 1; p >= 0; p--) {
            int i = order[p], j = receiver[i];
            if (j >= 0) area[j] += area[i];
        }
    }

    float distanceTo(int i, int j) {
        return distance(east[j] - east[i], south[j] - south[i]);
    }

    private void incise(int pass) {
        Arrays.fill(sediment, 0);
        for (int p = 0; p < count; p++) {
            int i = order[p], j = receiver[i];
            if (j < 0 || height[i] <= height[j] || age[i] == 0) continue;
            if (area[i] <= threshold[i] * .45f) {
                // Brief runoff in loose ash on young slopes, before the skin hardens.
                if (pass < 5 && area[i] > 4 && age[i] < .25f && rock[i] == 0) {
                    float rill = smooth(4, 27, area[i]) * Math.min(.59f, (height[i] - height[j]) * .077f);
                    sediment[i] = Math.min(Math.max(0, height[i] - floor[i]), rill);
                    height[i] -= sediment[i];
                }
                continue;
            }
            float time = Math.clamp(age[i] * PASSES * 1.7f - pass, 0, 1);
            if (time == 0) continue;
            // Implicit stream power against the receiver already lowered this pass.
            float cover = original[i] - height[i];
            float resistance = rock[i] > 0 ? .14f : 1 - .51f * smooth(18, 78, cover);
            float capture = smooth(.45f, 1.8f, area[i] / threshold[i]);
            float rate = 3.525f * time * capture * age[i] * resistance * (float) StrictMath.sqrt(area[i]);
            float available = Math.max(0, height[i] - floor[i]);
            float removed = Math.min(available, (height[i] - height[j]) * rate / (distanceTo(i, j) + rate));
            height[i] -= removed;
            rock[i] = Math.max(0, rock[i] - removed);
            sediment[i] = removed;
        }
    }

    private void deposit() {
        for (int p = count - 1; p >= 0; p--) {
            int i = order[p], j = receiver[i];
            if (j < 0 || sediment[i] == 0) continue;
            float grade = (height[i] - height[j]) / distanceTo(i, j);
            float load = sediment[i];
            if (grade < FAN_GRADE && age[i] > 0) {
                float laid = Math.min(load, 3.45f * (1 - smooth(0, FAN_GRADE, grade)));
                height[i] += laid;
                if (laid > .25f) deposits[i] |= Flank.FAN;
                load -= laid;
            }
            sediment[j] += load;
        }
    }

    private void relax() {
        // A slump transfers its mass to the slope below. Lava beds hold at 36 degrees, ash at 33.
        for (int p = count - 1; p >= 0; p--) {
            int i = order[p];
            if (age[i] == 0) continue;
            float repose = rock[i] > 0 ? .7265f : .6494f;
            int low = i;
            float excess = 0;
            for (int k = 0; k < links.length; k++) {
                int j = i + links[k];
                if (height[i] - height[j] <= excess) continue;
                float loose = height[i] - height[j] - repose * distanceTo(i, j);
                if (loose > excess && age[j] > 0) {
                    low = j;
                    excess = loose;
                }
            }
            if (low == i) continue;
            float moved = Math.min(Math.max(0, height[i] - floor[i]), .5f * excess * smooth(0, .09f, Math.min(age[i], age[low])));
            height[i] -= moved;
            height[low] += moved;
            if (moved > .5f) deposits[low] |= Flank.SCREE;
            rock[i] = Math.max(0, rock[i] - moved);
        }
    }
}
