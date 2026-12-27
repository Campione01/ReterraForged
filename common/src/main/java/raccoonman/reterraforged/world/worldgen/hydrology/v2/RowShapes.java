package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.List;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Column;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Face;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Layer;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Section;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_Y;

/**
 * The shapes of some rows, numbered from 0 on. A shape is all of a row but its position, its bed and its water, with spans relative to the
 * bed. It is written out in longs: kind and depth, material source, geometry source, number of faces and layers, the section if there is
 * one, the spans.
 */
final class RowShapes {
    static final int SECTION = 4, SECTION_LONGS = 3, SPAN_LONGS = 3;

    private static final int FIRST_LONGS = 1 << 10, FIRST_STARTS = 257, FIRST_INDEX = 512;

    long[] data = new long[FIRST_LONGS];
    /** Where every shape begins, and the end of the last one. */
    int[] starts = new int[FIRST_STARTS];
    int count;
    private int[] index = new int[FIRST_INDEX]; // Numbers plus one, by the hash of the shape. At least every other slot is empty.

    static long pair(int high, int low) { return (long) high << 32 | Integer.toUnsignedLong(low); }

    /** The row with the shape that is written out here. Throws unless it is a valid one. */
    static Column column(long[] data, int at, int x, int z, int solid, int water) {
        long kind = data[at];
        int flags = flags(kind), next = at + SECTION;
        Section section = null;
        if ((flags & BlockFacts.SECTION) != 0) {
            section = new Section((int) (data[next] >>> 32), (int) data[next], Double.longBitsToDouble(data[next + 1]), Double.longBitsToDouble(data[next + 2]));
            next += SECTION_LONGS;
        }
        var faces = new Face[(int) (data[at + 3] >>> 32)];
        for (int i = 0; i < faces.length; i++, next += SPAN_LONGS) {
            faces[i] = new Face((int) data[next] >>> 8, solid - (int) (data[next + 2] >>> 32), solid - (int) data[next + 2],
                BlockFacts.material((int) data[next] & 255), data[next + 1]);
        }
        var layers = new Layer[(int) data[at + 3]];
        for (int i = 0; i < layers.length; i++, next += SPAN_LONGS) {
            layers[i] = new Layer(BlockFacts.material((int) data[next]), data[next + 1], solid - (int) (data[next + 2] >>> 32), solid - (int) data[next + 2]);
        }
        var wet = BlockFacts.wet((int) kind & 255);
        return new Column(x, z, solid, wet == Round6Contracts.WetKind.DRY ? NO_Y : water, wet, BlockFacts.material((int) kind >>> 8 & 255),
            (int) (kind >>> 32), data[at + 1], (flags & BlockFacts.BARE_BED) != 0, data[at + 2], section, List.of(faces), List.of(layers),
            (flags & BlockFacts.SECTION_ONLY) != 0, (flags & BlockFacts.MATERIAL_ONLY) != 0);
    }

    static int flags(long kind) { return (int) kind >>> 16; }

    Column column(int number, int x, int z, int solid, int water) { return column(data, starts[number], x, z, solid, water); }

    /** The canonical bytes of a row with this shape. */
    long rowBytes(int number) {
        int at = starts[number];
        return BlockFacts.rowBytes((flags(data[at]) & BlockFacts.SECTION) != 0 ? BlockFacts.SECTION_BYTES : 0, (int) (data[at + 3] >>> 32), (int) data[at + 3]);
    }

    void clear() {
        Arrays.fill(index, 0);
        count = 0;
    }

    long bytes() {
        return BlockCompositionAssembly.Lease.array((long) Long.BYTES * data.length)
            + BlockCompositionAssembly.Lease.array((long) Integer.BYTES * starts.length)
            + BlockCompositionAssembly.Lease.array((long) Integer.BYTES * index.length);
    }

