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
        if (r.rp.riffleFronts && r.v.table != null) return new WithFronts(r, key, runs, starts, levels, correction, first, last);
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

    private static final class WithFronts extends WithPoolLips {
        private final byte[] fronts;

        WithFronts(FluvialReader r, double[] key, BendRuns runs, int[] starts, double[] levels,
                   double[] correction, double[] first, double[] last) {
            super(r, key, runs, starts, levels, correction, first, last);
            fronts = RiffleFront.build(r.v, r.arcAt);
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
        private final byte[] extremes;

        WithBanks(FluvialReader r, double[] key, BendRuns runs, int[] starts, double[] levels,
                  double[] correction, double[] first, double[] last) {
            super(r, key, runs, starts, levels, correction, first, last);
            extremes = RiverSection.bankExtremes(r.v, r.arcAt, r.rp.shortRims);
        }

        @Override byte[] bankExtremes() { return extremes; }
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
