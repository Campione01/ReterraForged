package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.List;

/**
 * Which type every stretch of a river has. A piece begins at a row of the {@link RiverTable} and reaches to the next piece or to the end of
 * its river, so every river with rows begins with a piece. Immutable by convention.
 */
public final class RiverTypes {
    /** No type: the river is drawn without regard to one. */
    public static final int NONE = 0;
    /** Mountain stream of steps and pools between boulders, T1 of the plan. */
    public static final int STEP_POOL = 1;
    /** Between walls of bedrock, T2. */
    public static final int BEDROCK = 2;
    /** Gravel pools and riffles at the foot of the mountains, T3. */
    public static final int POOL_RIFFLE = 3;
    /** T4. */
    public static final int BRAIDED = 4;
    /** T5. */
    public static final int MEANDERING = 5;
    /** Several deep channels through a swamp, T6. */
    public static final int ANASTOMOSING = 6;
    /** Dry river of a desert, T7. */
    public static final int WADI = 7;
    /** River that crosses a desert with water from elsewhere, T7. */
    public static final int DESERT_GUEST = 8;
    /** River of the snow belt, T8. */
    public static final int SNOW = 9;
    /** Spring river on pale rock, T9. */
    public static final int KARST = 10;
    /** Delta or estuary, T10. */
    public static final int MOUTH = 11;
    /** Bit of a type byte: this stretch runs in a gorge, whatever its type. */
    public static final int GORGE = 0x80;

    private final int[] firstRow;
    private final byte[] type;
    private final byte[] strength;

    private RiverTypes(int[] firstRow, byte[] type, byte[] strength) {
        this.firstRow = firstRow;
        this.type = type;
        this.strength = strength;
    }

    /**
     * The pieces in the order of the rows. The arrays are taken as they are, not copied. Refuses what no writer makes.
     *
     * @param rowStart as {@link RiverTable#start}
     * @param firstRow the row every piece begins at, counted over the whole table
     * @param type     one of the types above, with or without {@link #GORGE}
     * @param strength how marked the type is, 0 to 255
     */
    public static RiverTypes of(int[] rowStart, int[] firstRow, byte[] type, byte[] strength) {
        int pieces = firstRow.length;
        if (type.length != pieces || strength.length != pieces) throw new IllegalArgumentException("types of the rivers");
        int piece = 0;
        for (int s = 0; s + 1 < rowStart.length; s++) {
            if (rowStart[s] == rowStart[s + 1]) continue;
            if (piece == pieces || firstRow[piece] != rowStart[s]) throw new IllegalArgumentException("river " + s + " begins without a type");
            for (piece++; piece < pieces && firstRow[piece] < rowStart[s + 1]; piece++) {
                if (firstRow[piece] <= firstRow[piece - 1]) throw new IllegalArgumentException("types of river " + s + " not ascending");
            }
        }
        if (piece != pieces) throw new IllegalArgumentException("types behind the last river");
        for (byte t : type) if ((t & ~GORGE & 0xff) > MOUTH) throw new IllegalArgumentException("unknown type of a river " + (t & 0xff));
        return new RiverTypes(firstRow, type, strength);
    }

    /** One piece without a type for every river with rows. */
    static RiverTypes neutral(int[] rowStart) {
        return neutral(rowStart, count(rowStart));
    }

    static int count(int[] rowStart) {
        int pieces = 0;
        for (int s = 0; s + 1 < rowStart.length; s++) if (rowStart[s] < rowStart[s + 1]) pieces++;
        return pieces;
    }

    static RiverTypes neutral(int[] rowStart, int pieces) {
        int[] first = new int[pieces];
        for (int s = 0, i = 0; s + 1 < rowStart.length; s++) if (rowStart[s] < rowStart[s + 1]) first[i++] = rowStart[s];
        return new RiverTypes(first, new byte[pieces], new byte[pieces]);
    }

    /** Counting and writing visit the same kept chords. No per-vertex parameter array survives the pack. */
    static int count(int[] rows, ChannelVectors v, List<ChannelNetwork.Stream> rivers) {
        return project(rows, v, rivers, null, null);
    }

    static RiverTypes of(int[] rows, ChannelVectors v, List<ChannelNetwork.Stream> rivers, int count) {
        var result = new RiverTypes(new int[count], new byte[count], new byte[count]);
        project(rows, v, rivers, result, null);
        return result;
    }

