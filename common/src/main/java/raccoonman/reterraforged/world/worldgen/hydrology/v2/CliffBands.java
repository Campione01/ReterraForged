package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** The bank strip followed by a world-layer wall and talus profile. */
final class CliffBands {
    private CliffBands() {}

    static double phase(ReadParameters p, int x, int z) {
        return 0.25 * p.layerThickness * (2.0 * ValueNoise.at(5197, x / 512.0, z / 512.0) - 1.0);
    }

    static boolean hard(double y, double phase, double thickness, double share) {
        if (share <= 0.0) return false;
        if (share >= 1.0) return true;
        long layer = layer(y, phase, thickness);
        long h = layer * 0x9e3779b97f4a7c15L + 0xd1b54a32d192ed03L;
        h = (h ^ (h >>> 30)) * 0xbf58476d1ce4e5b9L;
        h = (h ^ (h >>> 27)) * 0x94d049bb133111ebL;
        h ^= h >>> 31;
        return (h >>> 11) * 0x1.0p-53 < share;
    }

    private static long layer(double y, double phase, double thickness) {
        return (long) Math.floor((y - phase) / thickness + 1.0e-9);
    }

    static double line(ReadParameters p, double top, double upper, double far, double reach, double hard, double phase,
                       boolean gorge, double bank) {
        double strip = Math.min(reach, p.sideApron);
        double softBank = Math.max(0.0, p.sideBankSlope);
        double y = top + softBank * Math.min(far, strip);
        if (far <= strip || y >= upper || !(reach > strip)) return Math.min(y, upper);
        double remaining = far - strip;
        if (gorge && bank < 0) remaining *= 1.0 + 0.5 * bank;
        while (y < upper && remaining > 0.0) {
            long k = layer(y, phase, p.layerThickness);
            double bound = Math.min(upper, (k + 1) * p.layerThickness + phase);
            if (!(bound > y)) bound = Math.min(upper, Math.nextUp(y));
            double slope = hard(y, phase, p.layerThickness, hard) ? p.cliffSlope : p.talusSlope;
            double distance = (bound - y) / slope;
            if (remaining < distance) return y + remaining * slope;
            remaining -= distance;
            y = bound;
        }
        return y;
    }
}
