package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.LakeBasin.SIDE;

/** Where the river and lake overlap, give the outlet its own throat before sealing the rest of the shore. */
final class LakeSpill implements RillPlan.IndexedVisitor {
    private static final short DRY = Short.MIN_VALUE;
    private static final int RILL = -2, MOUTH = -3, INLET = -4, BROOK = -5;
    private final int[] outlet = new int[SIDE * SIDE];
    private final short[] other = new short[SIDE * SIDE];
    private final BlockSample probe = new BlockSample();
    private final LakeBasin patch;
    private static final int RADIUS = 6;
    // A face can be six blocks outside a core that needs its path. Six more for the search and four
    // for separation fit in the sixteen-block halo. The first part of distance holds the candidate
    // tips from the inner rows. The rest holds the queue and its parents.
    private static final int QUEUE = (SIDE - 8) * (SIDE - 8);
    private static final int SQUARE = (2 * RADIUS + 1) * (2 * RADIUS + 1);
    private static final int PARENT = QUEUE + SQUARE;
    private int candidates;
    private final long[] shore = new long[SIDE], river = new long[SIDE];
    /** Water of rivers that end in a lake on its level. The floor of the lake has no bank there. */
    final long[] entering = new long[SIDE];
    // Past the rim of an outlet's gravel, a few blocks beside it. Standing there the lake would fill the gravel up from two sides.
    private final long[] past = new long[SIDE];
    // One-based lake ID, zero for an empty patch, -1 for mixed water.
    private int soleLakeId;
    private double minimum;
    private short owner;

    LakeSpill(LakeBasin patch) {
        this.patch = patch;
    }

    void prepare(FluvialReader r, RillPlan rills) {
        Arrays.fill(outlet, -1);
        Arrays.fill(other, DRY);
        Arrays.fill(entering, 0);
        Arrays.fill(past, 0);
        candidates = 0;
        if (rills == null || !rills.isRiverColumnPlan() || rills.isEmpty()) return;
        if (!LakeOutline.on(r.rp)) candidates = -1;
        rills.visitIndexed(patch.left, patch.top, patch.left + SIDE - 1, patch.top + SIDE - 1, this);
    }

    @Override public void accept(RillPlan source, int index) {
        if (!source.wetAt(index)) return;
        int x = source.xAt(index) - patch.left, z = source.zAt(index) - patch.top, p = z * SIDE + x;
        other[p] = (short) source.waterAt(index);
        outlet[p] = RILL;
        patch.lake[p] = 0;
        if (x == 0 || z == 0 || x == SIDE - 1 || z == SIDE - 1) return;
        // The rill plan ends against an original lake face. Moving it by just one block
        // can strand every column of the tributary behind that face.
        for (int k = 0; k < 4; k++) {
            int near = p + FluvialReader.OFFSET_X[k] + FluvialReader.OFFSET_Z[k] * SIDE;
            if (patch.source[near] != 0 && outlet[near] != RILL) {
                if (candidates >= 0) {
                    // Wait for the whole plan and both separated shores before deciding which way leads inland.
                    if (inside(p)) patch.distance[candidates++] = p;
                    return;
                }
                patch.restore(near);
                outlet[near] = MOUTH;
            }
        }
    }

