package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Optional attempt-owned backing for the immutable directed contact columns. */
public interface AdaptiveArcStorage {
    int READ_BLOCK_EDGES = 512;

    /** Upper bound on this adapter's heap workspace, including transfer buffers and integrity metadata. */
    long workspaceBytes();

    /** Natural power-of-two read unit. Existing adapters use the original 512-edge window. */
    default int readBlockEdges() { return READ_BLOCK_EDGES; }

    /**
     * Appends one full page, starting at zero and continuing immediately after each accepted page.
     * The arrays may be reused after return. False declines this and all subsequent pages.
     * Every acknowledged page must remain exactly readable for the life of the preparation.
     */
    boolean append(int firstEdge, int[] other, int[] geometry, float[] elevation);

    /** Reads all three raw columns into equally sized arrays inside the acknowledged prefix. */
    void read(int firstEdge, int[] other, int[] geometry, float[] elevation);

    /** Locked raw pages with absolute, read-only windows for the lifetime of a solve.
     * Each block of 64 triples is prefixed by its first edge ID and ends with a CRC32C.
     * Only the coordinator opens or releases windows, outside concurrent traversals. */
    interface Windowed extends Packed, AutoCloseable {
        /** Null before the first view if the provider only supports copying. */
        java.nio.ByteBuffer verifiedWindow(int firstEdge, int edgeCount);
        void releaseWindows();
        @Override void close();
    }

    /** Bulk transfer of authenticated records. The three original 32-bit words per edge are big endian. */
    interface Packed extends AdaptiveArcStorage {
        void readPacked(int firstEdge, int edgeCount, byte[] destination);

        /** Identifies the native allocator's typed refusal for an optional in-heap projection. */
        default boolean projectionShortage(RuntimeException failure) { return false; }
    }
}
