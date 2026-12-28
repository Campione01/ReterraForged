package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.util.BitSet;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.Objects;
import java.util.concurrent.CancellationException;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.HeapReservations;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.FailureKind;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.MemoryWaiter;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/**
 * Where the lazy overlay gets its landmasses. A source locates them without solving by {@link #locate} or {@link #discoverCell},
 * and {@link #compute} solves one. The results are pure functions of the world (seed, preset, settings) and, for a computation,
 * of the node budget and solver profile. The overlay serializes discovery and computes once per landmass at a time.
 */
public interface LandmassSource extends AutoCloseable {

	/**
	 * A landmass before it is computed: its id (32 lower-case hex digits, the name its files and its store entry carry), its
	 * canonical start (the packed grid node), its identity land, and the reason when the world itself
	 * rules it out (then it is never computed and keeps RTF's own rivers). Id and start name the same landmass from every node
	 * of it, in every session.
	 */
	record Plan(String id, long start, CoarseMask coarseLand, @Nullable Refused refusal, @Nullable HydrologyDomainDescriptor identity) {
		public Plan(String id, long start, CoarseMask coarseLand, @Nullable Refused refusal) {
			this(id, start, coarseLand, refusal, null);
		}

		public Plan {
			if (!LandmassEntry.isDomainId(id)) {
				throw new IllegalArgumentException("Not a landmass id: " + id);
			}
			Objects.requireNonNull(coarseLand, "coarseLand");
			if (identity != null && (!id.equals(identity.id().value()) || coarseLand.spacing() != identity.coarseSpacing())) {
				throw new IllegalArgumentException("Landmass plan does not match its identity: " + id);
			}
		}

		public int startBlockX() {
			return this.identity != null ? this.identity.canonicalAnchorX() : CoarseMask.unpackX(this.start) * CoarseLandBitmap.SPACING;
		}

		public int startBlockZ() {
			return this.identity != null ? this.identity.canonicalAnchorZ() : CoarseMask.unpackZ(this.start) * CoarseLandBitmap.SPACING;
		}

		public @Nullable LandmassKind identityKind() {
			return this.identity == null ? null : this.identity.canonicalKind().orElse(null);
		}
	}

	/** Exact row-major block ownership; each run ends at the next start, or at cellSize squared. */
	record ExactOwnership(int cellSize, int[] starts, String[] owners, boolean[] regularSeaSuppression, @Nullable BitSet unattachedRuns) {
		/** Legacy 256-cell block count. */
		public static final int BLOCKS = CoarseLandBitmap.SPACING * CoarseLandBitmap.SPACING;

		public ExactOwnership(int[] starts, String[] owners) {
			this(CoarseLandBitmap.SPACING, starts, owners);
		}

		public ExactOwnership(int cellSize, int[] starts, String[] owners) {
			this(cellSize, starts, owners, new boolean[Objects.requireNonNull(starts, "starts").length]);
		}

		public ExactOwnership(int cellSize, int[] starts, String[] owners, boolean[] regularSeaSuppression) {
			this(cellSize, starts, owners, regularSeaSuppression, null);
		}

		public ExactOwnership {
			validateCellSize(cellSize);
			Objects.requireNonNull(starts, "starts");
			Objects.requireNonNull(owners, "owners");
			Objects.requireNonNull(regularSeaSuppression, "regularSeaSuppression");
			if (starts.length == 0 || starts.length != owners.length || starts.length != regularSeaSuppression.length || starts[0] != 0) {
				throw new IllegalArgumentException("Exact ownership runs must begin at block zero and name every run");
			}
			starts = starts.clone();
			owners = owners.clone();
			regularSeaSuppression = regularSeaSuppression.clone();
			if (unattachedRuns != null) {
				if (unattachedRuns.length() > starts.length) throw new IllegalArgumentException("Unattached run outside ownership");
				unattachedRuns = unattachedRuns.isEmpty() ? null : (BitSet) unattachedRuns.clone();
			}
			for (int i = 0; i < starts.length; i++) {
				if (starts[i] < 0 || starts[i] >= cellSize * cellSize || i > 0 && starts[i] <= starts[i - 1]) {
					throw new IllegalArgumentException("Exact ownership run starts must increase inside the cell");
				}
				String owner = owners[i];
				if (owner != null && !CellDiscovery.UNOWNED.equals(owner) && !LandmassEntry.isDomainId(owner)) {
					throw new IllegalArgumentException("Invalid exact owner: " + owner);
				}
				if (regularSeaSuppression[i] && (owner == null || CellDiscovery.UNOWNED.equals(owner))) {
					throw new IllegalArgumentException("Coarse SEA suppression requires an explicit owner");
				}
				if (unattachedRuns != null && unattachedRuns.get(i)
					&& (regularSeaSuppression[i] || owner == null || CellDiscovery.UNOWNED.equals(owner))) {
					throw new IllegalArgumentException("Unattached hillslope requires an explicit land owner");
				}
			}
		}

