package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/**
 * Which kind of river one river is, piece by piece, as {@link RiverTypes} names them. A place is asked for by its position along the node
 * chain, {@link ChannelNetwork.Stream#param}: that stays with the river when its line is bent. Immutable, any thread may ask.
 */
public final class RiverKinds {
    /** Least width of a river that spreads into a band of bars and arms, blocks. */
    public static final double BAND_LEAST_WIDTH_BLOCKS = 12.0;
    /** Least width of a river that has side channels, blocks. */
    public static final double SIDE_CHANNEL_LEAST_WIDTH_BLOCKS = 14.0;
    private static final double RUN_WIDTHS = 6.0, RUN_LEAST_BLOCKS = 48.0, RUN_MOST_BLOCKS = 160.0;

    /**
     * What the kinds are judged by beside the network.
     *
     * @param routing  the settled flow of the landmass
     * @param rock     hardness of every node in 255ths, or null: then none counts as cliff
     * @param climate  null for a landmass without: then none of its rivers is of the desert, the swamp, the snow belt or of pale rock
     * @param paleRock null where there is no such rock, or nobody knows
     * @param column   one value a node that nobody reads at the moment, overwritten; or null: then one is made for the time it takes
     */
    public record Land(FlowRouting routing, byte[] rock, ClimateRunoffControls climate, HydrologyInput.PaleRock paleRock, float[] column) {}

    /** Stretches of a river between two borders. The ends of the river are none: there from and to are infinite. */
    private record Spans(double[] from, double[] to, float[] strength) {
        /** 0 outside of the stretches and at their borders, evenly up to the strength of the stretch in the middle of a run. */
        double at(double along, double width) {
            for (int i = 0; i < from.length; i++) {
                if (along < from[i] || along > to[i]) continue;
                double run = Math.clamp(RUN_WIDTHS * width, RUN_LEAST_BLOCKS, RUN_MOST_BLOCKS);
                return strength[i] * Math.min(1.0, Math.min(along - from[i], to[i] - along) / (0.5 * run));
            }
            return 0.0;
        }
    }

    private final double[] param, along, width;
    private final int[] first;
    private final byte[] type, strength;
    private final byte[] withoutPale;
    private final Spans kinds, bands, sideChannels;

    /**
     * @param param   of the stations, ascending
     * @param along   of the stations: blocks from the first one
     * @param width   of the river there by its catchment, blocks
     * @param kind    of every station
     * @param gorge   not 0 for a station in a gorge
     * @param own     the kind the rules gave the station before short pieces went to their neighbours
     */
    RiverKinds(double[] param, double[] along, double[] width, byte[] kind, byte[] gorge, byte[] own) {
        this(param, along, width, kind, gorge, own, null);
    }

    RiverKinds(double[] param, double[] along, double[] width, byte[] kind, byte[] gorge, byte[] own,
               java.util.function.IntUnaryOperator ordinary) {
        this.param = param;
        this.along = along;
        this.width = width;
        int n = kind.length, pieces = 1, runs = 1;
        for (int i = 1; i < n; i++) {
            if (kind[i] != kind[i - 1]) runs++;
            if (kind[i] != kind[i - 1] || gorge[i] != gorge[i - 1]) pieces++;
        }
        kinds = new Spans(new double[runs], new double[runs], new float[runs]);
        first = new int[pieces];
        type = new byte[pieces];
        strength = new byte[pieces];
        byte[] alternate = null;
        for (int run = 0, piece = 0, from = 0; from < n; run++) {
            int to = from + 1;
            while (to < n && kind[to] == kind[from]) to++;
            double all = 0, kept = 0;
            for (int i = from; i < to; i++) {
                double blocks = border(along, i + 1) - border(along, i);
                all += blocks;
                if (own[i] == kind[from]) kept += blocks;
            }
            kinds.from[run] = from == 0 ? Double.NEGATIVE_INFINITY : border(along, from);
            kinds.to[run] = to == n ? Double.POSITIVE_INFINITY : border(along, to);
            int marked = all > 0 ? (int) Math.round(255 * kept / all) : 255;
            kinds.strength[run] = marked / 255f;
            for (int i = from; i < to; i++) {
                if (i > from && gorge[i] == gorge[i - 1]) continue;
                first[piece] = i;
                type[piece] = (byte) (kind[i] | (gorge[i] != 0 ? RiverTypes.GORGE : 0));
                if (ordinary != null && kind[i] == RiverTypes.KARST) {
                    if (alternate == null) alternate = new byte[pieces];
                    // A run may have swallowed short stretches. Keep the non-karst rule of a station of its own.
                    int station = i;
                    while (station + 1 < to && own[station] != RiverTypes.KARST && gorge[station + 1] == gorge[i]) station++;
                    alternate[piece] = (byte) (ordinary.applyAsInt(station) | (type[piece] & RiverTypes.GORGE));
                }
                strength[piece++] = (byte) marked;
            }
            from = to;
        }
        withoutPale = alternate;
        bands = wide(kind, RiverTypes.BRAIDED, BAND_LEAST_WIDTH_BLOCKS);
        sideChannels = wide(kind, RiverTypes.ANASTOMOSING, SIDE_CHANNEL_LEAST_WIDTH_BLOCKS);
    }