    void separate(FluvialReader r) {
        int left = patch.left, top = patch.top;
        // Where a river begins or ends, the lake may stand beside its first or last drop, or it would be sealed against its own river.
        for (int z = 0; z < SIDE; z++) {
            for (long bits = patch.tips[z]; bits != 0; bits &= bits - 1) {
                int p = z * SIDE + Long.numberOfTrailingZeros(bits);
                if (outlet[p] == -1) outlet[p] = MOUTH;
            }
        }
        int[] ends = r.derived().lakeEnds();
        if (ends != null) for (int q : ends) {
            int s = r.streamOf(q);
            if (r.v.start[s] == q) throat(r, s, q);
        }
        // The centre test covers even the farthest core corner plus the full shelf clearance.
        if (LakeColumns.channelBandNear(r, left + SIDE / 2, top + SIDE / 2, SIDE * Math.sqrt(0.5))) {
            boolean open = LakeOutline.on(r.rp);
            for (int z = 0; z < SIDE; z++) {
                for (int x = 0; x < SIDE; x++) {
                    int p = z * SIDE + x;
                    int q = outlet[p];
                    double y = q >= 0 ? r.effectiveLevel(q, ChannelBanks.parameterOn(r.v, q, left + x, top + z))
                        : channel(r, left + x, top + z, probe);
                    if (!Double.isFinite(y)) continue;
                    other[p] = (short) Math.floor((float) y);
                    if (q < 0 && ColumnClass.running(probe.columnClass)) pastRim(r, x, z);
                    if (open && q < 0 && enters(r, probe.waterSegment, other[p])) entering[z] |= 1L << x;
                    if (q < 0 && patch.source[p] == 0 && x > 0 && x + 1 < SIDE && z > 0 && z + 1 < SIDE) {
                        contacts(r, p, probe.waterSegment);
                    }
                }
            }
            inlets(r);
        }
        hollows();
        soleLakeId = soleLakeId();
        if (soleLakeId >= 0) return;
        // Read both shores from the untrimmed mask. A decision for one side cannot move its opposite.
        System.arraycopy(patch.lake, 0, patch.source, 0, other.length);
        Arrays.fill(river, 0);
        for (int z = 4; z < SIDE - 4; z++) {
            long wet = 0, mouths = 0;
            for (int x = 4; x < SIDE - 4; x++) {
                int p = z * SIDE + x;
                if (patch.source[p] == 0) continue;
                if ((past[z] & 1L << x) != 0) {
                    patch.lake[p] = 0;
                    continue;
                }
                int y = (int) Math.floor(r.v.lakeLevel[Math.abs(patch.source[p]) - 1]);
                if (outlet[p] == MOUTH && (other[p] == DRY || other[p] == y)) {
                    mouths |= 1L << x;
                    continue;
                }
                if (outlet[p] >= 0 || other[p] != DRY && other[p] != y || conflict(r, p, y, patch.source[p] < 0)) patch.lake[p] = 0;
                else wet |= 1L << x;
            }
            // The six-block seal also sees mouths. Its whole box fits inside these rows.
            if ((wet | mouths) != 0) {
                long reach = spread(wet | mouths, 6);
                for (int j = Math.max(0, z - 6); j <= Math.min(SIDE - 1, z + 6); j++) river[j] |= reach;
            }
        }
        if (candidates > 0) brooks(r);
    }

    // The lakes have their lines, throats and inlets. What the ground can add to them comes last and takes nobody's place.
    private void hollows() {
        for (int p = 0; p < other.length; p++) {
            if (patch.hollow[p] != 0 && patch.lake[p] == 0 && outlet[p] == -1 && other[p] == DRY) patch.lake[p] = (short) -patch.hollow[p];
        }
    }

    private static boolean inside(int p) {
        int x = p % SIDE, z = p / SIDE;
        return x >= 4 && x < SIDE - 4 && z >= 4 && z < SIDE - 4;
    }

    private static int beside(int p, int k) {
        return p + FluvialReader.OFFSET_X[k] + FluvialReader.OFFSET_Z[k] * SIDE;
    }

    // A double-width end can have a neighbour along its lip as well as one behind it.
    private boolean tip(int p, int toward) {
        int across = Math.abs(p - toward) == 1 ? SIDE : 1;
        int a = p - across, b = p + across;
        if (outlet[a] != RILL && outlet[b] != RILL) return true;
        if (outlet[a] == RILL && outlet[b] == RILL) return false;
        int back = p - toward;
        if (outlet[p + back] != RILL) return true;
        int peer = outlet[a] == RILL ? a : b;
        if (outlet[peer - back] == RILL) return false;
        if (outlet[peer + back] == RILL) return other[peer] == other[p];
        // With no continuation except back to the tip, the side pool makes no bend.
        return outlet[peer + (peer - p)] != RILL;
    }

