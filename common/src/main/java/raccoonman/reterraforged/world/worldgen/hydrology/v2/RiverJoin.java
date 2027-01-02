package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Join the two beds at the shared vertex, including the head of a returning arm. */
final class RiverJoin {
    private static final int RUN = 16;

    private RiverJoin() {}

    // One exact contact per end. A returning arm can meet its parent twice.
    static int[] ends(ChannelVectors v) {
        int[] pins = new int[2 * v.streamCount];
        for (int s = 0; s < v.streamCount; s++) {
            int parent = v.receiving[s];
            if (v.isDry(s) || v.start[s + 1] - v.start[s] < 2) continue;
            if (parent < 0) {
                if (v.end[s] == ChannelVectors.END_OCEAN) pins[2 * s + 1] = 1 + commonMouth(v, v.start[s + 1] - 1);
                continue;
            }
            if (v.isDry(parent)) continue;
            pins[2 * s] = 1 + contact(v, parent, v.start[s]);
            pins[2 * s + 1] = 1 + contact(v, parent, v.start[s + 1] - 1);
        }
        return pins;
    }

    // Two streams that meet exactly on the coast both name the sea.
    // Only the narrower one yields, and only at the very same endpoint.
    private static int commonMouth(ChannelVectors v, int end) {
        int cell = ColumnComposer.channelCell(v, Math.round(v.x[end]), Math.round(v.z[end]));
        if (cell < 0) return -1;
        int pin = -1;
        for (int k = v.cellStart[cell]; k < v.cellStart[cell + 1]; k++) {
            int j = v.cellSegment[k] + 1;
            if (v.x[j] != v.x[end] || v.z[j] != v.z[end] || v.water[j] != v.water[end]
                    || v.width[j] <= v.width[pin < 0 ? end : pin]) continue;
            int s = v.streamOf(j);
            if (j == v.start[s + 1] - 1 && v.end[s] == ChannelVectors.END_OCEAN && !v.isDry(s)) pin = j;
        }
        return pin;
    }

    static long bytes(int streams) {
        return 8L + AdaptiveLeaves.arrayBytes(8L * streams);
    }

    // At a slant the closest part of the receiver can be several chords
    // away from the shared vertex. Use the same rank and tie order as water.
    private static int receiver(FluvialReader r, int parent, int x, int z) {
        var v = r.v;
        int cell = ColumnComposer.channelCell(v, x, z);
        if (cell < 0) return -1;
        int first = v.start[parent], last = v.start[parent + 1] - 1, best = -1;
        double rank = Double.POSITIVE_INFINITY;
        for (int k = v.cellStart[cell]; k < v.cellStart[cell + 1]; k++) {
            int p = v.cellSegment[k];
            if (p < first || p >= last || r.repeated(p)) continue;
            double f = ChannelBanks.parameterOn(v, p, x, z);
            double width = RiverSection.width(v, p, f);
            double half = RiverSection.halfWidth(width, r.rp.minHalfWidth);
            double distance = Math.abs(RiverSection.offset(v, p, f, x, z));
            if (distance >= half + RiverEdges.extent(r, p, width) || distance / half >= rank) continue;
            best = p;
            rank = distance / half;
        }
        return best;
    }

