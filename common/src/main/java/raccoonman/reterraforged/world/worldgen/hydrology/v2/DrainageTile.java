package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Sparse finishing heights keyed by block column, with arrays kept immutable after packing. */
public final class DrainageTile {
    final long[] columns;
    final double[] heights;

    private DrainageTile(List<Map.Entry<Long, Double>> corrections) {
        if (corrections.isEmpty()) throw new IllegalArgumentException("empty drainage tile");
        corrections.sort(Map.Entry.comparingByKey());
        columns = new long[corrections.size()];
        heights = new double[columns.length];
        for (int i = 0; i < columns.length; i++) {
            var correction = corrections.get(i);
            columns[i] = correction.getKey();
            heights[i] = correction.getValue();
        }
    }

    private DrainageTile(long[] columns, double[] heights) {
        this.columns = columns;
        this.heights = heights;
    }

    /**
     * Reconstructs a present tile payload from nonempty columns in strictly ascending signed packed-key order
     * and their finite heights. The decoder checks tile ownership against the stored lattice before publication.
     * An absent payload is represented by null. The arrays are copied.
     */
    public static DrainageTile fromColumns(long[] columns, double[] heights) {
        if (columns.length == 0 || columns.length != heights.length) throw new IllegalArgumentException("drainage tile shape");
        long[] keys = columns.clone();
        double[] values = heights.clone();
        for (int i = 0; i < keys.length; i++) {
            if (i > 0 && keys[i] <= keys[i - 1]) throw new IllegalArgumentException("drainage tile column order");
            if (!Double.isFinite(values[i])) throw new IllegalArgumentException("drainage tile height");
        }
        return new DrainageTile(keys, values);
    }

    static StoredForm.Tile[] pack(StoredForm form, Map<Long, Double> corrections) {
        if (corrections.isEmpty()) return form.tiles;
        StoredForm.Header h = form.header;
        double invSpacing = 1.0 / h.spacing;
        var byTile = new HashMap<Integer, List<Map.Entry<Long, Double>>>();
        for (var correction : corrections.entrySet()) {
            long column = correction.getKey();
            int x = (int) column;
            int z = (int) (column >> 32);
            // Match FluvialReader.sample, including rounding on tile boundaries.
            int iu = (int) Math.floor((x - h.originX) * invSpacing);
            int iv = (int) Math.floor((z - h.originZ) * invSpacing);
            if (iu < 0 || iv < 0 || iu >= h.width || iv >= h.height)
                throw new IllegalArgumentException("finishing height outside the lattice at " + x + ", " + z);
            int index = (iv / StoredForm.TILE) * h.tilesX + iu / StoredForm.TILE;
            if (form.tiles[index] == null)
                throw new IllegalArgumentException("finishing height in an absent tile at " + x + ", " + z);
            byTile.computeIfAbsent(index, ignored -> new ArrayList<>()).add(correction);
        }
        StoredForm.Tile[] tiles = form.tiles.clone();
        for (var entry : byTile.entrySet()) {
            int index = entry.getKey();
            tiles[index] = tiles[index].withJoins(new DrainageTile(entry.getValue()));
        }
        return tiles;
    }

    public long bytes() {
        return (Long.BYTES + Double.BYTES) * (long) columns.length;
    }

    void hash(MessageDigest digest) {
        var bytes = ByteBuffer.allocate(Long.BYTES + Double.BYTES);
        digest.update((byte) 'd');
        digest.update(bytes.putLong(columns.length).array(), 0, Long.BYTES);
        for (int i = 0; i < columns.length; i++) {
            bytes.clear();
            digest.update(bytes.putLong(columns[i]).putDouble(heights[i]).array());
        }
    }

    private void cacheRow(int z, BlockSample out) {
        // Packed keys sort x as unsigned within each signed z row.
        int first = Arrays.binarySearch(columns, DrainageJoins.key(0, z));
        int from = first < 0 ? ~first : first;
        int last = Arrays.binarySearch(columns, from, columns.length, DrainageJoins.key(-1, z));
        out.joinFrom = from;
        out.joinTo = last < 0 ? ~last : last + 1;
        out.joinTile = this;
        out.joinZ = z;
    }

    void apply(int x, int z, double base, BlockSample out) {
        long column = DrainageJoins.key(x, z);
        if (column < columns[0] || column > columns[columns.length - 1]) return;
        if (out.joinTile != this || out.joinZ != z) cacheRow(z, out);
        int from = out.joinFrom, to = out.joinTo;
        if (from == to || column < columns[from] || column > columns[to - 1]) return;
        int i = Arrays.binarySearch(columns, from, to, column);
        if (i < 0) return;
        out.height = heights[i];
        out.absolute = true;
        out.correction = out.height - base;
        if (!Double.isNaN(out.water)) {
            out.bed = out.height;
        } else {
            out.relative = Math.min(out.relative, out.height);
            out.floor = out.height;
        }
    }
}
