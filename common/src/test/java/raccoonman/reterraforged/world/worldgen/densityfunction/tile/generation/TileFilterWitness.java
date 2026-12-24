package raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicReference;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.WorldFilters;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.PackedErosion;

/** Observe an ordinary, synchronous generate() with the same padded hashes as placement.
 * Decorate the filters chosen by the context rather than picking a kernel for the candidate. */
public final class TileFilterWitness extends WorldFilters {
	private final TileGenerator generator;
	private final WorldFilters actual;
	private TileCost sample;

	public TileFilterWitness(GeneratorContext context, TileGenerator generator) throws ReflectiveOperationException {
		super(context);
		this.generator = generator;
		Field field = TileGenerator.class.getDeclaredField("filters");
		field.setAccessible(true);
		this.actual = (WorldFilters) field.get(generator);
		field.set(generator, this);
		generator.setExecutor(Runnable::run);
	}

	public Tile generate(int x, int z) {
		this.sample = new TileCost();
		this.sample.start();
		this.sample.beginTerrain();
		return this.generator.generate(x, z).join();
	}

	@Override
	public void apply(Tile tile, boolean optional, Runnable finish, TileCost cost) {
		assertTrue(optional);
		assertNull(cost);
		assertNull(this.sample.inputHash(), "duplicate filter pass");
		this.sample.inputReady(tile);
		this.actual.apply(tile, optional, finish, this.sample);
		this.sample.complete(tile);
	}

	@Override public void reapplyRequiredFilters(Tile tile) { this.actual.reapplyRequiredFilters(tile); }
	@Override public void close() { this.actual.close(); }

	public TileCost sample() {
		assertNotNull(this.sample.outputHash());
		return this.sample;
	}

	/** A scalar-against-scalar success would not witness the new call site. */
	public static void assertTerrainPath(TileGenerator generator, boolean batch) throws ReflectiveOperationException {
		var slots = (java.util.Queue<?>) field(generator, "idleTerrain");
		assertTrue(!slots.isEmpty(), "the tile did not enter the terrain batch");
		for (Object slot : slots) {
			Object kernel = field(field(slot, "batch"), "kernel");
			assertEquals(batch, field(kernel, "plan") != null, "wrong terrain entry");
			for (Object cell : (Object[]) field(slot, "cells")) assertNull(cell, "retained tile cell");
		}
	}

	public WorldFilters selected() { return this.actual; }

	/** Count actual primitive payload once per retained Drops, not per use.
	 * This does not count headers, references or peak construction overlap. */
	public static long retainedBytes(WorldFilters filters) throws ReflectiveOperationException {
		var cache = WorldFilters.class.getDeclaredField("erosion");
		cache.setAccessible(true);
		Object sized = field(cache.get(filters), "value");
		Object kernel = field(sized, "filter");
		assertEquals(PackedErosion.class, kernel.getClass());
		Object scratch = ((AtomicReference<?>) field(kernel, "spare")).get();
		assertNotNull(scratch);
		long bytes = ((byte[]) field(scratch, "axis")).length + ((boolean[]) field(scratch, "masked")).length;
		for (String name : new String[]{"height", "erosion", "deposit", "strength"}) {
			bytes += (long) Float.BYTES * ((float[]) field(scratch, name)).length;
		}
		for (Object brush : (Object[]) field(scratch, "brushes")) {
			bytes += (long) Integer.BYTES * ((int[]) field(brush, "offsets")).length;
			bytes += (long) Float.BYTES * ((float[]) field(brush, "weights")).length;
		}
		return bytes;
	}

	public static Object field(Object target, String name) throws ReflectiveOperationException {
		var field = target.getClass().getDeclaredField(name);
		field.setAccessible(true);
		return field.get(target);
	}

	public static String composed(Tile tile) {
		// inputReady hashes every Cell field, including the apron, in canonical order.
		var snapshot = new TileCost();
		snapshot.start();
		snapshot.beginTerrain();
		snapshot.inputReady(tile);
		return snapshot.inputHash();
	}

	public static void compare(TileCost expected, TileCost actual, String site) {
		assertNotNull(expected.outputHash(), site);
		assertEquals(expected.inputHash(), actual.inputHash(), site + " filter input");
		assertEquals(expected.markHash(), actual.markHash(), site + " marks");
		assertEquals(expected.heightHash(), actual.heightHash(), site + " terrain finish");
		assertEquals(expected.outputHash(), actual.outputHash(), site + " full filters");
	}
}
