package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/** Decides of which kind every stretch of a river is. Every limit goes by the catchment, none by the width that is drawn. */
final class RiverKindRules {
    /** Slope, valley and pale rock are means over so many blocks along the river. */
    static final double WINDOW_BLOCKS = 512.0;
    static final double LEAST_PIECE_BLOCKS = 240.0, LEAST_PIECE_WIDTHS = 20.0;
    /** Share of pale rock below the bed from which on a river is one of pale rock. */
    static final double LEAST_PALE_SHARE = 0.12;
    /** Runoff below which land is dry: over every desert, under every savanna. */
    static final double DRY_RUNOFF = 0.15;
    /** Runoff from which on land sends water into a desert. */
    static final double WET_RUNOFF = 0.7;
    /** Highest level of a river over the sea at which it can still be its mouth, blocks. */
    static final double MOUTH_LEVEL_BLOCKS = 1.2;
    /** A valley narrower than so many widths of its river is closed. */
    private static final double CLOSED_VALLEY = 2.0;
    private static final double LEAST_VALLEY = 0.5;

    private RiverKindRules() {}

    /** One value for every station of a river, from its beginning to its mouth. */
    static final class Stations {
        final int count;
        /** Lattice node of the station, which holds its flow and its rock. */
        final int[] node;
        /** Position along the node chain, and blocks from the first station. */
        final double[] param, along;
        final int[] blockX, blockZ;
        /** Level of the water, blocks. */
        final double[] water;
        /** Catchment weighted by runoff, km2, and the width and depth it gives, blocks. */
        final double[] catchment, width, depth;
        /** Open ground from wall to wall over the width. */
        final double[] valley;
        /** Erodibility, and hardness of the cliffs from 0 to 1. */
        final double[] erodibility, cliff;
        /** Sediment by catchment, first as it is, then as rank within the landmass from 0 to 1. */
        final double[] sediment;
        /** Share of the catchment that is not dry. */
        final double[] wetShare;
        /** Runoff of the place, NaN without a climate. */
        final double[] runoff;
        final ClimateRunoffControls.Biome[] biome;
        /** Blocks along the water to the sea, infinite where a lake or a level over the sea lies between; and the width there. */
        final double[] toSea, seaWidth;
        final double seaLevel;

        Stations(int count, double seaLevel) {
            this.count = count;
            this.seaLevel = seaLevel;
            node = new int[count];
            blockX = new int[count];
            blockZ = new int[count];
            param = new double[count];
            along = new double[count];
            water = new double[count];
            catchment = new double[count];
            width = new double[count];
            depth = new double[count];
            valley = new double[count];
            erodibility = new double[count];
            cliff = new double[count];
            sediment = new double[count];
            wetShare = new double[count];
            runoff = new double[count];
            biome = new ClimateRunoffControls.Biome[count];
            toSea = new double[count];
            seaWidth = new double[count];
            Arrays.fill(wetShare, 1.0);
            Arrays.fill(runoff, Double.NaN);
            Arrays.fill(toSea, Double.POSITIVE_INFINITY);
        }

        void profile(ChannelNetwork.Stream stream, int i) {
            blockX[i] = (int) Math.round(stream.x[i]);
            blockZ[i] = (int) Math.round(stream.z[i]);
            water[i] = stream.water[i];
            depth[i] = water[i] - stream.bed[i];
        }

        /** Heap bytes of the arrays. */
        static long bytes(int count) {
            // Param, along and width stay with RiverKinds. Eleven other doubles and the eight-byte biome references do not.
            return 192 + 3 * AdaptiveLeaves.arrayBytes(4L * count) + 12 * AdaptiveLeaves.arrayBytes(8L * count);
        }

        boolean dry(int i) { return runoff[i] < DRY_RUNOFF; }
    }

    /** The kinds of one river. {@code rock} null: no pale rock. */
    static RiverKinds decide(Stations s, HydrologyInput.PaleRock rock) {
        return decide(s, rock, null);
    }

