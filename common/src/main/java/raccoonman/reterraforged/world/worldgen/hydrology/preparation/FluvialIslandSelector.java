package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegion;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;

import static raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor.pack;
import static raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor.unpackX;
import static raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor.unpackZ;

public final class FluvialIslandSelector {
	private static final Comparator<HydrologyDomainDescriptor> BY_ID = Comparator.comparing(domain -> domain.id().value());

	public List<Candidate> select(
		HydrologyDomainDescriptor spawn,
		List<HydrologyDomainDescriptor> candidates,
		int maximumIslands,
		BooleanSupplier cancelled
	) {
		List<Candidate> ranked = rank(spawn, candidates, maximumIslands, cancelled);
		return List.copyOf(ranked.subList(0, Math.min(maximumIslands, ranked.size())));
	}

	static List<Candidate> rank(HydrologyDomainDescriptor spawn, List<HydrologyDomainDescriptor> candidates, int maximumIslands,
		BooleanSupplier cancelled) {
		return rank(spawn, candidates, maximumIslands, cancelled, null);
	}

	/** Editor discovery already owns these completed, world-bound regions on the preparation coordinator. */
	static List<Candidate> rankOwned(HydrologyDomainDescriptor spawn, List<HydrologyDomainDescriptor> candidates,
		int maximumIslands, BooleanSupplier cancelled, Function<HydrologyDomainDescriptor, GeodesicOwnership> ownership) {
		return rank(spawn, candidates, maximumIslands, cancelled, ownership);
	}

	private static List<Candidate> rank(HydrologyDomainDescriptor spawn, List<HydrologyDomainDescriptor> candidates, int maximumIslands,
		BooleanSupplier cancelled, @Nullable Function<HydrologyDomainDescriptor, GeodesicOwnership> ownership) {
		if (spawn == null || candidates == null || cancelled == null || maximumIslands < 1 || maximumIslands > 5) {
			throw new IllegalArgumentException("Island selection inputs are invalid");
		}
		check(cancelled);
		var seen = new HashSet<String>();
		seen.add(spawn.id().value());
		var unique = new ArrayList<Ranked>();
		ShorelineIndex shoreline = null;
		CoastIndex sampledCoast = null;
		for (HydrologyDomainDescriptor candidate : candidates) {
			check(cancelled);
			if (candidate == null || !seen.add(candidate.id().value())) continue;
			Distance distance;
			if (ownership != null) {
				if (sampledCoast == null) sampledCoast = new CoastIndex(ownedCoast(spawn, ownership.apply(spawn), cancelled), cancelled);
				distance = sampledCoast.distance(ownedCoast(candidate, ownership.apply(candidate), cancelled), cancelled);
			} else if (spawn.canonicalKind().isPresent() && candidate.canonicalKind().isPresent()) {
				if (shoreline == null) shoreline = new ShorelineIndex(spawn.coastline());
				distance = new Distance(0, shoreline.distanceSquared(candidate.coastline(), Long.MAX_VALUE));
			} else {
				distance = boundsDistance(spawn.landBounds(), candidate.landBounds());
			}
			unique.add(new Ranked(candidate, distance));
		}
		unique.sort(Comparator.comparing(Ranked::distance).thenComparing(Ranked::domain, ownership == null ? anchorOrder(spawn) : BY_ID));
		var result = new ArrayList<Candidate>(unique.size() + 1);
		result.add(new Candidate(spawn, 0L));
		for (var candidate : unique) {
			result.add(new Candidate(candidate.domain(), candidate.distance().reported()));
		}
		return result;
	}

	private static long[] ownedCoast(HydrologyDomainDescriptor domain, GeodesicOwnership ownership, BooleanSupplier cancelled) {
		var region = ownership.region();
		int spacing = GeodesicLandRegion.FINE_SPACING;
		long[] coast = new long[Math.min(region.nodeCount(), 256)];
		int count = 0;
		for (int i = 0; i < region.nodeCount(); i++) {
			if ((i & 4095) == 0) check(cancelled);
			var owner = ownership.ownerAtNode(i);
			if (owner == null || !owner.id().equals(domain.id())) continue;
			long node = region.node(i);
			int x = unpackX(node), z = unpackZ(node);
			if (region.indexOfFine(x - 1, z) >= 0 && region.indexOfFine(x + 1, z) >= 0
				&& region.indexOfFine(x, z - 1) >= 0 && region.indexOfFine(x, z + 1) >= 0) continue;
			if (count == coast.length) coast = Arrays.copyOf(coast, Math.min(region.nodeCount(), count * 2));
			coast[count++] = pack(x * spacing, z * spacing);
		}
		// An owner enclosed inside a shared LAND region has an ownership edge but no sampled sea edge.
		return count == 0 ? maskEdge(domain, cancelled) : Arrays.copyOf(coast, count);
	}

	/** An inland owner can still be ranked from the edge of its admitted mask. */
	private static long[] maskEdge(HydrologyDomainDescriptor domain, BooleanSupplier cancelled) {
		long[] mask = domain.coarseLandMask();
		long[] edge = new long[Math.min(mask.length, 256)];
		int count = 0, spacing = domain.coarseSpacing();
		for (int i = 0; i < mask.length; i++) {
			if ((i & 4095) == 0) check(cancelled);
			int x = unpackX(mask[i]), z = unpackZ(mask[i]);
			if (contains(mask, (long) x - 1, z) && contains(mask, (long) x + 1, z)
				&& contains(mask, x, (long) z - 1) && contains(mask, x, (long) z + 1)) continue;
			if (count == edge.length) edge = Arrays.copyOf(edge, Math.min(mask.length, count * 2));
			edge[count++] = pack(Math.multiplyExact(x, spacing), Math.multiplyExact(z, spacing));
		}
		if (count == 0) throw new IllegalArgumentException("Island selection requires sampled land");
		return Arrays.copyOf(edge, count);
	}

