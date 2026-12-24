package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * One float per lattice node, where nearly all nodes have the same value. Values are kept and compared by their raw bits. Storage
 * and threads as in {@link SparseWords}.
 */
public final class SparseColumn extends SparseWords {
    /** Every node starts with the common value. */
    public SparseColumn(int size, float common) { super(size, Float.floatToRawIntBits(common)); }

    float common() { return Float.intBitsToFloat(commonWord()); }

    public float get(int node) { return Float.intBitsToFloat(word(node)); }

    public void set(int node, float value) { word(node, Float.floatToRawIntBits(value)); }

    /** Adds to the value of one node, rounded like {@code column[node] += change}. */
    public void add(int node, float change) { set(node, get(node) + change); }
}