    static RiverKinds decide(Stations s, HydrologyInput.PaleRock rock, GorgeTrace gorges) {
        int n = s.count;
        double[] slope = slope(s), logs = new double[n];
        for (int i = 0; i < n; i++) logs[i] = Math.log(Math.max(s.valley[i], LEAST_VALLEY));
        double[] valley = windowMeans(s.along, logs, null);
        for (int i = 0; i < n; i++) valley[i] = Math.exp(valley[i]);

        int[] pale = rock == null ? null : paleBelow(s, slope, rock);
        double[] share = null;
        if (pale != null) {
            double[] parts = new double[n];
            for (int i = 0; i < n; i++) parts[i] = pale[i] < 0 ? 0 : Integer.bitCount(pale[i]) / (double) HydrologyInput.PaleRock.BLOCKS;
            share = windowMeans(s.along, parts, pale);
        }
        byte[] own = new byte[n], gorge = new byte[n];
        for (int i = 0; i < n; i++) {
            own[i] = (byte) kind(s, i, slope[i], valley[i], share != null && share[i] >= LEAST_PALE_SHARE);
            gorge[i] = (byte) (valley[i] < CLOSED_VALLEY && hard(s, i) ? 1 : 0);
        }
        if (share != null) dropHiddenKarst(s, slope, valley, pale, own);
        double[] widths = s.width.clone();
        Arrays.sort(widths);
        double least = Math.max(LEAST_PIECE_BLOCKS, LEAST_PIECE_WIDTHS * widths[n / 2]);
        byte[] kind = own.clone();
        joinShort(kind, s.along, least, RiverTypes.MOUTH);
        joinShort(gorge, s.along, least, -1);
        if (gorges != null) gorges.mark(s.node, gorge);
        return new RiverKinds(s.param, s.along, s.width, kind, gorge, own,
            i -> kind(s, i, slope[i], valley[i], false));
    }

    private static boolean hard(Stations s, int i) { return s.erodibility[i] <= 0.65 || s.cliff[i] >= 0.35; }

    private static int kind(Stations s, int i, double slope, double valley, boolean pale) {
        double area = s.catchment[i], sediment = s.sediment[i];
        boolean dry = s.dry(i);
        var biome = s.biome[i];
        if (s.water[i] - s.seaLevel <= MOUTH_LEVEL_BLOCKS && s.toSea[i] <= Math.clamp(12.0 * s.seaWidth[i], 120.0, 900.0)) return RiverTypes.MOUTH;
        if (dry && s.wetShare[i] < 0.35 && area < 6.4) return RiverTypes.WADI;
        if (slope >= 0.055 || slope >= 0.03 && area < 1.1 && valley < 2.2) return RiverTypes.STEP_POOL;
        if (valley < CLOSED_VALLEY && (slope >= 0.018 || slope >= 0.004 && hard(s, i))) return RiverTypes.BEDROCK;
        if (dry) return RiverTypes.DESERT_GUEST;
        if (biome == ClimateRunoffControls.Biome.TUNDRA) return RiverTypes.SNOW;
        if (pale && karstLand(s, i, slope)) return RiverTypes.KARST;
        if (valley >= 2.8 && slope >= 0.004 && sediment >= 0.65 && area >= 0.7 && slope * Math.pow(area, 0.22) >= 0.0075) return RiverTypes.BRAIDED;
        if (slope >= 0.008 || valley < 2.8) return RiverTypes.POOL_RIFFLE;
        if (s.runoff[i] >= 1.25 && mild(biome) && slope < 0.0028 && valley >= 3.8 && sediment < 0.6) return RiverTypes.ANASTOMOSING;
        return RiverTypes.MEANDERING;
    }

    /** Whether a river would be one of pale rock if there is enough of it. */
    private static boolean karstLand(Stations s, int i, double slope) {
        return s.runoff[i] >= 0.65 && s.erodibility[i] >= 0.55 && s.erodibility[i] <= 1.35 && s.sediment[i] < 0.45 && slope < 0.022
            && s.catchment[i] <= 5.4;
    }

    private static boolean mild(ClimateRunoffControls.Biome biome) {
        return biome != null && switch (biome) {
            case COLD_STEPPE, TAIGA, TUNDRA, ALPINE -> false;
            default -> true;
        };
    }

    /** Fall of the water over the window. */
    private static double[] slope(Stations s) {
        double[] slope = new double[s.count];
        double end = s.along[s.count - 1];
        for (int i = 0; i < s.count; i++) {
            double from = Math.max(0, s.along[i] - 0.5 * WINDOW_BLOCKS), to = Math.min(end, s.along[i] + 0.5 * WINDOW_BLOCKS);
            if (to > from) slope[i] = (ChannelNetwork.valueAt(s.water, s.along, from) - ChannelNetwork.valueAt(s.water, s.along, to)) / (to - from);
        }
        return slope;
    }