    // CHECK_BASE reads the stored floor of a lake independently of the incoming height. Ask it at the
    // lake level so that the lower-channel strip, dry overrides and deltas all have their usual say.
    private int surveyed(FluvialReader r, int p, int y) {
        if (outlet[p] == RILL || outlet[p] >= 0 || other[p] != DRY && other[p] != y
                || (past[p / SIDE] & 1L << (p % SIDE)) != 0) return 0;
        int x = patch.left + p % SIDE, z = patch.top + p / SIDE;
        int lake = r.latticeLakeAt(x, z);
        if (lake < 0 || Math.floor(r.v.lakeLevel[lake]) != y) return 0;
        r.sample(x, z, r.v.lakeLevel[lake], probe);
        return probe.owned && probe.landform == BlockSample.LAKE && probe.lake == lake
            && Math.floor(probe.water) == y && probe.height < y ? lake + 1 : 0;
    }

    private void brooks(FluvialReader r) {
        // The river tips have already been used. Collect the additions here, leaving the same body
        // and the same separation for every tip, even if two tips share a face.
        Arrays.fill(patch.tips, 0);
        for (int i = 0; i < candidates; i++) {
            int p = (int) patch.distance[i];
            if (outlet[p] != RILL) continue;
            int lake = 0, faces = 0;
            boolean joined = false;
            for (int k = 0; k < 4; k++) {
                int face = beside(p, k);
                if (!inside(face) || !tip(p, face)) continue;
                int id = surveyed(r, face, other[p]);
                if (id == 0 || lake != 0 && id != lake) continue;
                if (patch.body(face, id)) joined = true;
                else {
                    // The fitted mouth feeds the tip even if no way reaches the body. Only new steps need separation.
                    hold(face, id);
                    patch.distance[QUEUE + faces++] = face;
                }
                lake = id;
            }
            if (!joined && faces != 0) way(r, p, lake, faces);
        }
    }

    // Breadth first, with the cardinal offsets in fixed z, x order. A tip can have two faces of
    // the same join. Keep both, but cut just the shortest way from that tip.
    private void way(FluvialReader r, int tip, int id, int faces) {
        float[] work = patch.distance;
        int centre = (int) work[QUEUE];
        Arrays.fill(shore, 0);
        for (int i = 0; i < faces; i++) {
            int face = (int) work[QUEUE + i];
            shore[face / SIDE] |= 1L << (face % SIDE);
        }
        int count = faces;
        for (int head = 0; head < count; head++) {
            int p = (int) work[QUEUE + head];
            for (int k = 0; k < 4; k++) {
                int q = beside(p, k), x = q % SIDE, z = q / SIDE;
                if (!inside(q) || (shore[z] & 1L << x) != 0) continue;
                shore[z] |= 1L << x;
                int dx = x - tip % SIDE, dz = z - tip / SIDE;
                if (dx * dx + dz * dz > LakeOutline.RILL * LakeOutline.RILL) continue;
                // One step beyond the queue can finish the path in existing water, never extend it.
                boolean body = patch.body(q, id);
                if (!body && (Math.abs(x - centre % SIDE) > RADIUS || Math.abs(z - centre / SIDE) > RADIUS)) continue;
                if (surveyed(r, q, other[tip]) != id) continue;
                if (body) {
                    for (int j = head; j >= faces; j = (int) work[PARENT + j]) hold((int) work[QUEUE + j], id);
                    return;
                }
                if (conflict(r, q, other[tip], true, tip)) continue;
                work[QUEUE + count] = q;
                work[PARENT + count++] = head;
            }
        }
    }

    private void hold(int p, int id) {
        patch.tips[p / SIDE] |= 1L << (p % SIDE);
        patch.hollow[p] = (short) id;
    }

    // A brook does not deepen the lake around it. Add its last columns after the bed distances
    // have been measured, and give them the same cardinal bank as the rest of the brook.
    void connect(FluvialReader r) {
        if (candidates <= 0) return;
        for (int z = 0; z < SIDE; z++) {
            for (long bits = patch.tips[z]; bits != 0; bits &= bits - 1) {
                int p = z * SIDE + Long.numberOfTrailingZeros(bits);
                short id = patch.hollow[p];
                patch.restore(p, id);
                outlet[p] = BROOK;
                other[p] = (short) Math.floor(r.v.lakeLevel[id - 1]);
            }
        }
    }

