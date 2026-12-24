package raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter;

import static java.lang.Float.floatToRawIntBits;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.WorldFilters;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileCost;

/** Scalar reference for one generator. Compare the ordered kernels on the same pre-filter cells.
 * The paired production generator runs independently with no witness installed. */
public final class DropletWitness extends WorldFilters {
	private final Erosion scalar;
	private final PackedErosion packed;
	private final Smoothing smoothing;
	private final int rounds;
	private final Trace trace;
	private final Copy shadow, reference;
	private int passes;

	public DropletWitness(GeneratorContext context, Size size) {
		super(context);
		var filters = context.preset.filters();
		this.scalar = Erosion.factory(context).apply(size.total());
		this.packed = PackedErosion.factory(context, null).apply(size.total());
		this.smoothing = Smoothing.make(filters.smoothing, context.levels);
		this.rounds = filters.smoothing.iterations;
		this.trace = new Trace(size, filters.erosion.dropletsPerChunk, filters.erosion.dropletLifetime);
		this.shadow = new Copy(size);
		this.reference = new Copy(size);
	}

	public int drops() { return this.trace.drops; }
	public int steps() { return this.trace.steps; }
	public int uphill() { return this.trace.uphill; }

	@Override
	protected void applyErosion(Tile map, int x, int z, int iterations) {
		this.passes++;
		this.shadow.load(map);
		this.trace.start(map, false);
		this.scalar.apply(map, iterations, this.trace);
		this.trace.start(map, true);
		this.packed.apply(this.shadow, iterations, this.trace);
		this.trace.finish();
		same(map, this.shadow, 0);

		this.reference.load(map);
		for (int i = 1; i <= this.rounds; i++) {
			this.smoothing.apply(this.reference, x, z, 1);
			this.smoothing.apply(this.shadow, x, z, 1);
			same(this.reference, this.shadow, i);
		}
	}

	@Override
	public void apply(Tile tile, boolean optional, @Nullable Runnable finishTerrain, @Nullable TileCost cost) {
		int previous = this.passes;
		super.apply(tile, optional, () -> {
			assertEquals(previous + 1, this.passes, "fixture must enter erosion exactly once");
			same(tile, this.shadow, this.rounds);
			if (finishTerrain != null) finishTerrain.run();
		}, cost);
	}

	private static void same(Filterable a, Filterable b, int round) {
		for (int i = 0; i < a.getBlockSize().arraySize(); i++) {
			Cell expected = a.getBacking()[i], actual = b.getBacking()[i];
			if (floatToRawIntBits(expected.height) != floatToRawIntBits(actual.height)
					|| floatToRawIntBits(expected.heightErosion) != floatToRawIntBits(actual.heightErosion)
					|| floatToRawIntBits(expected.sediment) != floatToRawIntBits(actual.sediment)) {
				String at = "round " + round + " cell " + i;
				assertEquals(floatToRawIntBits(expected.height), floatToRawIntBits(actual.height), at + " height");
				assertEquals(floatToRawIntBits(expected.heightErosion), floatToRawIntBits(actual.heightErosion), at + " erosion");
				assertEquals(floatToRawIntBits(expected.sediment), floatToRawIntBits(actual.sediment), at + " deposit");
			}
		}
	}

	static final class Copy implements Filterable {
		private final Size size;
		private final Cell[] cells;
		private int x, z;

		Copy(Size size) {
			this.size = size;
			this.cells = new Cell[size.arraySize()];
			for (int i = 0; i < this.cells.length; i++) this.cells[i] = new Cell();
		}

		void load(Filterable from) {
			assertEquals(this.size, from.getBlockSize());
			this.x = from.getBlockX();
			this.z = from.getBlockZ();
			for (int i = 0; i < this.cells.length; i++) this.cells[i].copyFrom(from.getBacking()[i]);
		}

		@Override public Size getBlockSize() { return this.size; }
		@Override public int getBlockX() { return this.x; }
		@Override public int getBlockZ() { return this.z; }
		@Override public Cell[] getBacking() { return this.cells; }
		@Override public Cell getCellRaw(int x, int z) { return this.cells[this.size.indexOf(x, z)]; }
	}

	/** Record just one tile of scalar events. The second pass consumes each raw word once. */
	static final class Trace implements Erosion.Witness {
		private final int[] words;
		private final int expectedDrops;
		private boolean comparing;
		private int position, limit, drops, steps, uphill;
		private float carried;
		private String origin;

		Trace(Size size, int iterations, int lifetime) {
			int chunks = size.total() >> 4;
			this.expectedDrops = iterations * chunks * chunks;
			this.words = new int[this.expectedDrops * (6 + 3 * lifetime)];
		}

		void start(Filterable map, boolean comparing) {
			if (comparing) this.limit = this.position;
			this.comparing = comparing;
			this.position = this.drops = this.steps = this.uphill = 0;
			this.origin = map.getBlockX() + "," + map.getBlockZ();
		}

		@Override public void drop(int iteration, int x, int z, float px, float pz) {
			this.drops++;
			this.carried = 0;
			word(Integer.MIN_VALUE, "start");
			word(iteration, "iteration");
			word(x, "chunk x");
			word(z, "chunk z");
			word(floatToRawIntBits(px), "x");
			word(floatToRawIntBits(pz), "z");
		}

		@Override public void step(int index, float delta, float sediment, boolean stopped) {
			this.steps++;
			word(stopped ? ~index : index, "step cell");
			word(floatToRawIntBits(delta), "slope");
			word(floatToRawIntBits(sediment), "sediment");
			if (delta > 0 && this.carried > sediment) this.uphill++;
			this.carried = sediment;
		}

		private void word(int actual, String field) {
			if (!this.comparing) this.words[this.position] = actual;
			else if (this.position >= this.limit || this.words[this.position] != actual) {
				String expected = this.position >= this.limit ? "end" : Integer.toHexString(this.words[this.position]);
				throw new AssertionError(this.origin + " drop " + this.drops + " step " + this.steps + " " + field
					+ " expected " + expected + " actual " + Integer.toHexString(actual));
			}
			this.position++;
		}

		int uphill() { return this.uphill; }

		void finish() {
			assertEquals(this.expectedDrops, this.drops);
			assertTrue(this.steps >= this.drops);
			assertEquals(this.limit, this.position, "packed trace ended early");
		}
	}
}