    // Keep the entering bed through the dry bank and the rocks of a drop.
    // Once submerged, lose its raised tongue over one tributary width.
    private static double overlap(FluvialReader r, int parent, int x, int z, double nd, double water,
                                  double bed, double width, double depth, BlockSample out) {
        int p = receiver(r, parent, x, z);
        if (p < 0) return bed;
        var v = r.v;
        double f = ChannelBanks.parameterOn(v, p, x, z);
        double level = r.effectiveLevel(p, f);
        if (Math.floor(level) != Math.floor(water)) return bed;
        double across = RiverSection.offset(r, p, f, x, z);
        RiverEdges edges = RiverEdges.at(r, p, f, out);
        double ratio = edges.ratio(across);
        if (ratio >= 1) return bed;
        double half = edges.halfWidth(), gap = (1 - ratio) * half;
        double at = RiverSection.row(v, r.arcAt, parent, p, f);
        double span = RiverSection.width(v, p, f);
        if (RiverSection.bar(v.table, parent, at, edges.bank(across), across, true)
                || Double.isFinite(RiverSection.island(v.table, parent, at, across))) return bed;
        double other = RiverSection.bed(r, p, f, level, ratio * ratio, x, z, out, edges, true);
        int row = (int) Math.round(at + edges.bedShift);
        if (RiverSill.crest(v.table, row)) return bed;
        int place = v.table.reach[row];
        if (place == ColumnClass.PLACE_RIFFLE || place == ColumnClass.PLACE_STEP) other = Math.max(other, level - 3);
        if (r.rp.poolLips) other = PoolLips.bed(r, parent, at, edges.bedShift, across, span, level, other);
        if (v.end[parent] == ChannelVectors.END_LAKE) {
            // A river already entering a lake has a rising floor of its own.
            // Borrow that grade without relabelling the tributary's pool.
            short marks = out.columnClass;
            double shelf = out.basinCell < 0 ? Double.NaN : out.plannedHeight;
            other = LakeEnds.arrival(r, p, f, ratio * ratio, level, other, shelf, x, z, out);
            out.columnClass = marks;
        }
        if (other >= bed) return bed;
        // At equal rank the neighbouring column already reads the parent.
        // Let the middle keep a short lobe with an uneven leading edge.
        if (nd >= ratio || gap >= Math.max(1.3 * width, depth)) return other;
        double wave = edges.pool(r, (int) at).wave(x, z);
        double run = Math.min(half, Math.max(depth, width * (1 + 0.3 * wave)));
        double share = Planform.smooth(Math.max(nd / ratio, gap / run));
        return bed + share * (other - bed);
    }

    static double bed(FluvialReader r, int s, int q, double t, int x, int z, double nd, double water, double bed,
                      BlockSample out) {
        var v = r.v;
        int parent = v.receiving[s];
        int[] ends = r.rp.softWaters ? r.derived().joinEnds() : null;
        if (ends == null ? parent < 0 : (ends[2 * s] | ends[2 * s + 1]) == 0) return bed;
        int first = v.start[s], last = v.start[s + 1] - 1;
        double[] arc = r.arcAt;
        double at = arc[q] + t * (arc[q + 1] - arc[q]);
        double from = at - arc[first], to = arc[last] - at;
        // The longitudinal approach can already lie deeper. Keep it,
        // including its original floor on either side of a falling lip.
        if (parent >= 0 && Math.min(from, to) < RUN) {
            bed = grade(r, s, q, x, z, nd, water, bed, out, from, to, ends);
        }
        if (r.rp.softWaters && !v.isDry(s)) {
            int head = ends == null ? contact(v, parent, first) : ends[2 * s] - 1;
            int tail = ends == null ? contact(v, parent, last) : ends[2 * s + 1] - 1;
            boolean fork = head >= 0 && (from < to || tail < 0);
            int pin = fork ? head : tail;
            if (pin < 0) return bed;
            double distance = fork ? from : to;
            double width = v.width[fork ? first : last];
            // Allow a glancing entry. The bank itself, not this bound,
            // determines where the two wet sections overlap.
            double reach = 2 * v.width[pin] + width;
            if (distance >= reach || Math.floor(water) != Math.floor(v.water[pin])
                    || ColumnClass.sill(out.columnClass)) return bed;
            if (parent < 0) parent = v.streamOf(pin);
            double lower = overlap(r, parent, x, z, nd, water, bed, width, v.depth[pin], out);
            if (lower < bed) return bed + Planform.smooth((reach - distance) / Math.max(1, width)) * (lower - bed);
        }
        return bed;
    }

