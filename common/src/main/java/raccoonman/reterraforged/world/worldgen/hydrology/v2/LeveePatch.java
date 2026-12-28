package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/** The union of changed strips. All proposals read the same ground, including on the insides of close returns. */
final class LeveePatch {
    static final byte LOW = 1, HIGH = 2, SWAMP = 3, CREST = 4, EDGE = 5, RISER = 6;
    private static final byte BELT = 0, LINK = 7, ANCHOR = 8;
    int linked;
    private final ErosionState state;
    private final FlowRouting flow;
    private final SolveControl control;
    private int size;
    private int[] slots, node, owner, station;
    private float[] target, water, distance, gain, belt;
    private long[] proposed;
    private byte[] shape;
    long reserved;

    LeveePatch(ErosionState state, FlowRouting flow, SolveControl control) {
        this.state = state;
        this.flow = flow;
        this.control = control;
    }

    private int slot(int key) {
        int mask = slots.length - 1, hash = key * 0x9e3779b9;
        int i = (hash ^ hash >>> 16) & mask;
        while (slots[i] != 0 && node[slots[i] - 1] != key) i = i + 1 & mask;
        return i;
    }

    int at(int key) {
        if (size == 0 || key < 0 || key >= state.lattice.size || (proposed[key >>> 6] & 1L << key) == 0) return -1;
        return slots[slot(key)] - 1;
    }

    private void grow() {
        int length = Math.max(256, size * 2);
        // Two hash slots, three ints, five floats and one byte per proposal, plus the stack membership mask.
        int words = Math.ceilDiv(state.lattice.size, Long.SIZE);
        long bytes = 1024L + 48L * length + AdaptiveLeaves.arrayBytes((long) Long.BYTES * words);
        control.riverLease().reserveRequired(RiverLevees.PART, bytes - reserved);
        reserved = bytes;
        if (size == 0) proposed = new long[words];
        node = size == 0 ? new int[length] : Arrays.copyOf(node, length);
        owner = size == 0 ? new int[length] : Arrays.copyOf(owner, length);
        station = size == 0 ? new int[length] : Arrays.copyOf(station, length);
        target = size == 0 ? new float[length] : Arrays.copyOf(target, length);
        water = size == 0 ? new float[length] : Arrays.copyOf(water, length);
        distance = size == 0 ? new float[length] : Arrays.copyOf(distance, length);
        shape = size == 0 ? new byte[length] : Arrays.copyOf(shape, length);
        belt = size == 0 ? new float[length] : Arrays.copyOf(belt, length);
        slots = new int[2 * length];
        for (int i = 0; i < size; i++) slots[slot(node[i])] = i + 1;
    }

    private int index(int key) {
        int i = at(key);
        if (i < 0) {
            if (size == 0 || size == node.length) grow();
            i = size++;
            node[i] = key;
            slots[slot(key)] = i + 1;
            proposed[key >>> 6] |= 1L << key;
            distance[i] = Float.POSITIVE_INFINITY;
            water[i] = Float.NEGATIVE_INFINITY;
            target[i] = belt[i] = state.z[key];
        }
        return i;
    }

    void sweep(int key, int river, double elevation) {
        float rounded = (float) elevation;
        if (rounded < elevation) rounded = Math.nextUp(rounded);
        if (rounded >= state.z[key]) return;
        int i = index(key);
        if (rounded >= belt[i]) return;
        owner[i] = river;
        target[i] = belt[i] = rounded;
    }

    float ground(int key) {
        int i = at(key);
        return i < 0 ? state.z[key] : belt[i];
    }

    void offer(int key, int river, int segment, double d, double level, double elevation, byte kind) {
        float height = (float) Math.max(level, elevation);
        if (height == ground(key)) return;
        int i = index(key);
        if ((float) d >= distance[i]) return;
        owner[i] = river;
        station[i] = segment;
        distance[i] = (float) d;
        water[i] = (float) level;
        target[i] = height;
        shape[i] = kind;
    }

    void beginGaps() {
        gain = new float[size];
        Arrays.fill(gain, 1);
    }

    void connect(RiverLevees run) {
        new SwampLinks(run).join();
    }

    /** Link only original back-swamp patches. A new link can never start another one. */
    private final class SwampLinks {
        private static final double REACH = 48;
        private final RiverLevees run;
        private final int width, span, original = size;
        private final double radius;

