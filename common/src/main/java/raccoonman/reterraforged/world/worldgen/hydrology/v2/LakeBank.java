package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** The rock beneath a moraine and an exposed hillside recover with the same profile. */
final class LakeBank {
    private LakeBank() {}

    static double lowering(int seed, int x, int z, double grade, double height, double distance,
                           double bump, double reach) {
        double rib = Math.clamp(1.15 * ShoreCurve.noise(seed + 91, 0.8 * x + 0.6 * z, 0.8 * z - 0.6 * x, 23)
            + 0.55 * ShoreCurve.noise(seed + 92, x, z, 30) + 0.8 * (grade - 0.58), -1, 1);
        double lip = 2.5 + 1.5 * rib;
        double edge = Math.sqrt(2);
        double run = Math.min(reach - edge, (5 + 0.98 * (height - bump - lip)) * (1.05 - 0.45 * rib));
        double t = Math.clamp((distance - edge) / run, 0, 1);
        double rise = lip + bump / 3 * Math.clamp(distance - edge, 0, 1);
        return (height - rise) * (1 - t * (1.5 - 0.5 * t * t));
    }
}
