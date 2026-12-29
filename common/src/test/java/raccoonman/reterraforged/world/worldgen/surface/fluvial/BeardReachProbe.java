package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

import org.spongepowered.asm.mixin.transformer.meta.MixinMerged;

import it.unimi.dsi.fastutil.objects.ObjectListIterator;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import raccoonman.reterraforged.compat.beard.ForestCode;
import raccoonman.reterraforged.compat.hooks.TransformedClass;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.densityfunction.StructureBeard;
import raccoonman.reterraforged.world.worldgen.surface.CornerBiomes;

public final class BeardReachProbe {
	private final NoiseRowsProbe game;
	private final ChunkPos hill;
	private final int top, y;

	public static void main(String[] args) throws Exception {
		onAHill(BeardReachProbe::compare);
	}

	/** The same game after The Twilight Forest has changed the beardifier. */
	public static final class Forest {
		public static void main(String[] args) throws Exception {
			onAHill(BeardReachProbe::compareInTheForest);
		}
	}

	private interface Program {
		void run(BeardReachProbe probe) throws Exception;
	}

	private static void onAHill(Program program) throws Exception {
		TestContexts.bootstrapMinecraft();
		NoiseRowsProbe.registerFunctions();
		var preset = TestContexts.preset();
		var game = new NoiseRowsProbe(preset);
		try {
			var levels = ((RTFRandomState) (Object) game.randomState).generatorContext().levels;
			var hill = game.lowest(height -> Math.abs(height - levels.water(40)));
			program.run(new BeardReachProbe(game, hill));
		} finally {
			((RTFRandomState) (Object) game.randomState).closeGeneratorContext();
		}
	}

	public static final class Unknown {
		public static void main(String[] args) {
			TestContexts.bootstrapMinecraft();
			for (int i = 0; i < 2; i++) {
				assertEquals(320, StructureBeard.endOf(NoiseRowsProbe.beard(List.of(), List.of()), 320));
			}
		}
	}

	/** The field that the mod puts into the class, null in the game without it. */
	private static final Field LIST = Arrays.stream(Beardifier.class.getFields()).filter(field -> field.getName().equals(ForestCode.LIST)).findFirst().orElse(null);

	private BeardReachProbe(NoiseRowsProbe game, ChunkPos hill) {
		this.game = game;
		this.hill = hill;
		this.top = game.minY + game.allRows * game.rowBlocks;
		this.y = this.top - 96;
	}

	private void compare() throws Exception {
		String access = "raccoonman.reterraforged.test.beardaccess.mixin.";
		assertTrue(TransformedClass.hasMixin(Beardifier.class, access));
		assertTrue(TransformedClass.hasMixin(BiomeManager.class, access));
		var bridges = new HashSet<String>();
		for (var method : Beardifier.class.getDeclaredMethods()) {
			var mark = method.getAnnotation(MixinMerged.class);
			if (mark != null && method.getName().contains("$mixinextras$bridge$")) bridges.add(mark.mixin());
		}
		assertTrue(bridges.contains("dev.worldgen.lithostitched.mixin.common.BeardifierMixin"), bridges.toString());
		assertTrue(bridges.contains("dev.xkmc.golemdungeons.mixin.BeardifierMixin"), bridges.toString());
		this.run("empty", Integer.MIN_VALUE, () -> {});
		this.run("piece", this.y + 12, () -> TestBeards.moogPiece(this.y, false));
		this.run("band", this.y + 22, () -> TestBeards.moogPiece(this.y, true));
		this.run("junction", this.y + 2, () -> TestBeards.moogJoint(this.y));
		this.run("YUNG piece", this.y + 16, () -> TestBeards.yung(this.y, true));
		this.run("inverted padding", this.y + 23, () -> TestBeards.invertedPadding(this.y));
		this.run("YUNG junction", this.y + 8, () -> TestBeards.yung(this.y, false));
		this.run("road", this.y, () -> TestBeards.road(this.y, false));
		var box = new BoundingBox(this.hill.getBlockX(1), this.y, this.hill.getBlockZ(1), this.hill.getBlockX(8), this.y + 4, this.hill.getBlockZ(9));
		var piece = new Beardifier.Rigid(box, TerrainAdjustment.BURY, 9);
		this.run("rigid", this.y + 21, () -> TestBeards.road(0, false), piece);
		this.run("combined", this.y + 24, () -> {
			TestBeards.moogPiece(this.y, true);
			TestBeards.yung(this.y + 16, false);
			TestBeards.road(this.y + 8, false);
		}, piece);

		// The changed stamp first disagrees at the last column of the excluded layer, on a row boundary.
		this.run("changed", this.y, () -> TestBeards.road(this.y, true));
		assertEquals(this.top, StructureBeard.endOf(NoiseRowsProbe.beard(List.of(), List.of()), this.top));
	}

