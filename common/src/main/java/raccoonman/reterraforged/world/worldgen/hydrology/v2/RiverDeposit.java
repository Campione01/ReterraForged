package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** In-memory companion to ColumnClass. The surface reads the winning line, never a second search for a stream. */
public final class RiverDeposit {
    public static final int AXIS = 7, MEDIUM = 8, LARGE = 16, LOW = 32, KARST = 64, SWAMP = 128, COAST = 256,
        BADLANDS = 512, DRY = 1024, DESERT = 2048, WOODED = 1 << 15;
    private static final int SIDE = 12;
    private static final int FLOOR = 1 << 27;
    private static final int SPRAY = 1 << 28;
    private static final int KINDS = KARST | SWAMP | DRY | DESERT;
    /** River widths use at most one size bit. Both together identify a dry lake margin. */
    public static final int LAKE_SHORE = MEDIUM | LARGE;
    /** The old bed is a wet margin without a mineral beach. No river cause occupies these bits. */
    private static final int OLD_BED = LAKE_SHORE | SWAMP;
    // Old beds have no oriented beach. Use one axis bit for the newly exposed shelf.
    private static final int SILT = 1;

    private RiverDeposit() {}

    static int marks(int kind) {
        return switch (kind) {
            case RiverTypes.KARST -> KARST;
            case RiverTypes.ANASTOMOSING -> SWAMP;
            case RiverTypes.DESERT_GUEST -> DESERT;
            case RiverTypes.WADI -> DESERT | DRY;
            default -> 0;
        };
    }

    /** The wet surface alone can borrow a neighbouring kind. Keep the mouth and shore flags. */
    public static short bedReach(short reach, short bed) {
        if (bed == 0 || (reach & COAST) != 0) return reach;
        return (short) ((reach & ~KINDS) | (bed & KINDS));
    }

    public static int cause(short reach) { return shore(reach) ? RiverTable.CAUSE_NONE : (reach >>> SIDE) & 7; }

    public static boolean shore(int reach) { return (reach & LAKE_SHORE) == LAKE_SHORE; }

    public static boolean guest(int reach) {
        return (reach & (DESERT | DRY | COAST)) == DESERT && !shore(reach);
    }

    /** A guest river uses the damp-ground mark only on its green bank. */
    public static boolean oasis(int reach) {
        return guest(reach) && (reach & SWAMP) != 0;
    }

    public static boolean tuft(int reach, int growth) {
        return (growth & RiverGrowth.BELT) != 0 && (reach & SWAMP) == 0 && guest(reach);
    }

    static boolean highBank(double ground, double bed, double offset, double width) {
        return Math.abs(offset) >= width * 0.25 && Math.floor(ground) - Math.floor(bed) > 2;
    }

    public static boolean oldBed(int reach) {
        return (reach & OLD_BED) == OLD_BED && shoreGrain(reach) == ColumnClass.GRAIN_LEAVE;
    }

    public static boolean silt(int reach) {
        return oldBed(reach) && (reach & SILT) != 0;
    }

    private static boolean loop(ChannelVectors v, BlockSample sample) {
        if (sample.landform == BlockSample.OXBOW || sample.landform == BlockSample.WETLAND) return true;
        // A dry bank keeps the winning stream even when it has no water or river row of its own.
        if (sample.landform != BlockSample.BANK || sample.stream < 0 || v.kind == null) return false;
        byte kind = v.kind[sample.stream];
        return kind == ChannelVectors.KIND_OXBOW || kind == ChannelVectors.KIND_WETLAND;
    }

    static boolean lowLoop(BlockSample sample, int[] start, float[] water) {
        if (Double.isFinite(sample.water)) return true;
        int stream = sample.landform == BlockSample.BANK ? sample.stream : sample.relict;
        if (stream < 0 || sample.distanceToWater >= 3) return false;
        // A loop has one stored plane. The active-channel edge level may belong to another stream.
        double level = water[start[stream]];
        return Double.isFinite(level) && Math.floor(sample.height) - Math.floor(level) < 2;
    }

