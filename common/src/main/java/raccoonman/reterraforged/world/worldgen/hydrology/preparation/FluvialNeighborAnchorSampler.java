package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.LongBinaryOperator;

import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;

@FunctionalInterface
public interface FluvialNeighborAnchorSampler {
	List<int[]> sample(HydrologyDomainDescriptor spawn, BooleanSupplier cancelled);

	static FluvialNeighborAnchorSampler none() {
		return (spawn, cancelled) -> List.of();
	}

	static FluvialNeighborAnchorSampler nearestCenter(LongBinaryOperator nearestCenter) {
		if (nearestCenter == null) throw new IllegalArgumentException("Nearest continent center lookup is required");
		return (spawn, cancelled) -> {
			HydrologyBounds bounds = spawn.landBounds();
			int width = Math.addExact(Math.subtractExact(bounds.maxX(), bounds.minX()), 1);
			int height = Math.addExact(Math.subtractExact(bounds.maxZ(), bounds.minZ()), 1);
			int margin = Math.max(spawn.coarseSpacing() * 4, Math.max(width, height) / 8);
			List<int[]> anchors = new ArrayList<>();
			Set<Long> seen = new HashSet<>();
			for (int ring = 1; ring <= 3; ring++) {
				if (cancelled.getAsBoolean()) throw new java.util.concurrent.CancellationException("Neighbor island sampling was cancelled");
				int outward = Math.multiplyExact(margin, ring);
				for (int step = 0; step <= 4; step++) {
					int x = interpolate(bounds.minX(), bounds.maxX(), step, 4);
					int z = interpolate(bounds.minZ(), bounds.maxZ(), step, 4);
					add(nearestCenter, x, Math.subtractExact(bounds.minZ(), outward), anchors, seen);
					add(nearestCenter, x, Math.addExact(bounds.maxZ(), outward), anchors, seen);
					add(nearestCenter, Math.subtractExact(bounds.minX(), outward), z, anchors, seen);
					add(nearestCenter, Math.addExact(bounds.maxX(), outward), z, anchors, seen);
				}
			}
			return List.copyOf(anchors);
		};
	}

	private static int interpolate(int minimum, int maximum, int step, int steps) {
		return Math.toIntExact((long) minimum + ((long) maximum - minimum) * step / steps);
	}

	private static void add(LongBinaryOperator nearestCenter, int x, int z, List<int[]> anchors, Set<Long> seen) {
		long center = nearestCenter.applyAsLong(x, z);
		if (seen.add(center)) anchors.add(new int[] { (int) (center >> 32), (int) center });
	}
}