    /** Where the stretch of a station begins: halfway from the one before. The first and the last stretch end with the river. */
    static double border(double[] along, int station) {
        return station == 0 ? along[0] : station == along.length ? along[station - 1] : 0.5 * (along[station - 1] + along[station]);
    }

    private static long spans(int n) {
        return 48L + 2 * AdaptiveLeaves.arrayBytes(8L * n) + AdaptiveLeaves.arrayBytes(4L * n);
    }

    private static long columns(int stations, int pieces) {
        return 96L + 3 * AdaptiveLeaves.arrayBytes(8L * stations) + RiverTypes.arrayBytes(pieces);
    }

    static long mostBytes(int stations) {
        return columns(stations, stations) + AdaptiveLeaves.arrayBytes(stations) + 3 * spans(stations);
    }

    long bytes() {
        return columns(param.length, first.length) + spans(kinds.from.length) + spans(bands.from.length) + spans(sideChannels.from.length)
            + (withoutPale == null ? 0 : AdaptiveLeaves.arrayBytes(withoutPale.length));
    }

    private Spans wide(byte[] kind, int wanted, double leastWidth) {
        int n = kind.length, count = 0;
        for (int i = 0; i < n; i++) {
            if (kind[i] == wanted && width[i] >= leastWidth && (i == 0 || kind[i - 1] != wanted || width[i - 1] < leastWidth)) count++;
        }
        double[] from = new double[count], to = new double[count];
        float[] marked = new float[count];
        count = 0;
        for (int i = 0; i < n; i++) {
            if (kind[i] != wanted || width[i] < leastWidth) continue;
            int end = i + 1;
            while (end < n && kind[end] == wanted && width[end] >= leastWidth) end++;
            from[count] = i == 0 ? Double.NEGATIVE_INFINITY : border(along, i);
            to[count] = end == n ? Double.POSITIVE_INFINITY : border(along, end);
            marked[count++] = (strength[pieceOf(i)] & 0xff) / 255f;
            i = end - 1;
        }
        return new Spans(from, to, marked);
    }

    private int pieceOf(int station) {
        int found = Arrays.binarySearch(first, station);
        return found >= 0 ? found : -found - 2;
    }

    private double alongAt(double at) { return ChannelNetwork.valueAt(along, param, at); }

    private int pieceAt(double at) {
        double place = alongAt(at);
        int piece = first.length - 1;
        while (piece > 0 && place < border(along, first[piece])) piece--;
        return piece;
    }

    /** One of the types of {@link RiverTypes}, without its gorge bit, never {@link RiverTypes#NONE}. */
    public int typeAt(double param) { return type[pieceAt(param)] & ~RiverTypes.GORGE & 0xff; }

    /** Whether the river runs between walls of hard rock here, whatever its type. */
    public boolean gorgeAt(double param) { return (type[pieceAt(param)] & RiverTypes.GORGE) != 0; }

    /** How marked the type is, 0 to 1: 0 where two types meet, and less all along a piece that has taken in short ones. */
    public double strengthAt(double param) { return kinds.at(alongAt(param), ChannelNetwork.valueAt(width, this.param, param)); }

    /** How far the river spreads into one wide band of bars and arms, 0 to 1. */
    public double bandAt(double param) { return bands.at(alongAt(param), ChannelNetwork.valueAt(width, this.param, param)); }

    /** How far the river has side channels, 0 to 1. */
    public double sideChannelAt(double param) { return sideChannels.at(alongAt(param), ChannelNetwork.valueAt(width, this.param, param)); }

    int pieces() { return first.length; }

    /** Position along the node chain at which a piece begins. */
    double pieceParam(int piece) { return piece == 0 ? param[0] : 0.5 * (param[first[piece] - 1] + param[first[piece]]); }

    /** As {@link RiverTypes#type}. */
    byte pieceType(int piece) { return type[piece]; }

    boolean needsBedContact() { return withoutPale != null; }

    byte withoutPale(int piece) { return withoutPale[piece]; }

    /** As {@link RiverTypes#strength}. */
    byte pieceStrength(int piece) { return strength[piece]; }

    /** How many times the type changes along the river. */
    int changes() { return kinds.from.length - 1; }

    @Override public boolean equals(Object other) {
        return other instanceof RiverKinds that && Arrays.equals(param, that.param) && Arrays.equals(along, that.along)
            && Arrays.equals(width, that.width) && Arrays.equals(first, that.first) && Arrays.equals(type, that.type)
            && Arrays.equals(strength, that.strength) && Arrays.equals(withoutPale, that.withoutPale);
    }

    @Override public int hashCode() { return 31 * Arrays.hashCode(first) + Arrays.hashCode(type); }
}
