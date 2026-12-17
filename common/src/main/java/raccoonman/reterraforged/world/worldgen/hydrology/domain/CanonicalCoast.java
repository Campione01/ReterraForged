package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.IntUnaryOperator;
import java.util.function.LongConsumer;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

/** The represented coastline at fixed-16 resolution. A face midpoint is half-aligned on exactly one axis. */
public final class CanonicalCoast {
	public static final int SPACING = CanonicalLandmassResolver.CONNECTION_SPACING;
	public static final int HALF = SPACING / 2;

	private CanonicalCoast() {}

	static void describe(GeodesicLandRegion region, List<HydrologyDomainDescriptor> owners, IntUnaryOperator ownerAt,
		TerrainSurfaceSampler terrain, BooleanSupplier cancelled, LongConsumer memory) {
		memory.accept(128L + 128L * owners.size());
		var faces = new LongArrayList[owners.size()];
		var outlets = new LongOpenHashSet[owners.size()];
		var sample = new TerrainSurfaceSampler.Sample();
		long faceCount = 0;
		for (int i = 0; i < region.nodeCount(); i++) {
			if ((i & 1023) == 0) check(cancelled);
			long node = region.node(i);
			int gx = x(node), gz = z(node);
			for (var step : GeodesicLandRegion.STEPS) {
				if (region.indexOfFine(gx + step[0], gz + step[1]) >= 0) continue;
				long bx = (long) (gx + step[0]) * SPACING, bz = (long) (gz + step[1]) * SPACING;
				if (!representable(bx, bz)) continue;
				terrain.sample((int) bx, (int) bz, sample);
				if (!wet(sample)) continue;
				if ((faceCount++ & 255) == 0) memory.accept(128L * owners.size() + 96L * (faceCount + 255));
				int owner = ownerAt.applyAsInt(i);
				if (faces[owner] == null) {
					faces[owner] = new LongArrayList();
					outlets[owner] = new LongOpenHashSet();
				}
				faces[owner].add(pack((int) bx - HALF * step[0], (int) bz - HALF * step[1]));
				if (exteriorGuard((int) bx, (int) bz, step[0], step[1], sample, terrain)) {
					outlets[owner].add(pack((int) bx, (int) bz));
				}
			}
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
	private static boolean exteriorGuard(int bx, int bz, int dx, int dz, TerrainSurfaceSampler.Sample sample,
		TerrainSurfaceSampler terrain) {
		boolean oceanAtFace = sample.continentEdge() <= sample.shallowOcean();
		long gx = (long) bx + dx * SPACING, gz = (long) bz + dz * SPACING;
		if (!representable(gx, gz)) return false;
		terrain.sample((int) gx, (int) gz, sample);
		return wet(sample) && (oceanAtFace || sample.continentEdge() <= sample.shallowOcean());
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