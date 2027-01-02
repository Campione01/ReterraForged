package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** A constriction on the upper lip, spreading over the ledges into a scour pool. */
record FallGrade(int first, int toe, double start, double stop, double draw, FallGrade next) {
    static long bytes(int vertices, int steps) {
        return steps < 16 ? 0 : 64L * (steps / 16) + AdaptiveLeaves.arrayBytes(8L * (vertices + 2L * steps));
    }

    // Change only the wet width. The bank survey, the contact pins and the
    // landmass index all see the same final profile, including the broad toe.
    void dress(double[] arc, double[] width, double[] lip, double[] foot, double half) {
        double rim = lip[first], bottom = foot[toe], span = bottom - rim;
        if (span < 2) return;
        double w = ChannelNetwork.valueAt(width, arc, rim);
        double approach = Math.min(rim - start, Math.max(7, w));
        double exit = Math.min(stop - bottom, Math.max(14, 1.85 * w));
        if (approach <= 0 || exit <= 2) return;
        double throat = 0.41 + 0.17 * draw;
        double flanks = 0.78 + 0.28 * draw;
        double basin = 1.82 + 0.55 * (1 - draw);
        for (int i = ChannelNetwork.atOrAfter(arc, rim - approach); i < arc.length && arc[i] < bottom + exit; i++) {
            double x = arc[i] - rim, factor;
            if (x < 0) factor = 1 + (throat - 1) * Planform.smooth(1 + x / approach);
            else if (x <= span) factor = throat + (flanks - throat) * Planform.smooth(x / span);
            else {
                double t = (arc[i] - bottom) / exit;
                factor = t < .34 ? flanks + (basin - flanks) * Planform.smooth(t / .34)
                    : basin + (1 - basin) * Planform.smooth((t - .34) / .66);
            }
            width[i] = Math.max(Math.min(width[i], Math.max(2 * half, 2.5)), width[i] * factor);
        }
    }
}
