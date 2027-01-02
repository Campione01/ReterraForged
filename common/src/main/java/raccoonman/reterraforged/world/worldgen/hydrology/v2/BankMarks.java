package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * What stands out on the outer bank of one river: fallen earth, roots, corners of rock, places where animals drink. Each of them comes in
 * groups with drawn distances of its own, whatever the place is like. Only where the place gives a cause does the group appear, so that no
 * group begins just because a bend or a wood does. Asked once for every row, downstream.
 */
final class BankMarks {
    /** What the marks ask of a place. Coordinates in blocks. */
    record Land(StoredForm form, float[] base, ClimateRunoffControls climate) {
        static final Land UNKNOWN = new Land(null, null, null);

        /** Ground of the nearest node over the water, NaN where nobody knows it. */
        double rise(double x, double z, double water) {
            if (form == null) return Double.NaN;
            var h = form.header;
            int i = Math.clamp(Math.round((x - h.originX) / h.spacing), 0, h.width - 1);
            int j = Math.clamp(Math.round((z - h.originZ) / h.spacing), 0, h.height - 1);
            var tile = form.tiles[j / StoredForm.TILE * h.tilesX + i / StoredForm.TILE];
            if (tile == null) return Double.NaN;
            int k = (j % StoredForm.TILE + StoredForm.APRON_LO) * StoredForm.EDGE + i % StoredForm.TILE + StoredForm.APRON_LO;
            if (tile.zFinal != null) return tile.zFinal[k] * StoredForm.Z_QUANTUM - water;
            return base == null ? Double.NaN : base[j * h.width + i] + tile.dz[k] * StoredForm.DZ_QUANTUM - water;
        }

        /** Whether woods with enough rain stand here to hold a bank with their roots. */
        boolean wooded(double x, double z) {
            var biome = climate == null ? null : climate.biomeAt((int) Math.round(x), (int) Math.round(z));
            return biome != null && switch (biome) {
                case TROPICAL_RAINFOREST, TEMPERATE_RAINFOREST, TEMPERATE_FOREST, TAIGA -> rain(x, z) >= ROOT_RAIN;
                default -> false;
            };
        }

        /** Whether herds live here. In a desert they have nothing but the river. */
        boolean grazed(double x, double z) {
            var biome = climate == null ? null : climate.biomeAt((int) Math.round(x), (int) Math.round(z));
            return biome != null && switch (biome) {
                case GRASSLAND, SAVANNA, STEPPE, COLD_STEPPE -> rain(x, z) <= HERD_RAIN;
                case DESERT -> true;
                default -> false;
            };
        }

        private double rain(double x, double z) {
            return climate.weightAt((int) Math.round(x), (int) Math.round(z));
        }
    }

    /** One bank of one place, asked only where a group would begin. */
    interface Bank {
        double rise();
        boolean wooded();
        boolean grazed();
    }

    private static final double ROOT_RAIN = 0.8, HERD_RAIN = 1.5;
    /** From this height over the water on, a soft bank breaks down in pieces. Animals come down no higher one. */
    private static final double FALLS_BLOCKS = 2, CLIMBS_BLOCKS = 2.5;

    /** The blocks between two groups: at least the first number, by a drawn part of the second more. Earlier ones take the place first. */
    private enum Kind {
        FALL(12, 60), ROOTS(14, 90), ROCK(12, 80), DRINK(80, 200);

        final double least, spread;

        Kind(double least, double spread) {
            this.least = least;
            this.spread = spread;
        }
    }

    private static final Kind[] KINDS = Kind.values();

    private final int seed;
    private final int[] next = new int[KINDS.length], group = new int[KINDS.length];
    private int first, end, cause;
    /** Rows of the present group, counted from its first one: the marks, and the earth that lies in the water below them. */
    private long marks, fallen;

    BankMarks(int seed) {
        this.seed = seed;
        for (var kind : KINDS) next[kind.ordinal()] = (int) (gap(kind, 0) * draw(kind, 1, 0));
    }

    private double draw(Kind kind, int salt, int index) {
        return ValueNoise.at(seed + 211 + 16 * kind.ordinal() + salt, group[kind.ordinal()], index);
    }