    /** Mean of the values within the window around every station. With {@code asked}, stations that hold -1 there do not count. */
    private static double[] windowMeans(double[] along, double[] values, int[] asked) {
        int n = along.length;
        double[] sum = new double[n + 1], mean = new double[n];
        int[] counted = new int[n + 1];
        for (int i = 0; i < n; i++) {
            boolean counts = asked == null || asked[i] >= 0;
            sum[i + 1] = sum[i] + (counts ? values[i] : 0);
            counted[i + 1] = counted[i] + (counts ? 1 : 0);
        }
        for (int i = 0, from = 0, to = 0; i < n; i++) {
            while (along[i] - along[from] > 0.5 * WINDOW_BLOCKS) from++;
            while (to < n && along[to] - along[i] <= 0.5 * WINDOW_BLOCKS) to++;
            int among = counted[to] - counted[from];
            mean[i] = among == 0 ? 0 : (sum[to] - sum[from]) / among;
        }
        return mean;
    }

    /** What {@link HydrologyInput.PaleRock#below} says of every bed that a possible river of pale rock needs, -1 of the others; null without one. */
    private static int[] paleBelow(Stations s, double[] slope, HydrologyInput.PaleRock rock) {
        int n = s.count;
        int[] pale = new int[n];
        Arrays.fill(pale, -1);
        boolean any = false;
        double asked = Double.NEGATIVE_INFINITY;
        for (int i = 0, next = 0; i < n; i++) {
            while (next < n && (next < i || !karstLand(s, next, slope[next]))) next++;
            if (i < n && next == i) asked = s.along[i];
            boolean near = next < n && s.along[next] - s.along[i] <= 0.5 * WINDOW_BLOCKS || s.along[i] - asked <= 0.5 * WINDOW_BLOCKS;
            if (!near) continue;
            any = true;
            pale[i] = rock.below(s.blockX[i], s.blockZ[i], (int) Math.floor(s.water[i]), (int) Math.floor(s.water[i] - s.depth[i]));
        }
        return any ? pale : null;
    }

    /** Where no pale bed lies in the way of the water, bed and cliffs would show another rock than the kind says. */
    private static void dropHiddenKarst(Stations s, double[] slope, double[] valley, int[] pale, byte[] own) {
        for (int from = 0, to; from < own.length; from = to) {
            to = from + 1;
            if (own[from] != RiverTypes.KARST) continue;
            boolean seen = (pale[from] & 1) != 0;
            for (; to < own.length && own[to] == RiverTypes.KARST; to++) seen |= (pale[to] & 1) != 0;
            for (int i = from; !seen && i < to; i++) own[i] = (byte) kind(s, i, slope[i], valley[i], false);
        }
    }

    /**
     * Gives every piece that is too short to its longer neighbour, the shortest first, the one upstream if both are alike.
     *
     * @param value of every station, changed in place
     * @param fixed value of pieces that stay however short they are, -1 for none
     */
    static void joinShort(byte[] value, double[] along, double leastBlocks, int fixed) {
        int n = value.length;
        while (true) {
            int shortFrom = -1, shortTo = -1;
            double shortest = leastBlocks;
            for (int from = 0, to; from < n; from = to) {
                to = from + 1;
                while (to < n && value[to] == value[from]) to++;
                double blocks = RiverKinds.border(along, to) - RiverKinds.border(along, from);
                if (value[from] == fixed || blocks >= shortest || from == 0 && to == n) continue;
                shortest = blocks;
                shortFrom = from;
                shortTo = to;
            }
            if (shortFrom < 0) return;
            double before = shortFrom == 0 ? -1 : pieceBlocks(value, along, shortFrom - 1), after = shortTo == n ? -1 : pieceBlocks(value, along, shortTo);
            Arrays.fill(value, shortFrom, shortTo, before >= after ? value[shortFrom - 1] : value[shortTo]);
        }
    }

    private static double pieceBlocks(byte[] value, double[] along, int station) {
        int from = station, to = station + 1;
        while (from > 0 && value[from - 1] == value[station]) from--;
        while (to < value.length && value[to] == value[station]) to++;
        return RiverKinds.border(along, to) - RiverKinds.border(along, from);
    }
}
