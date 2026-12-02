package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.LongSupplier;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CoarseLand;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.PreparedLandmass;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoredLandmassException;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.AdmissionCollector;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;

/**
 * Keeps landmasses in the world's {@link LandmassStore}.
 * <ul>
 * <li>A landmass the store has committed is opened from it, index-only, and never computed again; one the store has committed
 * as left to RTF's own rivers keeps them.</li>
 * <li>A computed landmass is committed before it is returned, so nothing reads a landmass that a crash could lose. A refusal of
 * the world is committed likewise; a failure of the machine never comes here.</li>
 * <li>Files a writer left without their entry are completed by the same computation: the store finds them under the names the
 * computed landmass gives its own files. When the computation gives other files, the store refuses ({@link Conflict}).</li>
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

	/**
	 * Review B m7: an entry read the store refuses for heap takes the shared admission collection here, outside the store's
	 * locks, and is read once more; a lasting shortage is a session refusal, never damage that would keep RTF's own rivers.
	 */
	@Override
	public @Nullable Kept recall(LandmassSource.Plan plan) throws IOException {
		try {
			LandmassStore.Lookup found;
			try {
				found = this.store.lookup(plan.id());
			} catch (LandmassStore.MemoryRefusedException refused) {
				if (this.admission.reread(this.freeHeap, refused.requiredBytes()) < refused.requiredBytes()) throw refused;
				found = this.store.lookup(plan.id());
			}
			return this.recall(plan, found, plan.identity() != null);
		} catch (LandmassStore.MemoryRefusedException refused) {
			throw LandmassUnavailableException.memory(refused.getMessage(), refused.requiredBytes(), refused);
		}
	}

	private @Nullable Kept recall(LandmassSource.Plan plan, LandmassStore.Lookup found, boolean repair) throws IOException {
		return switch (found.state()) {
			case ABSENT -> null;
			case ORPHANED -> Kept.orphan();
			case DAMAGED -> this.recallDamaged(plan, found.failure(), repair);
			case COMMITTED -> this.recallCommitted(plan, found.entry(), repair);
		};
	}

	private @Nullable Kept recallCommitted(LandmassSource.Plan plan, LandmassEntry entry, boolean repair) throws IOException {
		var expected = plan.identity();
		var found = entry.descriptor();
		if ((expected == null) != (found == null) || expected != null && (!expected.id().equals(found.id())
			|| expected.contentHash() != found.contentHash() || plan.coarseLand().spacing() != found.coarseSpacing())) {
			return this.damaged(plan, new StoredLandmassException(plan.id(), StoredLandmassException.Reason.CONFLICT,
				StoredLandmassException.Part.ENTRY, "the committed landmass has different identity metadata", null));
		}
		if (!entry.ready()) {
			return new Kept(null, new LandmassSource.Refused(entry.refusalKind(), entry.refusalDetail()), false, true, entry.nodeBudget(), null, 0L);
		}
		try {
			Kept kept = this.open(entry, true);
			this.opened.increment();
			return kept;
		} catch (StoredLandmassException unusable) {
			return this.recallDamaged(plan, unusable, repair && entry.origin() == LandmassEntry.Origin.EXPLORED);
		}
	}

	private @Nullable Kept recallDamaged(LandmassSource.Plan plan, StoredLandmassException observed, boolean repair) throws IOException {
		if (!repair || observed.reason() != StoredLandmassException.Reason.CORRUPT) {
			return this.damaged(plan, observed);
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
		} catch (StoredLandmassException protectedFiles) {
			return this.damaged(plan, protectedFiles);
		}
		if (rechecked.state() == LandmassStore.State.ABSENT || rechecked.state() == LandmassStore.State.ORPHANED) {
			LOGGER.warn("The stored REALISTIC landmass {} at {}, {} will be recomputed after a corrupt {}: {}", plan.id(), plan.startBlockX(), plan.startBlockZ(),
				observed.part(), observed.detail());
		}
		return this.recall(plan, rechecked, false);
	}

	@Override
	public Kept keep(LandmassSource.Plan plan, int nodeBudget, LandmassSource.Computed computed, int workers) throws IOException, Conflict {
		PreparedLandmass prepared = new PreparedLandmass(new PreparedLandmass.Details(plan.id(), nodeBudget, computed.enclosed(), computed.riverContinents(),
			coarseLand(plan), plan.identity()), computed.stored(), computed.storedFormHash(), computed.inputContentHash());
		try {
			LandmassStore.Committed result;
			var compression = new HydrologyScheduler(new HydrologyScheduler.Config("RTF-Fluvial-Landmass-Commit", 1, workers, 4, Thread.NORM_PRIORITY - 1));
			try {
				result = this.store.commit(prepared, computed.geometry(), compression, () -> false);
			} finally {
				compression.closeAndAwait();
			}
			Kept kept = this.open(result.entry(), false);
			this.committed.increment();
			if (result.entryWritten() && !result.rasterWritten()) {
				this.completed.increment();
			}
			return kept;
		} catch (StoredLandmassException unusable) {
			if (unusable.reason() == StoredLandmassException.Reason.CONFLICT) {
				throw new Conflict(unusable.detail(), unusable);
			}
			return this.damaged(plan, unusable);
		}
	}

	@Override
	public Kept refuse(LandmassSource.Plan plan, int nodeBudget, LandmassSource.Refused refusal) throws IOException, Conflict {
		try {
			LandmassEntry entry = this.store.commitRefusal(plan.id(), nodeBudget, coarseLand(plan), new PreparedLandmass.Refusal(refusal.kind(), false, refusal.detail()),
				plan.identity());
			this.refused.increment();
			return new Kept(null, new LandmassSource.Refused(entry.refusalKind(), entry.refusalDetail()), false, false, entry.nodeBudget(), null, 0L);
		} catch (StoredLandmassException unusable) {
			if (unusable.reason() == StoredLandmassException.Reason.CONFLICT) {
				throw new Conflict(unusable.detail(), unusable);
			}
			return this.damaged(plan, unusable);
		}
	}

	private Kept open(LandmassEntry entry, boolean recalled) throws StoredLandmassException {
		LandmassStore.Opened opened = this.store.open(entry, this.cacheTiles);
		LandmassEntry.StoredFormRef stored = entry.storedForm();
		return new Kept(opened.island(), null, false, recalled, entry.nodeBudget(), stored.storedFormHash().value(),
			size(this.store.directory().resolve(stored.raster().fileName())) + size(this.store.directory().resolve(stored.vectors().fileName())));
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
