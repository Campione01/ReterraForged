package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Objects;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Column;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_KEY;

/** Extra LIGHT placements in a geometry-only merge. The publication hash still sees complete logical columns. */
final class PlacementRows extends BlockFacts.LogicalRows {
    private static final int WIDTH = Long.BYTES * 2 + 1;
    private final ByteBuffer[] pages;

    private PlacementRows(int count, long bytes) {
        super(count, (long) count * COLUMN_BYTES, bytes);
        pages = new ByteBuffer[Math.ceilDiv(count, PAGE_ROWS)];
        for (int p = 0; p < pages.length; p++) pages[p] = ByteBuffer.allocate(WIDTH * Math.min(PAGE_ROWS, count - (p << ROW_SHIFT)));
    }

    static PlacementRows open(int count, Lease lease) {
        int full = count >>> ROW_SHIFT, tail = count & ROW_MASK;
        int groups = Math.ceilDiv(count, PAGE_ROWS);
        long bytes = COLUMN_FIXED + references(groups) + groups * PAGE_VIEW + full * Lease.array(WIDTH * PAGE_ROWS)
            + (tail == 0 ? 0 : Lease.array(WIDTH * tail));
        lease.reserveRequired("block-material", bytes);
        try {
            var rows = new PlacementRows(count, bytes);
            lease.allocated("block-material", bytes);
            return rows;
        } catch (RuntimeException | Error error) {
            lease.releaseReserved("block-material", bytes);
            throw error;
        }
    }

    void put(int row, Column c) {
        ByteBuffer page = pages[row >>> ROW_SHIFT];
        int at = (row & ROW_MASK) * WIDTH;
        page.putLong(at, c.key());
        page.putLong(at + 8, RowShapes.pair(c.solidTopY(), c.waterTopY()));
        page.put(at + 16, (byte) c.wet().code);
    }

    @Override long boundary(int row) { return (long) row * COLUMN_BYTES; }
    @Override boolean addressable() { return true; }
    @Override public boolean overridesPlacement(int index) { return true; }

    @Override long key(int row) {
        return pages[row >>> ROW_SHIFT].getLong((row & ROW_MASK) * WIDTH);
    }

    @Override public Column get(int row) {
        ByteBuffer page = pages[Objects.checkIndex(row, size()) >>> ROW_SHIFT];
        int at = (row & ROW_MASK) * WIDTH;
        long key = key(row), levels = page.getLong(at + 8);
        return new Column(BlockWindow.x(key), BlockWindow.z(key), (int) (levels >>> 32), (int) levels,
            wet(page.get(at + 16)), Round6Contracts.Material.BASE, 0, NO_KEY, false, NO_KEY, null, List.of());
    }

    @Override Column find(int x, int z) {
        int at = row(BlockWindow.key(x, z));
        return at < 0 ? null : get(at);
    }

    boolean sameFields(int row, Column c) {
        ByteBuffer page = pages[row >>> ROW_SHIFT];
        int at = (row & ROW_MASK) * WIDTH;
        return page.getLong(at + 8) == RowShapes.pair(c.solidTopY(), c.waterTopY()) && page.get(at + 16) == c.wet().code
            && c.geometrySource() == NO_KEY && c.material() == Round6Contracts.Material.BASE && c.section() == null
            && c.overridesPlacement() && !c.bareBedrock() && c.faces().isEmpty() && c.layers().isEmpty();
    }

    @Override void emit(RowStream out, int from, int to) throws IOException {
        for (int i = from; i < to; i++) {
            out.next(COLUMN_BYTES).put(pages[i >>> ROW_SHIFT].array(), (i & ROW_MASK) * WIDTH, WIDTH)
                .put((byte) Round6Contracts.Material.BASE.code).putInt(0).putLong(NO_KEY).putLong(NO_KEY).put((byte) 0).putLong(0);
        }
    }
}
