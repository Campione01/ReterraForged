package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

/** A transient failure. Confirmed demand can retry solve-time memory and arc storage failures with FAST. */
public final class LandmassUnavailableException extends RuntimeException {
	private static final long serialVersionUID = 1L;
	private final long requiredHeapBytes;
	private enum Kind { OTHER, ARC_STORAGE, MEMORY }
	private final Kind kind;

	public LandmassUnavailableException(String message) {
		this(message, null);
	}

	public LandmassUnavailableException(String message, Throwable cause) {
		this(message, cause, -1L, Kind.OTHER);
	}

	private LandmassUnavailableException(String message, Throwable cause, long requiredHeapBytes, Kind kind) {
		super(message, cause);
		this.requiredHeapBytes = requiredHeapBytes;
		this.kind = kind;
	}

	static LandmassUnavailableException arcStorage(String message) {
		return new LandmassUnavailableException(message, null, -1L, Kind.ARC_STORAGE);
	}

	boolean arcStorageFailure() {
		return this.kind == Kind.ARC_STORAGE;
	}

	/** A memory preflight refused: the request may be tried once more when free heap, read again, covers requiredHeapBytes. */
	public static LandmassUnavailableException memory(String message, long requiredHeapBytes, Throwable cause) {
		if (requiredHeapBytes < 0) throw new IllegalArgumentException("Negative heap requirement");
		return new LandmassUnavailableException(message, cause, requiredHeapBytes, Kind.MEMORY);
	}

	/** A typed refusal without an allocation size cannot be used as a free-heap threshold. */
	public static LandmassUnavailableException memory(String message, Throwable cause) {
		return new LandmassUnavailableException(message, cause, -1L, Kind.MEMORY);
	}

	public boolean memoryRefusal() {
		return this.kind == Kind.MEMORY;
	}

	/** -1 when no byte threshold is known, including for a heap forecast. */
	public long requiredHeapBytes() {
		return this.requiredHeapBytes;
	}
}