    /** A lake has no river cause. The same three bits carry its shore material. */
    public static int shoreGrain(int reach) { return reach >>> SIDE & 7; }

    public static short shore(int reach, int grain) { return (short) (LAKE_SHORE | reach | grain << SIDE); }

    static int shape(double width, double dx, double dz) {
        return size(width) | axis(dx, dz);
    }

    static int size(double width) {
        return width < 8 ? 0 : width < 21 ? MEDIUM : LARGE;
    }

    private static int axis(double dx, double dz) {
        return (int) Math.round(StrictMath.atan2(dz, dx) * (8 / Math.PI)) & AXIS;
    }

    // The piece can change in mid-chord. Check the interval against the current
    // table even when the scratch came from another reader.
    private static int piece(RiverTypes types, int row, BlockSample sample) {
        int i = sample.depositPiece;
        int[] starts = types.firstRow();
        if (i < starts.length && row >= starts[i] && (i + 1 == starts.length || row < starts[i + 1])) return i;
        return sample.depositPiece = types.pieceAt(row);
    }

    public static short describe(FluvialReader reader, BlockSample sample, int x, int z) {
        return (short) column(reader, sample, x, z, false);
    }

    /** The flooded band includes the second block above the local water. A wooded island keeps its soil. */
    public static boolean highDeposit(short reach, short marks) {
        int band = ColumnClass.band(marks);
        if ((reach & (LOW | WOODED)) != 0 || band == ColumnClass.BAND_WET_EDGE || band == ColumnClass.BAND_FLOODED) return false;
        if (ColumnClass.middleBar(marks) != 0) return false;
        int place = ColumnClass.place(marks), cause = cause(reach);
        return place == ColumnClass.PLACE_SPIT || place == ColumnClass.PLACE_BAR
            || cause == RiverTable.CAUSE_SPIT || cause == RiverTable.CAUSE_BAR;
    }

    /** Change only the surface grain. Keep sculpted relief and all the reader's water marks. */
    public static short cover(short column, int deposit) {
        if (column != 0 && (deposit & FLOOR) != 0) column |= ColumnClass.CHANNEL_FLOOR;
        if ((deposit & SPRAY) != 0) column |= ColumnClass.HARD_SIDE;
        int grain = deposit >>> 24 & 7;
        return grain == 0 || column == 0 || ColumnClass.sill(column) || ColumnClass.middleBar(column) != 0
            || ColumnClass.rapidStone(column)
            ? column : (short) ((column & ~7) | grain);
    }

    /** On a dry rock in the channel the high bit is free. A valley wall always carries SIDE too. */
    public static boolean spray(short column) {
        return (column & (ColumnClass.SIDE | ColumnClass.HARD_SIDE)) == ColumnClass.HARD_SIDE
            && (ColumnClass.rapidStone(column) || ColumnClass.place(column) == ColumnClass.PLACE_ROCK);
    }

    public static int column(FluvialReader reader, BlockSample sample, int x, int z, boolean plants) {
        return (int) layers(reader, sample, x, z, plants);
    }

    /** A tile and a point use the cover rules of their own generator. */
    public static long layers(FluvialReader reader, BlockSample sample, int x, int z, boolean plants) {
        return layers(reader, sample, x, z, plants, SideSteps.dresses(sample));
    }

