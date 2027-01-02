package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

/**
 * The dry drainage paths of the full mode. Its solver cuts them one node wide so that every place drains, and marks nothing
 * beside them. Where such a path turns a corner of the lattice each node fades out by itself and stays as a pit in a meadow.
 * They hold no water, so the ground is placed as if they had not been cut. The solver and the rill planner still see them.
 */
final class ThinCuts {
    /** A planned rill within so many node spacings of a node keeps its cut. */
    private static final double RILL_SPACINGS = 1.5;
    /** The node itself among the nine of {@link #around}. */
    static final int CENTRE = 1 << 4;

    private ThinCuts() {}

    /** One bit for each of the 3 x 3 nodes round {@code nearest}, row by row, set where the cut is left out. */
    static int around(FluvialReader r, StoredForm.Tile t, int nearest, RillPlan rills, BlockSample out) {
        boolean planned = rills != null;
        if (out.thinTile == t && out.thinCentre == nearest && out.thinPlanned == planned) return out.thinNodes;
        int nodes = 0;
        // An unmarked node has no share of any cut, whatever lies beside it.
        if (t.flags2 != null && (t.flags2[nearest] & StoredForm.WRITE_SUPPORT) != 0) {
            for (int j = -1, bit = 1; j <= 1; j++) {
                for (int i = -1; i <= 1; i++, bit <<= 1) {
                    int at = nearest + j * StoredForm.EDGE + i;
                    if (thin(t, at) && !(planned && rill(r.h, t, at, rills))) nodes |= bit;
                }
            }
        }
        out.thinTile = t;
        out.thinCentre = nearest;
        out.thinPlanned = planned;
        out.thinNodes = nodes;
        return nodes;
    }

    /**
     * A lowered dry node that no 2 x 2 block of marked nodes holds. Beside a lake or the sea the cut can belong to the shore,
     * and beside two nodes of a river to its bank. A single one is the end of its course.
     */
    static boolean thin(StoredForm.Tile t, int at) {
        int wet = StoredForm.LAKE | StoredForm.OCEAN | StoredForm.CHANNEL;
        if (t.dz[at] >= 0 || (t.flags2[at] & StoredForm.WRITE_SUPPORT) == 0
                || (t.flags[at] & (StoredForm.OWNED | wet)) != StoredForm.OWNED) return false;
        int marked = 0, rivers = 0;
        for (int j = -1, bit = 1; j <= 1; j++) {
            for (int i = -1; i <= 1; i++, bit <<= 1) {
                int k = at + j * StoredForm.EDGE + i;
                if ((t.flags[k] & (StoredForm.LAKE | StoredForm.OCEAN)) != 0) return false;
                if ((t.flags[k] & StoredForm.CHANNEL) != 0 && ++rivers > 1) return false;
                if ((t.flags2[k] & StoredForm.WRITE_SUPPORT) != 0) marked |= bit;
            }
        }
        // The four blocks of 2 x 2 that hold the middle.
        return (marked & 0b000011011) != 0b000011011 && (marked & 0b000110110) != 0b000110110
            && (marked & 0b011011000) != 0b011011000 && (marked & 0b110110000) != 0b110110000;
    }

    private static boolean rill(StoredForm.Header h, StoredForm.Tile t, int at, RillPlan rills) {
        double x = h.originX + (t.tx * StoredForm.TILE - StoredForm.APRON_LO + at % StoredForm.EDGE) * h.spacing;
        double z = h.originZ + (t.tz * StoredForm.TILE - StoredForm.APRON_LO + at / StoredForm.EDGE) * h.spacing;
        double reach = RILL_SPACINGS * h.spacing;
        return rills.touches((int) Math.ceil(x - reach), (int) Math.ceil(z - reach), (int) Math.floor(x + reach), (int) Math.floor(z + reach));
    }
}
