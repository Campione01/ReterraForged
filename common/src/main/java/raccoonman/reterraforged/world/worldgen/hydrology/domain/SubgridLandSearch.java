package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import org.jetbrains.annotations.Nullable;

/**
 * Caller-confined, non-reentrant block-level LAND search. Predicates must remain stable during a call; no predicate or world
 * state is retained afterwards. Only four-neighbour LAND paths of at most 64 steps can attach to an owned 16-grid LAND sample.
 */
public final class SubgridLandSearch {
	public static final int MAX_STEPS = 64;
	private static final int SAMPLE_SPACING = 16;
	private static final int SIDE = 2 * MAX_STEPS + 1;
	private static final int MAX_LAND_NODES = 1 + 2 * MAX_STEPS * (MAX_STEPS + 1);
	private static final int[][] STEPS = {{1, 0}, {0, 1}, {-1, 0}, {0, -1}};
	private final TerrainSurfaceSampler.Sample sample = new TerrainSurfaceSampler.Sample();
	private final boolean reverseTraversal;
	private byte[] seen;
	private int[] queue;

	public record Hit(int x, int z, int steps) {}

	/**
	 * completedSteps is the last fully examined LAND distance layer, or zero when the start is SEA. A null hit certifies only
	 * that no owned sample was found in this bounded search; it does not classify a component or claim closure beyond the bound.
	 * landVisited counts enqueued LAND points; terrainSamples and ownershipChecks count actual callback invocations.
	 */
	public record Result(@Nullable Hit hit, int completedSteps, int landVisited, int terrainSamples, int ownershipChecks) {}

	@FunctionalInterface
	public interface OwnedSite { boolean owned(int x, int z); }

	public SubgridLandSearch() { this(false); }

	/** Test-only traversal permutation; it cannot change distances or signed-coordinate tie breaking. */
	SubgridLandSearch(boolean reverseTraversal) { this.reverseTraversal = reverseTraversal; }

	public @Nullable Hit find(int x, int z, TerrainSurfaceSampler terrain, OwnedSite ownership, BooleanSupplier cancelled) {
		return findDetailed(x, z, terrain, ownership, cancelled).hit();
	}

	public Result findDetailed(int x, int z, TerrainSurfaceSampler terrain, OwnedSite ownership, BooleanSupplier cancelled) {
		Objects.requireNonNull(terrain); Objects.requireNonNull(ownership); Objects.requireNonNull(cancelled);
		check(cancelled);
		terrain.sample(x, z, this.sample);
		check(cancelled);
		if (!this.sample.land()) return new Result(null, 0, 0, 1, 0);
		if (this.seen == null) {
			this.seen = new byte[SIDE * SIDE];
			this.queue = new int[MAX_LAND_NODES];
		} else Arrays.fill(this.seen, (byte) 0);
		int start = MAX_STEPS * SIDE + MAX_STEPS;
		this.seen[start] = 1;
		this.queue[0] = start;
		int head = 0, tail = 1, samples = 1, ownershipChecks = 0, completed = 0;
		for (int distance = 0; head < tail && distance <= MAX_STEPS; distance++) {
			int end = tail;
			Hit best = null;
			// Finish the complete shortest layer before expanding any of it or choosing among tied donors.
			for (int i = head; i < end; i++) {
				check(cancelled);
				int node = this.queue[i];
				int bx = (int) ((long) x + node % SIDE - MAX_STEPS), bz = (int) ((long) z + node / SIDE - MAX_STEPS);
				if (bx % SAMPLE_SPACING != 0 || bz % SAMPLE_SPACING != 0) continue;
				ownershipChecks++;
				boolean owned = ownership.owned(bx, bz);
				check(cancelled);
				if (owned && (best == null || bx < best.x() || bx == best.x() && bz < best.z())) best = new Hit(bx, bz, distance);
			}
			completed = distance;
			if (best != null || distance == MAX_STEPS) return new Result(best, completed, tail, samples, ownershipChecks);
			for (int i = head; i < end; i++) {
				check(cancelled);
				int node = this.queue[i], localX = node % SIDE, localZ = node / SIDE;
				for (int direction = 0; direction < STEPS.length; direction++) {
					int[] step = STEPS[this.reverseTraversal ? STEPS.length - 1 - direction : direction];
					int nx = localX + step[0], nz = localZ + step[1];
					if (nx < 0 || nz < 0 || nx >= SIDE || nz >= SIDE) continue;
					int next = nz * SIDE + nx;
					if (this.seen[next] != 0) continue;
					this.seen[next] = 1;
					long bx = (long) x + nx - MAX_STEPS, bz = (long) z + nz - MAX_STEPS;
					if (bx < Integer.MIN_VALUE || bx > Integer.MAX_VALUE || bz < Integer.MIN_VALUE || bz > Integer.MAX_VALUE) continue;
					check(cancelled);
					terrain.sample((int) bx, (int) bz, this.sample);
					samples++;
					check(cancelled);
					if (this.sample.land()) this.queue[tail++] = next;
				}
			}
			head = end;
		}
		check(cancelled);
		return new Result(null, completed, tail, samples, ownershipChecks);
	}

	private static void check(BooleanSupplier cancelled) {
		if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) throw new CancellationException("Subgrid LAND search cancelled");
	}
}
