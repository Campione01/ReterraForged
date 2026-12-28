package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RasterTileCache.arrayBytes;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.LongSupplier;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RillPlanArtifact;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CoarseLand;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.PreparedLandmass;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoredLandmassException;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.AdmissionCollector;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.CommitGrant;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.HeapReservations;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.MemoryNeed;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers;

/**
 * Keeps landmasses in the world's {@link LandmassStore}.
 * <ul>
 * <li>A landmass the store has committed is opened from it, index-only, and never computed again; one the store has committed
 * as left to RTF's own rivers keeps them.</li>
 * <li>A computed landmass is committed before it is returned, so nothing reads a landmass that a crash could lose. A refusal of
 * the world is committed likewise; a failure of the machine never comes here.</li>
 * <li>The store recovers its recorded commits before recall. Legacy orphaned files can still be completed by replaying the
 * computation that wrote them. When a replay gives other files, the store refuses ({@link Conflict}).</li>
 * <li>A canonical landmass with confirmed corrupt explored files can be cleared by the store and computed again. Anything the
 * store cannot safely reset keeps RTF's own rivers ({@link Kept#damaged}); nothing is written over it.</li>
 * </ul>
 */
public final class StoredLandmassKeeper implements LandmassKeeper {
	@Override
	public boolean canRecallEvicted() {
		return true;
	}

	private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");

	private final LandmassStore store;
	private final int cacheTiles;
	private final AdmissionCollector admission;
	private final LongSupplier freeHeap;
	private final LongAdder opened = new LongAdder(), committed = new LongAdder(), completed = new LongAdder(), refused = new LongAdder(), damaged = new LongAdder();

	/** @param cacheTiles decoded raster tiles each opened landmass may hold */
	public StoredLandmassKeeper(LandmassStore store, int cacheTiles) {
		this(store, cacheTiles, AdmissionCollector.shared(), AdmissionCollector::freeHeap);
	}

	/** Test hook: the admission collection and the free-heap reading after an entry read's refusal. */
	StoredLandmassKeeper(LandmassStore store, int cacheTiles, AdmissionCollector admission, LongSupplier freeHeap) {
		if (cacheTiles < 1) {
			throw new IllegalArgumentException("A landmass keeps at least one tile");
		}
		this.store = Objects.requireNonNull(store, "store");
		this.cacheTiles = cacheTiles;
		this.admission = Objects.requireNonNull(admission);
		this.freeHeap = Objects.requireNonNull(freeHeap);
	}

	public LandmassStore store() {
		return this.store;
	}

	/** Landmasses opened from entries the store already had. */
	public long opened() {
		return this.opened.sum();
	}

	/** Landmasses computed in this session and committed. */
	public long committed() {
		return this.committed.sum();
	}

	/** Of those, landmasses whose raster a writer had left behind and this commit completed. */
	public long completed() {
		return this.completed.sum();
	}

	/** Refusals of the world committed in this session. */
	public long refused() {
		return this.refused.sum();
	}

	/** Landmasses whose entry or files could not be used. */
	public long damaged() {
		return this.damaged.sum();
	}

	@Override
	public @Nullable Kept recall(LandmassSource.Plan plan) throws IOException {
		return this.recallForComputation(plan).kept();
	}

	@Override
	public Recall recallForComputation(LandmassSource.Plan plan) throws IOException {
		return this.recall(plan, this.lookup(plan.id()), plan.identity() != null);
	}

	@Override
	public boolean keeps(LandmassSource.Plan plan) throws IOException {
		return this.lookup(plan.id()).state() == LandmassStore.State.COMMITTED;
	}

	/** Review B m7: retry a heap-refused entry read after the shared collection, outside the store's locks. */
	private LandmassStore.Lookup lookup(String domainId) throws IOException {
		try {
			try {
				return this.store.lookup(domainId);
			} catch (LandmassStore.MemoryRefusedException refused) {
				if (this.admission.reread(this.freeHeap, refused.requiredBytes()) < refused.requiredBytes()) throw refused;
				return this.store.lookup(domainId);
			}
		} catch (LandmassStore.MemoryRefusedException refused) {
			throw LandmassUnavailableException.memory(refused.getMessage(), refused.requiredBytes(), refused);
		}
	}

