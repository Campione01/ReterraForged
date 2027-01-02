package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.concurrent.CancellationException;

/**
 * Tries the lows of some panels, the next one of a panel and those after it side by side, as if all before them would
 * stall. The panel counts the rows in their order, so its outcome does not depend on the lanes. When it accepts a row,
 * the later ones have been tried in vain, because the ground is a new one.
 */
final class ReliefRows {
    // Rows that a panel may be ahead of the next one it can count, each with its events.
    private static final int AHEAD = 64;
    // Most first rows are accepted after this many trials. Until then the others would mostly be in vain.
    private static final int ALONE = 2;

    private static final class Queue {
        final ReliefPanel panel;
        // The trials of the rows that have stalled, or a negative number, with their events.
        final int[] trials;
        final int[][] events;
        int next, running;
        boolean doubt;
        // A row that has helped. It waits for those before it.
        ReliefRow accepted;
        // Rows from this one on are in vain.
        volatile int end;

        Queue(ReliefPanel panel) {
            this.panel = panel;
            trials = new int[panel.crests.length];
            events = new int[trials.length][];
            begin();
        }

        // The panel has a new ground.
        void begin() {
            Arrays.fill(trials, 0, panel.lows(), -1);
            Arrays.fill(events, null);
            next = panel.next();
            doubt = false;
            accepted = null;
            end = Integer.MAX_VALUE;
        }
    }

    /** What waits of a panel with so many lows. */
    static long bytes(long lows) { return 12 * lows + AHEAD * ReliefRow.EVENT_BYTES; }

    private final ReliefCrew crew;
    private final ValleySection section;
    private final int edge, h, parts;
    private final Queue[] queues;
    // By lane: a row that a turn has left open.
    private final ReliefRow[] rows;
    private final Queue[] homes;
    private final ReliefRow[] spare;
    private int spares, room, left;
    private boolean cramped;

    /** Parts of a panel that suffice for all rows seen so far. A row has touched up to 208, on the widest panels 402. */
    static int parts(int radius) { return Math.max(128, 2 * radius / 3); }

    /**
     * Gives every panel its outcome. Belongs to the coordinator.
     *
     * @param panels with their lows selected. Those that have an outcome are left alone
     * @param parts  a row can hold at first. One that needs more begins again when there is room for them
     * @param held   bytes the caller has claimed for the rows
     * @param spare  bytes the rows may borrow besides. A single row is allowed more, up to what its whole panel needs
     */
    static void solve(ReliefPanel[] panels, int count, ValleySection section, int spacing, int parts, ReliefCrew crew,
                      long held, long spare) {
        solve(panels, count, section, spacing, parts, crew, held, spare, null);
    }

    /** The same panels open on a new group of anchors. Only the unused portion of the row grant survives a group. */
    static ReliefRow[] solve(ReliefPanel[] panels, int count, ValleySection section, int spacing, int parts, ReliefCrew crew,
                             long held, long spare, ReliefRow[] previous) {
        int initial = parts;
        long flood = 8L * panels[0].edge * panels[0].edge;
        for (boolean done = false; !done; parts *= 2) {
            long each = ReliefRow.bytes(panels[0].edge, parts, spacing);
            int rows = (int) Math.clamp((held + Math.max(0, spare)) / each, 1, crew.lanes);
            long more = Math.max(0, rows * each - held);
            int keep = (int) Math.min(panels.length, Math.max(0, held - rows * each) / flood);
            for (int i = keep; i < panels.length; i++) panels[i].lendFlood();
            crew.borrow(more);
            var group = new ReliefRows(panels, count, rows, parts, section, spacing, crew);
            if (previous != null) {
                group.spares = previous.length;
                System.arraycopy(previous, 0, group.spare, 0, group.spares);
                previous = null;
            }
            done = group.run();
            crew.giveBack(more);
            if (done && parts == initial) {
                // The next label pass needs both integer planes of every panel again.
                int reuse = (int) Math.min(group.spares, Math.max(0, held - panels.length * flood) / each);
                return reuse == 0 ? null : Arrays.copyOf(group.spare, reuse);
            }
            if (!done && ReliefRow.bytes(panels[0].edge, 2 * parts, spacing) == each) {
                throw new IllegalStateException("A relief row does not fit into the room of its whole panel");
            }
        }
        return null;
    }

