package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.IntUnaryOperator;
import java.util.function.LongConsumer;

import org.jetbrains.annotations.Nullable;

import it.unimi.dsi.fastutil.bytes.ByteArrayList;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

/** The represented coastline at fixed-16 resolution. A face midpoint is half-aligned on exactly one axis. */
public final class CanonicalCoast {
	public static final int SPACING = CanonicalLandmassResolver.CONNECTION_SPACING;
	public static final int HALF = SPACING / 2;

	private CanonicalCoast() {}

	/** Bits of what lies at an aligned block beside the region. */
	static final int WET = 1, OCEAN = 2;
	/** Nodes a part of {@link #sampled} covers; a coast this long asks a few hundred questions. */
	private static final int PART_NODES = 1 << 14;

	/** Asked in one fixed order on the describing thread: {@link #WET} and {@link #OCEAN} at an aligned block. */
	@FunctionalInterface
	interface Shore { int at(int blockX, int blockZ); }

	/** A neighbour of the region's node that is no node of it; {@code step} is an index of {@link GeodesicLandRegion#STEPS}. */
	@FunctionalInterface
	private interface OpenSide { void at(int index, long node, int step); }

	static int observe(TerrainSurfaceSampler terrain, int blockX, int blockZ, TerrainSurfaceSampler.Sample sample) {
		terrain.sample(blockX, blockZ, sample);
		return (wet(sample) ? WET : 0) | (sample.continentEdge() <= sample.shallowOcean() ? OCEAN : 0);
	}

	/**
	 * Samples every block {@link #describe} will ask for, with the pool's help, and answers from that. For one description only.
	 *
	 * @param own the calling thread's sampler
	 * @param shared a thread-safe sampler of the same terrain
	 */
	static Shore sampled(GeodesicLandRegion region, @Nullable Executor pool, TerrainSurfaceSampler own, TerrainSurfaceSampler shared,
		BooleanSupplier cancelled) {
		int parts = Math.ceilDiv(region.nodeCount(), PART_NODES);
		var answers = SharedParts.evaluate(pool, parts, part -> {
			check(cancelled);
			return answers(region, part, own);
		}, part -> answers(region, part, shared));
		return new Shore() {
			private int part, at;

			@Override
			public int at(int blockX, int blockZ) {
				while (this.at == answers.get(this.part).length) {
					this.part++;
					this.at = 0;
				}
				return answers.get(this.part)[this.at++];
			}
		};
	}

	private static byte[] answers(GeodesicLandRegion region, int part, TerrainSurfaceSampler terrain) {
		var sample = new TerrainSurfaceSampler.Sample();
		var answers = new ByteArrayList();
		Shore recording = (x, z) -> {
			int side = observe(terrain, x, z, sample);
			answers.add((byte) side);
			return side;
		};
		openSides(region, part * PART_NODES, (int) Math.min(region.nodeCount(), (part + 1L) * PART_NODES), (i, node, step) -> {
			long bx = beside(node, step, 0), bz = beside(node, step, 1);
			if (!representable(bx, bz)) return;
			int side = recording.at((int) bx, (int) bz);
			if ((side & WET) != 0) exteriorGuard((int) bx, (int) bz, step, side, recording);
		});
		return answers.toByteArray();
	}

	private static long beside(long node, int step, int axis) {
		return ((long) (axis == 0 ? x(node) : z(node)) + GeodesicLandRegion.STEPS[step][axis]) * SPACING;
	}

