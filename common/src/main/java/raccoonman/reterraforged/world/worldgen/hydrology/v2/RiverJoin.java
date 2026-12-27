package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Join the two beds at the shared vertex, including the head of a returning arm. */
final class RiverJoin {
    private static final int RUN = 16;

    private RiverJoin() {}

    static double bed(FluvialReader r, int s, int q, double t, int x, int z, double nd, double water, double bed) {
        var v = r.v;
        int parent = v.receiving[s];
        if (parent < 0) return bed;
        int first = v.start[s], last = v.start[s + 1] - 1;
        double[] arc = r.arcAt;
        double at = arc[q] + t * (arc[q + 1] - arc[q]);
        double from = at - arc[first], to = arc[last] - at;
        if (Math.min(from, to) >= RUN || v.isDry(parent)) return bed;

        int head = from < RUN ? contact(v, parent, first) : -1;
        boolean fork = from < to && head >= 0;
        double distance = fork ? from : to;
        if (distance >= RUN) return bed;
        int pin = fork ? head : contact(v, parent, last);
        if (pin < 0 || v.table.types.type()[v.table.types.pieceAt(v.table.start[parent])] == RiverTypes.NONE) return bed;
        // A level rapid can carry the very same rock as a sill. End the ramp at an actual
        // change of water level, so it cannot dig into a fall above the contact.
        if (Math.floor(water) != Math.floor(v.water[pin])) return bed;
        double length = arc[last] - arc[first];
        double run = Math.min(RUN, length);
        if (length < 2 * RUN && (head >= 0 || from >= RUN && contact(v, parent, first) >= 0)) run = length * 0.5;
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
        double ratio = Math.abs(across) / RiverSection.halfWidth(RiverSection.width(v, p, f), r.rp.minHalfWidth);
        if (ratio >= 1 || nd == 0) return result;
        double other = RiverSection.bed(r, p, f, water, ratio * ratio, x, z);
        return result + Planform.smooth(nd / ratio) * (other - result);
    }

    private static int contact(ChannelVectors v, int parent, int end) {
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