    static RiverTypes finish(int[] rows, StoredForm form, List<ChannelNetwork.Stream> rivers, int count,
                             HydrologyInput.PaleRock rock, BlockCompositionAssembly.Lease lease) {
        if (rock != null) {
            for (var river : rivers) {
                if (river.kinds == null || !river.kinds.needsBedContact()) continue;
                var result = new RiverTypes(new int[count], new byte[count], new byte[count]);
                try (var profile = FluvialReader.open(form, lease)) {
                    project(rows, form.vectors, rivers, result, new RiverBedContact(profile, rock));
                }
                return result;
            }
        }
        return of(rows, form.vectors, rivers, count);
    }

    private static int project(int[] rows, ChannelVectors v, List<ChannelNetwork.Stream> rivers, RiverTypes out,
                               RiverBedContact contact) {
        int count = 0;
        for (int s = 0; s + 1 < rows.length; s++) {
            if (rows[s] == rows[s + 1]) continue;
            var river = s < rivers.size() ? rivers.get(s) : null;
            if (river == null || river.kinds == null) {
                if (out != null) out.firstRow[count] = rows[s];
                count++;
                continue;
            }
            var kinds = river.kinds;
            int q = v.start[s], end = v.start[s + 1] - 1, station = 0;
            double arc = 0, next = 0, from = river.param[0], to = from;
            int previous = -1;
            for (int piece = 0; piece < kinds.pieces(); piece++) {
                double at = kinds.pieceParam(piece);
                while (at > to && q < end) {
                    from = to;
                    arc = next;
                    double dx = (double) v.x[q + 1] - v.x[q], dz = (double) v.z[q + 1] - v.z[q];
                    next += Math.sqrt(dx * dx + dz * dz);
                    q++;
                    // Thinning copies float positions in order. The last vertex is always pinned.
                    if (q == end) station = river.x.length - 1;
                    else {
                        station++;
                        while ((float) river.x[station] != v.x[q] || (float) river.z[station] != v.z[q]) station++;
                    }
                    to = river.param[station];
                }
                double t = to > from ? Math.clamp((at - from) / (to - from), 0.0, 1.0) : 0;
                double length = arc + t * (next - arc);
                int last = rows[s + 1] - 1;
                double endLength = next;
                if (length > (last - rows[s] - 1) * (double) RiverTable.ROW_BLOCKS) {
                    for (int i = q; i < end; i++) {
                        double dx = (double) v.x[i + 1] - v.x[i], dz = (double) v.z[i + 1] - v.z[i];
                        endLength += Math.sqrt(dx * dx + dz * dz);
                    }
                }
                int row = piece == 0 ? rows[s] : (int) Math.round(RiverSection.row(rows[s], last, length, endLength));
                // When two boundaries round to the same four-block station the downstream piece owns it.
                if (row == previous) count--;
                else if (contact != null && previous >= 0) {
                    contact.confirm(kinds, piece - 1, out, count - 1, s, rows, row);
                }
                if (out != null) {
                    out.firstRow[count] = row;
                    out.type[count] = kinds.pieceType(piece);
                    out.strength[count] = kinds.pieceStrength(piece);
                }
                previous = row;
                count++;
            }
            if (contact != null) contact.confirm(kinds, kinds.pieces() - 1, out, count - 1, s, rows, rows[s + 1]);
        }
        return count;
    }

    /** The row every piece begins at, as stored. Not to be written. */
    public int[] firstRow() { return firstRow; }

    /** The type of every piece with its {@link #GORGE} bit, as stored. Not to be written. */
    public byte[] type() { return type; }

    /** How marked the type of every piece is, unsigned, as stored. Not to be written. */
    public byte[] strength() { return strength; }

    /** The piece a row of the table belongs to. */
    public int pieceAt(int row) {
        int found = Arrays.binarySearch(firstRow, row);
        return found >= 0 ? found : -found - 2;
    }

    /** Bytes of the three arrays with their headers. */
    static long arrayBytes(int pieces) {
        return AdaptiveLeaves.arrayBytes(4L * pieces) + 2 * AdaptiveLeaves.arrayBytes(pieces);
    }

    @Override public boolean equals(Object other) {
        return other instanceof RiverTypes that && Arrays.equals(firstRow, that.firstRow) && Arrays.equals(type, that.type)
            && Arrays.equals(strength, that.strength);
    }

    @Override public int hashCode() { return 31 * Arrays.hashCode(firstRow) + Arrays.hashCode(type); }
}
