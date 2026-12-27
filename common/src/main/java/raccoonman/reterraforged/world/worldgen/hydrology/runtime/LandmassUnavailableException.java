package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.MemoryNeed;

/** A transient failure. Confirmed demand can answer a certain shortage of memory and an arc storage failure with FAST. */
public final class LandmassUnavailableException extends RuntimeException {
	private static final long serialVersionUID = 1L;
	private final long requiredHeapBytes;
	private final transient MemoryNeed need;
	private enum Kind { OTHER, ARC_STORAGE, MEMORY, MEMORY_TO_OPEN, SERVER_STOPS }
	private final Kind kind;

	public LandmassUnavailableException(String message) {
		this(message, null);
	}

	public LandmassUnavailableException(String message, Throwable cause) {
		this(message, cause, -1L, MemoryNeed.UNKNOWN, Kind.OTHER);
	}

	private LandmassUnavailableException(String message, Throwable cause, long requiredHeapBytes, MemoryNeed need, Kind kind) {
		super(message, cause);
		this.requiredHeapBytes = requiredHeapBytes;
		this.need = need;
		this.kind = kind;
	}

	static LandmassUnavailableException arcStorage(String message) {
		return new LandmassUnavailableException(message, null, -1L, MemoryNeed.UNKNOWN, Kind.ARC_STORAGE);
	}

	boolean arcStorageFailure() {
		return this.kind == Kind.ARC_STORAGE;
	}

	/** The computation or lookup was ended because the server stops ({@link ServerStop}). Nothing is known about the landmass. */
	static LandmassUnavailableException serverStops() {
		return new LandmassUnavailableException("The server stops", null, -1L, MemoryNeed.UNKNOWN, Kind.SERVER_STOPS);
	}

	boolean endedByServerStop() {
		return this.kind == Kind.SERVER_STOPS;
	}

	/** A memory preflight refused: the request may be tried once more when free heap, read again, covers requiredHeapBytes. */
	public static LandmassUnavailableException memory(String message, long requiredHeapBytes, Throwable cause) {
		return memory(message, requiredHeapBytes, new MemoryNeed(requiredHeapBytes, false, false), cause);
	}

	/** As above, for a step whose whole need differs from the heap that has to be free before it is tried again. */
	public static LandmassUnavailableException memory(String message, long requiredHeapBytes, MemoryNeed need, Throwable cause) {
		if (requiredHeapBytes < 0) throw new IllegalArgumentException("Negative heap requirement");
		return new LandmassUnavailableException(message, cause, requiredHeapBytes, need, Kind.MEMORY);
	}

	/** A typed refusal without an allocation size cannot be used as a free-heap threshold. */
	public static LandmassUnavailableException memory(String message, Throwable cause) {
		return new LandmassUnavailableException(message, cause, -1L, MemoryNeed.UNKNOWN, Kind.MEMORY);
	}

	/** The landmass has just been stored, and what this memory refusal was for is only its opening. */
	static LandmassUnavailableException opening(LandmassUnavailableException refusal) {
		return new LandmassUnavailableException("It is stored, but there is no memory to open it: " + refusal.getMessage(), refusal,
			refusal.requiredHeapBytes, refusal.memoryNeed(), Kind.MEMORY_TO_OPEN);
	}

	/** Whether it is stored as this computation has solved it, and nothing has to be computed again. */
	boolean landmassStored() {
		return this.kind == Kind.MEMORY_TO_OPEN;
	}

	public boolean memoryRefusal() {
		return this.kind == Kind.MEMORY || this.kind == Kind.MEMORY_TO_OPEN;
	}

	/** -1 when no byte threshold is known, including for a heap forecast. */
	public long requiredHeapBytes() {
		return this.requiredHeapBytes;
	}

	/** What the refused step needs in all; {@link MemoryNeed#UNKNOWN} when the refusal names no amount or is not one of memory. */
	public MemoryNeed memoryNeed() {
		return this.need == null ? MemoryNeed.UNKNOWN : this.need;
	}
}