        SwampLinks(RiverLevees run) {
            this.run = run;
            width = run.in.width;
            radius = REACH / run.in.spacing;
            span = (int) radius;
        }

        private boolean patch(int i) {
            return i >= 0 && i < original && (shape[i] == SWAMP || shape[i] == ANCHOR)
                && target[i] <= water[i] + 0.5f;
        }

        void join() {
            for (int i = 0; i < original; i++) {
                if (!patch(i)) continue;
                int x = node[i] % width, z = node[i] / width;
                for (int dz = 0; dz <= span && z + dz < run.in.height; dz++) {
                    for (int dx = dz == 0 ? 2 : -span; dx <= span; dx++) {
                        if (Math.max(Math.abs(dx), dz) < 2 || dx * dx + dz * dz > radius * radius
                            || x + dx < 0 || x + dx >= width) continue;
                        int j = at(node[i] + dz * width + dx);
                        if (!patch(j) || owner[j] != owner[i] || ((station[i] ^ station[j]) & 1) != 0
                            || Math.abs((station[i] >> 1) - (station[j] >> 1)) > 2 * span
                            || Math.abs(water[i] - water[j]) > 0.5f) continue;
                        link(i, j, dx, dz);
                    }
                }
            }
        }

        private void link(int i, int j, int dx, int dz) {
            int n = Math.max(Math.abs(dx), dz);
            double high = Math.max(target[i], target[j]) + 1.0;
            boolean missing = false;
            for (int k = 1; k < n; k++) {
                double t = (double) k / n;
                int key = node[i] + (int) Math.round(t * dx) + (int) Math.round(t * dz) * width;
                int p = at(key);
                if (p >= 0 && shape[p] != BELT && (owner[p] != owner[i] || ((station[p] ^ station[i]) & 1) != 0
                    || shape[p] != SWAMP && shape[p] != ANCHOR && shape[p] != LINK
                    && (shape[p] != EDGE || distance[p] < 48))) return;
                double level = water[i] + t * (water[j] - water[i]);
                if (!run.land(key) || !run.room(key) || run.net.nodeOrder[key] != 0
                    || ground(key) > high || state.z[key] < level) return;
                if (!patch(p) && (p < 0 || shape[p] != LINK)) missing = true;
            }
            if (!missing) return;
            shape[i] = shape[j] = ANCHOR;
            for (int k = 1; k < n; k++) {
                double t = (double) k / n;
                int key = node[i] + (int) Math.round(t * dx) + (int) Math.round(t * dz) * width;
                int p = index(key);
                if (patch(p)) {
                    shape[p] = ANCHOR;
                    continue;
                }
                if (shape[p] == LINK) continue;
                owner[p] = owner[i];
                station[p] = t < 0.5 ? station[i] : station[j];
                distance[p] = (float) (distance[i] + t * (distance[j] - distance[i]));
                water[p] = Math.max(water[p], (float) (water[i] + t * (water[j] - water[i])));
                target[p] = Math.min(state.z[key], water[p] + 0.25f);
                shape[p] = LINK;
            }
        }
    }

    /** First proposal in a row of the search rectangle, or the end of that row. */
    int next(int from, int end) {
        if (size == 0 || from >= end) return end;
        int word = from >>> 6, last = (end - 1) >>> 6;
        long bits = proposed[word] & (-1L << from);
        while (bits == 0) {
            if (word == last) return end;
            bits = proposed[++word];
        }
        return Math.min(end, (word << 6) + Long.numberOfTrailingZeros(bits));
    }

    boolean gap(int i, int river, double distance, double margin, double adjacent, HydrologyInput in, int col, int row) {
        if (adjacent > water[i]) water[i] = (float) adjacent;
        if (river == owner[i] && (shape[i] == BELT || distance + margin >= this.distance[i] - 0.01)) return false;
        double step = in.spacing;
        double fade = step * LeveeEdge.nodes(in.network.seed, in.originX + col * step, in.originZ + row * step, step);
        double share = Planform.smooth(distance / fade);
        if (shape[i] == CREST) share = LeveeEdge.crest(share);
        if (share >= gain[i]) return false;
        gain[i] = (float) share;
        return share == 0 && shape[i] != BELT;
    }

    private int active(int key) {
        int i = at(key);
        return i < 0 || gain[i] == 0 || shape[i] == BELT ? -1 : i;
    }

