package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.GROUP_ROWS;

/**
 * The finished rows of one composition as groups that workers encode on their own. The coordinator walks only the edits: between
 * two of them every row is a section of the same length, so the start of each group follows without reading a row.
 */
final class CompositionRows implements BlockFacts.GroupedRows {
    private static final String PART = "block-columns";
    private final BlockCompositionAssembly.Rows rows;
    private final long[] positions;
    private final int[] bases, edits;

    private CompositionRows(BlockCompositionAssembly.Rows rows, int groups) {
        this.rows = rows;
        positions = new long[groups + 1];
        bases = new int[groups];
        edits = new int[groups];
    }

    /** Coordinator. The table of these rows, in the segment of the lease where it has one. */
    static BlockFacts pack(BlockCompositionAssembly.Rows rows, Lease lease) {
        if (rows.size == 0 || !rows.active.sectioned() || !(lease instanceof BlockFacts.MaterialLease owner)
                || owner.materialWorkers() == null) return BlockFacts.fromOrdered(rows, rows.size, lease);
        int groups = Math.ceilDiv(rows.size, GROUP_ROWS);
        long bytes = 32 + Lease.array(8L * (groups + 1)) + 2 * Lease.array(4L * groups);
        boolean narrow;
        lease.reserveRequired(PART, bytes);
        var plan = new CompositionRows(rows, groups);
        lease.allocated(PART, bytes);
        try {
            narrow = plan.measure();
            if (narrow) {
                var segment = owner.materialSegment(plan.positions[groups]);
                if (segment != null) return BlockFacts.fromGroups(plan, segment, owner);
            }
        } finally {
            lease.retire(PART, bytes);
        }
        // The lease has answered for these rows. A wide row was never offered to it.
        return narrow ? BlockFacts.resident(rows, rows.size, lease) : BlockFacts.fromOrdered(rows, rows.size, lease);
    }

    /** The start of every group. False when an edit is wider than a segment takes. */
    private boolean measure() {
        var active = rows.active;
        var changes = rows.changes;
        int row = 0, base = 0, group = 0;
        long at = 0;
        for (int edit = changes.first(); ; edit = changes.next(edit)) {
            int until = edit < 0 ? active.size() : active.from(base, changes.key(edit));
            for (; group < bases.length && (long) group * GROUP_ROWS <= (long) row + until - base; group++) {
                int skip = group * GROUP_ROWS - row;
                bases[group] = base + skip;
                edits[group] = edit;
                positions[group] = at + (long) skip * BlockFacts.SECTION_ROW;
            }
            row += until - base;
            at += (long) (until - base) * BlockFacts.SECTION_ROW;
            base = until;
            if (edit < 0) break;
            long length = rows.log.length(changes.value(edit));
            if (length > BlockFacts.MAX_INPUT) return false;
            at += length;
            row++;
            if (base < active.size() && active.key(base) == changes.key(edit)) base++;
        }
        if (row != rows.size) throw new IllegalArgumentException("missing exact block columns");
        positions[bases.length] = at;
        return true;
    }

    @Override public int size() { return rows.size; }
    @Override public long[] positions() { return positions; }

    @Override public long encode(int group, BlockFacts.Packer output) {
        var from = rows.from(bases[group], edits[group]);
        long previous = 0;
        for (int i = 0, count = Math.min(GROUP_ROWS, rows.size - group * GROUP_ROWS); i < count; i++) {
            var row = from.next();
            long key = BlockWindow.key(row.x(), row.z());
            if (i > 0 && key <= previous) throw new IllegalArgumentException("duplicate or unordered exact block columns");
            output.add(row);
            previous = key;
        }
        return previous;
    }
}