	// Store readers can wrap a typed shortage in an I/O or damage report. Do not let the
	// outer exception authorize repair, replace an artifact, or settle an island.
	private static @Nullable Shortfall shortfall(Throwable failure) {
		for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
			if (cause instanceof LandmassUnavailableException unavailable && unavailable.requiredHeapBytes() >= 0) {
				return new Shortfall(unavailable.requiredHeapBytes(), unavailable.memoryNeed());
			}
			if (cause instanceof HeapReservations.Shortage shortage) return new Shortfall(shortage.required(), shortage.need());
			if (cause instanceof FluvialPreparationRefusedException refused && refused.kind() == FluvialPreparationRefusedException.Kind.NOT_ENOUGH_MEMORY) {
				var original = refused.canonicalRefusal();
				if (original != null && original.memory() != null) return new Shortfall(original.memory().requiredBytes(), original.memory().need());
				if (refused.memory() != null) {
					long bytes = Math.multiplyExact(refused.memory().requiredMiB(), 1L << 20);
					return new Shortfall(bytes, new MemoryNeed(bytes, true, false));
				}
			}
			if (cause instanceof LandmassStore.MemoryRefusedException refused) return Shortfall.ofRead(refused.requiredBytes());
			if (cause instanceof LandmassStore.NotEnoughMemoryException refused) return Shortfall.ofRead(refused.requiredBytes());
			if (cause instanceof GeodesicOwnershipStore.MemoryRefusedException refused) return Shortfall.ofRead(refused.requiredBytes());
		}
		return null;
	}

	private record Shortfall(long requiredBytes, MemoryNeed need) {
		/** The readers of stored files compare with free heap alone. */
		static Shortfall ofRead(long bytes) { return new Shortfall(bytes, new MemoryNeed(bytes, false, false)); }
	}

	static LandmassUnavailableException unavailable(String message, Throwable failure) {
		if (!LandmassStore.isMemoryFailure(failure)) return new LandmassUnavailableException(message, failure);
		return memoryFailure(message, failure);
	}

	private static LandmassUnavailableException memoryFailure(String message, Throwable failure) {
		var shortfall = shortfall(failure);
		return shortfall == null ? LandmassUnavailableException.memory(message, failure)
			: LandmassUnavailableException.memory(message, shortfall.requiredBytes(), shortfall.need(), failure);
	}

	static void checkMemoryFailure(Throwable failure) {
		if (LandmassStore.isMemoryFailure(failure)) throw memoryFailure(failure.getMessage(), failure);
	}

	Recall recall(LandmassSource.Plan plan, LandmassStore.Lookup found, boolean repair) throws IOException {
		return switch (found.state()) {
			case ABSENT -> new Recall(null, false);
			case ORPHANED -> new Recall(Kept.orphan(), false);
			case DAMAGED -> this.recallDamaged(plan, found.failure(), repair);
			case COMMITTED -> this.recallCommitted(plan, found.entry(), repair);
		};
	}

	private Recall recallCommitted(LandmassSource.Plan plan, LandmassEntry entry, boolean repair) throws IOException {
		var expected = plan.identity();
		var found = entry.descriptor();
		if ((expected == null) != (found == null) || expected != null && (!expected.id().equals(found.id())
			|| expected.contentHash() != found.contentHash() || plan.coarseLand().spacing() != found.coarseSpacing())) {
			return new Recall(this.damaged(plan, new StoredLandmassException(plan.id(), StoredLandmassException.Reason.CONFLICT,
				StoredLandmassException.Part.ENTRY, "the committed landmass has different identity metadata", null)), false);
		}
		if (!entry.ready()) {
			return new Recall(new Kept(null, new LandmassSource.Refused(entry.refusalKind(), entry.refusalDetail()), false, true, entry.nodeBudget(), null,
				0L), false);
		}
		try {
			Kept kept = this.open(entry, true, HydrologyWorkers.capacity());
			this.opened.increment();
			return new Recall(kept, false);
		} catch (StoredLandmassException unusable) {
			return this.recallDamaged(plan, unusable, repair && entry.origin() == LandmassEntry.Origin.EXPLORED);
		}
	}

	private Recall recallDamaged(LandmassSource.Plan plan, StoredLandmassException observed, boolean repair) throws IOException {
		checkMemoryFailure(observed);
		if (!repair || observed.reason() != StoredLandmassException.Reason.CORRUPT) {
			return new Recall(this.damaged(plan, observed), false);
		}
		LandmassStore.Lookup rechecked;
		try {
			try {
				rechecked = this.store.prepareRecompute(plan.id(), observed);
			} catch (LandmassStore.MemoryRefusedException refused) {
				// The repair read the entry under the landmass's lock; the shared collection runs here, outside it.
				if (this.admission.reread(this.freeHeap, refused.requiredBytes()) < refused.requiredBytes()) throw refused;
				rechecked = this.store.prepareRecompute(plan.id(), observed);
			}
		} catch (LandmassStore.MemoryRefusedException refused) {
			throw LandmassUnavailableException.memory(refused.getMessage(), refused.requiredBytes(), refused);
		} catch (StoredLandmassException protectedFiles) {
			checkMemoryFailure(protectedFiles);
			return new Recall(this.damaged(plan, protectedFiles), false);
		}
		if (rechecked.state() == LandmassStore.State.ABSENT || rechecked.state() == LandmassStore.State.ORPHANED) {
			LOGGER.warn("The stored REALISTIC landmass {} at {}, {} will be recomputed after a corrupt {}: {}", plan.id(), plan.startBlockX(), plan.startBlockZ(),
				observed.part(), observed.detail());
			return new Recall(rechecked.state() == LandmassStore.State.ORPHANED ? Kept.orphan() : null, true);
		}
		return this.recall(plan, rechecked, false);
	}

	/** Test hook: without waiting out a shortage. */
	LandmassPreparation.Readback reserveReadback(HeapReservations account, String domainId, LandmassSource.Computed computed, Runnable releaseCaches) {
		return LandmassPreparation.reserveReadback(account, publicationBytes(computed, this.store.hasEntry(domainId)), this.freeHeap, this.admission,
			releaseCaches);
	}

	LandmassPreparation.Readback reserveReadback(HeapReservations account, String domainId, LandmassSource.Computed computed, Runnable releaseCaches,
		LandmassSource.Work work, CommitGrant grant) {
		return grant.readback(account, publicationBytes(computed, this.store.hasEntry(domainId)), this.freeHeap, this.admission,
			releaseCaches, work::cancelled, work::waiter);
	}

	/**
	 * The room for writing a landmass and checking the files, in bytes of heap. What the opening needs beyond it is asked for when the
	 * files are there: {@link #openingBytes}.
	 *
	 * @param entryThere whether the store already has an entry of the landmass, which somebody else wrote since the solve began
	 */
	static long publicationBytes(LandmassSource.Computed computed, boolean entryThere) {
		// The product stays live alongside the largest scratch space through commit.
		var form = computed.stored();
		var raster = RasterContainer.actualPublicationBytes(form, LandmassStore.LIMITS);
		var vectors = StoredFormFiles.actualPublicationBytes(form, LandmassStore.LIMITS);
		long write = Math.max(raster.write(), vectors.write());
		if (!computed.geometry().isEmpty()) write = Math.max(write, StoredFormFiles.aprioriEnvelopeBytes(LandmassStore.LIMITS));

		// The check of files just written keeps no second copy of tiles or facts. An entry
		// that is there already, of another profile, is read in full instead: verifyContent
		// decodes the vectors first, then all tiles, then hashes the complete form. Only the
		// index survives into the companion write.
		long verify = StoredFormFiles.actualVerificationBytes(form, LandmassStore.LIMITS);
		if (entryThere) {
			long tiles = Math.max(raster.read(), Math.addExact(raster.columns(), vectors.hash()));
			verify = Math.max(verify, Math.addExact(raster.index(), Math.addExact(vectors.retained(), tiles)));
		}
		long peak = Math.max(write, Math.max(raster.opening(), verify));
		var rills = computed.rills();
		if (rills != null) {
			int count = rills.columns().size();
			boolean roles = rills.hasSpecialRoles();
			peak = Math.max(peak, Math.addExact(raster.index(), RillPlanArtifact.actualMaterializedBytes(count, roles, true)));
			peak = Math.max(peak, Math.addExact(raster.lead(), RillPlanArtifact.actualFramedReadBytes(count, roles)));
		}
		return peak;
	}

	/** The room for opening a landmass that has just been stored, in bytes of heap, with its block rows as the check of the file counted them. */
	static long openingBytes(LandmassSource.Computed computed, StoredFormFiles.RowsRoom rows) {
		// The lead is read first, then the companion. The vectors are decoded while both are
		// held. The reader and a cache directory are built then, without tiles.
		var form = computed.stored();
		var raster = RasterContainer.actualPublicationBytes(form, LandmassStore.LIMITS);
		var vectors = StoredFormFiles.actualOpeningBytes(form, LandmassStore.LIMITS, rows);
		long directory = 2 * arrayBytes(form.tiles.length) + arrayBytes(8L * form.tiles.length);
		long held = raster.lead(), peak = raster.opening();
		var rills = computed.rills();
		if (rills != null) {
			int count = rills.columns().size();
			peak = Math.max(peak, Math.addExact(held, RillPlanArtifact.actualFramedReadBytes(count, rills.hasSpecialRoles())));
			held = Math.addExact(held, RillPlan.retainedBytes(count));
		}
		return Math.max(peak, Math.addExact(held, Math.max(vectors.decode(), Math.addExact(directory, vectors.reader()))));
	}

	static long columnBytes(Object column) {
		long payload = switch (column) {
			case int[] values -> Math.multiplyExact(4L, values.length);
			case float[] values -> Math.multiplyExact(4L, values.length);
			case long[] values -> Math.multiplyExact(8L, values.length);
			case byte[] values -> values.length;
			default -> throw new IllegalArgumentException("Unexpected channel array");
		};
		return arrayBytes(payload);
	}

	@Override
	public Kept keep(LandmassSource.Plan plan, int nodeBudget, LandmassSource.Computed computed, int workers) throws IOException, Conflict {
		return this.keep(plan, nodeBudget, computed, workers, OpeningRoom.UNLIMITED);
	}

	@Override
	public Kept keep(LandmassSource.Plan plan, int nodeBudget, LandmassSource.Computed computed, int workers, OpeningRoom room)
		throws IOException, Conflict {
		PreparedLandmass prepared = new PreparedLandmass(new PreparedLandmass.Details(plan.id(), nodeBudget, computed.enclosed(), computed.riverContinents(),
			coarseLand(plan), plan.identity()), computed.stored(), computed.storedFormHash(), computed.inputContentHash(),
			computed.rills(), computed.profile());
		try {
			LandmassStore.Committed result;
			var compression = new HydrologyScheduler(new HydrologyScheduler.Config("RTF-Fluvial-Landmass-Commit", 1, workers, 4, Thread.NORM_PRIORITY - 1));
			try {
				result = this.store.commit(prepared, computed.geometry(), compression, () -> false);
			} finally {
				compression.closeAndAwait();
			}
			if (!result.entryWritten()) {
				Kept kept = this.open(result.entry(), true, workers);
				this.opened.increment();
				return kept;
			}
			this.committed.increment();
			if (!result.rasterWritten()) {
				this.completed.increment();
			}
			return this.openStored(result, computed, workers, room);
		} catch (IOException | RuntimeException failure) {
			if (failure instanceof LandmassUnavailableException refused && refused.landmassStored()) throw refused;
			checkMemoryFailure(failure);
			throw failure;
		} catch (StoredLandmassException unusable) {
			checkMemoryFailure(unusable);
			if (unusable.reason() == StoredLandmassException.Reason.CONFLICT) {
				throw new Conflict(unusable.detail(), unusable);
			}
			return this.damaged(plan, unusable);
		}
	}

	/** A shortage of memory from here on concerns the opening alone, and says so. */
	private Kept openStored(LandmassStore.Committed stored, LandmassSource.Computed computed, int workers, OpeningRoom room)
		throws StoredLandmassException {
		try {
			room.atLeast(openingBytes(computed, Objects.requireNonNull(stored.rows())));
			return this.open(stored.entry(), false, workers);
		} catch (StoredLandmassException | RuntimeException failure) {
			if (!LandmassStore.isMemoryFailure(failure)) throw failure;
			throw LandmassUnavailableException.opening(memoryFailure(failure.getMessage(), failure));
		}
	}

	@Override
	public Kept refuse(LandmassSource.Plan plan, int nodeBudget, LandmassSource.Refused refusal) throws IOException, Conflict {
		try {
			LandmassEntry entry = this.store.commitRefusal(plan.id(), nodeBudget, coarseLand(plan), new PreparedLandmass.Refusal(refusal.kind(), false, refusal.detail()),
				plan.identity());
			this.refused.increment();
			return new Kept(null, new LandmassSource.Refused(entry.refusalKind(), entry.refusalDetail()), false, false, entry.nodeBudget(), null, 0L);
		} catch (IOException | RuntimeException failure) {
			checkMemoryFailure(failure);
			throw failure;
		} catch (StoredLandmassException unusable) {
			checkMemoryFailure(unusable);
			if (unusable.reason() == StoredLandmassException.Reason.CONFLICT) {
				var current = this.lookup(plan.id());
				if (current.state() == LandmassStore.State.COMMITTED && current.entry().ready()) {
					return this.recallCommitted(plan, current.entry(), false).kept();
				}
				throw new Conflict(unusable.detail(), unusable);
			}
			return this.damaged(plan, unusable);
		}
	}

	private Kept open(LandmassEntry entry, boolean recalled, int workers) throws StoredLandmassException {
		LandmassStore.Opened opened;
		// The workers are as urgent as the caller, but never above the chunk workers.
		int priority = Math.min(Thread.NORM_PRIORITY, Thread.currentThread().getPriority());
		var reading = new HydrologyScheduler(new HydrologyScheduler.Config("RTF-Fluvial-Landmass-Open", 1, workers, 4, priority));
		try {
			opened = this.store.open(entry, this.cacheTiles, reading);
		} catch (RuntimeException failure) {
			checkMemoryFailure(failure);
			throw failure;
		} finally {
			reading.closeAndAwait();
		}
		LandmassEntry.StoredFormRef stored = entry.storedForm();
		return new Kept(opened.island(), null, false, recalled, entry.nodeBudget(), stored.storedFormHash().value(),
			size(this.store.directory().resolve(stored.raster().fileName())) + size(this.store.directory().resolve(stored.vectors().fileName())), entry.profile());
	}

	private Kept damaged(LandmassSource.Plan plan, StoredLandmassException failure) throws IOException {
		this.damaged.increment();
		if (this.store.world().seal() != null) throw new IOException(failure.getMessage(), failure);
		LOGGER.error("The stored REALISTIC landmass {} at {}, {} cannot be used and keeps RTF's own rivers: {}", plan.id(), plan.startBlockX(), plan.startBlockZ(),
			failure.getMessage());
		return new Kept(null, new LandmassSource.Refused("STORE_" + failure.reason().name(), failure.detail()), true, true, 0, null, -1L);
	}

	private static CoarseLand coarseLand(LandmassSource.Plan plan) {
		return CoarseLand.of(plan.coarseLand().spacing(), plan.coarseLand().nodes());
	}

	private static long size(Path file) {
		try {
			return Files.size(file);
		} catch (IOException unreadable) {
			return 0L;
		}
	}
}
