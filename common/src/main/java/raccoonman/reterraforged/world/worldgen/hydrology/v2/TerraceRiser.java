package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** A dry tread at its stored heights, with a transition centred at half membership. */
final class TerraceRiser {
    private TerraceRiser() {}

    static void apply(StoredForm.Tile tile, int corner, double x, double z, double inverseSpacing,
                      double width, boolean bare, double base, double strength, BlockSample out) {
        int q00 = corner, q01 = corner + 1, q10 = corner + StoredForm.EDGE, q11 = q10 + 1;
        int bits = StoredForm.TERRACE_MASK;
        int l00 = tile.flags2[q00] & bits, l01 = tile.flags2[q01] & bits;
        int l10 = tile.flags2[q10] & bits, l11 = tile.flags2[q11] & bits;
        double w00 = (1.0 - x) * (1.0 - z), w01 = x * (1.0 - z);
        double w10 = (1.0 - x) * z, w11 = x * z;
        double ground = out.height;
        double target = ground;
        double strongest = 0.5;
        for (int level = 1; level <= 2; level++) {
            int a = l00 == level ? 1 : 0, b = l01 == level ? 1 : 0;
            int c = l10 == level ? 1 : 0, d = l11 == level ? 1 : 0;
            double weight = a * w00 + b * w01 + c * w10 + d * w11;
            if (weight <= 0.0) continue;
            if (weight >= strongest) {
                strongest = weight;
                out.terraceLevel = (byte) level;
            }
            double gx = (b - a) * (1.0 - z) + (d - c) * z;
            double gz = (c - a) * (1.0 - x) + (d - b) * x;
            double blend = riser(weight, Math.hypot(gx, gz) * inverseSpacing, width);
            if (blend == 0.0) continue;
            double tread = ((a == 0 ? 0.0 : w00 * elevation(tile, q00, bare))
                          + (b == 0 ? 0.0 : w01 * elevation(tile, q01, bare))
                          + (c == 0 ? 0.0 : w10 * elevation(tile, q10, bare))
                          + (d == 0 ? 0.0 : w11 * elevation(tile, q11, bare))) / weight;
            target = Math.max(target, ground + blend * (tread - ground));
        }
        if (target > ground && strength > 0.0) {
            out.height = TerraceDrainage.blend(ground, target, strength);
            out.correction = out.height - base;
            out.absolute = true;
        }
        if (out.terraceLevel != 0) out.landform = BlockSample.TERRACE;
    }

    static double riser(double weight, double gradient, double width) {
        double span = gradient * width;
        if (span == 0.0) return weight >= 0.5 ? 1.0 : 0.0;
        double x = Math.max(0.0, Math.min(1.0, 0.5 + (weight - 0.5) / span));
        return x * x * (3.0 - 2.0 * x);
    }

    private static double elevation(StoredForm.Tile tile, int index, boolean bare) {
        double z = tile.zFinal[index] * StoredForm.Z_QUANTUM;
        if (bare && tile.landLaid != null) z -= tile.landLaid[index];
        return z;
    }
}