    /** Upper bound for so many shapes in so many longs, while an array takes the place of a smaller one. The last shape has room for a section. */
    static long bytes(int shapes, long longs) {
        return BlockPages.Encoder.grown(FIRST_LONGS, longs + SECTION_LONGS, Long.BYTES)
            + BlockPages.Encoder.grown(FIRST_STARTS, shapes + 1L, Integer.BYTES) + BlockPages.Encoder.grown(FIRST_INDEX, 2L * shapes + 1, Integer.BYTES);
    }

    /** The number of the shape of this row, a new one if none of the others is the same. The number of the row before it is the first guess. */
    int number(Column row, int guess) {
        int at = starts[count], end = write(row, at);
        if (guess >= 0 && is(guess, at, end)) return guess;
        int slot = slot(at, end);
        for (int found; (found = index[slot]) != 0; slot = slot + 1 & index.length - 1) if (is(found - 1, at, end)) return found - 1;
        index[slot] = count + 1;
        end(end);
        if (2 * count == index.length) {
            index = new int[2 * index.length];
            for (int i = 0; i < count; i++) {
                for (slot = slot(starts[i], starts[i + 1]); index[slot] != 0;) slot = slot + 1 & index.length - 1;
                index[slot] = i + 1;
            }
        }
        return count - 1;
    }

    private boolean is(int number, int at, int end) { return Arrays.equals(data, starts[number], starts[number + 1], data, at, end); }

    private int slot(int at, int end) {
        long hash = 0;
        for (int i = at; i < end; i++) hash = (hash ^ data[i]) * 0x9E3779B97F4A7C15L ^ hash >>> 32;
        return (int) (hash ^ hash >>> 32) & index.length - 1;
    }

    /** Room for so many longs behind the last shape. Returns where they begin. */
    int reserve(long longs) {
        int at = starts[count];
        if (at + longs > data.length) data = Arrays.copyOf(data, Math.toIntExact(Math.max(at + longs, Math.min(2L * data.length, Integer.MAX_VALUE - 8))));
        return at;
    }

    /** What has been written behind the last shape is one of its own, whatever the others are. */
    void end(int end) {
        if (++count == starts.length) starts = Arrays.copyOf(starts, 2 * count);
        starts[count] = end;
    }

    /** Writes the shape of a row to this place and returns its end. */
    private int write(Column row, int at) {
        var section = row.section();
        var faces = row.faces();
        var layers = row.layers();
        reserve(SECTION + SECTION_LONGS + SPAN_LONGS * ((long) faces.size() + layers.size()));
        int solid = row.solidTopY();
        int flags = (row.bareBedrock() ? BlockFacts.BARE_BED : 0) | (section != null ? BlockFacts.SECTION : 0)
            | (row.sectionOnly() ? BlockFacts.SECTION_ONLY : 0) | (row.materialOnly() ? BlockFacts.MATERIAL_ONLY : 0);
        data[at++] = pair(row.materialDepth(), flags << 16 | row.material().code << 8 | row.wet().code);
        data[at++] = row.materialSource();
        data[at++] = row.geometrySource();
        data[at++] = pair(faces.size(), layers.size());
        if (section != null) {
            data[at++] = pair(section.bankY(), section.valleyFloorY());
            data[at++] = Double.doubleToRawLongBits(section.leftExtent());
            data[at++] = Double.doubleToRawLongBits(section.rightExtent());
        }
        for (int i = 0, n = faces.size(); i < n; i++) {
            Face face = faces.get(i);
            at = span(at, face.side() << 8 | face.material().code, face.source(), solid - face.bottomY(), solid - face.topY());
        }
        for (int i = 0, n = layers.size(); i < n; i++) {
            Layer layer = layers.get(i);
            at = span(at, layer.material().code, layer.source(), solid - layer.bottomY(), solid - layer.topY());
        }
        return at;
    }

    private int span(int at, int kind, long source, int bottom, int top) {
        data[at] = kind;
        data[at + 1] = source;
        data[at + 2] = pair(bottom, top);
        return at + SPAN_LONGS;
    }
}
