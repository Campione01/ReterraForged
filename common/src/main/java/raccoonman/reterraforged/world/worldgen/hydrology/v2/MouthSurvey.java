package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.List;
import java.util.TreeMap;

/** Contacts are reported in commit order, after a plan or a cut has won. */
final class MouthSurvey {
    private final HydrologyInput in;
    private final DeltaMouths mouths;
    private final List<int[]> fans = new ArrayList<>();
    private final BitSet pending = new BitSet();
    /** A cut that the last section of a river runs out into: as wide as this, and its way where it is the river's own. */
    private record Cut(double width, float[][] way) {}

    private final TreeMap<Integer, Cut> cuts = new TreeMap<>();
    private float[] floorTapers, lengths;

    MouthSurvey(HydrologyInput in, DeltaMouths mouths) {
        this.in = in;
        this.mouths = mouths;
    }

    static long bytes(RiverDeltas.Rivers rivers, int streamCount) {
        long count = 0;
        for (int s = 0; s < rivers.outlet().length; s++) {
            if (rivers.outlet()[s] >= 0) count++;
        }
        // Temporary records, sorting and the packed and derived vectors overlap.
        // Lengths and pending bits are indexed by the finished vectors, including split reaches.
        long runouts = count == 0 ? 0 : 8L + AdaptiveLeaves.arrayBytes(8L * Math.ceilDiv(streamCount, Long.SIZE));
        // Every outlet can need a cut of its own, which waits for the floor pass. That pass reads other lengths than the finished land.
        return 256 + count * (704 + MouthCut.WAY_BYTES) + runouts + 2 * AdaptiveLeaves.arrayBytes(4L * streamCount)
            + AdaptiveLeaves.arrayBytes(16L * Math.ceilDiv(streamCount, 64));
    }

    void unresolved(int stream) { pending.set(stream); }

    /** Takes back the deposit of an outlet that has turned out to stand on dry blocks. */
    void withdraw(int stream) { fans.removeIf(fan -> fan[MouthFans.STREAM] == stream); }

    /** The river's own cut to the sea, whose banks are shaped once the floor stands. */
    void breached(int stream, double width, float[][] way) { cuts.put(stream, new Cut(width, way)); }

    /** A cut as wide as the flare of the mouth. */
    void flared(int stream, double width) { cuts.put(stream, new Cut(width, null)); }

    void terminals(FluvialReader reader, DeltaColumns.Builder columns, Q4PlacementGate.RillIndex kept, RiverDeltas.Account account) {
        double widest = 0;
        for (int s : cuts.keySet()) {
            var cut = cuts.get(s);
            widest = Math.max(widest, cut.width);
            if (cut.way == null) continue;
            in.control.check();
            account.take(kept.bytes() + columns.bytes() + MouthCut.finishBytes(cut.width));
            open(reader, columns, kept, s).finish(cut.way);
        }
        var uneven = new ArrayList<>(cuts.keySet());
        for (int look = 0; look < MouthCut.LOOKS && !uneven.isEmpty(); look++) {
            // The columns once more, packed for a reader. No cut lies in the cells of another.
            account.take(kept.bytes() + 2 * columns.bytes() + MouthCut.finishBytes(widest));
            var land = asRead(reader, columns);
            for (var next = uneven.iterator(); next.hasNext(); ) {
                in.control.check();
                int s = next.next();
                if (!open(reader, columns, kept, s).ease(runout(s), land, look)) next.remove();
            }
        }
        lengths = MouthTaper.survey(in, reader, columns, kept, pending, account);
    }

    private MouthCut open(FluvialReader reader, DeltaColumns.Builder columns, Q4PlacementGate.RillIndex kept, int stream) {
        var cut = cuts.get(stream);
        return cut.way != null ? MouthCut.ofRiver(in, reader, mouths, kept, columns, stream, mouths.ocean())
            : new MouthCut(in, reader, mouths, kept, columns, stream, cut.width, mouths.ocean());
    }

    /**
     * The rivers with the ends that the finished land gives them, as far as those are known before the floor stands: over the sea they
     * follow a floor that is deeper than their bed, and one with a cut goes on into it. Without that the floor would be graded round beds
     * that nobody will find there. The deposits wait, they lie on the floor.
     */
    FluvialReader ends(FluvialReader reader) {
        var runouts = new ArrayList<int[]>();
        for (int[] fan : fans) {
            if (Float.intBitsToFloat(fan[MouthFans.RUNOUT]) > 0) runouts.add(MouthFans.bare(fan));
        }
        floorTapers = new float[reader.v.streamCount];
        return reader.over(reader.v.withMouthFans(words(runouts)).withMouthTapers(floorTapers));
    }