    // The probe has just been at this column of the patch.
    private void pastRim(FluvialReader r, int x, int z) {
        Riffle riffle = Riffle.under(r, patch.left + x, patch.top + z, probe);
        if (riffle == null) return;
        for (int k = 0; FluvialReader.OFFSET_D[k] < 4; k++) {
            int nx = x + FluvialReader.OFFSET_X[k], nz = z + FluvialReader.OFFSET_Z[k];
            if (nx >= 0 && nz >= 0 && nx < SIDE && nz < SIDE && riffle.past(patch.left + nx, patch.top + nz)) past[nz] |= 1L << nx;
        }
    }

    private static boolean enters(FluvialReader r, int q, int level) {
        if (q < 0) return false;
        int s = r.streamOf(q);
        return LakeInflow.ends(r, s) && Math.floor(r.v.water[r.v.start[s + 1] - 1]) == level;
    }

    // Only an original lake face beside a wet inlet or outlet is fixed. Higher
    // water and the sill itself still go through the normal separation rules.
    private void contacts(FluvialReader r, int p, int q) {
        var v = r.v;
        if (q < 0 || r.kindAt != null && r.kindAt[q] != ChannelVectors.KIND_ACTIVE) return;
        int s = r.streamOf(q);
        boolean inlet = v.end[s] == ChannelVectors.END_LAKE && v.receiving[s] < 0;
        boolean head = v.table != null && v.table.reach[v.table.start[s]] == ColumnClass.PLACE_ROCK;
        if (!inlet && !head) return;
        for (int k = 0; k < 4; k++) {
            int near = p + FluvialReader.OFFSET_X[k] + FluvialReader.OFFSET_Z[k] * SIDE;
            int lake = patch.source[near] - 1;
            if (lake < 0 || outlet[near] != -1 || Math.floor(v.lakeLevel[lake]) != other[p]) continue;
            if (inlet && meets(r, v.start[s + 1] - 1, lake) || head && meets(r, v.start[s], lake)) {
                patch.restore(near);
                outlet[near] = INLET;
            }
        }
    }

    private static boolean meets(FluvialReader r, int vertex, int lake) {
        var v = r.v;
        return v.water[vertex] == v.lakeLevel[lake]
            && r.latticeLakeAt(Math.round(v.x[vertex]), Math.round(v.z[vertex])) == lake;
    }

    // Roll a disc along the two actual banks. Where it can no longer fit, the
    // inlet opens. Two radii plus the shore filter fit inside the patch halo.
    private void inlets(FluvialReader r) {
        int id = 0;
        while (true) {
            int next = Integer.MAX_VALUE;
            for (short mark : patch.lake) if (mark > id && mark < next) next = mark;
            if (next == Integer.MAX_VALUE) break;
            id = next;
            open(r, id);
        }
        for (int p = 0; p < other.length; p++) {
            if (patch.lake[p] >= 0) continue;
            patch.lake[p] = (short) -patch.lake[p];
            outlet[p] = INLET;
        }
    }

    private void open(FluvialReader r, int id) {
        int level = (int) Math.floor(r.v.lakeLevel[id - 1]);
        int largest = 0;
        Arrays.fill(patch.source, (short) 0);
        for (int z = 1; z < SIDE - 1; z++) {
            for (int x = 1; x < SIDE - 1; x++) {
                int p = z * SIDE + x;
                if (other[p] != level || outlet[p] != -1 || other[p - 1] != DRY && other[p + 1] != DRY
                    && other[p - SIDE] != DRY && other[p + SIDE] != DRY) continue;
                int gap = (int) LakeEnds.opening(r, patch.left + x, patch.top + z, id - 1, probe);
                patch.source[p] = (short) Math.min(2 * RADIUS, gap);
                largest = Math.max(largest, patch.source[p]);
            }
        }
        for (int radius = 1; 2 * radius - 1 <= largest; radius++) round(id, radius);
    }