    private ReliefRows(ReliefPanel[] panels, int count, int rows, int parts, ValleySection section, int spacing,
                       ReliefCrew crew) {
        this.crew = crew;
        this.section = section;
        this.parts = parts;
        h = spacing;
        edge = panels[0].edge;
        room = rows;
        spare = new ReliefRow[rows];
        this.rows = new ReliefRow[crew.lanes];
        homes = new Queue[crew.lanes];
        queues = new Queue[count];
        for (int i = 0; i < count; i++) {
            if (panels[i].outcome() != null) continue;
            queues[left++] = new Queue(panels[i]);
        }
    }

    // False when some lows are left and need rows with more parts.
    private boolean run() {
        // A lane that waits in vain ends its unit and takes another one later.
        if (left > 0) crew.run(crew.lanes, 16 * crew.lanes, (lane, unit) -> turn(lane));
        if (left > 0 && !cramped) throw new IllegalStateException(left + " relief panels without a row");
        return left == 0;
    }

    private boolean turn(int lane) {
        while (rows[lane] != null || begin(lane)) {
            var queue = homes[lane];
            var row = rows[lane];
            boolean ended = false, full = false;
            try {
                while (!ended && row.index < queue.end) {
                    ended = row.advance();
                    if (row.trials == ALONE) doubt(queue);
                    if (!ended && crew.late(lane)) return false;
                }
            } catch (ReliefBasin.Outside beyond) {
                synchronized (this) {
                    queue.panel.outside = true;
                }
            } catch (ReliefPatch.Full overflow) {
                full = true;
            }
            rows[lane] = null;
            end(queue, row, full);
        }
        return true;
    }

    // Takes up the next low. Without one it waits for the other lanes, but not longer than a turn may take.
    private boolean begin(int lane) {
        ReliefRow row;
        Queue queue;
        int low;
        synchronized (this) {
            while ((queue = pick()) == null) {
                if (left == 0 || cramped || crew.late(lane)) return false;
                if (crew.lanes == 1) throw new IllegalStateException("No relief row for the only lane");
                try {
                    wait(5);
                } catch (InterruptedException stop) {
                    Thread.currentThread().interrupt();
                    throw new CancellationException("relief rows interrupted");
                }
                crew.control.check();
            }
            low = queue.next++;
            queue.running++;
            row = spares > 0 ? spare[--spares] : null;
            room--;
        }
        if (row == null) row = new ReliefRow(edge, parts, section, h, crew.control);
        row.open(queue.panel, low);
        homes[lane] = queue;
        rows[lane] = row;
        return true;
    }

    // The panel with the fewest open rows among those that have another one to begin.
    private Queue pick() {
        Queue best = null;
        if (room == 0 || cramped) return null;
        for (int i = 0; i < left; i++) {
            var queue = queues[i];
            int ahead = queue.next - queue.panel.next();
            if (queue.next >= Math.min(queue.end, queue.panel.lows()) || ahead > (queue.doubt ? AHEAD : 0)) continue;
            if (best == null || queue.running < best.running) best = queue;
        }
        return best;
    }

    private synchronized void doubt(Queue queue) {
        if (queue.doubt) return;
        queue.doubt = true;
        notifyAll();
    }

    private synchronized void end(Queue queue, ReliefRow row, boolean full) {
        queue.running--;
        boolean counts = row.index < queue.end;
        if (counts && !full && row.accepted) {
            if (queue.accepted != null) release(queue.accepted);
            queue.accepted = row;
            queue.end = row.index;
        } else {
            if (counts && full) cramped = true;
            else if (counts) {
                queue.trials[row.index] = row.trials;
                queue.events[row.index] = row.events();
                queue.doubt = true;
            }
            release(row);
        }
        count(queue);
        notifyAll();
    }

    private void release(ReliefRow row) {
        spare[spares++] = row;
        room++;
    }

    // In their order, as far as the rows have ended.
    private void count(Queue queue) {
        var panel = queue.panel;
        // A row in vain may end after its panel.
        if (panel.outcome() != null) return;
        while (!panel.outside && panel.goesOn()) {
            int next = panel.next();
            if (next == queue.end) {
                // The others still read what the panel is about to change.
                if (queue.running > 0) return;
                panel.accept(queue.accepted);
                release(queue.accepted);
                queue.begin();
            } else if (queue.trials[next] < 0) return;
            else {
                panel.stall(queue.trials[next], queue.events[next]);
                queue.events[next] = null;
            }
        }
        if (queue.accepted != null) release(queue.accepted);
        queue.accepted = null;
        queue.end = 0;
        panel.finish();
        int at = 0;
        while (queues[at] != queue) at++;
        queues[at] = queues[--left];
        queues[left] = null;
    }
}
