package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/**
 * A hand-made world for the lazy overlay's tests: landmasses given by their coarse land nodes, each with a one-tile stored form
 * that owns a rectangle of blocks and raises every owned block by its own amount, so a composed height names its landmass.
 * Landmasses of one group are located together, like the landmasses of one cluster. Counts every locate and compute, records
 * the order, the node budget and the workers of the computations, and can hold computations (all of them or one landmass's; a
 * held computation ends as soon as it is told to stop), refuse them for the world, or fail them for the machine.
 */
final class SyntheticLandmasses implements LandmassSource {
	static final int UNITS = 256;
	static final double SEA = 62.0;
	static final int SPACING = 16;
	/** More heap than this JVM can ever have, in bytes: a refusal that names it is certain, not one of the moment. */
	static final long NEVER_FITS_BYTES = Runtime.getRuntime().maxMemory() + 1L;

	/** How a landmass answers a computation. */
	enum Mode { COMPUTED, REFUSED_BY_THE_WORLD, UNAVAILABLE_ONCE, UNAVAILABLE }

	static final class Land {
		final long start;
		final CoarseMask mask;
		final int group;
		final int ownedMinX, ownedMinZ, ownedMaxX, ownedMaxZ;
		final double raise;
		final long[] continents;
		volatile Mode mode = Mode.COMPUTED;
		Refused planRefusal;
		/** When set, this landmass's computations wait for it. */
		volatile CountDownLatch gate;
		final AtomicInteger computes = new AtomicInteger(), stopped = new AtomicInteger();
		final List<Integer> budgets = new CopyOnWriteArrayList<>(), workers = new CopyOnWriteArrayList<>();
		final List<ComputationProfile> profiles = new CopyOnWriteArrayList<>();
		volatile Work running;

		Land(int group, long[] nodes, int ownedMinX, int ownedMinZ, int ownedMaxX, int ownedMaxZ, double raise, long... continents) {
			this.mask = CoarseMask.of(nodes);
			this.start = this.mask.node(0);
			this.group = group;
			this.ownedMinX = ownedMinX;
			this.ownedMinZ = ownedMinZ;
			this.ownedMaxX = ownedMaxX;
			this.ownedMaxZ = ownedMaxZ;
			this.raise = raise;
			this.continents = continents;
		}

		String id() {
			return String.format("%016x%016x", this.start, (long) this.group);
		}

		/** One tile at spacing 16 around the owned rectangle; nodes inside the rectangle are OWNED, every node carries the raise. */
		StoredForm stored() {
			int originX = Math.floorDiv(this.ownedMinX, SPACING) * SPACING - 4 * SPACING, originZ = Math.floorDiv(this.ownedMinZ, SPACING) * SPACING - 4 * SPACING;
			int width = (this.ownedMaxX - originX) / SPACING + 6, height = (this.ownedMaxZ - originZ) / SPACING + 6;
			if (width > StoredForm.TILE || height > StoredForm.TILE) {
				throw new IllegalArgumentException("A synthetic landmass fits one tile");
			}
			StoredForm.Header header = new StoredForm.Header(originX, originZ, SPACING, width, height, SEA, new ReadParameters());
			int entries = StoredForm.EDGE * StoredForm.EDGE;
			byte[] flags = new byte[entries];
			short[] dz = new short[entries];
			Arrays.fill(dz, (short) Math.round(this.raise / StoredForm.DZ_QUANTUM));
			for (int j = 0; j < height; j++) {
				for (int i = 0; i < width; i++) {
					int x = originX + i * SPACING, z = originZ + j * SPACING;
					if (x >= this.ownedMinX && x <= this.ownedMaxX && z >= this.ownedMinZ && z <= this.ownedMaxZ) {
						flags[(j + StoredForm.APRON_LO) * StoredForm.EDGE + i + StoredForm.APRON_LO] = (byte) StoredForm.OWNED;
					}
				}
			}
			StoredForm.Tile tile = new StoredForm.Tile(0, 0, dz, null, flags, null);
			int cellsX = width * SPACING / ChannelVectors.INDEX_CELL + 1, cellsZ = height * SPACING / ChannelVectors.INDEX_CELL + 1;
			ChannelVectors vectors = ChannelVectors.of(new int[1], new float[0], new float[0], new float[0], new float[0], new float[0], new int[0], new int[0],
				new byte[0], new float[0], new int[0], originX, originZ, cellsX, cellsZ, new int[cellsX * cellsZ + 1], new int[0]);
			return new StoredForm(header, new StoredForm.Tile[] { tile }, vectors);
		}