		/** Null retains regular ownership, empty retains base terrain, and an id exclusively selects its plan. */
		public static ExactOwnership fromBlocks(String[] blocks) {
			return fromBlocks(CoarseLandBitmap.SPACING, blocks);
		}

		public static ExactOwnership fromBlocks(int cellSize, String[] blocks) {
			return fromBlocks(cellSize, blocks, new boolean[Objects.requireNonNull(blocks, "blocks").length]);
		}

		/** Suppression flags follow runs, independently of the exclusive owner; true retains the union of coarse candidates. */
		public static ExactOwnership fromBlocks(int cellSize, String[] blocks, boolean[] regularSeaSuppression) {
			return fromBlocks(cellSize, blocks, regularSeaSuppression, null);
		}

		/** A distant witness selects its named owner only if its opened product records the exact hillslope. */
		public static ExactOwnership fromBlocks(int cellSize, String[] blocks, boolean[] regularSeaSuppression,
			@Nullable BitSet unattachedBlocks) {
			validateCellSize(cellSize);
			Objects.requireNonNull(blocks, "blocks");
			Objects.requireNonNull(regularSeaSuppression, "regularSeaSuppression");
			if (blocks.length != cellSize * cellSize || regularSeaSuppression.length != blocks.length
				|| unattachedBlocks != null && unattachedBlocks.length() > blocks.length) {
				throw new IllegalArgumentException("Exact ownership and suppression require every cell block");
			}
			int count = 1;
			for (int i = 1; i < blocks.length; i++) {
				if (startsRun(blocks, regularSeaSuppression, unattachedBlocks, i)) count++;
			}
			int[] starts = new int[count];
			String[] owners = new String[count];
			boolean[] suppression = new boolean[count];
			BitSet unattached = unattachedBlocks == null ? null : new BitSet();
			for (int i = 0, run = 0; i < blocks.length; i++) {
				if (i > 0 && !startsRun(blocks, regularSeaSuppression, unattachedBlocks, i)) continue;
				starts[run] = i;
				owners[run] = blocks[i];
				if (unattachedBlocks != null && unattachedBlocks.get(i)) unattached.set(run);
				suppression[run++] = regularSeaSuppression[i];
			}
			return new ExactOwnership(cellSize, starts, owners, suppression, unattached);
		}

		private static boolean startsRun(String[] owners, boolean[] suppression, @Nullable BitSet unattached, int at) {
			return !Objects.equals(owners[at - 1], owners[at]) || suppression[at - 1] != suppression[at]
				|| unattached != null && unattached.get(at - 1) != unattached.get(at);
		}

		public static ExactOwnership constant(int cellSize, @Nullable String owner) {
			return new ExactOwnership(cellSize, new int[] {0}, new String[] {owner});
		}

		public int blockCount() { return this.cellSize * this.cellSize; }

		private static void validateCellSize(int cellSize) {
			if (cellSize != 16 && cellSize != CoarseLandBitmap.SPACING) {
				throw new IllegalArgumentException("Discovery cell size must be 16 or 256 blocks");
			}
		}

		@Override public int[] starts() { return this.starts.clone(); }
		@Override public String[] owners() { return this.owners.clone(); }
		@Override public boolean[] regularSeaSuppression() { return this.regularSeaSuppression.clone(); }
		@Override public @Nullable BitSet unattachedRuns() { return this.unattachedRuns == null ? null : (BitSet) this.unattachedRuns.clone(); }
	}

