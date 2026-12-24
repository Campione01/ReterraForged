package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/**
 * Sites in runs of neighbours. Neighbours share most of the columns that are sampled around them, so one lane takes a
 * whole run. The coordinator fills and cuts the list, then the lanes work on different runs.
 */
final class SiteRuns {
    interface Body {
        /** False when the site is not finished. The lane then goes on with it in its next turn. */
        boolean accept(int lane, int tag);
    }

    // Knots along the edge of a square, and sites of it that one lane takes.
    private static final int SQUARE = 16, RUN = 64;

    private final ReliefCrew crew;
    private final int width;
    private final long[] order;
    private final int[] starts, done;
    private int size;
    int count;

    static long bytes(int capacity) { return 1024 + 12L * capacity; }

    /** The width is the one of the lattice. */
    SiteRuns(ReliefCrew crew, int width, int capacity) {
        this.crew = crew;
        this.width = width;
        order = new long[capacity];
        starts = new int[capacity + 1];
        done = new int[crew.lanes];
    }

    void clear() { size = 0; }

    /** The tag is what a lane gets to see of the site. Sites of one square keep the order of their tags. */
    void add(int site, int tag) {
        order[size++] = (long) (site / width / SQUARE * (width / SQUARE + 1) + site % width / SQUARE) << 32 | tag;
    }

    void cut() {
        Arrays.sort(order, 0, size);
        count = 0;
        for (int i = 0, start = 0; i < size; i++) {
            if (i == 0 || i - start == RUN || order[i] >> 32 != order[i - 1] >> 32) starts[count++] = start = i;
        }
        starts[count] = size;
    }

    void run(int lanes, Body body) { crew.run(lanes, count, (lane, run) -> turn(lane, run, body)); }

    /** One turn on a run, for {@link ReliefCrew.Task}. It can end between two sites or with an unfinished one. */
    boolean turn(int lane, int run, Body body) {
        int from = starts[run], to = starts[run + 1];
        for (int k = from + done[lane]; k < to; k++) {
            if (k > from + done[lane]) {
                crew.control.check();
                if (crew.late(lane)) {
                    done[lane] = k - from;
                    return false;
                }
            }
            if (!body.accept(lane, (int) order[k])) {
                done[lane] = k - from;
                return false;
            }
        }
        done[lane] = 0;
        return true;
    }
}
