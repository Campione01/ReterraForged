package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/**
 * Lends one solve the sampled driver columns of its input as its own rock, rain and opening cover columns. The sampled values
 * wait in packed form, and {@link #close()} puts every bit back after a failure as well as after a result. Only the solve's
 * coordinator uses it, and only while none of its workers runs.
 */
final class DriverLoan implements AutoCloseable {
    private final HydrologyInput input;
    private final Rows rock, rain;
    private ErosionState borrower;
    private boolean closed;

    private DriverLoan(HydrologyInput input, Rows rock, Rows rain) {
        this.input = input;
        this.rock = rock;
        this.rain = rain;
    }

    /**
     * Null when the solve has to copy the columns: the caller does not lend them, a stage after the stored rock would read the
     * rain again, or the sampled values need more than one byte per node in packed form.
     */
    static DriverLoan open(HydrologyInput in) {
        var p = in.erosion;
        if (in.driverLending == null || in.driverControls == null || in.climateRunoff == null || in.adaptiveEpoch == null
            || !in.network.c4Hydraulics || !p.uplift() || !(p.hillslopeRhoMax > 0.0)
            || in.erodibility == in.rain || in.erodibility == in.baseElevation || in.rain == in.baseElevation) return null;
        if (!in.driverLending.compareAndSet(false, true)) {
            throw new IllegalStateException("Another solve still works in the sampled drivers of this input");
        }
        DriverLoan loan = null;
        try {
            int runs = in.rain.length / Rows.RUN_BYTES;
            var rock = Rows.of(in.erodibility, in.width, runs);
            var rain = rock == null ? null : Rows.of(in.rain, in.width, runs);
            if (rain != null) loan = new DriverLoan(in, rock, rain);
            return loan;
        } finally {
            if (loan == null) in.driverLending.set(false);
        }
    }

    /**
     * Heap bytes that a solve on such a lattice needs for its drivers beside the input: the packed values of a loan, or three columns of
     * its own where a loan would have too many runs.
     *
     * @param controls distance in blocks of the values that rock and rain are sampled from, each over a square of its own
     */
    static long expectedBytes(int width, int height, int spacing, int controls, HeapRegions regions) {
        long nodes = (long) width * height;
        long runs = (Math.ceilDiv((long) width * spacing, controls) + 1) * (Math.ceilDiv((long) height * spacing, controls) + 1);
        return runs > nodes / Rows.RUN_BYTES ? 3 * regions.bytes(Float.BYTES * nodes) : 2 * (Rows.RUN_BYTES * runs + (long) Integer.BYTES * height);
    }

    /** Heap bytes of the packed values. */
    long heldBytes() { return rock.heldBytes() + rain.heldBytes(); }

    float[] rock() { return input.erodibility; }

    float[] rain() { return input.rain; }

    /** Names the state that holds the lent columns. Closing takes them away from it. */
    void borrower(ErosionState state) {
        if (state.kRock != input.erodibility || state.rain != input.rain) throw new IllegalArgumentException("The state has its own drivers");
        borrower = state;
    }

    /** Turns the rain into the opening cover, zero at every node. The stored rock was the last to read it. */
    void rainToOpeningCover() {
        Arrays.fill(input.rain, 0f);
        borrower.rain = null;
        borrower.openingNativeCover = input.rain;
        borrower.openingCoverLent = true;
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        if (borrower != null) {
            borrower.kRock = null;
            borrower.rain = null;
            borrower.openingNativeCover = null;
            borrower.epochDrivers = null;
        }
        rock.restore(input.erodibility);
        rain.restore(input.rain);
        input.driverLending.set(false);
    }

    /** A row-major column in which a row that repeats the one above it costs one int. Every other row is a list of runs. */
    static final class Rows {
        static final int RUN_BYTES = 2 * Integer.BYTES;
        private static final int FIRST_RUNS = 1024;
        private final int width;
        private final int[] first;
        /** Of each run the column after its last node, then its raw bits. */
        private int[] runs;
        private int used;

        private Rows(int width, int height) {
            this.width = width;
            first = new int[height];
            runs = new int[2 * FIRST_RUNS];
        }

        /** Null when the column has more than {@code limit} runs. */
        static Rows of(float[] values, int width, int limit) {
            var rows = new Rows(width, values.length / width);
            for (int row = 0, at = 0; row < rows.first.length; row++, at += width) {
                if (row > 0 && repeats(values, at, width)) {
                    rows.first[row] = rows.first[row - 1];
                } else {
                    rows.first[row] = rows.used;
                    if (!rows.append(values, at, limit)) return null;
                }
            }
            rows.runs = Arrays.copyOf(rows.runs, 2 * rows.used);
            return rows;
        }

        private static boolean repeats(float[] values, int at, int width) {
            for (int i = at; i < at + width; i++) {
                if (Float.floatToRawIntBits(values[i]) != Float.floatToRawIntBits(values[i - width])) return false;
            }
            return true;
        }

        private boolean append(float[] values, int at, int limit) {
            for (int column = 0; column < width; used++) {
                if (used == limit) return false;
                int bits = Float.floatToRawIntBits(values[at + column++]);
                while (column < width && Float.floatToRawIntBits(values[at + column]) == bits) column++;
                if (2 * used == runs.length) runs = Arrays.copyOf(runs, 2 * runs.length);
                runs[2 * used] = column;
                runs[2 * used + 1] = bits;
            }
            return true;
        }

        long heldBytes() { return SolverColumns.bytes(first) + SolverColumns.bytes(runs); }

        void restore(float[] values) {
            for (int row = 0, at = 0; row < first.length; row++, at += width) {
                int column = 0;
                for (int run = 2 * first[row]; column < width; run += 2) {
                    float value = Float.intBitsToFloat(runs[run + 1]);
                    for (int end = runs[run]; column < end; column++) values[at + column] = value;
                }
            }
        }
    }
}