	/** Complete plans and optional ownership. Exact block runs take precedence; corner overrides retain legacy test callers. */
	record CellDiscovery(List<Plan> plans, @Nullable String[] overrides, @Nullable ExactOwnership exactOwnership) {
		public static final int OVERRIDE_SPACING = 16;
		public static final int OVERRIDE_SIDE = CoarseLandBitmap.SPACING / OVERRIDE_SPACING + 1;
		public static final String UNOWNED = "";

		public CellDiscovery(List<Plan> plans, @Nullable String[] overrides) {
			this(plans, overrides, null);
		}

		public CellDiscovery {
			plans = List.copyOf(plans);
			if (overrides != null) {
				if (exactOwnership != null && exactOwnership.cellSize() != CoarseLandBitmap.SPACING) {
					throw new IllegalArgumentException("Corner overrides are only defined for 256-block cells");
				}
				if (overrides.length != OVERRIDE_SIDE * OVERRIDE_SIDE) throw new IllegalArgumentException("Invalid cell override grid");
				overrides = overrides.clone();
				boolean explicit = false;
				for (String id : overrides) {
					if (id == null) continue;
					explicit = true;
					if (!UNOWNED.equals(id) && !LandmassEntry.isDomainId(id)) throw new IllegalArgumentException("Invalid override owner: " + id);
				}
				if (!explicit) overrides = null;
			}
		}

		/** Row-major corner sites, from local 0 to 256 inclusive. Null selects normal ownership; empty selects base terrain. */
		@Override
		public @Nullable String[] overrides() {
			return this.overrides == null ? null : this.overrides.clone();
		}
	}

	/** What one computation is given and has to watch. */
	interface Work {
		/**
		 * Whether neither a chunk nor a player waits for this landmass and nobody has asked for it by hand. Such work begins only with room for
		 * what it is expected to need.
		 */
		default boolean background() { return false; }

		/** Who waits for this computation now. */
		default MemoryWaiter waiter() { return MemoryWaiter.NOBODY; }

		/** Solve ordinal for this island, including retries in later flights. */
		default int attemptNumber() { return 1; }

		/** Memory waits already spent parked in this flight. */
		default long parkedNanos() { return 0L; }

		/** The node budget the lattice is planned with: the exploration quality when the computation started. */
		int nodeBudget();

		/** The solver selected at the same time as the node budget. */
		default ComputationProfile profile() {
			return ComputationProfile.STANDARD;
		}

		/** The threads the computation may use now; a source that cannot follow a change reads it once. */
		int workers();

		/** Monotonic clock for estimating work, excluding any scheduler-confirmed suspension. */
		default long activeNanos() {
			return System.nanoTime();
		}

		/**
		 * Polls the live worker allowance, or zero while workers should drain for suspension. Only the computation's coordinator
		 * may pass true, after every worker task has drained; that call may suspend the same computation in place. The default
		 * preserves a source's cancellation-only behavior.
		 */
		default int checkpoint(boolean await) {
			if (this.cancelled()) {
				throw new CancellationException("The landmass computation was stopped");
			}
			return this.workers();
		}

		/** Java thread priority for this computation, separate from {@link LandmassPriority}. */
		default int threadPriority() {
			return Thread.NORM_PRIORITY - 1;
		}

		/** True once the computation should stop: it then ends with a CancellationException and leaves nothing behind. */
		boolean cancelled();

		/** The stage the computation is in and how far the whole of it has come, 0 to 1. */
		void progress(String stage, double fraction);

		/** Full-mode clients can also display the stage fraction and the remaining time. */
		default void progress(FluvialPreparationProgress event) {
			progress(event.stage().name(), event.totalProgress());
		}

		/** A computation nobody stops or watches. */
		static Work of(int nodeBudget, int workers) {
			return of(nodeBudget, workers, Thread.NORM_PRIORITY - 1);
		}

