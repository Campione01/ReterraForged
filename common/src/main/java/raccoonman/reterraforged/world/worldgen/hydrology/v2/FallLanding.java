package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** The lowest lip of a tall flight and the fallen rock in its pool: a rib, rubble under one wall or the other, any of them or none. */
final class FallLanding {
    // As far below the lip as nearLip looks for one, four rows.
    private static final int FARTHEST = 4 * RiverTable.ROW_BLOCKS;

    private FallLanding() {}

    static int stone(FluvialReader r, int stream, int row, double across, BlockSample out) {
        int q = out.waterSegment;
        ChannelVectors v = r.v;
        if (Math.abs(across) < .8 || v.width[q] < 5 || v.width[q] > 30) return 0;
        int start = v.table.start[stream], end = v.table.start[stream + 1];
        if (!nearLip(v.table, start, end, row)) return 0;
        double[] arc = r.arcAt;
        double at = arc[q] + (arc[q + 1] - arc[q]) * out.waterParameter;
        int first = v.start[stream], last = v.start[stream + 1] - 1;
        // Locate the last falling chord, even where the three lips share one run of crest rows.
        while (q + 1 < last && arc[q + 1] <= at + 4) q++;
        for (; q > first && arc[q] >= at - FARTHEST; q--) {
            if (!drop(v, arc, q)) continue;
            if (v.width[q] < 6 || v.width[q] >= 16) return 0;
            for (int i = q + 1; i < last && arc[i] - arc[q] < 10; i++) {
                if (drop(v, arc, i)) return 0;
            }
            for (int i = q - 1; i >= first && arc[q] - arc[i] <= 19; i--) {
                if (!drop(v, arc, i) || v.water[i] - v.water[q + 1] < 15) continue;
                int key = RiverEdges.key(v, first) ^ (q - first);
                double half = .5 * RiverSection.width(v, out.waterSegment, out.waterParameter);
                return apron(key, half, across, at - arc[q]);
            }
            return 0;
        }
        return 0;
    }

    private static boolean drop(ChannelVectors v, double[] arc, int q) {
        return arc[q + 1] - arc[q] <= 1 && v.water[q] - v.water[q + 1] >= 4.5;
    }

    static boolean nearLip(RiverTable rows, int start, int end, int row) {
        for (int i = Math.max(start, row - 4); i <= Math.min(row + 2, end - 1); i++) {
            if (RiverSill.crest(rows, i)) return true;
        }
        return false;
    }

    static int apron(int key, double half, double across, double run) {
        double side = (key & 1) == 0 ? across : -across;
        if (run <= 0) {
            if (ValueNoise.corner(key, 4, 1) > .6) return 0;
            // The rib stops on the high side. Leave a second chute between it and the wall.
            double d = side - Math.max(1.25, (.2 + .16 * ValueNoise.corner(key, 4, 4)) * half) - .08 * run;
            if (side < .8 || side > half - 1.6 || Math.abs(d) > .86 || run < -3.8 + d * d) return 0;
            return Math.abs(d) < .64 && run > -3 ? StepFront.BOULDER : RiffleFront.SHOAL;
        }
        if (run < 4 || Math.abs(side) < Math.max(1.8, .38 * half)) return 0;
        // Opposite walls shed rubble at different stations. The inner toes stay submerged.
        boolean early = side > 0;
        if (ValueNoise.corner(key, 4, early ? 2 : 3) > (early ? .7 : .55)) return 0;
        double along = run - (early ? 4.5 + 7 * ValueNoise.corner(key, 3, 1) : 6.5 + 6.5 * ValueNoise.corner(key, 3, 2));
        double bank = half - Math.abs(side);
        double u = bank - (early ? 1.9 : 1.2) + .34 * along;
        double d = u * u / (early ? 4.8 : 3) + along * along / (early ? 6 : 8);
        double v = bank - 3.4, t = along - (early ? 1.4 : -2.2);
        d = Math.min(d, .35 + .72 * v * v + .5 * t * t);
        if (d < .47) return StepFront.BOULDER;
        if (d < 1.03) return RiffleFront.SHOAL;
        if (d < 1.55) return StepFront.ROCK;
        return d < 2.1 ? StepFront.GRAVEL : 0;
    }
}