    private void round(int id, int radius) {
        Arrays.fill(river, 0);
        Arrays.fill(shore, 0);
        for (int z = 0; z < SIDE; z++) {
            long row = 0;
            for (int x = 0; x < SIDE; x++) {
                int p = z * SIDE + x;
                if (patch.lake[p] == id) row |= 1L << x;
                int gap = patch.source[p];
                if (gap < 2 * radius - 1) continue;
                int reach = Math.min(radius, gap - radius);
                for (int d = -reach; d <= reach; d++) {
                    if (z + d < 0 || z + d >= SIDE) continue;
                    int span = (int) Math.sqrt(reach * reach - d * d);
                    river[z + d] |= spread(1L << x, span);
                }
            }
            for (int d = -radius; d <= radius; d++) {
                if (z + d < 0 || z + d >= SIDE) continue;
                int span = (int) Math.sqrt(radius * radius - d * d);
                shore[z + d] |= spread(row, span);
            }
        }
        for (int z = radius; z < SIDE - radius; z++) {
            long dry = 0, bank = 0, lake = 0;
            for (int d = -radius; d <= radius; d++) {
                int span = (int) Math.sqrt(radius * radius - d * d);
                long a = river[z + d], b = shore[z + d];
                dry |= spread(~(a | b), span);
                bank |= spread(a, span);
                lake |= spread(b, span);
            }
            for (long bits = bank & lake & ~dry; bits != 0; bits &= bits - 1) {
                int x = Long.numberOfTrailingZeros(bits), p = z * SIDE + x;
                if (x >= radius && x < SIDE - radius && patch.lake[p] == 0 && other[p] == DRY && outlet[p] == -1) {
                    patch.lake[p] = (short) -id;
                }
            }
        }
    }

    private static long spread(long row, int span) {
        long expanded = row;
        for (int d = 1; d <= span; d++) expanded |= row << d | row >>> d;
        return expanded;
    }

    // With no other water there is no divide, and the first wet offset sets the floor.
    private int soleLakeId() {
        int id = 0;
        for (int p = 0; p < outlet.length; p++) {
            if (outlet[p] != -1 || other[p] != DRY) return -1;
            int lake = Math.abs(patch.lake[p]);
            if (lake == 0) continue;
            if (id != 0 && id != lake) return -1;
            id = lake;
        }
        return id;
    }

    // The bank seal uses an upper bound. The divide needs the actual water on a notched crest.
    static double channel(FluvialReader r, int x, int z, BlockSample probe) {
        // A probe carries the riffle between columns. Only this column's run can put the lake past its rim.
        probe.columnClass = 0;
        double level;
        if (r.rp.softWaters) {
            RiverChoice choice = RiverChoice.scan(r, x, z, probe, true);
            boolean recess = choice.ratio >= 1;
            level = choice.neighbor(r, x, z, probe, true);
            if (recess && Double.isFinite(level)) {
                return ColumnComposer.recessLevel(r, x, z, choice.segment, choice.parameter, probe);
            }
        } else level = ChannelBanks.channelWater(r, x, z, probe, true);
        if (!Double.isFinite(level) || r.v.table == null) return level;
        int q = probe.waterSegment;
        if (r.kindAt != null && r.kindAt[q] != ChannelVectors.KIND_ACTIVE) return level;
        double t = probe.waterParameter;
        int stream = r.streamOf(q);
        double row = RiverSection.row(r.v, r.arcAt, stream, q, t);
        double across = RiverSection.offset(r.v, q, t, x, z);
        int crest = RiverSill.move(r, stream, row, across, probe);
        if (RiffleFront.exposed(crest)) return Double.NEGATIVE_INFINITY;
        if (crest == 0) {
            // The original shore stops the riffle at the edge of the arm.
            if (!r.rp.riffleFronts) return level;
            if (!r.rp.softWaters && Math.abs(across) >= RiverSection.halfWidth(
                    RiverSection.width(r.v, q, t), r.rp.minHalfWidth)) return level;
            int front = RiffleFront.move(r, stream, row, across, x, z, probe);
            if (front == 0) return level;
            if (front == Riffle.RUN) probe.columnClass = ColumnClass.run(ColumnClass.GRAIN_COARSE_GRAVEL, 0);
            if (RiffleFront.exposed(front)) {
                if (BrookPath.reserved(r, q, RiverSection.width(r.v, q, t), across, x, z)) return level;
                return Double.NEGATIVE_INFINITY;
            }
        }
        return r.effectiveLevel(probe.waterSegment, probe.waterParameter);
    }