		static Work of(int nodeBudget, int workers, int threadPriority) {
			if (threadPriority < Thread.MIN_PRIORITY || threadPriority > Thread.MAX_PRIORITY) {
				throw new IllegalArgumentException("Not a Java thread priority: " + threadPriority);
			}
			return new Work() {
				@Override
				public int nodeBudget() {
					return nodeBudget;
				}

				@Override
				public int workers() {
					return workers;
				}

				@Override
				public int threadPriority() {
					return threadPriority;
				}

				@Override
				public boolean cancelled() {
					return false;
				}

				@Override
				public void progress(String stage, double fraction) {
				}
			};
		}
	}

	/** What a computation gives: a solved landmass, or the world's refusal. Both are final for the world. */
	sealed interface Outcome permits Computed, Refused {
	}

	/** The time a computation took, as the preparation reports it; all zero when it reports none. */
	record Timing(long prepareMillis, long sampleMillis, long solveMillis, long writeMillis, long verifyMillis) {
		public static final Timing NONE = new Timing(0L, 0L, 0L, 0L, 0L);
	}

	/**
	 * A solved landmass, in memory: its stored form with the solver's content hash, the hash of the sampled input it was solved
	 * from, whether its lattice encloses it, and the RTF continents of its land (RealisticFluvialOverlay.continentKey, strictly
	 * ascending). A {@link LandmassKeeper} makes it durable and builds the read layer.
	 */
	record Computed(StoredForm stored, ArtifactFingerprint storedFormHash, ArtifactFingerprint inputContentHash, boolean enclosed, long[] riverContinents,
		Timing timing, List<ArtifactKey> geometry, @Nullable RillPlan rills, ComputationProfile profile) implements Outcome {
		public Computed {
			Objects.requireNonNull(stored, "stored");
			Objects.requireNonNull(storedFormHash, "storedFormHash");
			Objects.requireNonNull(inputContentHash, "inputContentHash");
			Objects.requireNonNull(riverContinents, "riverContinents");
			Objects.requireNonNull(timing, "timing");
			Objects.requireNonNull(profile, "profile");
			geometry = List.copyOf(geometry);
		}

		public Computed(StoredForm stored, ArtifactFingerprint storedFormHash, ArtifactFingerprint inputContentHash, boolean enclosed,
			long[] riverContinents, Timing timing) {
			this(stored, storedFormHash, inputContentHash, enclosed, riverContinents, timing, List.of());
		}

		public Computed(StoredForm stored, ArtifactFingerprint storedFormHash, ArtifactFingerprint inputContentHash, boolean enclosed,
			long[] riverContinents, Timing timing, List<ArtifactKey> geometry) {
			this(stored, storedFormHash, inputContentHash, enclosed, riverContinents, timing, geometry, null, ComputationProfile.STANDARD);
		}
	}

	/** Only a typed solve refusal may switch profiles. Discovery and stored decisions are final. */
	record Refused(String kind, String detail, @Nullable FailureKind solverFailure) implements Outcome {
		public Refused(String kind, String detail) {
			this(kind, detail, null);
		}
	}

	/**
	 * Every landmass whose coarse land can contain the coarse land node (gridX, gridZ), each with its whole coarse land. The
	 * answer for one node never changes, and two nodes of one landmass name it by the same id and start.
	 */
	List<Plan> locate(int gridX, int gridZ);

	/** A source whose coarse LAND sites identify their owners without deciding the surrounding cells. */
	@FunctionalInterface
	interface CoarseHints {
		List<Plan> locate(int gridX, int gridZ, BooleanSupplier discarded, @Nullable Runnable beforeTerrainSample);
	}

	default @Nullable CoarseHints coarseHints() { return null; }

	/** The stable FAST preference of the terrain preset from which the source was made. */
	default boolean presetFastMode() {
		return false;
	}

	/** Passive discovery-time check for a full product which may already carry exact hillslope ownership. */
	default boolean hasStoredStandard(String domainId) { return false; }

	/** The account of the memory its computations take. The overlay judges their refusals, and waits for room, on the same one. */
	default HeapReservations reservations() {
		return HeapReservations.shared();
	}

	/** How many workers may sample terrain for this source's lookups (the overlay passes its waiting-worker limit); ignored by default. */
	default void samplingWorkers(int workers) {
	}

