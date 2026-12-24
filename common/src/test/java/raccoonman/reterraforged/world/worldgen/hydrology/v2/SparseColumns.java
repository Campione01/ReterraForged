package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.stream.IntStream;

/** Sparse columns from and to plain ones, bit for bit. */
final class SparseColumns {
    private SparseColumns() {}

    static SparseColumn of(float common, float... values) {
        var column = new SparseColumn(values.length, common);
        for (int i = 0; i < values.length; i++) column.set(i, values[i]);
        return column;
    }

    static int[] plain(SparseIds ids) { return IntStream.range(0, ids.size()).map(ids::get).toArray(); }

    static float[] plain(SparseColumn column) {
        if (column == null) return null;
        var values = new float[column.size()];
        for (int i = 0; i < values.length; i++) values[i] = column.get(i);
        return values;
    }
}
