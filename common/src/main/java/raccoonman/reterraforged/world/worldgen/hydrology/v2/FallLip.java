package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** A rock ledge retreats farthest under the incoming deep lane. */
final class FallLip {
    private FallLip() {}

    private static double rib(int key, double lane) {
        double offset = 0.26 + 0.16 * ValueNoise.corner(key, 0, 1);
        return lane > 0 || lane == 0 && (key & 1) != 0 ? -offset : offset;
    }

    static double lane(RiverTable table, int s, int first) {
        int above = Math.max(table.start[s], first - 1);
        return Math.clamp(table.deepAt[above] * RiverTable.DEEP_AT_SHARE, -0.42, 0.42);
    }

    // Carry the deepest lane through the landing and return it to the
    // downstream bed before RiverRows grades both slopes of the hollow.
    static void pool(ChannelVectors v, int s, int begin, int last, double length, int q, double lip, int face) {
        RiverTable table = v.table;
        double at = RiverSection.row(begin, last, lip, length);
        int first = (int) Math.floor(at), toe = (int) Math.ceil(at) + 1;
        if (toe >= last || table.reach[toe] != ColumnClass.PLACE_POOL) return;
        int key = RiverSill.crestSeed(table, begin, first);
        double axis = lane(table, s, first);
        double width = v.width[q];
        double core = width >= 18 && (key & 3) != 0 ? -0.7 * rib(key, axis) : axis;
        int rows = Math.min(5, 1 + (int) (Math.min(face, width) / RiverTable.ROW_BLOCKS));
        for (int i = toe; i <= toe + rows && i < last; i++) {
            if (i > toe && table.reach[i] != ColumnClass.PLACE_BED && table.reach[i] != ColumnClass.PLACE_POOL) break;
            if (table.islandTop[i] != 0 || table.causes[i] != 0) break;
            double share = Planform.smooth(1 - (double) (i - toe) / (rows + 1));
            double seat = 0.9 * core + 0.23 * (ValueNoise.along(key, (i - toe) * 0.5) - 0.5);
            table.deepAt[i] = (byte) Math.round(table.deepAt[i] + share * (seat * 127 - table.deepAt[i]));
            table.deepBy[i] = (byte) Math.max(table.deepBy[i], Math.round(share * table.deepBy[toe]));
            table.reach[i] = ColumnClass.PLACE_POOL;
        }
    }

    // Widen the foot on the lee bank and expose the opposite wall. The
    // valley's ordinary shoulder still brings both benches back to the hill.
    static double bench(boolean right, int seed, double at, double apron, double drop, double width) {
        double share = Planform.smooth((drop - 3) / 11);
        if (share <= 0) return apron;
        double side = ValueNoise.along(seed + 17, at / 47);
        double shelf = 1 + Math.min(12, 2 + width * 0.42) * (right ? side : 1 - side);
        return apron + share * (shelf - apron);
    }

    // The same displacement applies to every station on a given flank. A
    // second, shorter cut leaves a rib between the two streams of water.
    static double retreat(int key, double half, double lane, double across, double edge) {
        double u = across / half;
        double centre = lane * 0.7 + (ValueNoise.corner(key, 1, 0) - 0.5) * 0.36;
        double bow = Planform.smooth(1 - Math.abs(u - centre) / (1 + Math.abs(centre)));
        if (half >= 9 && (key & 3) != 0) {
            double rock = rib(key, lane);
            double t = (u - rock) / (u < rock ? 1 + rock : 1 - rock);
            double nose = Planform.smooth(Math.abs(t) * 2.4) * Planform.smooth((1 - Math.abs(t)) * 2);
            bow = 0.26 * bow + (rock * t < 0 ? 0.74 : 0.42) * nose;
        }
        double wear = ValueNoise.along(key + 11, across / 4.5);
        double sweep = (key & 4) == 0 ? u : -u;
        double reach = Math.min(14, half * .76);
        return reach * (.71 * bow + .15 * (1 + sweep) + .12 * wear) * Planform.smooth(edge / 2);
    }

    /**
     * How far the crest of a low fall has worn back at this place, in blocks: once, where the water over it is deepest. A crest reaches
     * a single row upstream, so no notch is longer than one.
     */
    static double notch(int key, double half, double lane, double across, double edge) {
        double skew = .7 + .6 * ValueNoise.corner(key, 2, 2);
        double u = across - half * Math.clamp(lane + .3 * (ValueNoise.corner(key, 2, 0) - .5), -.6, .6);
        double wide = Math.max(2, half * (.28 + .3 * ValueNoise.corner(key, 2, 1))) * (u < 0 ? skew : 2 - skew);
        double reach = Math.min(RiverTable.ROW_BLOCKS, 2 + .08 * half + 1.2 * ValueNoise.corner(key, 2, 3));
        double wear = .84 + .32 * ValueNoise.along(key + 19, across / 2.5);
        return Math.min(RiverTable.ROW_BLOCKS, reach * wear) * Planform.smooth(1.25 * (1 - Math.abs(u) / wide)) * Planform.smooth(edge / 2);
    }

    // The high spine continues upstream into a broken shelf. Its lower
    // shoulder is offset to the other side of the deepest water. A lip
    // keeps one of them, both or none.
    static int ledge(int key, double half, double lane, double across, double run) {
        if (half < 8 || Math.abs(across) < 2 || run > 5 || run < -10) return 0;
        double divide = rib(key, lane);
        boolean main = across * divide > 0;
        if (ValueNoise.corner(key, main ? 6 : 7, 2) > (main ? .6 : .45)) return 0;
        double place = ValueNoise.corner(key, 1, 3);
        double centre = main ? divide * (.85 + .35 * place) : -Math.copySign(.5 + .26 * place, divide);
        double length = (main ? 5.5 : 3.6) + ValueNoise.corner(key, main ? 3 : 5, 1) * 1.6;
        double v = (run + (main ? 2.5 : .7)) / length;
        double u = across - centre * half + (main ? .31 : -.26) * run;
        double w = Math.min(main ? 3.8 : 2.6, half * (main ? .21 : .14));
        double d = u * u / (w * w) + v * v;
        if (d < .76 && run < 1) return d < .28 && main ? StepFront.BOULDER : RiffleFront.SHOAL;
        if (d < 1.35) return StepFront.ROCK;
        return d < 2 ? StepFront.GRAVEL : 0;
    }
}
