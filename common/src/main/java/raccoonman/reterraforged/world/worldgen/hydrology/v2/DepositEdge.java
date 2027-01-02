package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** One face into a deposit. Neighbours see the attached bar, never another fill. */
final class DepositEdge {
    enum Face { WATER, RECESS, SHOAL, LAND, BAR, OTHER }

    private DepositEdge() {}

    static boolean near(RiverTable table, int stream, double at, double bank, double across, boolean deposit) {
        if (deposit) return true;
        int i = (int) at, j = Math.min(i + 1, table.start[stream + 1] - 1);
        byte[] bars = across < 0 ? table.barLeft : table.barRight;
        if ((bars[i] | bars[j]) == 0) return false;
        // The shore vote can put water just outside the back of a bar.
        double inward = bank - Math.abs(across);
        return inward >= -1 && inward <= 1 + Math.max(bars[i] & 255, bars[j] & 255) * RiverTable.FINE_BLOCKS;
    }

    static boolean fill(FluvialReader r, int stream, int x, int z, BlockSample out) {
        boolean attached = false;
        int wet = 0;
        for (int i = 0; i < 4; i++) {
            Face face = RiverChoice.face(r, stream, x + FluvialReader.OFFSET_X[i], z + FluvialReader.OFFSET_Z[i], out);
            if (face == Face.OTHER) return false;
            if (face == Face.BAR) attached = true;
            else if (face != Face.LAND && ++wet == 2) return false;
        }
        return attached;
    }

    // Dry grass in the middle of a shallow tongue keeps its seal and height.
    static boolean isolated(FluvialReader r, int stream, int x, int z, BlockSample out) {
        boolean tongue = false;
        for (int i = 0; i < 4; i++) {
            Face face = RiverChoice.face(r, stream, x + FluvialReader.OFFSET_X[i], z + FluvialReader.OFFSET_Z[i], out);
            if (face == Face.OTHER || face == Face.LAND || face == Face.BAR) return false;
            if (face == Face.RECESS || face == Face.SHOAL) tongue = true;
        }
        return tongue;
    }
}