		/** The island as a keeper in memory builds it from {@link #stored}. */
		RealisticFluvialOverlay.Island island() {
			StoredForm stored = this.stored();
			int[] box = RealisticFluvialOverlay.ownedBox(stored);
			return new RealisticFluvialOverlay.Island(new FluvialReader(stored.header, stored.source(), stored.vectors), box[0], box[1], box[2], box[3], this.continents);
		}

		Computed computed() {
			return new Computed(this.stored(), ArtifactFingerprint.hashUtf8("synthetic landmass " + this.start), ArtifactFingerprint.hashUtf8("synthetic input"), true,
				this.continents, Timing.NONE);
		}
	}

	final List<Land> lands = new ArrayList<>();
	final LongOpenHashSet coarseLand = new LongOpenHashSet();
	final AtomicInteger locates = new AtomicInteger();
	final AtomicInteger computing = new AtomicInteger(), mostComputing = new AtomicInteger();
	final Map<Long, String> computeThreads = new ConcurrentHashMap<>();
	/** The starts of the landmasses in the order their computations began; a landmass stopped and started again is there twice. */
	final List<Long> order = new CopyOnWriteArrayList<>();
	/** When set, every computation without a gate of its own waits for it. */
	volatile CountDownLatch gate;
	/** Counted down once by every computation as it begins. */
	volatile CountDownLatch begun;

	static long[] nodes(int... xz) {
		long[] nodes = new long[xz.length / 2];
		for (int i = 0; i < nodes.length; i++) {
			nodes[i] = CoarseMask.pack(xz[2 * i], xz[2 * i + 1]);
		}
		return nodes;
	}

	Land add(Land land) {
		this.lands.add(land);
		for (int i = 0; i < land.mask.size(); i++) {
			this.coarseLand.add(land.mask.node(i));
		}
		return land;
	}

	CoarseLandBitmap bitmap() {
		return new CoarseLandBitmap((blockX, blockZ) -> this.coarseLand.contains(CoarseMask.pack(blockX >> 8, blockZ >> 8)));
	}

	LazyFluvialOverlay overlay(LocalSeaRules rules, int concurrency) {
		return new LazyFluvialOverlay(this.bitmap(), this, rules, UNITS, concurrency);
	}

	LazyFluvialOverlay overlay(LocalSeaRules rules, Exploration exploration) {
		return new LazyFluvialOverlay(this.bitmap(), this, rules, UNITS, exploration);
	}

	Land landOf(long start) {
		return this.lands.stream().filter(land -> land.start == start).findFirst().orElseThrow();
	}

	int computes() {
		return this.lands.stream().mapToInt(land -> land.computes.get()).sum();
	}

	@Override
	public List<Plan> locate(int gridX, int gridZ) {
		this.locates.incrementAndGet();
		Land touched = this.lands.stream().filter(land -> land.mask.contains(gridX, gridZ)).findFirst().orElseThrow();
		return this.lands.stream().filter(land -> land.group == touched.group).map(land -> new Plan(land.id(), land.start, land.mask, land.planRefusal)).toList();
	}

	@Override
	public Outcome compute(Plan plan, Work work) {
		Land land = this.landOf(plan.start());
		int count = land.computes.incrementAndGet();
		land.budgets.add(work.nodeBudget());
		land.profiles.add(work.profile());
		land.workers.add(work.workers());
		land.running = work;
		this.order.add(plan.start());
		this.computeThreads.put(plan.start(), Thread.currentThread().getName());
		int now = this.computing.incrementAndGet();
		this.mostComputing.accumulateAndGet(now, Math::max);
		try {
			CountDownLatch begun = this.begun;
			if (begun != null) {
				begun.countDown();
			}
			work.progress("SYNTHETIC", 0.5);
			CountDownLatch gate = land.gate != null ? land.gate : this.gate;
			while (gate != null && !gate.await(2L, TimeUnit.MILLISECONDS)) {
				if (work.cancelled()) {
					land.stopped.incrementAndGet();
					throw new CancellationException("the synthetic computation was told to stop");
				}
			}
			return switch (land.mode) {
				case COMPUTED -> land.computed();
				case REFUSED_BY_THE_WORLD -> new Refused("NO_COASTAL_BASIN", "a synthetic refusal of the world");
				case UNAVAILABLE_ONCE -> {
					if (count == 1) {
						throw new LandmassUnavailableException("not enough heap, the first time");
					}
					yield land.computed();
				}
				case UNAVAILABLE -> throw new LandmassUnavailableException("not enough heap");
			};
		} catch (InterruptedException interrupted) {
			throw new LandmassUnavailableException("interrupted", interrupted);
		} finally {
			land.running = null;
			this.computing.decrementAndGet();
		}
	}
}
