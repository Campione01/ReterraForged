package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** The opening that a steep outlet leaves in its ledge of rock, see {@link LakeOutletSill#ledge}, in signed offsets from the original
 * channel axis. The winning segment and its water projection never change. */
record OutletRapid(double left, double right, double weight, double upper, double along) {
    private static final double LEAD = 1.5, TAIL = 2.25, FLANK = 1.65;

    // A ledge already has a throat at the first drops. Keep a
    // whole flight on its own water stations if its first drop lies there.
    static void keepProjection(FluvialReader r, int s, byte[] fronts) {
        var v = r.v;
        if (v.lakeCount == 0) return;
        int start = v.table.start[s], head = v.start[s], last = v.start[s + 1] - 1;
        if (last <= head || v.width[head] < 12 || !LakeOutletSill.ledge(v, s)) return;
        double reach = Math.min(2 * v.width[head], r.arcAt[last]);
        if (forcedThroat(r, s, head, last, r.arcAt[last])) return;
        int q = head, plunge = -1, fall = RiverTable.ROW_BLOCKS;
        int top = (int) Math.floor((float) r.effectiveLevel(q, 0));
        for (int i = start; i + 1 < v.table.start[s + 1] && (i - start) * RiverTable.ROW_BLOCKS < reach; i++) {
            double arc = Math.min(reach, (i + 1 - start) * (double) RiverTable.ROW_BLOCKS);
            while (q + 1 < last && r.arcAt[q + 1] < arc) q++;
            double span = r.arcAt[q + 1] - r.arcAt[q];
            double t = span > 0 ? (arc - r.arcAt[q]) / span : 0;
            int lower = (int) Math.floor((float) r.effectiveLevel(q, t));
            if (top - lower > fall && i > start && arc + RiverTable.ROW_BLOCKS <= reach) {
                plunge = i;
                fall = top - lower;
            }
            int remaining = fronts[i] & 255;
            if (lower < top && remaining > 0 && remaining <= StepFront.ROWS) {
                int first = i;
                while (first > start && i + remaining - first < StepFront.ROWS
                        && fronts[first - 1] == i + remaining - first + 1) first--;
                java.util.Arrays.fill(fronts, first, i + remaining, (byte) 0);
                // The lake can feed the full width before the rock shoulders converge.
                if (i == start && v.width[head] >= 20 || .37 * v.width[head] > 16) {
                    StepFront.hold(fronts, first, i + remaining, i, (byte) 0);
                }
            }
            top = lower;
        }
        if (plunge >= 0) StepFront.plunge(v.table, fronts, plunge);
    }

    // Copy RiverEdges.left() and right() before any other section borrows the scratch.
    static OutletRapid section(FluvialReader r, int s, int q, double t, double left, double right) {
        return at(r, s, q, t, left, right, null, false, 0, 0);
    }

    // Only the dry valley cut can retreat. The bank of the original channel, including
    // its actual height on this side, is the landward end of the solid shoulder.
    static void back(FluvialReader r, ChannelWindow window, int x, int z, double surface, double room, BlockSample out) {
        int q = window.nearest, s = r.streamAt[q];
        double t = window.nearestT;
        if (station(r, s, q, t) <= 0) return;
        double bank = RiverSection.bankTop(r, q, t, x, z, r.sectionLevel(q, t), surface);
        double excess = out.sideWide - Math.max(0, surface - bank);
        if (excess <= 0) return;
        RiverEdges edges = RiverEdges.at(r, q, t, out);
        double left = edges.left(), right = edges.right();
        at(r, s, q, t, left, right, out, RiverSection.right(r.v, q, x, z), window.nearestEdge, room * excess);
    }

    private static double station(FluvialReader r, int s, int q, double t) {
        var v = r.v;
        if (!r.rp.softWaters || !r.rp.lakeEnds || v.table == null || v.lakeCount == 0) return 0;
        if (v.table.reach[v.table.start[s]] != ColumnClass.PLACE_ROCK
                || v.kind != null && v.kind[s] != ChannelVectors.KIND_ACTIVE) return 0;
        int head = v.start[s];
        double width = v.width[head];
        double span = r.arcAt[q + 1] - r.arcAt[q];
        double arc = r.arcAt[q] - r.arcAt[head] + t * span;
        if (width < 12 || span <= 0 || arc <= 0 || arc >= (2 + FLANK) * width + TAIL || !LakeOutletSill.ledge(v, s)) return 0;
        int lake = r.latticeLakeAt(Math.round(v.x[head]), Math.round(v.z[head]));
        return lake >= 0 && v.lakeLevel[lake] == v.water[head] ? arc : 0;
    }

    private static OutletRapid at(FluvialReader r, int s, int q, double t, double left, double right,
                                  BlockSample back, boolean onRight, double edge, double excess) {
        double arc = station(r, s, q, t);
        if (arc <= 0 || right <= left) return null;
        var v = r.v;
        int head = v.start[s], last = v.start[s + 1] - 1;
        double width = v.width[head], length = r.arcAt[last] - r.arcAt[head];
        if (forcedThroat(r, s, head, last, length) || LakeEnds.drowned(r, s)) return null;

        // Neighbouring drops share a throat. A longer staircase must open between steps.
        double first = Double.NaN, crest = 0, upper = 0, along = 0, weight = 0, approachRun = 0;
        double flank = FLANK * width;
        scan:
        for (int i = head; i < last && r.arcAt[i] - r.arcAt[head] <= 2 * width; i++) {
            double distance = r.arcAt[i + 1] - r.arcAt[i];
            if (distance <= 0) continue;
            double a = r.sectionLevel(i, 0), b = r.sectionLevel(i, 1);
            int high = (int) Math.floor((float) a), low = (int) Math.floor((float) b);
            if (high <= low || high - low > 1 && high - low > distance) continue;
            for (int y = high; y > low; y--) {
                double lip = r.arcAt[i] - r.arcAt[head] + distance * crossing(r, i, a, b, y);
                if (lip > 2 * width || lip > arc + flank + LEAD + 10) break scan;
                if (Double.isNaN(first) || lip - first > 10 - LEAD - TAIL) {
                    first = lip;
                    crest = y;
                }
                double approach = Math.max(0, first - LEAD - arc);
                double exit = Math.max(0, arc - lip - TAIL);
                double close = 1 - Math.max(approach / Math.clamp(first - LEAD, 1, 1.5 * width), exit / flank);
                if (close >= weight) {
                    weight = close;
                    along = arc - (first + lip) * 0.5;
                    upper = crest;
                    approachRun = Math.clamp(first - LEAD, 1, 1.5 * width);
                }
            }
        }
        if (weight <= 0) return null;
        double free = clearance(r, s, q, arc, length, flank);
        if (free <= 0) return null;

        double x = v.x[q] + t * ((double) v.x[q + 1] - v.x[q]);
        double z = v.z[q] + t * ((double) v.z[q + 1] - v.z[q]);
        double opening = (0.37 + 0.065 * ShoreCurve.noise(1733, x, z, 6)) * width;
        double spare = right - left - opening;
        if (spare <= 0) return null;
        double side = Math.copySign(1, ShoreCurve.noise(1733, v.x[head], v.z[head], 12));
        double sweep = 0.68 * ShoreCurve.noise(1741, x, z, 9) + 0.32 * ShoreCurve.noise(1747, x, z, 4);
        double offset = side * 0.16 * spare + Math.min(0.18 * spare, 4) * sweep;
        double run = along < 0 ? approachRun : flank;
        double other = along < 0 ? Math.max(0.5 * run, run - 0.42 * width) : 1.05 * width;
        double early = 1 - (1 - weight) * run / other;
        double a = shoulder(side * along > 0 ? early : weight, x, z, 1759);
        double b = shoulder(side * along < 0 ? early : weight, x, z, 1763);
        double insetLeft = free * a * (0.5 * spare + offset);
        double insetRight = free * b * (0.5 * spare - offset);
        if (back != null) {
            double advance = onRight ? insetRight : insetLeft;
            double rise = shoulderRise(excess, advance);
            back.sideWide -= rise * (1 - Planform.smooth(edge / Math.min(24, 10 + advance)));
            return null;
        }
        return new OutletRapid(left + insetLeft, right - insetRight, free * Planform.smooth(weight), upper, along);
    }

    // The second bank starts farther down the approach. Below the lip it lingers longer.
    private static double shoulder(double weight, double x, double z, int salt) {
        if (weight <= 0) return 0;
        double shift = 0.65 * ShoreCurve.noise(salt, x, z, 12) + 0.35 * ShoreCurve.noise(salt + 1, x, z, 5);
        return Planform.smooth(weight + shift * weight * (1 - weight));
    }

    private static double crossing(FluvialReader r, int q, double a, double b, int high) {
        double threshold = 0.5 * (high + (double) Math.nextDown((float) high));
        double t = (a - threshold) / (a - b);
        // A bend can inherit a flat run inside a chord. Only that case needs a search.
        if (Math.abs(r.effectiveLevel(q, t) - threshold) < 1e-9) return t;
        double lo = 0, hi = 1;
        for (int i = 0; i < 20; i++) {
            if (r.effectiveLevel(q, t) >= threshold) lo = t;
            else hi = t;
            t = (lo + hi) * 0.5;
        }
        return t;
    }

    private static boolean forcedThroat(FluvialReader r, int s, int head, int last, double length) {
        var v = r.v;
        int into = v.receiving[s];
        if (into < 0 || v.isDry(into) || Math.floor(v.water[head]) - Math.floor(v.water[last]) != 1) return false;
        return length <= Math.max(2 * r.h.spacing, v.width[head])
            + RiverSection.halfWidth(v.width[v.start[into]], r.rp.minHalfWidth);
    }

    static long contactBytes(int vertices) {
        return 8L + AdaptiveLeaves.arrayBytes(8L * Math.ceilDiv(vertices, Long.SIZE));
    }

    // Held lips, plunge pools and pins all have negative tags. Resolve the exact
    // contacts once, after the tags are final, including repeated vertices.
    static long[] contacts(FluvialReader r, byte[] fronts) {
        var v = r.v;
        if (v.lakeCount == 0 || !r.rp.lakeEnds) return null;
        long[] pins = null;
        for (int s = 0; s < v.streamCount; s++) {
            int head = v.start[s], start = v.table.start[s];
            double width = v.width[head];
            if (head + 1 >= v.start[s + 1] || width < 12 || !LakeOutletSill.ledge(v, s)) continue;
            // Last possible station plus the full clearance on the far side.
            double limit = (2 + FLANK) * width + TAIL + FLANK * width + 16;
            for (int p = head; p < v.start[s + 1] && r.arcAt[p] < limit; p++) {
                int row = start + (int) (r.arcAt[p] / RiverTable.ROW_BLOCKS);
                // For a deferred stream index possible contacts now and check its final tag on use.
                if (fronts[row] >= 0 && (r.pending == null || r.pending[s] == null) || !contact(r, s, p)) continue;
                if (pins == null) pins = new long[Math.ceilDiv(v.x.length, Long.SIZE)];
                pins[p >>> 6] |= 1L << p;
            }
        }
        return pins;
    }

    private static boolean contact(FluvialReader r, int s, int p) {
        var v = r.v;
        int cell = ColumnComposer.channelCell(v, Math.round(v.x[p]), Math.round(v.z[p]));
        if (cell < 0) return false;
        for (int k = v.cellStart[cell]; k < v.cellStart[cell + 1]; k++) {
            int j = v.cellSegment[k], other = r.streamOf(j);
            if (v.receiving[other] != s || v.isDry(other)) continue;
            if (j == v.start[other] && meets(v, p, j)
                    || j + 1 == v.start[other + 1] - 1 && meets(v, p, j + 1)) return true;
        }
        return false;
    }

    private static double clearance(FluvialReader r, int s, int q, double arc, double length, double flank) {
        var v = r.v;
        int head = v.start[s], last = v.start[s + 1] - 1;
        double room = Math.min(flank, length - arc - (v.receiving[s] >= 0 ? 16 : 0));
        long[] pins = r.derived().outletContacts();
        if (pins == null && r.derived().fronts() != null) return Planform.smooth(room / flank);
        byte[] deferred = pins != null && r.pending != null && r.pending[s] != null ? r.fronts(s) : null;
        int start = q;
        while (start > head && r.arcAt[start - 1] >= arc - room - 16) start--;
        for (int p = start; p <= last && r.arcAt[p] < arc + room + 16; p++) {
            if (pins != null && (pins[p >>> 6] & 1L << p) == 0) continue;
            if (deferred != null && deferred[v.table.start[s] + (int) (r.arcAt[p] / RiverTable.ROW_BLOCKS)] >= 0) continue;
            double gap = Math.abs(r.arcAt[p] - arc) - 16;
            if (gap < room && (pins != null || contact(r, s, p))) room = gap;
        }
        return Planform.smooth(room / flank);
    }

    private static boolean meets(ChannelVectors v, int p, int end) {
        return v.x[end] == v.x[p] && v.z[end] == v.z[p] && v.water[end] == v.water[p];
    }

    boolean shoulder(double across) {
        return across <= left || across >= right;
    }

    double distance(double across) {
        return Math.max(left - across, across - right);
    }

    // The slot can lie entirely to one side of the axis. Grade each shoulder to its own bank.
    double top(FluvialReader r, int i, int j, double f, double water, double surface, double sealed,
               double across, double leftHalf, double rightHalf, int x, int z) {
        var table = r.v.table;
        boolean onLeft = across <= left;
        double ground = Math.max(water, surface);
        int rim = RiverTable.rimHeight(r.rp.shortRims, ground - water);
        double bank = RiverSection.between(onLeft ? table.bankLeft : table.bankRight, i, j, f, water, ground, ground, rim);
        double back = onLeft ? leftHalf + across : rightHalf - across;
        double from = distance(across);
        double bedrock = 1.3 + 1.25 * ShoreCurve.noise(1777, x, z, 7) + 0.65 * ShoreCurve.noise(1781, x, z, 4);
        double rise = Planform.smooth(from / 5) * Planform.smooth(back / 5);
        return bankTop(water, bank, sealed, from, back) + rise * weight * Math.max(0, bedrock);
    }

    // A thinning shoulder can reach a high bank in a single block. Spend
    // the same rise per block of actual rock on both sides of the old shore.
    private static double shoulderRise(double rise, double advance) {
        return Math.min(rise, 1.5 * Math.max(0, advance)) * Planform.smooth(advance / 5);
    }

    // Grade to the natural bank outside the slot. The adjacent water seal still has final say.
    double bankTop(double water, double bank, double sealed, double distanceFromSlot, double toBank) {
        double base = water + weight * Math.max(0, upper - water);
        double grade = toBank <= 0 ? 1 : Planform.smooth(distanceFromSlot / (distanceFromSlot + toBank));
        double rise = shoulderRise(Math.max(0, bank - base), distanceFromSlot + toBank);
        return Math.max(sealed, base + grade * rise);
    }

    boolean stone(int x, int z, double across) {
        double d = distance(across);
        if (Math.abs(along) > 10 || weight < 0.5 || d > 10) return false;
        double seam = along + 2.4 * ShoreCurve.noise(1787, x, z, 7) + (across <= left ? -1.5 : 1.5);
        double grain = ShoreCurve.noise(1789, x, z, 3);
        double reach = 6.5 + 2.5 * ShoreCurve.noise(1793, x, z, 6);
        return Math.abs(seam) <= 4 + grain && d < reach || d < 1.5 && ShoreCurve.noise(1801, x, z, 1) > 0.65;
    }

    double bed(int x, int z, double across, double floor) {
        if (shoulder(across)) return floor;
        double u = (2 * across - left - right) / (right - left);
        double profile = 1 - u * u;
        return floor - weight * (1.1 + 0.4 * ShoreCurve.noise(1753, x, z, 9)) * profile * profile;
    }
}
