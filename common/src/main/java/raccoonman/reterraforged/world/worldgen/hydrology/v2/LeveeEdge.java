package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Taper distances in grid steps, continuous across stations and neighbouring patches. */
final class LeveeEdge {
    private LeveeEdge() {}

    static double nodes(int seed, double x, double z, double step) {
        return 3 + ValueNoise.at(seed + 223, x / (4 * step), z / (4 * step));
    }

    static double weight(double distance, double fade) {
        return Planform.smooth(distance / fade);
    }

    static double crest(double share) {
        double rest = 1 - share;
        return share + rest * share * (1 + rest * share);
    }
}