	/** Visits the open sides of the nodes from {@code from} to before {@code to}, by node and then by step. */
	private static void openSides(GeodesicLandRegion region, int from, int to, OpenSide side) {
		LandRuns runs = region.nodes();
		int run = runs.runOf(from), west = runs.runReaching(region.node(from) - LandRuns.ROW), east = runs.runReaching(region.node(from) + LandRuns.ROW);
		for (int i = from; i < to;) {
			while (runs.first(run + 1) <= i) run++;
			int first = runs.first(run), last = runs.first(run + 1) - 1;
			long node = runs.start(run) + (i - first);
			// The columns beside this one are in the same order, so both neighbours only move forward.
			while (runs.last(west) < node - LandRuns.ROW) west++;
			while (east < runs.count() && runs.last(east) < node + LandRuns.ROW) east++;
			// Nodes from this one on that have land beside them.
			long landWest = runs.start(west) <= node - LandRuns.ROW ? runs.last(west) - (node - LandRuns.ROW) + 1 : 0;
			long landEast = east < runs.count() && runs.start(east) <= node + LandRuns.ROW ? runs.last(east) - (node + LandRuns.ROW) + 1 : 0;
			// z is stored unsigned: 0 and -1 are neighbours without being next to each other.
			boolean north = i > first || z(node) == 0 && region.indexOfFine(x(node), -1) >= 0;
			boolean south = i < last || z(node) == -1 && region.indexOfFine(x(node), 0) >= 0;
			if (landWest == 0) side.at(i, node, 0);
			if (!north) side.at(i, node, 1);
			if (!south) side.at(i, node, 2);
			if (landEast == 0) side.at(i, node, 3);
			// Inside a run no side is open before the land on one of its two sides ends.
			i += (int) Math.max(1, Math.min(last - i, Math.min(landWest, landEast)));
		}
	}

	/** The flood counts LAND and distinct cardinal neighbours. Restored regions retain only the LAND runs. */
	public static boolean exceedsFloodLimit(GeodesicLandRegion region, int limit, BooleanSupplier cancelled) {
		if (region.nodeCount() > limit) return true;
		var bounds = region.bounds();
		long width = (bounds.maxX() - bounds.minX()) / SPACING + 3L;
		long depth = (bounds.maxZ() - bounds.minZ()) / SPACING + 3L;
		if (width * depth <= limit) return false;

		class Count implements OpenSide {
			int sites = region.nodeCount();

			@Override
			public void at(int index, long node, int step) {
				long bx = beside(node, step, 0), bz = beside(node, step, 1);
				if (!representable(bx, bz)) return;
				// Charge the neighbour to the first direction that reaches it.
				for (int i = 0; i < step; i++) {
					int[] earlier = GeodesicLandRegion.STEPS[i];
					if (region.indexOfFine((int) bx / SPACING - earlier[0], (int) bz / SPACING - earlier[1]) >= 0) return;
				}
				this.sites++;
			}
		}
		var count = new Count();
		for (int from = 0; from < region.nodeCount(); from += PART_NODES) {
			check(cancelled);
			openSides(region, from, Math.min(region.nodeCount(), from + PART_NODES), count);
			if (count.sites > limit) return true;
		}
		return false;
	}

	static void describe(GeodesicLandRegion region, List<HydrologyDomainDescriptor> owners, IntUnaryOperator ownerAt,
		Shore shore, BooleanSupplier cancelled, LongConsumer memory) {
		memory.accept(128L + 128L * owners.size());
		var faces = new LongArrayList[owners.size()];
		var outlets = new LongOpenHashSet[owners.size()];
		var facesFound = new OpenSide() {
			private long count;

			@Override
			public void at(int i, long node, int step) {
				long bx = beside(node, step, 0), bz = beside(node, step, 1);
				if (!representable(bx, bz)) return;
				int side = shore.at((int) bx, (int) bz);
				if ((side & WET) == 0) return;
				if ((this.count++ & 255) == 0) memory.accept(128L * owners.size() + 96L * (this.count + 255));
				int owner = ownerAt.applyAsInt(i);
				if (faces[owner] == null) {
					faces[owner] = new LongArrayList();
					outlets[owner] = new LongOpenHashSet();
				}
				int[] direction = GeodesicLandRegion.STEPS[step];
				faces[owner].add(pack((int) bx - HALF * direction[0], (int) bz - HALF * direction[1]));
				if (exteriorGuard((int) bx, (int) bz, step, side, shore)) outlets[owner].add(pack((int) bx, (int) bz));
			}
		};
		for (int from = 0; from < region.nodeCount(); from += 1024) {
			check(cancelled);
			openSides(region, from, Math.min(region.nodeCount(), from + 1024), facesFound);
		}
		for (int i = 0; i < owners.size(); i++) {
			if (faces[i] == null) continue;
			check(cancelled);
			var d = owners.get(i);
			long[] mask = d.coarseLandMask(), coast = faces[i].toLongArray(), wet = outlets[i].toLongArray();
			Arrays.sort(coast);
			Arrays.sort(wet);
			long hash = HydrologyDomainIntegrity.hash(d.seed(), d.presetFingerprint().value(), d.algorithmVersion(),
				d.canonicalAnchorX(), d.canonicalAnchorZ(), d.landBounds(), d.samplingBounds(), d.coarseSpacing(),
				d.refinementSpacing(), d.oceanGuardCells(), mask, coast, wet);
			owners.set(i, new HydrologyDomainDescriptor(d.id(), d.seed(), d.presetFingerprint(), d.algorithmVersion(),
				d.canonicalAnchorX(), d.canonicalAnchorZ(), d.landBounds(), d.samplingBounds(), d.coarseSpacing(),
				d.refinementSpacing(), d.oceanGuardCells(), mask, coast, wet, hash));
		}
	}

