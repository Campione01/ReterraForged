package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** One int per lattice node, where nearly all nodes have the same value. Storage and threads as in {@link SparseWords}. */
public final class SparseIds extends SparseWords {
    /** Every node starts with the common value. */
    public SparseIds(int size, int common) { super(size, common); }

    public int get(int node) { return word(node); }

    public void set(int node, int value) { word(node, value); }
}
