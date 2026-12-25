package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

/**
 * A landmass could not be computed here and now: not enough heap, a terrain table that differs in this session, an I/O failure,
 * a closed overlay. It says nothing about the world, so nothing is remembered: the request fails, and the next request for the
 * landmass computes again. Terrain is never generated as if the landmass had RTF's own rivers.
 */
public final class LandmassUnavailableException extends RuntimeException {
	private static final long serialVersionUID = 1L;
	private final long requiredHeapBytes;

	public LandmassUnavailableException(String message) {
		this(message, null, -1);
	}

	public LandmassUnavailableException(String message, Throwable cause) {
		this(message, cause, -1);
	}

	private LandmassUnavailableException(String message, Throwable cause, long requiredHeapBytes) {
		super(message, cause);
		this.requiredHeapBytes = requiredHeapBytes;
	}

	/** A memory preflight refused: the request may be tried once more when free heap, read again, covers requiredHeapBytes. */
	public static LandmassUnavailableException memory(String message, long requiredHeapBytes, Throwable cause) {
		if (requiredHeapBytes < 0) throw new IllegalArgumentException("Negative heap requirement");
		return new LandmassUnavailableException(message, cause, requiredHeapBytes);
	}

	public boolean memoryRefusal() {
		return this.requiredHeapBytes >= 0;
	}

	/** -1 unless this is a {@link #memoryRefusal()}. */
	public long requiredHeapBytes() {
		return this.requiredHeapBytes;
	}
}