    /** Rows without a mark after a group. Many short ones and few long ones. */
    private int gap(Kind kind, int salt) {
        double u = draw(kind, salt, 0);
        return (int) Math.round((kind.least + kind.spread * u * u) / RiverTable.ROW_BLOCKS);
    }

    /**
     * The mark of this row on the outer bank, a {@code CAUSE_} of {@link RiverTable}.
     *
     * @param row   of the river, from 0, ascending
     * @param type  one of {@link RiverTypes} without its gorge bit
     * @param bend  strength of the bend, 0 to 1
     * @param gorge whether the river runs between walls of rock
     * @param steep whether it falls so steeply that it cuts down and leaves its banks alone
     */
    int at(int row, int type, double width, double bend, boolean gorge, boolean steep, Bank bank) {
        for (var kind : KINDS) {
            int k = kind.ordinal();
            while (row >= next[k]) {
                boolean appears = next[k] == row && row >= end && asked(kind, type, bend, gorge, steep, bank);
                int length = lay(kind, width);
                if (appears) {
                    first = row;
                    // The row after a group stays clear, whichever kind comes next.
                    end = row + length + 1;
                    marks = laid;
                    fallen = below;
                    cause = switch (kind) {
                        case FALL -> RiverTable.CAUSE_SCAR;
                        case ROOTS -> RiverTable.CAUSE_ROOTS;
                        case ROCK -> RiverTable.CAUSE_ROCK;
                        case DRINK -> RiverTable.CAUSE_WATERING_PLACE;
                    };
                }
                next[k] += length + Math.max(1, gap(kind, 2));
                group[k]++;
            }
        }
        if (row >= end) return RiverTable.CAUSE_NONE;
        long bit = 1L << row - first;
        return (fallen & bit) != 0 ? RiverTable.CAUSE_SLUMP : (marks & bit) != 0 ? cause : RiverTable.CAUSE_NONE;
    }

    private boolean asked(Kind kind, int type, double bend, boolean gorge, boolean steep, Bank bank) {
        boolean rock = gorge || switch (type) {
            case RiverTypes.STEP_POOL, RiverTypes.BEDROCK, RiverTypes.SNOW, RiverTypes.KARST -> true;
            default -> false;
        };
        if (kind == Kind.ROCK) return rock;
        if (rock || steep) return false;
        return switch (kind) {
            // Loose gravel and dry sand give way along the whole river. Other soil only where the current runs against it.
            case FALL -> type == RiverTypes.BRAIDED || type == RiverTypes.WADI ? draw(kind, 3, 0) < 0.6
                : type != RiverTypes.ANASTOMOSING && draw(kind, 3, 0) < Planform.smooth((bend - 0.2) / 0.4) && bank.rise() >= FALLS_BLOCKS;
            case ROOTS -> bank.wooded();
            case DRINK -> type != RiverTypes.WADI && type != RiverTypes.BRAIDED && bank.rise() <= CLIMBS_BLOCKS && bank.grazed();
            case ROCK -> false;
        };
    }

    private long laid, below;

    /** Draws the next group of a kind and returns its length in rows. */
    private int lay(Kind kind, double width) {
        laid = below = 0;
        if (kind == Kind.DRINK) {
            laid = 1;
            return 1;
        }
        double many = draw(kind, 4, 0);
        int count = switch (kind) {
            case FALL -> many < 0.35 ? 1 : many < 0.75 ? 2 : 3;
            case ROOTS -> many < 0.45 ? 2 : many < 0.8 ? 3 : 4;
            default -> many < 0.5 ? 2 : 3;
        };
        int row = 0;
        for (int n = 0; n < count; n++) {
            double size = draw(kind, 5, n), space = draw(kind, 6, n);
            int rows = kind != Kind.FALL || width < 12 || size > 0.45 ? 1 : width >= 24 && size < 0.2 ? 3 : 2;
            for (int i = 0; i < rows; i++) laid |= 1L << row++;
            // Half of what has fallen still lies at its foot, carried on a little.
            if (kind == Kind.FALL && draw(kind, 7, n) < 0.5) below |= 1L << row++;
            if (n + 1 < count) row += space < 0.2 && kind != Kind.FALL ? 0 : space < 0.65 ? 1 : 2;
        }
        return row;
    }
}