	private void compareInTheForest() throws Exception {
		this.run("no list", Integer.MIN_VALUE, () -> {});
		this.run("empty list", Integer.MIN_VALUE, () -> TestBeards.forest());
		this.run("empty list with others", this.y + 24, () -> {
			TestBeards.forest();
			TestBeards.moogPiece(this.y, true);
			TestBeards.yung(this.y + 16, false);
			TestBeards.road(this.y + 8, false);
		});
		int high = this.top - 20;
		this.run("list", this.top, () -> TestBeards.forest(this.y, high));
		this.run("list with others", this.top, () -> {
			TestBeards.forest(high);
			TestBeards.moogPiece(this.y, false);
			TestBeards.road(this.y + 8, false);
		});

		TestBeards.reset();
		for (var list : List.of(new LookedAt(0, 0), new LookedAt(0, 1), new LookedAt(1, 1))) {
			var beard = NoiseRowsProbe.beard(List.of(), List.of());
			LIST.set(beard, list);
			assertEquals(list.size == 0 ? Integer.MIN_VALUE : this.top, StructureBeard.endOf(beard, this.top), list.toString());
		}
		this.run("changed", this.y, () -> TestBeards.road(this.y, true));
	}

	/** The iterator of the mod's list, wherever it stands. Whoever moves it fails. */
	private record LookedAt(int place, int size) implements ObjectListIterator<DensityFunction> {
		@Override public boolean hasNext() { return this.place < this.size; }
		@Override public boolean hasPrevious() { return this.place > 0; }
		@Override public int nextIndex() { return this.place; }
		@Override public int previousIndex() { return this.place - 1; }
		@Override public DensityFunction next() { throw new AssertionError("moved on"); }
		@Override public DensityFunction previous() { throw new AssertionError("moved back"); }
	}

	private Beardifier beard(Beardifier.Rigid... pieces) throws ReflectiveOperationException {
		var beard = NoiseRowsProbe.beard(List.of(pieces), List.of());
		if (TestBeards.forest != null) LIST.set(beard, TestBeards.forest.iterator());
		return beard;
	}

	private void run(String name, int expected, Runnable setup, Beardifier.Rigid... pieces) throws Exception {
		TestBeards.reset();
		setup.run();
		var reference = this.beard(pieces);
		var before = this.game.fill(this.hill, new EveryBlock(reference));
		int old = TestBeards.questions;
		assertTrue(old > 0, name);

		TestBeards.reset();
		setup.run();
		var beard = this.beard(pieces);
		if (TestBeards.moogPieces != null) TestBeards.moogPieces.next();
		int end = StructureBeard.endOf(beard, this.top);
		if (TestBeards.moogPieces != null) assertTrue(TestBeards.moogPieces.hasNext(), name);
		assertEquals(expected, end, name);
		boolean whole = TestBeards.forest != null && !TestBeards.forest.isEmpty();
		assertEquals(whole, end == this.top, name);
		boolean changed = name.equals("changed");
		if (!changed) {
			for (int y = Math.max(this.game.minY, end); y < this.top; y++) {
				for (int z = 0; z < 16; z++) {
					for (int x = 0; x < 16; x++) {
						var at = new DensityFunction.SinglePointContext(this.hill.getBlockX(x), y, this.hill.getBlockZ(z));
						assertTrue(reference.compute(at) <= 0, name);
					}
				}
			}
		}
		var after = this.game.fill(this.hill, beard);
		int now = TestBeards.questions;
		if (end == Integer.MIN_VALUE) {
			assertEquals(0, now);
			assertInstanceOf(CornerBiomes.class, CornerBiomes.forChunk(new BiomeManager(after, 42L), after));
		} else if (changed) {
			assertEquals(old + 256, now);
		} else if (whole) {
			assertEquals(old, now, name);
			assertFalse(after.getBlockState(this.hill.getBlockAt(15, this.top - 20, 15)).isAir(), name);
		} else {
			assertEquals(old - (this.top - end) * 256 + 256, now, name);
		}
		SurfaceSectionsProbe.assertSameChunk(before, after);
		int rows = NoiseRowsProbe.highestCorner(before);
		assertEquals(rows, NoiseRowsProbe.highestCorner(after), name);
		this.game.assertFullHeight(name, after);
		System.err.printf("[beard] %s end=%d rows=%d before=%d after=%d%n", name, end, rows, old, now);
	}

	/** Identical computation through an unknown class makes the old loop start at the world top. */
	private record EveryBlock(Beardifier beard) implements DensityFunctions.BeardifierOrMarker {
		@Override public double compute(DensityFunction.FunctionContext at) { return this.beard.compute(at); }
		@Override public double minValue() { return this.beard.minValue(); }
		@Override public double maxValue() { return this.beard.maxValue(); }
	}
}