	/** Two consecutive wet samples toward RTF's open-ocean mask. An inland wet pocket does not certify an outlet. */
	private static boolean exteriorGuard(int bx, int bz, int step, int side, Shore shore) {
		long gx = (long) bx + GeodesicLandRegion.STEPS[step][0] * SPACING, gz = (long) bz + GeodesicLandRegion.STEPS[step][1] * SPACING;
		if (!representable(gx, gz)) return false;
		int beyond = shore.at((int) gx, (int) gz);
		return (beyond & WET) != 0 && ((side | beyond) & OCEAN) != 0;
	}

	private static void check(BooleanSupplier cancelled) {
		if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
			throw new java.util.concurrent.CancellationException("Canonical coastline discovery cancelled");
		}
	}

	private static boolean wet(TerrainSurfaceSampler.Sample sample) {
		return !sample.land() && sample.height() <= sample.water();
	}

	static boolean representable(long x, long z) {
		return x >= Integer.MIN_VALUE && x <= Integer.MAX_VALUE && z >= Integer.MIN_VALUE && z <= Integer.MAX_VALUE;
	}

	public static boolean vertical(long face) { return Math.floorMod(x(face), SPACING) == HALF; }

	static boolean isFace(long face) {
		int xOffset = Math.floorMod(x(face), SPACING), zOffset = Math.floorMod(z(face), SPACING);
		return xOffset == HALF && zOffset == 0 || xOffset == 0 && zOffset == HALF;
	}

	static int landIndex(GeodesicLandRegion region, long face) {
		int dx = vertical(face) ? HALF : 0, dz = vertical(face) ? 0 : HALF;
		long ax = (long) x(face) - dx, az = (long) z(face) - dz;
		long bx = (long) x(face) + dx, bz = (long) z(face) + dz;
		if (!representable(ax, az) || !representable(bx, bz)) return -1;
		int a = region.indexOfFine((int) ax / SPACING, (int) az / SPACING);
		int b = region.indexOfFine((int) bx / SPACING, (int) bz / SPACING);
		return a >= 0 && b < 0 ? a : b >= 0 && a < 0 ? b : -1;
	}

	static boolean borders(long wet, long[] faces) {
		int bx = x(wet), bz = z(wet);
		for (var step : GeodesicLandRegion.STEPS) {
			long x = (long) bx + HALF * step[0], z = (long) bz + HALF * step[1];
			if (representable(x, z) && Arrays.binarySearch(faces, pack((int) x, (int) z)) >= 0) return true;
		}
		return false;
	}

	public static int x(long point) { return HydrologyDomainDescriptor.unpackX(point); }
	public static int z(long point) { return HydrologyDomainDescriptor.unpackZ(point); }
	public static long pack(int x, int z) { return HydrologyDomainDescriptor.pack(x, z); }
}