    /**
     * Whether water on block y would stand too close to lower water here.
     *
     * @param led the ground alone leads the lake to the column. Then it gives way to every other surveyed lake, higher ones too. Such a
     *            column never drives a lake from its own line
     */
    private boolean conflict(FluvialReader r, int p, int y, boolean led) {
        return conflict(r, p, y, led, -1);
    }

    private boolean conflict(FluvialReader r, int p, int y, boolean led, int tip) {
        for (int k = 0; FluvialReader.OFFSET_D[k] <= 4; k++) {
            int dx = FluvialReader.OFFSET_X[k], dz = FluvialReader.OFFSET_Z[k];
            int near = p + dx + dz * SIDE;
            if (other[near] != DRY && other[near] != y && !(tip >= 0 && k >= 4 && own(tip, near, 4))) {
                if (FluvialReader.OFFSET_D[k] < 4) return true;
                // A long parallel river still leaves a curving shore outside the three solid rows.
                int along = dx == 0 ? patch.left + p % SIDE : patch.top + p / SIDE;
                if (LakeBasin.shear(along, 631) > 0) return true;
            }
            // A brook comes last. A lobe already removed by the divide cannot block its return.
            int id = tip < 0 ? patch.source[near] : patch.lake[near];
            if (id == 0 || id < 0 && !led || FluvialReader.OFFSET_D[k] > 3) continue;
            double block = Math.floor(r.v.lakeLevel[Math.abs(id) - 1]);
            if (block < y || led && id > 0 && block > y) return true;
        }
        return false;
    }

    // Only the connected steps at this end can approach its water. A lower cardinal neighbour
    // always breaks the bank, even on the brook itself.
    private boolean own(int p, int target, int steps) {
        if (outlet[p] != RILL) return false;
        if (p == target) return true;
        if (Math.abs(p % SIDE - target % SIDE) + Math.abs(p / SIDE - target / SIDE) > steps) return false;
        for (int k = 0; k < 4; k++) if (own(beside(p, k), target, steps - 1)) return true;
        return false;
    }

    private void throat(FluvialReader r, int stream, int head) {
        var v = r.v;
        int last = v.start[stream + 1] - 1;
        double half = Math.max(2, v.width[head] * 0.5);
        double run = Math.max(2 * r.h.spacing, 2 * half);
        int into = v.receiving[stream];
        if (into < 0 || v.isDry(into) || Math.floor(v.water[head]) - Math.floor(v.water[last]) != 1) return;
        // Only the short connection can be swallowed whole by the next river's round cap.
        double room = run + RiverSection.halfWidth(v.width[v.start[into]], r.rp.minHalfWidth);
        double length = r.arcAt[last] - r.arcAt[head];
        if (length > room) return;
        double reach = length + Math.max(half, 3);
        if (v.x[head] < patch.left - reach || v.x[head] > patch.left + SIDE + reach
                || v.z[head] < patch.top - reach || v.z[head] > patch.top + SIDE + reach) return;
        int lake = r.latticeLakeAt(Math.round(v.x[head]), Math.round(v.z[head]));
        if (lake < 0 || v.lakeLevel[lake] != v.water[head]) return;
        for (int q = head; q < last; q++) {
            double dx = (double) v.x[q + 1] - v.x[q], dz = (double) v.z[q + 1] - v.z[q];
            double span = Math.sqrt(dx * dx + dz * dz);
            if (span == 0) continue;
            // Four distinct wet faces even on a diagonal.
            double radius = Math.max(half, 2 * (Math.abs(dx) + Math.abs(dz)) / span);
            int ax = Math.max(0, (int) Math.ceil(Math.min(v.x[q], v.x[q + 1]) - radius - patch.left));
            int az = Math.max(0, (int) Math.ceil(Math.min(v.z[q], v.z[q + 1]) - radius - patch.top));
            int bx = Math.min(SIDE - 1, (int) Math.floor(Math.max(v.x[q], v.x[q + 1]) + radius - patch.left));
            int bz = Math.min(SIDE - 1, (int) Math.floor(Math.max(v.z[q], v.z[q + 1]) + radius - patch.top));
            for (int j = az; j <= bz; j++) for (int i = ax; i <= bx; i++) {
                int x = patch.left + i, z = patch.top + j, p = j * SIDE + i;
                double d = square(v, q, x, z);
                if (d <= Math.nextUp(radius * radius) && (outlet[p] < 0 || d < square(v, outlet[p], x, z))) outlet[p] = q;
            }
        }
    }