    private static double grade(FluvialReader r, int s, int q, int x, int z, double nd, double water, double bed,
                                BlockSample out, double from, double to, int[] ends) {
        var v = r.v;
        int parent = v.receiving[s];
        int first = v.start[s], last = v.start[s + 1] - 1;
        double[] arc = r.arcAt;
        if (v.isDry(parent)) return bed;

        int head = from < RUN ? (ends == null ? contact(v, parent, first) : ends[2 * s] - 1) : -1;
        boolean fork = from < to && head >= 0;
        double distance = fork ? from : to;
        if (distance >= RUN) return bed;
        int pin = fork ? head : ends == null ? contact(v, parent, last) : ends[2 * s + 1] - 1;
        if (pin < 0 || v.table.types.type()[v.table.types.pieceAt(v.table.start[parent])] == RiverTypes.NONE) return bed;
        // A level rapid can carry the very same rock as a sill. End the ramp at an actual
        // change of water level, so it cannot dig into a fall above the contact.
        if (Math.floor(water) != Math.floor(v.water[pin])) return bed;
        double length = arc[last] - arc[first];
        double run = Math.min(RUN, length);
        if (length < 2 * RUN && (head >= 0 || from >= RUN
                && (ends == null ? contact(v, parent, first) >= 0 : ends[2 * s] != 0))) run = length * 0.5;
        int a = q;
        if (fork) {
            while (a < last - 1 && arc[a + 1] < arc[first] + run && Math.floor(v.water[a + 1]) == Math.floor(water)) a++;
            if (Math.floor(v.water[a + 1]) != Math.floor(water)) run = Math.min(run, arc[a] - arc[first]);
        } else {
            while (a > first && arc[a] > arc[last] - run && Math.floor(v.water[a]) == Math.floor(water)) a--;
            if (Math.floor(v.water[a]) != Math.floor(water)) run = Math.min(run, arc[last] - arc[a + 1]);
        }
        if (distance >= run) return bed;
        double anchor = fork ? arc[first] + run : arc[last] - run;
        double u = arc[a + 1] > arc[a] ? (anchor - arc[a]) / (arc[a + 1] - arc[a]) : 0;
        double depth = RiverSection.axisDepth(r, s, a, u);
        boolean tail = pin == v.start[parent + 1] - 1;
        double target = RiverSection.axisDepth(r, parent, tail ? pin - 1 : pin, tail ? 1 : 0);
        // The two narrow shoulders disappear inside the wider section. At the ownership boundary
        // use its actual bed here, not the narrow arm's one-block edge or its half-width depth cap.
        double centre = target + Math.clamp(depth - target, -run, run) * distance / run;
        double edge = 1 - Planform.smooth(nd);
        double result = bed + edge * (water - centre - bed);
        int p = pin;
        if (tail || pin > v.start[parent] && ChannelBanks.parameterOn(v, pin, x, z) == 0) p--;
        double f = ChannelBanks.parameterOn(v, p, x, z);
        double across = RiverSection.offset(v, p, f, x, z);
        RiverEdges parentBed = r.rp.softWaters ? RiverEdges.at(r, p, f, out) : null;
        double half = parentBed == null ? RiverSection.halfWidth(RiverSection.width(v, p, f), r.rp.minHalfWidth)
            : parentBed.halfWidth();
        double ratio = parentBed == null ? Math.abs(across) / half : parentBed.ratio(across);
        if (ratio >= 1 || nd == 0) return result;
        double other = RiverSection.bed(r, p, f, water, ratio * ratio, x, z, out);
        double pull = (nd >= ratio ? 1 : Planform.smooth(nd / ratio)) * (other - result);
        if (parentBed == null || nd >= ratio) return result + pull;
        // Full at equal ownership, zero at the parent's bank. Use the entire
        // overlap. Where the lift needs more run at the centre's 1:1 grade,
        // stretch the tail of the fade without losing the shared endpoint.
        double gap = (1 - ratio) * half, overlap = (1 - nd) * half;
        double ramp = Math.max(overlap, Math.abs(pull));
        return result + pull * Planform.smooth(gap / (gap + (ratio - nd) * half * (ramp / overlap)));
    }

    static int contact(ChannelVectors v, int parent, int end) {
        int cell = ColumnComposer.channelCell(v, Math.round(v.x[end]), Math.round(v.z[end]));
        if (cell < 0) return -1;
        for (int k = v.cellStart[cell]; k < v.cellStart[cell + 1]; k++) {
            int q = v.cellSegment[k];
            if (q >= v.start[parent] && q < v.start[parent + 1] - 1 && v.x[q] == v.x[end]
                    && v.z[q] == v.z[end] && v.water[q] == v.water[end]) return q;
        }
        int last = v.start[parent + 1] - 1;
        if (last > v.start[parent] && v.x[last] == v.x[end] && v.z[last] == v.z[end] && v.water[last] == v.water[end]) return last;
        return -1;
    }
}