    /** Low word for bank, growth and grain. High word for wet cover or dry bank material. */
    public static long layers(FluvialReader reader, BlockSample sample, int x, int z, boolean plants, boolean dress) {
        if (reader.rp.riverSurface && sample.owned && loop(reader.v, sample)) {
            int flags = OLD_BED;
            if (sample.landform == BlockSample.WETLAND && sample.stream >= 0 && !Double.isFinite(sample.water)
                    && sample.stream == sample.relict) flags |= SILT;
            if (lowLoop(sample, reader.v.start, reader.v.water)) flags |= LOW;
            if (plants && (!Double.isFinite(sample.water) || reader.rp.riverPlants && LoopSilt.stillReach(reader, sample.stream))) {
                flags |= RiverGrowth.BELT << 16;
            }
            return flags;
        }
        int margin = 0;
        if (reader.rp.riverSurface && reader.rp.lakeEnds && reader.v.lakeCount > 0 && reader.v.table != null && sample.owned) {
            margin = LakeMargin.at(reader, sample, x, z, plants);
            if (shore(margin)) return margin;
        }
        long flags = 0;
        if (sample.landform == BlockSample.WETLAND || sample.landform == BlockSample.OXBOW) flags |= SWAMP;
        if (sample.landform == BlockSample.DELTA || sample.landform == BlockSample.DELTA_ARM) flags |= COAST;
        if (sample.landform == BlockSample.PALEOCHANNEL) flags |= DRY;
        double level = sample.lake >= 0 ? reader.v.lakeLevel[sample.lake] : sample.edgeLevel;
        if (sample.distanceToWater < 3 && Double.isFinite(level)
                && Math.floor(sample.height) - Math.floor(level) < 2) flags |= LOW;
        int q = sample.waterSegment >= 0 ? sample.waterSegment : sample.bankSegment;
        ChannelVectors v = reader.v;
        if (q < 0 || v.table == null || sample.lake >= 0 || sample.landform == BlockSample.SEA) return flags | margin;
        double t = sample.waterSegment >= 0 ? sample.waterParameter : ChannelBanks.parameterOn(v, q, x, z);
        double width = RiverSection.width(v, q, t);
        double dx = v.x[q + 1] - (double) v.x[q], dz = v.z[q + 1] - (double) v.z[q];
        // Only the direction belongs to the chord. Width varies along it.
        if (sample.depositReader != reader.identity || sample.depositSegment != q) {
            sample.depositReader = reader.identity;
            sample.depositSegment = q;
            sample.depositAxis = axis(dx, dz);
        }
        flags |= size(width) | sample.depositAxis;
        int s = reader.streamOf(q);
        if (sample.waterSegment < 0 && v.kind != null && v.kind[s] == ChannelVectors.KIND_DRY_RIVER) {
            // Dry reaches keep the centre bed profile. Their side bits need no wet-bank cause.
            double bed = v.water[q] + t * (v.water[q + 1] - v.water[q]) - RiverSection.depth(v, q, t);
            int rock = highBank(sample.height, bed, RiverSection.offset(v, q, t, x, z), width) ? RiverTable.CAUSE_ROCK : 0;
            return flags | DESERT | DRY | rock << SIDE;
        }
        double at = RiverSection.row(v, reader.arcAt, s, q, t);
        int row = (int) Math.round(at);
        int piece = piece(v.table.types, row, sample);
        int type = v.table.types.type()[piece];
        double cross = dx * (z - (double) v.z[q]) - dz * (x - (double) v.x[q]);
        if (reader.rp.riverSurface) {
            int other = RiverTransition.piece(v.table, s, piece, at, width, x, z);
            if (sample.waterSegment >= 0 && sample.landform == BlockSample.CHANNEL) {
                int bed = BedBoundary.surface(reader, sample, s, piece, other, row, at, width, cross);
                flags |= (long) bed << 32;
                // Ice can lower this floor after the reader has finished.
                if (reader.rp.softWaters) flags |= FLOOR;
            }
            if (other != piece) {
                int across = other < piece ? v.table.types.firstRow()[piece] - 1 : v.table.types.firstRow()[other];
                flags |= (v.table.grain[across] & 7) << 24;
                type = (type & RiverTypes.GORGE) | (v.table.types.type()[other] & 127);
            }
        }
        int kind = type & 127;
        flags |= marks(kind);
        int shift = cross >= 0 ? RiverTable.CAUSE_RIGHT_SHIFT : 0;
        if (sample.waterSegment < 0) {
            if (FallRules.enabled(reader.rp) && sample.landform == BlockSample.BANK
                    && (sample.columnClass & ColumnClass.SIDE) == 0
                    && (ColumnClass.rapidStone(sample.columnClass) || ColumnClass.place(sample.columnClass) == ColumnClass.PLACE_ROCK)
                    && (BrookPath.byFall(v.table, s, (int) at)
                        || FallRules.tall(reader.rp) && (int) at >= v.table.start[s] + 2
                            && BrookPath.byFall(v.table, s, (int) at - 2))) flags |= SPRAY;
            int cause = (v.table.causes[row] >>> shift) & 7;
            if (reader.rp.riverSurface && cause == RiverTable.CAUSE_SPIT && ColumnClass.place(sample.columnClass) != ColumnClass.PLACE_SPIT) {
                // Mirror the exposed tongue across the waterline. A row can still name a spit after its width reaches zero.
                double half = RiverSection.halfWidth(width, reader.rp.minHalfWidth);
                double across = half - sample.distanceToWater;
                if (across <= 0 || !RiverSection.bar(v.table, s, at, half, shift == 0 ? -across : across)) cause = RiverTable.CAUSE_NONE;
            }
            flags |= cause << SIDE;
        }
        if (sample.waterSegment < 0 && ColumnClass.place(sample.columnClass) == ColumnClass.PLACE_BAR
                && (v.table.islandTop[row] & RiverTable.ISLAND_WOODED) != 0
                && Double.isFinite(RiverSection.island(v.table, s, at, RiverSection.offset(v, q, t, x, z)))) flags |= WOODED;
        if (dress && reader.rp.riverSurface && sample.waterSegment < 0 && ColumnClass.middleBar(sample.columnClass) == 0) {
            flags |= (long) SandBand.cover(reader, sample, x, z, type, s, q, t, at, width, shift) << 32;
        }
        if (kind == RiverTypes.DESERT_GUEST && reader.rp.riverSurface) {
            // The strip reads its wet donor. Desert reaches return before the usual gorge mark in RiverGrowth.
            if (dress && sample.waterSegment >= 0 && (type & RiverTypes.GORGE) != 0) {
                return flags | RiverGrowth.GORGE << 16;
            }
            int place = ColumnClass.place(sample.columnClass);
            if (sample.waterSegment >= 0 || ColumnClass.band(sample.columnClass) == ColumnClass.BAND_NONE
                    || place == ColumnClass.PLACE_BAR || place == ColumnClass.PLACE_SPIT || place == ColumnClass.PLACE_LEVEE) return flags;
            int first = v.start[s];
            double along = reader.arcAt[q] - reader.arcAt[first] + t * (reader.arcAt[q + 1] - reader.arcAt[q]);
            int seed = Math.round(v.x[first]) * 73856093 ^ Math.round(v.z[first]) * 19349663 ^ shift * 977;
            if (RiverGrowth.dryBar(v.table, s, at, shift)) {
                if (plants && (flags & LOW) == 0 && RiverGrowth.tuft(seed, along, x, z)) flags |= RiverGrowth.BELT << 16;
                return flags;
            }
            if (sample.distanceToWater > 6) return flags;
            boolean inside = (shift == 0 ? v.table.barLeft : v.table.barRight)[row] != 0;
            int strip = RiverGrowth.oasis(seed, along, inside);
            if (strip != 0 && sample.distanceToWater <= strip) {
                flags |= SWAMP;
                if (sample.distanceToWater <= 1 || sample.distanceToWater > strip - 1) flags |= RiverGrowth.TURF_EDGE << 16;
                if (plants) flags |= RiverGrowth.BELT << 16;
            }
            return flags;
        }
        if (plants && sample.columnClass != 0) {
            double[] arc = reader.arcAt;
            double along = arc[q] - arc[v.start[s]] + t * (arc[q + 1] - arc[q]);
            flags |= RiverGrowth.at(v, s, row, type, width, along, shift, sample) << 16;
            if (sample.waterSegment < 0 && v.water[q] > v.water[q + 1]
                    && v.water[q] - v.water[q + 1] >= 0.025 * (arc[q + 1] - arc[q])) flags |= RiverGrowth.RAPID << 16;
        }
        return flags | margin;
    }
}