    private static double square(ChannelVectors v, int q, int x, int z) {
        double t = ChannelBanks.parameterOn(v, q, x, z);
        double dx = v.x[q] + t * ((double) v.x[q + 1] - v.x[q]) - x;
        double dz = v.z[q] + t * ((double) v.z[q + 1] - v.z[q]) - z;
        return dx * dx + dz * dz;
    }

    private static boolean opening(int mark, int lakeId) {
        return (mark == INLET || mark == MOUTH || mark == BROOK) && lakeId > 0;
    }

    boolean isolated() {
        return soleLakeId > 0;
    }

    boolean marked(int p) {
        return outlet[p] != -1;
    }

    void project(FluvialReader r, int p, LakeBasin.Surface surface, int cell) {
        surface.outlet[cell] = outlet[p];
        if (outlet[p] >= 0 || opening(outlet[p], patch.lake[p])) return;
        measure(r, p);
        surface.floor[cell] = minimum;
        surface.owner[cell] = owner;
    }

    static boolean protectedBank(FluvialReader r, BlockSample out, double level) {
        int p = out.basinCell;
        LakeBasin.Surface surface = out.basin.surface;
        if (surface != null) return surface.outlet[p] != -1 || surface.floor[p] > level + 1;
        LakeSpill spill = out.basin.spill;
        if (spill.outlet[p] != -1) return true;
        if (spill.soleLakeId == 0) return false;
        spill.measure(r, p);
        return spill.minimum > level + 1;
    }

    static void finish(FluvialReader r, int x, int z, double base, BlockSample out) {
        int p = out.basinCell;
        if (p < 0) return;
        LakeSpill spill = out.basin.spill;
        LakeBasin.Surface surface = out.basin.surface;
        int q = surface == null ? spill.outlet[p] : surface.outlet[p];
        if (q >= 0) {
            open(r, x, z, base, out, q);
        } else if (opening(q, out.basin.lake[p]) && !Double.isFinite(out.water)) {
            inlet(r, p, base, out);
        } else if (!Double.isFinite(out.water)) {
            if (surface == null) {
                if (spill.soleLakeId == 0 || spill.soleLakeId > 0 && out.height >= r.v.lakeLevel[spill.soleLakeId - 1]) return;
                spill.measure(r, p);
                seal(r, base, out, spill.minimum, spill.owner);
            } else {
                seal(r, base, out, surface.floor[p], surface.owner[p]);
            }
        }
    }

    // On an exact lattice row the last lake corner can have zero cubic weight.
    // The opening already survived the spill and bank checks, so it owns this
    // column even when the ground pass returned the old bar.
    private static void inlet(FluvialReader r, int p, double base, BlockSample out) {
        out.lake = out.basin.lake[p] - 1;
        out.water = r.v.lakeLevel[out.lake];
        double shelf = out.water - Math.max(1, r.rp.edgeDepth);
        out.height = out.bed = out.basin.shelf(p, out.water, Math.min(shelf, base));
        out.correction = out.height - base;
        out.landform = BlockSample.LAKE;
        out.absolute = true;
        out.exactColumn = null;
        out.stream = out.relict = out.entrenched = -1;
        out.waterSegment = out.bankSegment = out.geometrySegment = -1;
        out.relative = out.floor = out.channelWidth = Double.NaN;
        out.columnClass = out.terraceLevel = 0;
        out.cliffBand = false;
        out.distanceToWater = out.sideCut = 0;
    }

