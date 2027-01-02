package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** A writer's section in the same world-space relief as the river. Signed offset is positive on the right. */
final class MouthBed {
    static final long BYTES = 32 + RiverBedRelief.BYTES;
    private final RiverBedRelief relief = new RiverBedRelief();

    double depth(int x, int z, double offset, double half, double deep, double shore, double wave) {
        if (half <= 1 || deep <= shore) return shore;
        double width = 2 * half;
        // Never divide world coordinates by the moving width. A tenth of a block
        // at the bank would jump several noise cells in a distant mouth.
        double turn = ShoreCurve.noise(67, x, z, 24);
        double line = .32 * (half - 1) * turn;
        double side = offset - line, span = side < 0 ? half + line : half - line;
        double slope = .5 + .48 * ShoreCurve.noise(side < 0 ? 51 : 52, x, z, 19);
        side = RiverBedRelief.wall(side, span, true, deep, slope, wave, 1);
        return relief.depth(x, z, side, span, deep, shore, true, slope, width, 1);
    }

    // Join the table's last pool or riffle to the new section, with zero slope at both ends.
    static double joined(double before, double after, double along, double width) {
        return before + MouthFans.smooth(along / (1.35 * width)) * (after - before);
    }
}
