package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader.BendRuns;

/** Shared reader columns. No reader or tile source stays reachable through the cache. */
class ReaderDerived {
    static final long OBJECT_BYTES = 144;
    final double[] parameters;
    final BendRuns runs;
    final int[] streamAt, sampleStart;
    final double[] sampleStep, levelSum, levelCorrection, sideLow, ringBand;
    final boolean[] gorgeCells, dryAt;
    final byte[] kindAt;
    final double[] bendAt, sectionStart, sectionEnd;

    static ReaderDerived of(FluvialReader r, double[] key, BendRuns runs, int[] starts, double[] levels,
                            double[] correction, double[] first, double[] last) {
        if (r.rp.riffleFronts && r.v.table != null) {
            return r.rp.softWaters ? new WithFolds(r, key, runs, starts, levels, correction, first, last)
                : new WithFronts(r, key, runs, starts, levels, correction, first, last);
        }
        if (r.rp.poolLips && r.v.table != null) return new WithPoolLips(r, key, runs, starts, levels, correction, first, last);
        if (r.rp.lakeEnds && r.v.table != null) return new WithLakes(r, key, runs, starts, levels, correction, first, last);
        return r.v.table == null ? new ReaderDerived(r, key, runs, starts, levels, correction, first, last)
            : new WithBanks(r, key, runs, starts, levels, correction, first, last);
    }

    private ReaderDerived(FluvialReader r, double[] key, BendRuns runs, int[] starts, double[] levels,
                          double[] correction, double[] first, double[] last) {
        parameters = key;
        this.runs = runs;
        streamAt = r.streamAt;
        sampleStart = starts;
        sampleStep = r.sampleStep;
        levelSum = levels;
        levelCorrection = correction;
        sideLow = r.sideLow;
        ringBand = r.ringBand;
        gorgeCells = r.gorgeCells;
        kindAt = r.kindAt;
        dryAt = r.dryAt;
        bendAt = r.bendAt;
        sectionStart = first;
        sectionEnd = last;
    }

    BendRuns runs() { return runs; }
    double[] levelSum() { return levelSum; }
    double[] levelCorrection() { return levelCorrection; }
    byte[] bankExtremes() { return null; }
    byte[] poolLips() { return null; }

    int[] lakeEnds() { return null; }

    byte[] fronts() { return null; }

    byte[] folds() { return null; }
    int[] joinEnds() { return null; }
    /** Per row of the table where a river has a bed of its own, see {@link BedReach}. Null without soft waters or a table. */
    byte[] bedReach() { return null; }
    BrookJogs jogs() { return null; }
    long[] outletContacts() { return null; }

    static void markStream(FluvialReader r, int s, byte[] fronts, byte[] folds) {
        StepFront.build(r, s, fronts);
        if (r.rp.lakeEnds) OutletRapid.keepProjection(r, s, fronts);
        BedTurn.mark(r.v, r.arcAt, s, fronts, folds);
        RapidRocks.mark(r, s, fronts);
    }

    private static final class WithFolds extends WithFronts {
        private final byte[] folds;
        private final long[] contacts;

        WithFolds(FluvialReader r, double[] key, BendRuns runs, int[] starts, double[] levels,
                  double[] correction, double[] first, double[] last) {
            super(r, key, runs, starts, levels, correction, first, last);
            folds = new byte[r.v.x.length];
            for (int s = 0; s < r.v.streamCount; s++) {
                // The fold strength needs geometry alone. Its pins must follow the final steps.
                if (r.pending != null && r.pending[s] != null) BedTurn.mark(r.v, r.arcAt, s, null, folds);
                else markStream(r, s, fronts(), folds);
            }
            contacts = OutletRapid.contacts(r, fronts());
        }

        @Override byte[] folds() { return folds; }
        @Override long[] outletContacts() { return contacts; }
        @Override long bytes() {
            return super.bytes() + BedTurn.foldBytes(folds.length)
                + (contacts == null ? 8L : OutletRapid.contactBytes(folds.length));
        }
    }

    private static class WithFronts extends WithPoolLips {
        private final byte[] fronts;

        WithFronts(FluvialReader r, double[] key, BendRuns runs, int[] starts, double[] levels,
                   double[] correction, double[] first, double[] last) {
            super(r, key, runs, starts, levels, correction, first, last);
            fronts = RiffleFront.build(r);
        }