    private static void open(FluvialReader r, int x, int z, double base, BlockSample out, int q) {
        int s = r.streamOf(q);
        double t = ChannelBanks.parameterOn(r.v, q, x, z);
        double level = r.effectiveLevel(q, t);
        boolean high = Math.floor((float) level) == Math.floor(r.v.water[r.v.start[s]]);
        if (!high && out.landform == BlockSample.CHANNEL && Math.floor((float) out.water) == Math.floor((float) level)) return;
        out.exactColumn = null;
        out.landform = BlockSample.CHANNEL;
        out.stream = s;
        out.lake = out.relict = -1;
        out.channelWidth = Math.max(4, RiverSection.width(r.v, q, t));
        out.waterSegment = q;
        out.waterParameter = t;
        out.water = level;
        out.height = out.bed = level - (high ? 1.5 : 2);
        out.correction = out.height - base;
        out.absolute = true;
        out.distanceToWater = 0;
        out.relative = Double.NaN;
        out.columnClass = ColumnClass.of(ColumnClass.GRAIN_ROCK, high ? ColumnClass.PLACE_STEP : ColumnClass.PLACE_POOL,
            ColumnClass.BAND_NONE, ColumnClass.STRENGTH_MAX);
        if (out.pointDetail) {
            out.geometrySegment = q;
            out.geometryParameter = t;
            out.bankFloor = level + 1;
        }
    }

    private void measure(FluvialReader r, int p) {
        double floor = Double.NEGATIVE_INFINITY;
        int nearest = -1;
        owner = 0;
        if (soleLakeId == 0) {
            minimum = floor;
            return;
        }
        // Without a lake in the box only the four adjacent river levels can raise the floor.
        int reach = soleLakeId < 0 && (river[p / SIDE] & 1L << (p % SIDE)) == 0 ? 1 : 6;
        for (int k = 0; FluvialReader.OFFSET_D[k] <= reach; k++) {
            int near = p + FluvialReader.OFFSET_X[k] + FluvialReader.OFFSET_Z[k] * SIDE;
            if (k < 4 && other[near] != DRY) floor = Math.max(floor, other[near]);
            int id = Math.abs(patch.lake[near]) - 1;
            if (id < 0 || outlet[near] == BROOK) continue;
            if (nearest < 0 && FluvialReader.OFFSET_D[k] <= 3) nearest = id;
            double y = r.v.lakeLevel[id];
            double min = FluvialReader.OFFSET_D[k] <= 3 ? y : y - 1;
            if (min > floor) {
                floor = min;
                owner = (short) (FluvialReader.OFFSET_D[k] <= 3 ? id + 1 : -1 - id);
            }
            if (soleLakeId > 0) break;
        }
        if (soleLakeId < 0 && nearest >= 0) {
            double level = r.v.lakeLevel[nearest];
            if (floor < level + 1 && conflict(r, p, (int) Math.floor(level), false)) floor = Math.max(floor, level + 1);
        }
        minimum = floor;
    }

    /**
     * Raise a dry column that stands under the floor beside water.
     *
     * @param floor in blocks, negative infinity where nothing has to be held
     * @param owner one-based lake whose full level is the floor, negative where the floor is a block lower, 0 without a lake
     */
    static void seal(FluvialReader r, double base, BlockSample out, double floor, int owner) {
        if (floor <= out.height) return;
        // An adjacent stream can raise the final minimum after a lake claimed the column.
        // The lake owns it only when its own near (+) or outer (-) floor beat the input.
        int id = Math.abs(owner) - 1;
        if (id >= 0 && out.height < r.v.lakeLevel[id] - (owner > 0 ? 0.0 : 1.0)) out.lake = id;
        floor = Math.max(floor, out.height);
        out.height = out.floor = floor;
        out.correction = floor - base;
        out.absolute = true;
        out.exactColumn = null;
        out.landform = BlockSample.BANK;
    }
}