	private static boolean contains(long[] mask, long x, long z) {
		return x >= Integer.MIN_VALUE && x <= Integer.MAX_VALUE && z >= Integer.MIN_VALUE && z <= Integer.MAX_VALUE
			&& Arrays.binarySearch(mask, pack((int) x, (int) z)) >= 0;
	}

	private static void check(BooleanSupplier cancelled) {
		if (cancelled.getAsBoolean()) throw new CancellationException("Island selection was cancelled");
	}

	static Comparator<Candidate> order(HydrologyDomainDescriptor spawn) {
		return Comparator.comparingLong(Candidate::coastDistanceSquared)
			.thenComparing(Candidate::domain, anchorOrder(spawn));
	}

	private static Comparator<HydrologyDomainDescriptor> anchorOrder(HydrologyDomainDescriptor spawn) {
		return Comparator.comparing((HydrologyDomainDescriptor domain) -> Distance.between(
			(long) spawn.canonicalAnchorX() - domain.canonicalAnchorX(), (long) spawn.canonicalAnchorZ() - domain.canonicalAnchorZ()))
			.thenComparing(BY_ID);
	}

	private static Distance boundsDistance(HydrologyBounds first, HydrologyBounds second) {
		long dx = axisDistance(first.minX(), first.maxX(), second.minX(), second.maxX());
		long dz = axisDistance(first.minZ(), first.maxZ(), second.minZ(), second.maxZ());
		return Distance.between(dx, dz);
	}

	private static long axisDistance(int firstMin, int firstMax, int secondMin, int secondMax) {
		return Math.max(0L, Math.max((long) secondMin - firstMax, (long) firstMin - secondMax));
	}

	private record Ranked(HydrologyDomainDescriptor domain, Distance distance) {}

	/** Two full signed world axes need 65 bits for the exact squared distance. */
	private record Distance(int carry, long low) implements Comparable<Distance> {
		static Distance between(long dx, long dz) {
			long x = dx * dx, z = dz * dz;
			long sum = x + z;
			return new Distance(Long.compareUnsigned(sum, x) < 0 ? 1 : 0, sum);
		}

		@Override public int compareTo(Distance other) {
			return this.carry != other.carry ? Integer.compare(this.carry, other.carry)
				: Long.compareUnsigned(this.low, other.low);
		}

		long reported() { return this.carry == 0 && this.low >= 0 ? this.low : Long.MAX_VALUE; }
	}

	private static final class CoastIndex {
		private final long[] points;
		private final Box root;

		CoastIndex(long[] points, BooleanSupplier cancelled) {
			this.points = points;
			this.root = build(0, points.length, cancelled);
		}

		Distance distance(long[] coast, BooleanSupplier cancelled) {
			Distance best = new Distance(1, -1L);
			for (int i = 0; i < coast.length; i++) {
				if ((i & 255) == 0) check(cancelled);
				best = nearest(this.root, unpackX(coast[i]), unpackZ(coast[i]), best);
				if (best.carry() == 0 && best.low() == 0) break;
			}
			return best;
		}

		private Box build(int from, int to, BooleanSupplier cancelled) {
			int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
			for (int i = from; i < to; i++) {
				if ((i & 4095) == 0) check(cancelled);
				int x = unpackX(points[i]), z = unpackZ(points[i]);
				minX = Math.min(minX, x); maxX = Math.max(maxX, x);
				minZ = Math.min(minZ, z); maxZ = Math.max(maxZ, z);
			}
			if (to - from <= 32) return new Box(minX, minZ, maxX, maxZ, from, to, null, null);
			boolean zFirst = (long) maxZ - minZ > (long) maxX - minX;
			if (zFirst) flip(from, to);
			Arrays.sort(points, from, to);
			if (zFirst) flip(from, to);
			int middle = from + (to - from) / 2;
			return new Box(minX, minZ, maxX, maxZ, from, to, build(from, middle, cancelled), build(middle, to, cancelled));
		}

		private void flip(int from, int to) {
			for (int i = from; i < to; i++) points[i] = pack(unpackZ(points[i]), unpackX(points[i]));
		}

		private Distance nearest(Box box, int x, int z, Distance best) {
			if (box.bound(x, z).compareTo(best) >= 0) return best;
			if (box.low() == null) {
				for (int i = box.from(); i < box.to(); i++) {
					Distance distance = Distance.between((long) x - unpackX(points[i]), (long) z - unpackZ(points[i]));
					if (distance.compareTo(best) < 0) best = distance;
				}
				return best;
			}
			Box first = box.low(), second = box.high();
			if (second.bound(x, z).compareTo(first.bound(x, z)) < 0) {
				first = second;
				second = box.low();
			}
			return nearest(second, x, z, nearest(first, x, z, best));
		}
	}

	private record Box(int minX, int minZ, int maxX, int maxZ, int from, int to, Box low, Box high) {
		Distance bound(int x, int z) {
			return Distance.between((long) x - Math.clamp(x, minX, maxX), (long) z - Math.clamp(z, minZ, maxZ));
		}
	}

	public record Candidate(HydrologyDomainDescriptor domain, long coastDistanceSquared) {
		public Candidate {
			if (domain == null || coastDistanceSquared < 0L) throw new IllegalArgumentException("Invalid island candidate");
		}
	}
}
