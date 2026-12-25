package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.BooleanSupplier;

import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;

public final class FluvialIslandSelector {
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
		if (spawn == null || candidates == null || cancelled == null || maximumIslands < 1 || maximumIslands > 5) {
			throw new IllegalArgumentException("Island selection inputs are invalid");
		}
		List<Candidate> unique = new ArrayList<>();
		unique.add(new Candidate(spawn, 0L));
		for (HydrologyDomainDescriptor candidate : candidates) {
			if (cancelled.getAsBoolean()) throw new java.util.concurrent.CancellationException("Island selection was cancelled");
			if (candidate == null || candidate.id().equals(spawn.id()) || unique.stream().anyMatch(value -> value.domain().id().equals(candidate.id()))) continue;
			unique.add(new Candidate(candidate, distanceSquared(spawn.landBounds(), candidate.landBounds())));
		}
		unique.subList(1, unique.size()).sort(Comparator.comparingLong(Candidate::coastDistanceSquared)
			.thenComparing(candidate -> anchorDistanceSquared(spawn, candidate.domain()))
			.thenComparing(candidate -> candidate.domain().id().value()));
		return unique;
	}

	private static BigInteger anchorDistanceSquared(HydrologyDomainDescriptor from, HydrologyDomainDescriptor to) {
		long dx = (long) from.canonicalAnchorX() - to.canonicalAnchorX();
		long dz = (long) from.canonicalAnchorZ() - to.canonicalAnchorZ();
		// Opposite-sign int coordinates can be more than sqrt(Long.MAX_VALUE) apart.
		return BigInteger.valueOf(dx).pow(2).add(BigInteger.valueOf(dz).pow(2));
	}

	private static long distanceSquared(HydrologyBounds first, HydrologyBounds second) {
		long dx = axisDistance(first.minX(), first.maxX(), second.minX(), second.maxX());
		long dz = axisDistance(first.minZ(), first.maxZ(), second.minZ(), second.maxZ());
		return Math.addExact(Math.multiplyExact(dx, dx), Math.multiplyExact(dz, dz));
	}

	private static long axisDistance(int firstMin, int firstMax, int secondMin, int secondMax) {
		if (firstMax >= secondMin && secondMax >= firstMin) return 0L;
		return firstMax < secondMin ? (long) secondMin - firstMax : (long) firstMin - secondMax;
	}

	public record Candidate(HydrologyDomainDescriptor domain, long coastDistanceSquared) {
		public Candidate {
			if (domain == null || coastDistanceSquared < 0L) throw new IllegalArgumentException("Invalid island candidate");
		}
	}
}