	default boolean supportsCellDiscovery() {
		return false;
	}

	/** World-aligned discovery cell side. Sources without cell discovery always retain the legacy 256-block traversal. */
	default int discoveryCellSize() {
		return CoarseLandBitmap.SPACING;
	}

	/** Locates all plans relevant to the cell, including the reach for its sea rules, without computing any of them. */
	/** Optional idle discovery may abandon a lookup, and meter its terrain sampling without changing the answer. */
	default CellDiscovery discoverCell(int cellX, int cellZ, int reachBlocks, BooleanSupplier discarded) {
		if (discarded.getAsBoolean()) throw new java.util.concurrent.CancellationException("Landmass discovery lost admission");
		return this.discoverCell(cellX, cellZ, reachBlocks);
	}

	default CellDiscovery discoverCell(int cellX, int cellZ, int reachBlocks, BooleanSupplier discarded, Runnable beforeTerrainSample) {
		beforeTerrainSample.run();
		return this.discoverCell(cellX, cellZ, reachBlocks, discarded);
	}

	default CellDiscovery discoverCell(int cellX, int cellZ, int reachBlocks) {
		throw new UnsupportedOperationException("This source locates only by coarse land node");
	}

	/**
	 * Explicitly opts into live-worker checkpoints and suspend-in-place scheduling. True only when the complete computation
	 * honors {@link Work#checkpoint(boolean)}, including the drained-coordinator rule; existing sources keep restart semantics.
	 */
	default boolean supportsInPlaceSuspension() {
		return false;
	}

	/**
	 * Asked by the overlay after {@link #locate} or {@link #discoverCell} threw {@code refused}, once it holds none of its own
	 * locks: whether the same request may be tried once more. A source may take the shared admission collection here
	 * ({@link raccoonman.reterraforged.world.worldgen.hydrology.preparation.AdmissionCollector}). The default never retries.
	 */
	default boolean admitAgain(LandmassUnavailableException refused) {
		return false;
	}

	/**
	 * Whether {@link #awaitRoom} is there for this refusal. A chunk, an arrival or a tick cannot go on without the answer, so it waits
	 * with that instead of {@link #admitAgain}, and again when the retry is refused.
	 */
	default boolean waitsUntilRoom(LandmassUnavailableException refused) {
		return false;
	}

	/**
	 * Waits, holding nothing, until the memory {@code refused} asks for is there.
	 *
	 * @param waiter who waits for the answer now; the wait ends once nobody does
	 * @param waitNanos the longest wait
	 * @return whether the same request may be tried again; false when it can never fit, the source is closing or the time is over
	 */
	default boolean awaitRoom(LandmassUnavailableException refused, Supplier<MemoryWaiter> waiter, long waitNanos) {
		return admitAgain(refused);
	}

	/**
	 * Runs, on the calling thread, the retry that {@link #admitAgain} allowed for {@code refused}. A source may give the first
	 * lookup of that call the place of the refused one; nothing of it outlives the call, whether the call asks the source anything
	 * or not. The default just runs it.
	 */
	default <T> T retry(LandmassUnavailableException refused, Supplier<T> call) {
		return call.get();
	}

	/**
	 * Whether {@link #admitAgain} for this refusal first waits for other work of this source to end (region floods that hold the
	 * heap). The overlay then tells its wait listener, so a watchdog can leave the wait out as it does a wait for a landmass.
	 */
	default boolean waitsForOtherFloods(LandmassUnavailableException refused) {
		return false;
	}

	/**
	 * Computes the landmass of a plan without a refusal.
	 *
	 * @throws LandmassUnavailableException when this machine or session cannot compute it now (heap, terrain table, I/O): never
	 *         a property of the world, so nothing remembers it
	 * @throws java.util.concurrent.CancellationException when {@link Work#cancelled} asked it to stop
	 */
	Outcome compute(Plan plan, Work work);

	/** Stop accepting work and signal current preparation before the overlay joins its workers. */
	default void cancelPending() {
	}

	/** Stop background geometry writes ahead of vanilla's final chunk save. */
	default void stopBackgroundPublication() {
	}

	@Override
	default void close() {
	}
}
