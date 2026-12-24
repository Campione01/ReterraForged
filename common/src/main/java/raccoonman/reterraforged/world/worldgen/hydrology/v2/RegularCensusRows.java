package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.concurrent.ConcurrentLinkedQueue;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

/**
 * Native column counts of every regular control in one pass over the row runs of an immutable census. Bands of control rows
 * write disjoint cells, so any number of workers gives the counts of a cell-by-cell query.
 */
final class RegularCensusRows {
    private static final int BAND_ROWS = RegularCensus.BAND_ROWS;
    private static final int LAND = RegularCensus.LAND, WATER = RegularCensus.WATER, OTHER = RegularCensus.OTHER;
    private static final int GUARD = 3, COAST = 4, TOTALS = 5;

    private final RegularGrid grid;
    private final AdaptiveSamplingRows source;
    private final long[] totals = new long[TOTALS];
    // At most one per worker, see RegularCensus.buildBytes.
    private final ConcurrentLinkedQueue<RegularCensus.Tally> spare = new ConcurrentLinkedQueue<>();
    private int active;

    private RegularCensusRows(RegularGrid grid, AdaptiveSamplingRows source) {
        this.grid = grid;
        this.source = source;
    }

    /** Coordinator only. {@code rows} may be null, then the caller's thread does all the work. */
    static RegularCensusRows count(RegularGrid grid, AdaptiveSamplingRows source, RowParallel rows) {
        var result = new RegularCensusRows(grid, source);
        var bands = new Band[Math.ceilDiv(grid.height, BAND_ROWS)];
        if (rows == null) {
            for (int b = 0; b < bands.length; b++) {
                grid.control.check();
                (bands[b] = result.new Band(b)).count();
            }
        } else {
            rows.forTasks(bands.length, b -> (bands[b] = result.new Band(b)).count());
        }
        for (var band : bands) {
            // The first invalid control in row order, whichever worker found one first.
            if (band.invalid >= 0) throw grid.invalidSupport(band.invalid);
            for (int k = 0; k < TOTALS; k++) result.totals[k] += band.sums[k];
            result.active += band.active;
        }
        return result;
    }

    Coverage coverage() { return new Coverage(totals[LAND], totals[WATER], totals[OTHER], totals[GUARD]); }

    /** Land columns under controls that are not solved. */
    long coastalColumns() { return totals[COAST]; }

    int active() { return active; }

    private final class Band implements AdaptiveSamplingRows.RunVisitor {
        final long[] sums = new long[TOTALS];
        final int band, first, end;
        int active, invalid = -1;
        private final Bounds box;
        private int nextX, nextZ;
        private RegularCensus.Tally tally;

        Band(int band) {
            this.band = band;
            first = band * BAND_ROWS;
            end = Math.min(grid.height, first + BAND_ROWS);
            var frame = grid.domain.bounds();
            box = new Bounds(frame.x0(), grid.z(first), frame.x1(), end == grid.height ? frame.z1() : grid.z(end));
            nextX = box.x0();
            nextZ = box.z0();
        }

        void count() {
            grid.poll.check();
            tally = spare.poll();
            if (tally == null) tally = grid.census.tally();
            source.samplingRuns(box, this);
            if (nextZ != box.z1() || nextX != box.x0()) throw incomplete();
            tally.sum(grid.width);
            for (int row = first; row < end && invalid < 0; row++) {
                grid.poll.check();
                for (int col = 0; col < grid.width; col++) {
                    int p = row * grid.width + col, i = grid.controlAt(p);
                    long land = tally.get(p - first * grid.width, LAND);
                    if (grid.st.active(i)) {
                        active++;
                        if (land != 0) continue;
                        invalid = p;
                        break;
                    }
                    sums[COAST] += land;
                    if (grid.st.terminal(i) != Terminal.NONE && grid.touchesLand(col, row)) grid.pins.set(p);
                }
            }
            grid.census.put(band, tally);
            tally.clear();
            spare.add(tally);
            tally = null;
        }

        // The runs of a row are contiguous, hence each control gets exactly its own area.
        @Override public void accept(int z, int x0, int x1, Kind kind) {
            if (z != nextZ || x0 != nextX || x1 <= x0 || x1 > box.x1() || z >= box.z1() || kind == null) throw incomplete();
            nextX = x1;
            if (x1 == box.x1()) {
                nextX = box.x0();
                nextZ++;
                if (((nextZ - box.z0()) & 63) == 0) grid.poll.check();
            }
            switch (kind) {
                case OWNED -> add(LAND, z, x0, x1);
                case SEA -> add(WATER, z, x0, x1);
                case FOREIGN -> add(OTHER, z, x0, x1);
                case GUARD -> sums[GUARD] += x1 - x0;
            }
        }

        // Only the first and the last support of a run can hold a part of it. The tally takes the changes from support to support.
        private void add(int column, int z, int x0, int x1) {
            sums[column] += x1 - x0;
            int row = ((int) (((long) z - grid.oz) / grid.s) - first) * grid.width;
            int a = (int) (((long) x0 - grid.ox) / grid.s), b = (int) ((x1 - 1L - grid.ox) / grid.s);
            int columns = (a == b ? x1 : grid.x(a + 1)) - x0;
            tally.add(row + a, column, columns);
            if (b > a + 1) {
                tally.add(row + a + 1, column, grid.s - columns);
                columns = grid.s;
            }
            if (b > a) {
                int last = x1 - grid.x(b);
                tally.add(row + b, column, last - columns);
                columns = last;
            }
            if (b + 1 < grid.width) tally.add(row + b + 1, column, -columns);
        }

        private Refusal incomplete() {
            return new Refusal(Reason.UNCERTIFIED_COVERAGE, "incomplete regular census runs at " + box);
        }
    }
}
