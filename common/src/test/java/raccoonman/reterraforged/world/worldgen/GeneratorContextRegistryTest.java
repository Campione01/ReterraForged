package raccoonman.reterraforged.world.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.core.HolderGetter;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.CountingOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlayRegistry;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.WaterFixtureOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;

/**
 * GeneratorContext's signatures without an overlay resolve through the process registry (W7a decision 5), and a shared overlay
 * outlives the release of one of its contexts (decision 6).
 */
class GeneratorContextRegistryTest {
	static final int SEED = 0;
	static final int TILE_BLOCKS = 16 << TestContexts.TILE_SIZE;
	static final int SIZE = TestContexts.TILE_SIZE, BATCH = TestContexts.BATCH_COUNT;
	static Preset realistic;
	static HolderGetter<Noise> noise;
	static WaterFixtureOverlay fixture;
	static int tileX, tileZ;
	final List<GeneratorContext> contexts = new ArrayList<>();

	@BeforeAll
	static void setUp() {
		TestContexts.bootstrapMinecraft();
		realistic = TestContexts.preset();
		realistic.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		noise = TestContexts.noise(realistic);
		GeneratorContext probe = GeneratorContext.makeUncached(realistic, noise, SEED, SIZE, 1, BATCH, null);
		Heightmap heightmap = probe.generator.getHeightmap();
		long centre = heightmap.continent().getNearestCenter(0, 0);
		int[] site = WaterFixtureOverlay.findSite(heightmap, probe.levels, TILE_BLOCKS, PosUtil.unpackLeft(centre), PosUtil.unpackRight(centre));
		fixture = new WaterFixtureOverlay(heightmap, probe.levels, site[0], site[1]);
		tileX = Math.floorDiv(site[0], TILE_BLOCKS);
		tileZ = Math.floorDiv(site[1], TILE_BLOCKS);
	}

	@AfterEach
	void closeContexts() {
		this.contexts.forEach(GeneratorContext::close);
		this.contexts.clear();
	}

	GeneratorContext keep(GeneratorContext context) {
		this.contexts.add(context);
		return context;
	}

	int border() {
		return Math.max(1, (raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.Erosion.requiredRadius(realistic.filters()) + 15) / 16);
	}

	@Test
	void oldSignaturesTakeTheRegisteredOverlayAndExplicitNullTakesNone() {
		FluvialOverlayRegistry.Registration registration = FluvialOverlayRegistry.global().register(fixture, SEED, FluvialOverlayRegistry.OVERWORLD, realistic, null);
		try {
			GeneratorContext explicitCached = this.keep(GeneratorContext.makeCached(realistic, noise, SEED, SIZE, BATCH, false, fixture));
			List<Supplier<GeneratorContext>> old = List.of(
				() -> GeneratorContext.makeCached(realistic, noise, SEED, SIZE, BATCH, false),
				() -> GeneratorContext.makeBackground(realistic, noise, SEED, SIZE, BATCH, false),
				() -> GeneratorContext.makeUncached(realistic, noise, SEED, SIZE, this.border(), BATCH),
				() -> new GeneratorContext(realistic, noise, SEED, SIZE, this.border(), BATCH, null)
			);
			for (int i = 0; i < old.size(); i++) {
				GeneratorContext context = this.keep(old.get(i).get());
				assertSame(fixture, context.fluvialOverlay(), "old signature " + i);
				this.assertSameCells(explicitCached, context, "old signature " + i);
			}
			// Another instance of the same preset finds it too, by fingerprint.
			Preset copy = TestContexts.preset();
			copy.rivers().hydrologyMode = HydrologyMode.REALISTIC;
			assertSame(fixture, this.keep(GeneratorContext.makeCached(copy, noise, SEED, SIZE, BATCH, false)).fluvialOverlay());
			// The explicit overloads use exactly what they are given.
			GeneratorContext none = this.keep(GeneratorContext.makeCached(realistic, noise, SEED, SIZE, BATCH, false, null));
			assertNull(none.fluvialOverlay());
			assertNull(this.keep(GeneratorContext.makeUncached(realistic, noise, SEED, SIZE, this.border(), BATCH, null)).fluvialOverlay());
			assertNull(this.keep(new GeneratorContext(realistic, noise, SEED, SIZE, this.border(), BATCH, null, null)).fluvialOverlay());
			int channels = 0;
			Cell cell = new Cell();
			for (int dz = -40; dz <= 80; dz += 2) {
				for (int dx = -90; dx <= 90; dx += 2) {
					none.lookup.applyCell(cell.reset(), fixture.originX() + dx, fixture.originZ() + dz, false, true);
					assertEquals(FluvialLandform.NONE, cell.fluvialLandform, "explicit null still marks");
					channels += FluvialLandform.holdsWater(fixture.landform(dx, dz)) ? 1 : 0;
				}
			}
			assertTrue(channels > 0);
			// REALISTIC off never looks, even with an overlay registered for it.
			Preset flat = TestContexts.preset();
			FluvialOverlayRegistry.Registration flatRegistration = FluvialOverlayRegistry.global().register(fixture, SEED, FluvialOverlayRegistry.OVERWORLD, flat, null);
			try {
				assertNull(this.keep(GeneratorContext.makeCached(flat, noise, SEED, SIZE, BATCH, false)).fluvialOverlay());
			} finally {
				FluvialOverlayRegistry.global().unregister(flatRegistration);
			}
		} finally {
			FluvialOverlayRegistry.global().unregister(registration);
		}
		assertNull(this.keep(GeneratorContext.makeCached(realistic, noise, SEED, SIZE, BATCH, false)).fluvialOverlay(), "nothing registered, no overlay");
	}

