package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Objects;
import java.util.Optional;

import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;

/** The regular block-coordinate grid sampled for a single solve. */
public record PreparationLattice(int originX, int originZ, int spacing, int width, int height, boolean enclosed) {
	static final int MIN_BUDGET_SPACING = 8;
	static final int MAX_BUDGET_SPACING = 96;
	static final int BUDGET_SPACING_STEP = 4;
	private static final int ALIGNMENT = 192;
	private static final int CUT_SPACING = 16;
	private static final int[] SPACINGS = {8, 12, 16, 24, 32};

	public PreparationLattice {
		if (spacing < 1 || width < 3 || height < 3 || (long) width * height > Integer.MAX_VALUE
			|| originX + (long) (width - 1) * spacing > Integer.MAX_VALUE
			|| originZ + (long) (height - 1) * spacing > Integer.MAX_VALUE) {
			throw new IllegalArgumentException("Invalid preparation lattice geometry");
		}
	}

	/** sampledBounds already includes the resolver's ocean guard. Null requests a cut around the anchor. */
	public static PreparationLattice plan(HydrologyBounds sampledBounds, int anchorX, int anchorZ, int budget) {
		if (budget < 1) throw new IllegalArgumentException("Preparation lattice node budget must be positive");
		if (sampledBounds != null) {
			long x = alignDown(sampledBounds.minX());
			long z = alignDown(sampledBounds.minZ());
			long extentX = Math.max(ALIGNMENT, alignDown((long) sampledBounds.maxX() + ALIGNMENT - 1) - x);
			long extentZ = Math.max(ALIGNMENT, alignDown((long) sampledBounds.maxZ() + ALIGNMENT - 1) - z);
			for (int spacing : SPACINGS) {
				long width = extentX / spacing + 1;
				long height = extentZ / spacing + 1;
				if (width * height <= budget) {
					return new PreparationLattice(Math.toIntExact(x), Math.toIntExact(z), spacing, (int) width, (int) height, true);
				}
			}
		}

		int nodesPerSide = (int) Math.sqrt(budget);
		int extent = (nodesPerSide - 1) / (ALIGNMENT / CUT_SPACING) * ALIGNMENT;
		if (extent == 0) throw new IllegalArgumentException("Preparation lattice node budget cannot fit an aligned cut");
		int originX = Math.toIntExact(alignDown((long) anchorX - extent / 2 + ALIGNMENT / 2));
		int originZ = Math.toIntExact(alignDown((long) anchorZ - extent / 2 + ALIGNMENT / 2));
		return new PreparationLattice(originX, originZ, CUT_SPACING, extent / CUT_SPACING + 1, extent / CUT_SPACING + 1, false);
	}

	/** The finest candidate for the guarded box alone. The final budget choice must also fit after growth. */
	static Optional<PreparationLattice> planBudget(HydrologyBounds sampledBounds, int budget) {
		for (int spacing = MIN_BUDGET_SPACING; spacing <= MAX_BUDGET_SPACING; spacing += BUDGET_SPACING_STEP) {
			var candidate = budgetCandidate(sampledBounds, budget, spacing);
			if (candidate.isPresent()) return candidate;
		}
		return Optional.empty();
	}

	/** Initial coverage of known LAND seeds, including the ownership ring and reader margin; fine flooding may grow it. */
	static Optional<PreparationLattice> coverageCandidate(HydrologyBounds landBounds, int budget, int spacing) {
		Objects.requireNonNull(landBounds);
		if (budget < 1) throw new IllegalArgumentException("Preparation lattice node budget must be positive");
		if (spacing < MIN_BUDGET_SPACING || spacing > MAX_BUDGET_SPACING || spacing % BUDGET_SPACING_STEP != 0) {
			throw new IllegalArgumentException("Invalid coverage lattice spacing");
		}
		int padding = (NodeKindBuilder.ringNodes(spacing) + 2) * spacing;
		try {
			return budgetCandidate(landBounds.expand(padding), budget, spacing);
		} catch (ArithmeticException unrepresentable) {
			return Optional.empty();
		}
	}

	/** A budget candidate is always enclosed; no cut or finer-origin realignment is allowed. */
	static Optional<PreparationLattice> budgetCandidate(HydrologyBounds sampledBounds, int budget, int spacing) {
		Objects.requireNonNull(sampledBounds);
		if (budget < 1) throw new IllegalArgumentException("Preparation lattice node budget must be positive");
		if (spacing < MIN_BUDGET_SPACING || spacing > MAX_BUDGET_SPACING || spacing % BUDGET_SPACING_STEP != 0) {
			throw new IllegalArgumentException("Invalid budget lattice spacing");
		}
		long x = alignDown(sampledBounds.minX());
		long z = alignDown(sampledBounds.minZ());
		long extentX = Math.max(ALIGNMENT, alignDown((long) sampledBounds.maxX() + ALIGNMENT - 1) - x);
		long extentZ = Math.max(ALIGNMENT, alignDown((long) sampledBounds.maxZ() + ALIGNMENT - 1) - z);
		long width = Math.ceilDiv(extentX, spacing) + 1;
		long height = Math.ceilDiv(extentZ, spacing) + 1;
		if (width > budget / height || x < Integer.MIN_VALUE || z < Integer.MIN_VALUE
			|| x + (width - 1) * spacing > Integer.MAX_VALUE || z + (height - 1) * spacing > Integer.MAX_VALUE) {
			return Optional.empty();
		}
		return Optional.of(new PreparationLattice((int) x, (int) z, spacing, (int) width, (int) height, true));
	}

	public int nodes() {
		return width * height;
	}

	public int blockX(int i) {
		return (int) (originX + (long) Objects.checkIndex(i, width) * spacing);
	}

	public int blockZ(int j) {
		return (int) (originZ + (long) Objects.checkIndex(j, height) * spacing);
	}

	public int maxX() {
		return blockX(width - 1);
	}

	public int maxZ() {
		return blockZ(height - 1);
	}

	private static long alignDown(long block) {
		return Math.floorDiv(block, ALIGNMENT) * ALIGNMENT;
	}
}
