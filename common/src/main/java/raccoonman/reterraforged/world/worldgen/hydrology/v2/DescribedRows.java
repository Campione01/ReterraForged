package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * The rows of a material segment that keep their placement, described by the workers in whole groups. Every accepted row becomes one
 * row of the output. So the coordinator reserves the places of some groups in their order, dresses the placed rows between them, and
 * the workers bring in the bytes. The groups lie in pages of the segment's own cache, which keeps the others for neighbours of placed rows.
 */
final class DescribedRows {
    private static final int CONTACT_PAGES = 4;
    /** Groups of one read. The channel takes one read after the other, so few large ones are faster. */
    private static final int READ_GROUPS = 2;

    private final BlockFacts facts;
    private final SegmentRows rows;
    private final BlockFacts.Segment source;
    private final SegmentRows.Page[] pages;
    private final DressedRows.Writer output;
    private final SolveControl control;
    /** The groups in the pages. */
    private int first, count;

    /** Null when the coordinator has to describe the rows one by one. */
    static DescribedRows of(BlockFacts facts, DressedRows.Writer output, SolveControl control) {
        var rows = facts.segmentRows();
        if (rows == null || rows.workers == null || rows.workers.threads() <= 1 || rows.groups() <= CONTACT_PAGES + 1) return null;
        var shared = rows.shared();
        return shared == null ? null : new DescribedRows(facts, rows, shared, output, control);
    }

    private DescribedRows(BlockFacts facts, SegmentRows rows, BlockFacts.Segment source, DressedRows.Writer output, SolveControl control) {
        this.facts = facts;
        this.rows = rows;
        this.source = source;
        this.output = output;
        this.control = control;
        pages = rows.lend(CONTACT_PAGES);
    }

    /**
     * Adds the rows from this one up to the next that overrides its placement, and returns that one or the row count. Asks the control
     * once before the first row of every group.
     */
    int append(int row) {
        while (row < rows.size()) {
            int group = row >>> BlockFacts.GROUP_SHIFT, at = row & (BlockFacts.GROUP_ROWS - 1);
            if (group == first + count) turn(group, Math.min(pages.length, rows.groups() - group));
            if (at == 0) control.check();
            var page = pages[group - first];
            if (page.group != group) {
                if (rows.overridesPlacement(row)) return row;
                output.description(facts, row++);
                continue;
            }
            int end = rows.rows(group), to = at;
            while (to < end && page.starts[to] >= 0) to++;
            if (to > at) output.reserve(page, at, to, end);
            row += to - at;
            if (to < end) return row;
        }
        return row;
    }

    /** Brings in the bytes of the rows added since the last turn. Needed once more behind the last row. */
    void place() { turn(first + count, 0); }

    /** Every task empties its pages before it takes the next groups. */
    private void turn(int next, int size) {
        int tasks = Math.ceilDiv(Math.max(count, size), READ_GROUPS);
        if (tasks == 0) return;
        rows.workers.forLanes(tasks, tasks, (lane, task) -> {
            int from = task * READ_GROUPS;
            for (int i = from; i < Math.min(count, from + READ_GROUPS); i++) {
                int group = first + i;
                if (pages[i].group == group) output.place(pages[i], group << BlockFacts.GROUP_SHIFT, rows.rows(group));
            }
            if (from < size) describe(next, from, Math.min(size, from + READ_GROUPS));
        });
        rows.loaded(next, size);
        first = next;
        count = size;
    }

    /** Reads neighbouring groups behind the room that the first of them needs in the page it shares with them. */
    private void describe(int group, int from, int to) {
        long start = rows.position(group + from);
        var read = pages[from].body.duplicate().clear();
        long at = read.capacity() - (rows.position(group + to) - start);
        if (at < SegmentRows.Page.describeRoom(rows.rows(group + from))) {
            if (to - from == 1) {
                // The walk finds no described group here and takes its rows one by one.
                pages[from].group = -1;
                return;
            }
            for (int i = from; i < to; i++) describe(group, i, i + 1);
            return;
        }
        source.read(start, read.position((int) at));
        read.clear();
        for (int i = from; i < to; i++) {
            pages[i].describe(group + i, read, (int) (at + rows.position(group + i) - start), rows.rows(group + i));
        }
    }
}