	@Test
	void longWorldSeedsSelectTheExactRegisteredOverlayAndStayOnContextIdentity() {
		long firstSeed = 0x1234_5678_0000_3039L;
		long secondSeed = firstSeed ^ 0x0000_0001_0000_0000L;
		var first = new raccoonman.reterraforged.world.worldgen.cell.fluvial.CountingOverlay(fixture);
		var second = new raccoonman.reterraforged.world.worldgen.cell.fluvial.CountingOverlay(fixture);
		var registry = FluvialOverlayRegistry.global();
		var firstRegistration = registry.register(first, firstSeed, FluvialOverlayRegistry.OVERWORLD, realistic, null);
		var secondRegistration = registry.register(second, secondSeed, FluvialOverlayRegistry.OVERWORLD, realistic, null);
		try {
			GeneratorContext firstContext = this.keep(GeneratorContext.makeUncached(realistic, noise, firstSeed, SIZE, 1, BATCH));
			GeneratorContext secondContext = this.keep(GeneratorContext.makeUncached(realistic, noise, secondSeed, SIZE, 1, BATCH));
			assertEquals(firstSeed, firstContext.worldSeed);
			assertEquals(secondSeed, secondContext.worldSeed);
			assertSame(first, firstContext.fluvialOverlay());
			assertSame(second, secondContext.fluvialOverlay());
			assertNull(this.keep(GeneratorContext.makeUncached(realistic, noise, (int) firstSeed, SIZE, 1, BATCH)).fluvialOverlay(),
				"the compatibility int API must reject a low-bit collision between different worlds");
		} finally {
			registry.unregister(firstRegistration);
			registry.unregister(secondRegistration);
		}
	}

	// The same cells as the explicit overload, through the Tile path (a fresh tile) and, for contexts with a cache (the lookup of an
	// uncached context has none to consult), the uncached path: the lookup of a cached context that holds no tile.
	void assertSameCells(GeneratorContext explicitCached, GeneratorContext context, String what) {
		try (Tile expected = explicitCached.generator.generate(tileX, tileZ).join(); Tile actual = context.generator.generate(tileX, tileZ).join()) {
			for (int i = 0; i < expected.getBacking().length; i++) {
				assertSameCell(expected.getBacking()[i], actual.getBacking()[i], what + " tile cell " + i);
			}
		}
		if (context.cache == null) {
			return;
		}
		Cell expected = new Cell(), actual = new Cell();
		for (int dz = -40; dz <= 80; dz += 6) {
			for (int dx = -90; dx <= 90; dx += 6) {
				int x = fixture.originX() + dx, z = fixture.originZ() + dz;
				int chunkTileX = context.cache.chunkToTile(x >> 4), chunkTileZ = context.cache.chunkToTile(z >> 4);
				assertNull(context.cache.provideIfPresent(chunkTileX, chunkTileZ));
				assertNull(explicitCached.cache.provideIfPresent(chunkTileX, chunkTileZ));
				explicitCached.lookup.applyCell(expected.reset(), x, z, false, true);
				context.lookup.applyCell(actual.reset(), x, z, false, true);
				assertSameCell(expected, actual, what + " uncached at " + x + "," + z);
			}
		}
	}

	@Test
	void closingOneOfTwoContextsSharingAnOverlayLeavesTheOtherUnchanged() {
		CountingOverlay shared = new CountingOverlay(fixture);
		GeneratorContext first = this.keep(GeneratorContext.makeCached(realistic, noise, SEED, SIZE, BATCH, false, shared));
		GeneratorContext second = GeneratorContext.makeCached(realistic, noise, SEED, SIZE, BATCH, false, shared);
		List<Cell> before = this.sample(first);
		Tile tileBefore = first.generator.generate(tileX, tileZ).join();
		second.close();
		second.close();
		assertEquals(2, shared.release.get(), "each close releases");
		List<Cell> after = this.sample(first);
		for (int i = 0; i < before.size(); i++) {
			assertSameCell(before.get(i), after.get(i), "sample " + i);
		}
		try (tileBefore; Tile tileAfter = first.generator.generate(tileX, tileZ).join()) {
			for (int i = 0; i < tileBefore.getBacking().length; i++) {
				assertSameCell(tileBefore.getBacking()[i], tileAfter.getBacking()[i], "tile cell " + i);
			}
		}
		assertSame(shared, second.fluvialOverlay(), "a closed context keeps its overlay");
	}

	List<Cell> sample(GeneratorContext context) {
		List<Cell> cells = new ArrayList<>();
		for (int dz = -40; dz <= 80; dz += 8) {
			for (int dx = -90; dx <= 90; dx += 8) {
				Cell cell = new Cell();
				context.lookup.applyCell(cell, fixture.originX() + dx, fixture.originZ() + dz, false, true);
				cells.add(cell);
			}
		}
		return cells;
	}

	static void assertSameCell(Cell expected, Cell actual, String where) {
		for (Field field : Cell.class.getFields()) {
			if (Modifier.isStatic(field.getModifiers())) {
				continue;
			}
			try {
				Object a = field.get(expected), b = field.get(actual);
				boolean same = a instanceof Float fa && b instanceof Float fb ? Float.floatToRawIntBits(fa) == Float.floatToRawIntBits(fb) : java.util.Objects.equals(a, b);
				if (!same) {
					fail(where + ": " + field.getName() + " expected " + a + " but was " + b);
				}
			} catch (IllegalAccessException impossible) {
				throw new AssertionError(impossible);
			}
		}
	}
}
