package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Cancellation check and progress callback for a solve. Called from the solving thread only, between stages and steps;
 * the stage names are "exclusion", "conditioning", "erosion", "network", "statistics" and "stored form".
 */
public interface SolveControl {
    /** When this returns true the solve stops at the next check with a {@link java.util.concurrent.CancellationException}. */
    boolean cancelled();

    /** Fraction in [0, 1] of the named stage. */
    void progress(String stage, double fraction);

    /** Coordinator only. Replace the currently borrowed primitive columns, or clear with null.
     * Report only arrays allocated since the last material admission, never existing inputs. */
    default void liveWorkspace(int[] workspace, Object... columns) {}

    /** The corridor grant is separate from the coarse bank. Only one report is live at a time. */
    default void liveIndex(int[] workspace, Object... columns) { liveWorkspace(workspace, columns); }

    /** The epoch is complete. Borrow immutable counts before replacing the published form. */
    default void publicationShape(ChannelNetwork network, int lakes, java.util.List<?> receipts) {}

    /** Coordinator's account for stored river rows and temporary ground work, in bytes. */
    default BlockCompositionAssembly.Lease riverLease() { return BlockCompositionAssembly.Lease.none(); }

    SolveControl NONE = new SolveControl() {
        @Override
        public boolean cancelled() {
            return false;
        }

        @Override
        public void progress(String stage, double fraction) {
        }
    };

    /**
     * A finishing stage could not keep its guarantee and leaves the rest to the stage after it. Called at
     * most once per stage of a solve, with the counts in the message. By default the solve fails. A caller
     * that must go on overrides this and logs the message.
     */
    default void violation(String message) {
        throw new IllegalStateException(message);
    }

    default void check() {
        if (cancelled()) throw new java.util.concurrent.CancellationException("hydrology solve cancelled");
    }

    /** Marks the exceptions with which the owner of a solve refuses it memory. */
    interface MemoryRefusal {}
}