    // Normal sections already taper across a bank. At a cliff, an interrupted tread or an inflection
    // use the distance to the actual outline as well. The low notch across the crest stays open.
    private double fringe(int i, HydrologyInput in) {
        if (shape[i] == CREST || shape[i] == EDGE && distance[i] <= 24) return 1;
        int key = node[i], x = key % in.width, z = key / in.width;
        double fade = LeveeEdge.nodes(in.network.seed, in.originX + x * in.spacing, in.originZ + z * in.spacing, in.spacing);
        double best = fade * fade;
        for (int b = -3; b <= 3; b++) for (int a = -3; a <= 3; a++) {
            int squared = a * a + b * b;
            if (squared >= best || squared == 0) continue;
            int k = x + a < 0 || x + a >= in.width ? -1 : active(key + a + b * in.width);
            if (k < 0 || owner[k] != owner[i]) best = squared;
        }
        return LeveeEdge.weight(Math.sqrt(best), fade);
    }

    // Every donor still has its entering height. Raising it first would close a drainage gap.
    void drain(RiverLevees run, float[] surface, BeltPlaning.Report report, boolean[] touched) {
        if (size == 0) return;
        for (int q = 0; q < flow.stackSize; q++) {
            if ((q & 65535) == 0) control.check();
            int key = flow.stack[q];
            int i = at(key);
            if (i < 0 || gain[i] == 0) continue;
            fit(i, run, surface, report, touched);
        }
    }

    private void fit(int i, RiverLevees run, float[] surface, BeltPlaning.Report report, boolean[] touched) {
        int key = node[i];
        float before = state.z[key];
        double weight = gain[i];
        if (shape[i] != BELT && shape[i] != LINK && shape[i] != ANCHOR) weight *= fringe(i, run.in);
        float want = (float) (before + weight * ((double) target[i] - before));
        if (shape[i] == CREST && want - water[i] >= 1.95f) run.lengths.reach(station[i], LeveeLength.GAPS);
        float y = LeveeDrainage.fit(state, flow, key, want, water[i]);
        if (y < water[i] || y == before && want != before) return;
        if (shape[i] == LINK && (y > before || y > water[i] + 0.5f)) return;
        if (y != before) {
            state.admitDrainageWrite(key);
            if (y < before) {
                float shared = Math.max(y, belt[i]);
                if (shared < before) BeltPlaning.record(state, key, (double) before - shared, report);
                if (y < shared) state.takeAlluvium(key, (double) shared - y);
            }
            state.z[key] = y;
            if (surface != null) surface[key] = y;
            if (touched != null) touched[key] = true;
        }
        if (shape[i] == BELT) {
            if (y < before) state.flags[key] |= NodeFlags.FLOODPLAIN;
            return;
        }
        float rise = y - water[i];
        if (shape[i] == LOW || shape[i] == HIGH) {
            if (gain[i] == 1 && weight >= 0.5 && rise >= (shape[i] == LOW ? 3 : 8)) {
                run.marks.terrace(key, shape[i]);
            }
        } else if (shape[i] != RISER) {
            state.flags[key] |= NodeFlags.FLOODPLAIN;
            if ((shape[i] == SWAMP || shape[i] == ANCHOR || shape[i] == LINK) && rise <= 0.5f) {
                run.wet(key, owner[i], station[i] >>> 1);
                if (shape[i] == LINK) linked++;
            }
            if (shape[i] == CREST && rise >= 1.95f && want - water[i] >= 1.95f) {
                run.crest.set(station[i] >>> 1);
                run.lengths.reach(station[i], LeveeLength.CREST);
                if (run.gaps != null) run.gaps.raised(key);
            }
        }
    }

    LeveeGaps crossings() {
        int count = 0;
        for (int i = 0; i < size; i++) if (shape[i] == CREST) count++;
        long bytes = LeveeGaps.bytes(count);
        var lease = control.riverLease();
        lease.reserveRequired(RiverLevees.PART, bytes);
        var gaps = new LeveeGaps(count);
        lease.allocated(RiverLevees.PART, bytes);
        for (int i = 0; i < size; i++) if (shape[i] == CREST) gaps.add(node[i]);
        gaps.sort();
        return gaps;
    }

    boolean foreignCrest(int i, int river) { return shape[i] == CREST && owner[i] != river; }
}
