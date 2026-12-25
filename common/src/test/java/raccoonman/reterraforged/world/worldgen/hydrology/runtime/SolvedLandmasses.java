package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.PreparedLandmass;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoreLandmasses;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.HeapReservations;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/**
 * Really solved landmasses for the lazy overlay's tests against a real landmass store: the small solved islands of the store's
 * own tests ({@link StoreLandmasses}), each as one landmass whose coarse land is the 256-block cells of its land nodes. Terrain
 * t lies at its own place, more than a trigger distance from the others, so every landmass is needed on its own. A landmass can
 * be refused, fail, or give another stored form at a chosen node budget, and all computations can be held.
 */
final class SolvedLandmasses implements LandmassSource {
	private static final Map<Integer, PreparedLandmass> SOLVED = new HashMap<>();

	/** Terrain {@code terrain} solved as landmass {@code terrain}; solved once per JVM, about a second. */
	static synchronized PreparedLandmass solved(int terrain) {
		return SOLVED.computeIfAbsent(terrain, key -> StoreLandmasses.solve(key, key));
	}

	enum Mode { COMPUTED, REFUSED_BY_THE_WORLD, UNAVAILABLE }

	static final class Land {
		final int index;
		final PreparedLandmass prepared;
		final String id;
		final CoarseMask mask;
		final long start;
		/** A block on the landmass's land, the land node nearest to the middle of its lattice. */
		final int landX, landZ;
		volatile Mode mode = Mode.COMPUTED;
		Refused planRefusal;
		/** The stored form a computation gives at a node budget, where it is not the landmass's own. */
		final Map<Integer, PreparedLandmass> atBudget = new ConcurrentHashMap<>();
		final AtomicInteger computes = new AtomicInteger();
		final List<Integer> budgets = new CopyOnWriteArrayList<>();

		Land(int terrain) {
			this.index = terrain;
			this.prepared = solved(terrain);
			this.id = this.prepared.details().domainId();
			this.mask = CoarseMask.of(this.prepared.details().coarseLand().packed());
			this.start = this.mask.node(0);
			StoredForm stored = this.prepared.stored();
			StoredForm.Header header = stored.header;
			double middleX = header.originX + (header.width - 1) * header.spacing / 2.0, middleZ = header.originZ + (header.height - 1) * header.spacing / 2.0;
			double best = Double.MAX_VALUE;
			int bestX = 0, bestZ = 0;
			for (StoredForm.Tile tile : stored.tiles) {
				if (tile == null) {
					continue;
				}
				for (int b = StoredForm.APRON_LO; b < StoredForm.APRON_LO + StoredForm.TILE; b++) {
					for (int a = StoredForm.APRON_LO; a < StoredForm.APRON_LO + StoredForm.TILE; a++) {
						int flags = tile.flags[b * StoredForm.EDGE + a];
						if ((flags & StoredForm.OWNED) == 0 || (flags & StoredForm.OCEAN) != 0) {
							continue;
						}
						int x = (int) (header.originX + (tile.tx * StoredForm.TILE + a - StoredForm.APRON_LO) * header.spacing);
						int z = (int) (header.originZ + (tile.tz * StoredForm.TILE + b - StoredForm.APRON_LO) * header.spacing);
						double distance = Math.hypot(x - middleX, z - middleZ);
						if (distance < best) {
							best = distance;
							bestX = x;
							bestZ = z;
						}
					}
				}
			}
			this.landX = bestX;
			this.landZ = bestZ;
		}
	}

	final List<Land> lands = new ArrayList<>();
	final LongOpenHashSet coarseLand = new LongOpenHashSet();
	/** When set, every computation waits for it. */
	volatile CountDownLatch gate;
	/** Counted down once by every computation as it begins. */
	volatile CountDownLatch begun;
	/** Where the memory is counted. The shared account reads this JVM's real heap; a test that sets its own free memory needs its own. */
	HeapReservations account = HeapReservations.shared();

	Land add(int terrain) {
		Land land = new Land(terrain);
		this.lands.add(land);
		for (int i = 0; i < land.mask.size(); i++) {
			this.coarseLand.add(land.mask.node(i));
		}
		return land;
	}

	CoarseLandBitmap bitmap() {
		return new CoarseLandBitmap((blockX, blockZ) -> this.coarseLand.contains(CoarseMask.pack(blockX >> 8, blockZ >> 8)));
	}

	int computes() {
		return this.lands.stream().mapToInt(land -> land.computes.get()).sum();
	}

	@Override
	public HeapReservations reservations() {
		return this.account;
	}

	@Override
	public List<Plan> locate(int gridX, int gridZ) {
		Land touched = this.lands.stream().filter(land -> land.mask.contains(gridX, gridZ)).findFirst().orElseThrow();
		return List.of(new Plan(touched.id, touched.start, touched.mask, touched.planRefusal));
	}

	@Override
	public Outcome compute(Plan plan, Work work) {
		Land land = this.lands.stream().filter(candidate -> candidate.id.equals(plan.id())).findFirst().orElseThrow();
		land.computes.incrementAndGet();
		land.budgets.add(work.nodeBudget());
		CountDownLatch begun = this.begun, gate = this.gate;
		if (begun != null) {
			begun.countDown();
		}
		try {
			if (gate != null && !TestDeadlines.await(gate, 60, TimeUnit.SECONDS)) {
				throw new LandmassUnavailableException("the held computation was never released");
			}
		} catch (InterruptedException interrupted) {
			throw new LandmassUnavailableException("interrupted", interrupted);
		}
		return switch (land.mode) {
			case COMPUTED -> {
				PreparedLandmass form = land.atBudget.getOrDefault(work.nodeBudget(), land.prepared);
				yield new Computed(form.stored(), form.storedFormHash(), form.inputContentHash(), true, land.prepared.details().riverContinents(), Timing.NONE);
			}
			case REFUSED_BY_THE_WORLD -> new Refused("NO_COASTAL_BASIN", "a refusal of the world");
			case UNAVAILABLE -> throw new LandmassUnavailableException("not enough heap");
		};
	}
}