    /** The land as it would be read with the columns and deposits so far. */
    FluvialReader asRead(FluvialReader reader, DeltaColumns.Builder columns) {
        // Packing drops empty cells. The builder goes on with its own.
        var copy = new DeltaColumns.Builder();
        copy.lay(columns);
        return reader.over(reader.v.withDeltas(copy.build(reader.v.table != null)).withMouthFans(words()));
    }

    private int[] words() { return words(fans); }

    private static int[] words(List<int[]> fans) {
        fans.sort(Comparator.<int[]>comparingInt(a -> a[0]).thenComparingInt(a -> a[1]));
        int[] words = new int[fans.size() * MouthFans.WORDS];
        for (int i = 0; i < fans.size(); i++) System.arraycopy(fans.get(i), 0, words, i * MouthFans.WORDS, MouthFans.WORDS);
        return words;
    }

    /** The deposit into which the last section of this river runs out, null without one. */
    private int[] runout(int stream) {
        for (int[] fan : fans) if (fan[MouthFans.STREAM] == stream && Float.intBitsToFloat(fan[MouthFans.RUNOUT]) > 0) return fan;
        return null;
    }

    /**
     * What a river lays down before its mouth.
     *
     * @param sand   blocks that it has brought. A delta has used them up, and a high or steep coast keeps none
     * @param runout width of the river's section that runs out into its own cut, 0 without one
     */
    void add(int stream, double width, double x, double z, double heading, double sand, double runout) {
        if (runout == 0 && MouthFans.size(width, sand) == 0) return;
        // The first submerged contour with room for a layer anchors the fan.
        double step = Math.clamp(.35 * width, 6, 14);
        double cap = Math.min(in.seaLevel, DeltaColumns.seaTop(in.seaLevel)) - 1.5;
        double best = Double.NEGATIVE_INFINITY;
        int ox = 0, oz = 0;
        double direction = heading;
        for (int k = -6; k <= 6; k++) {
            double angle = heading + k * StrictMath.PI / 12;
            double dx = StrictMath.cos(angle), dz = StrictMath.sin(angle);
            // Follow the tidal shallows into open water. Prefer the first contour
            // with room for a layer over jumping out to the continental slope.
            for (double r = step; r <= step + 32; r += 4) {
                int bx = (int) Math.round(x + r * dx), bz = (int) Math.round(z + r * dz);
                if (!ocean(bx, bz)) continue;
                double floor = MouthPlan.base(in, bx, bz);
                if (!(floor < in.seaLevel)) continue;
                double score = -.035 * k * k - .017 * r + Math.min(.50, cap - floor);
                for (int d = 8; d <= 32; d += 8) {
                    if (ocean(bx + d * dx, bz + d * dz)) score++;
                }
                if (score > best) {
                    best = score;
                    ox = bx;
                    oz = bz;
                    direction = angle;
                }
                if (floor <= cap - .50) break;
            }
        }
        if (Double.isFinite(best)) fans.add(MouthFans.record(stream, ox, oz, direction, width, in.network.seed, runout, sand));
    }

    private boolean ocean(double x, double z) {
        int i = (int) Math.round((x - in.originX) / in.spacing), j = (int) Math.round((z - in.originZ) / in.spacing);
        return i >= 0 && j >= 0 && i < in.width && j < in.height && mouths.ocean().get(j * in.width + i);
    }

    StoredForm publish(StoredForm form) {
        // With neither a deposit nor delta columns, the floor's zero tapers distinguish a surveyed
        // sea floor from an unsurveyed section. Keep them only when no other mark survives packing.
        float[] tapers = lengths;
        if (fans.isEmpty() && tapers == null) {
            if (form.vectors.deltas != null || floorTapers == null) return form;
            tapers = floorTapers;
        }
        var vectors = form.vectors.withMouthFans(words());
        if (tapers != null) vectors = vectors.withMouthTapers(tapers);
        return new StoredForm(form.header, form.tiles, vectors, form.captures, form.adaptiveFacts());
    }
}
