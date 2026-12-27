package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Locale;

/** Classify each interval once, by the furthest step reached on either bank or on each side independently. */
final class LeveeLength {
    static final byte FLAT = 1, OUTER = 2, SUPPORT = 3, ENDS = 4, GAPS = 5, CREST = 6;
    private final byte[] stage;

    LeveeLength(int count) { stage = new byte[2 * count]; }

    int intervals() { return stage.length / 2; }

    void merge(LeveeLength other) {
        for (int i = 0; i < stage.length; i++) reach(i, other.stage[i]);
    }

    void reach(int side, byte step) {
        if (stage[side] < step) stage[side] = step;
    }

    void report(double spacing) {
        int[] bins = new int[CREST + 1], sides = new int[CREST + 1];
        for (int i = 0; i < stage.length; i += 2) {
            bins[Math.max(stage[i], stage[i + 1])]++;
            sides[stage[i]]++;
            sides[stage[i + 1]]++;
        }
        print("river", bins, spacing / 1000);
        print("bank", sides, spacing / 1000);
    }

    private static void print(String unit, int[] counts, double scale) {
        int flat = 0;
        for (int i = FLAT; i <= CREST; i++) flat += counts[i];
        int outer = flat - counts[FLAT];
        System.err.printf(Locale.ROOT, "RTF_LEVEE_LOSS unit=%s flat=%.3f inner=%.3f outer=%.3f support=%.3f "
            + "ends=%.3f gaps=%.3f drainage=%.3f budget=0 crest=%.3f coverage=%.4f%n", unit, flat * scale,
            counts[FLAT] * scale, outer * scale, counts[OUTER] * scale, counts[SUPPORT] * scale, counts[ENDS] * scale,
            counts[GAPS] * scale, counts[CREST] * scale, (double) counts[CREST] / Math.max(1, outer));
    }
}