        @Override byte[] fronts() { return fronts; }
        @Override long bytes() { return super.bytes() + RiffleFront.bytes(fronts.length); }
    }

    private static class WithPoolLips extends WithLakes {
        private final byte[] lips;

        WithPoolLips(FluvialReader r, double[] key, BendRuns runs, int[] starts, double[] levels,
                     double[] correction, double[] first, double[] last) {
            super(r, key, runs, starts, levels, correction, first, last);
            lips = PoolLips.build(r.v, r.arcAt);
        }

        @Override byte[] poolLips() { return lips; }

        @Override long bytes() { return super.bytes() + 8L + PoolLips.bytes(lips.length); }
    }

    private static class WithLakes extends WithBanks {
        private final int[] ends;

        WithLakes(FluvialReader r, double[] key, BendRuns runs, int[] starts, double[] levels,
                  double[] correction, double[] first, double[] last) {
            super(r, key, runs, starts, levels, correction, first, last);
            ends = r.rp.lakeEnds ? LakeEnds.index(r.v) : null;
        }

        @Override int[] lakeEnds() { return ends; }

        @Override long bytes() { return super.bytes() + 8L + (ends == null ? 0L : ints(ends)); }
    }

    private static class WithBanks extends ReaderDerived {
        private final byte[] extremes, bedReach;
        private final int[] joinEnds;
        private final BrookJogs jogs;

        WithBanks(FluvialReader r, double[] key, BendRuns runs, int[] starts, double[] levels,
                  double[] correction, double[] first, double[] last) {
            super(r, key, runs, starts, levels, correction, first, last);
            extremes = RiverSection.bankExtremes(r.v, r.arcAt, r.rp.shortRims);
            joinEnds = r.rp.softWaters ? RiverJoin.ends(r.v) : null;
            bedReach = r.rp.softWaters ? BedReach.build(r, joinEnds) : null;
            jogs = r.rp.softWaters ? BrookJogs.of(r) : null;
        }

        @Override byte[] bankExtremes() { return extremes; }
        @Override int[] joinEnds() { return joinEnds; }
        @Override byte[] bedReach() { return bedReach; }
        @Override BrookJogs jogs() { return jogs; }

        @Override long bytes() {
            return super.bytes() + (bedReach == null ? 0 : softBytes(joinEnds.length / 2, bedReach.length, streamAt.length));
        }
    }

    /** What a river table with soft waters adds: the ends of its joins, the reach of its beds and the jogs of its brooks. */
    static long softBytes(int streams, int rows, int vertices) {
        return RiverJoin.bytes(streams) + BedReach.bytes(rows) + BrookJogs.bytes(rows, vertices);
    }

    static long bankBytes(boolean table, int vertices) {
        return table ? 8L + AdaptiveLeaves.arrayBytes(2L * vertices) : 0;
    }

    long bytes() {
        // arcAt aliases runs.arcAt, water belongs to the vectors.
        return OBJECT_BYTES + 96 + doubles(parameters) + doubles(runs.dropChange()) + doubles(levelCorrection)
            + doubles(runs.arcAt()) + ints(runs.runFrom()) + ints(runs.runsOfStream())
            + doubles(runs.runStart()) + doubles(runs.runEnd()) + doubles(runs.runLevel()) + doubles(runs.runDrop())
            + ints(streamAt) + ints(sampleStart) + doubles(sampleStep) + doubles(levelSum) + doubles(sideLow)
            + doubles(ringBand) + (gorgeCells == null ? 0 : AdaptiveLeaves.arrayBytes(gorgeCells.length))
            + (kindAt == null ? 0 : AdaptiveLeaves.arrayBytes(kindAt.length))
            + (dryAt == null ? 0 : AdaptiveLeaves.arrayBytes(dryAt.length)) + doubles(bendAt) + doubles(sectionStart) + doubles(sectionEnd)
            + bankBytes(bankExtremes() != null, streamAt.length);
    }

    private static long ints(int[] a) { return AdaptiveLeaves.arrayBytes(4L * a.length); }
    private static long doubles(double[] a) { return a == null ? 0 : AdaptiveLeaves.arrayBytes(8L * a.length); }
}
