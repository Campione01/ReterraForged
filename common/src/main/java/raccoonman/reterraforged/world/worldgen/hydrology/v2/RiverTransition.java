package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Both sides of a type boundary use the same patches, including across the stream. */
final class RiverTransition {
    private RiverTransition() {}

    // The cover can cross at most two four-block rows, including a short piece at a gorge.
    static int kind(RiverTypes types, int piece, int row) {
        int[] start = types.firstRow();
        while (row < start[piece]) piece--;
        while (piece + 1 < start.length && row >= start[piece + 1]) piece++;
        return types.type()[piece] & 127;
    }

    static double span(double width) {
        return Math.clamp(2 * width, 16, 48);
    }

    static int piece(RiverTable table, int stream, int here, double at, double width, int x, int z) {
        int[] start = table.types.firstRow();
        boolean before = start[here] > table.start[stream];
        boolean after = here + 1 < start.length && start[here + 1] < table.start[stream + 1];
        if (!before && !after) return here;
        // The nearest stored row changes halfway between stations.
        int seam = before && (!after || at + 0.5 - start[here] < start[here + 1] - at - 0.5) ? here : here + 1;
        double distance = (at + 0.5 - start[seam]) * RiverTable.ROW_BLOCKS;
        double span = span(width);
        if (Math.abs(distance) >= 0.5 * span) return here;
        byte[] kind = table.types.type();
        int left = kind[seam - 1] & 127, right = kind[seam] & 127;
        if (left == right || left == RiverTypes.NONE || right == RiverTypes.NONE) return here;
        double patch = ValueNoise.at(997 * left + 37 * right, x / 5.0, z / 5.0);
        return patch < 0.5 + distance / span ? seam : seam - 1;
    }
}
