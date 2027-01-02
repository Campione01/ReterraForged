package raccoonman.reterraforged.world.worldgen.densityfunction;

import java.util.concurrent.atomic.AtomicReferenceArray;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.QuartPos;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeGround;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeTrials;
import raccoonman.reterraforged.world.worldgen.biome.territory.Site;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler.Field;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.TileCache;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;

/**
 * The cells that direct samples of one lookup read last. All fields of a climate sample, and later samples at the same quart position on
 * any thread, share one evaluation of the cell. A sample never changes once it is published; a newer one takes its slot.
 */
public final class CellSamples {
	private static final int MAX_BYTES = 108 * 1024;
	private static final Field[] FIELDS = Field.values();
	/** A slot, its sample and the values of that. */
	private static final int SAMPLE_BYTES = 4 + 32 + 16 + Float.BYTES * FIELDS.length;
	private static final int SLOT_BITS = 31 - Integer.numberOfLeadingZeros(MAX_BYTES / SAMPLE_BYTES);
	private static final long SPREAD = 0x9E3779B97F4A7C15L;

	private static class Sample {
		final long quart;
		final int tileChanges;
		final boolean fromTile;
		final float[] values;

		Sample(long quart, int tileChanges, boolean fromTile, float[] values) {
			this.quart = quart;
			this.tileChanges = tileChanges;
			this.fromTile = fromTile;
			this.values = values;
		}
	}

	// A new float in every field array would halve the number of slots even for unmanaged worlds.
	private static final class WithGround extends Sample {
		final BiomeGround ground;

		WithGround(long quart, int tileChanges, boolean fromTile, float[] values, BiomeGround ground) {
			super(quart, tileChanges, fromTile, values);
			this.ground = ground;
		}
	}

	private final AtomicReferenceArray<Sample> samples = new AtomicReferenceArray<>(1 << SLOT_BITS);
	private final boolean loadsTiles;
	private final @Nullable TileCache tiles;

	/**
	 * @param loadsTiles whether every cell comes from its tile, which is generated when it is missing
	 * @param tiles the tiles that give a cell only while they are in memory; null when a cell reads the same at any time
	 */
	public CellSamples(boolean loadsTiles, @Nullable TileCache tiles) {
		this.loadsTiles = loadsTiles;
		this.tiles = tiles;
	}

	/** {@link TileCache#changes} where a cell reads otherwise once its tile is there: a sample from before a change can be old. */
	int tileChanges() {
		return this.tiles == null ? 0 : this.tiles.changes();
	}

	/** The field at a block's quart position, as {@link CellSampler.Cache2d} would read it now. */
	float read(Field field, WorldLookup lookup, int blockX, int blockZ) {
		// Also for a sample that is kept: this refuses a dimension whose landscape is gone.
		Heightmap heightmap = lookup.getHeightmap();
		long quart = PosUtil.pack(QuartPos.fromBlock(blockX), QuartPos.fromBlock(blockZ));
		int slot = (int) (quart * SPREAD >>> Long.SIZE - SLOT_BITS);
		Sample sample = this.samples.getAcquire(slot);
		int tileChanges = this.tileChanges();
		int index = field.ordinal();
		if (current(sample, quart, tileChanges) && index < sample.values.length) return sample.values[index];
		Cell road = HydrologySearch.roadClimate(lookup, blockX, blockZ, field);
		if (road != null) return field.read(road, heightmap);

		// A diagnostic miss must bypass both the tile wait and publication to the shared samples.
		Cell debug = lookup.debugCell(blockX, blockZ);
		if (debug != null) return field.read(debug, heightmap);
		sample = this.resolve(lookup, heightmap, quart, slot, sample, tileChanges);
		return index < sample.values.length ? sample.values[index]
			: field.read(this.cell(new CellSampler.Cache2d(), lookup, sample.quart), heightmap);
	}

	BiomeGround ground(WorldLookup lookup, int x, int z) {
		Heightmap heightmap = lookup.getHeightmap();
		long quart = PosUtil.pack(QuartPos.fromBlock(x), QuartPos.fromBlock(z));
		int slot = (int) (quart * SPREAD >>> Long.SIZE - SLOT_BITS);
		Sample sample = this.samples.getAcquire(slot);
		int changes = this.tileChanges();
		if (!current(sample, quart, changes)) {
			if (CellSampler.onRenderThread()) return lookup.renderGround(x, z);
			sample = this.resolve(lookup, heightmap, quart, slot, sample, changes);
		}
		return sample instanceof WithGround withGround ? withGround.ground : BiomeGround.UNCHANGED;
	}

	private static boolean current(@Nullable Sample sample, long quart, int tileChanges) {
		return sample != null && sample.quart == quart && sample.tileChanges == tileChanges;
	}

	private Sample resolve(WorldLookup lookup, Heightmap heightmap, long quart, int slot, @Nullable Sample sample, int tileChanges) {
		if (!current(sample, quart, tileChanges)) {
			boolean stillWithoutTile = sample != null && sample.quart == quart && !sample.fromTile && !(sample instanceof WithGround)
				&& this.tiles.provideAtChunkIfPresent(QuartPos.toSection(PosUtil.unpackLeft(quart)), QuartPos.toSection(PosUtil.unpackRight(quart))) == null;
			sample = stillWithoutTile ? new Sample(quart, tileChanges, false, sample.values)
				: this.evaluate(lookup, heightmap, quart, tileChanges);
			if (sample.fromTile || !this.loadsTiles) this.samples.setRelease(slot, sample);
		}
		return sample;
	}

	private Sample evaluate(WorldLookup lookup, Heightmap heightmap, long quart, int tileChanges) {
		var cells = new CellSampler.Cache2d();
		Cell cell = this.cell(cells, lookup, quart);
		float[] values = new float[heightmap.managedLand() == null ? Field.TERRITORY.ordinal() : FIELDS.length];
		for (int i = 0; i < values.length; i++) values[i] = FIELDS[i].read(cell, heightmap);
		BiomeTrials rules = heightmap.levels().biomeRules;
		if (rules.active() && heightmap.managedLand() != null
				&& (rules.borders() && BiomeGround.atEdge(cell) || rules.sites() && Site.mayChange(cell))) {
			return new WithGround(quart, tileChanges, cells.fromTile, values,
				lookup.biomeGround(cell, QuartPos.toBlock(PosUtil.unpackLeft(quart)), QuartPos.toBlock(PosUtil.unpackRight(quart))));
		}
		return new Sample(quart, tileChanges, cells.fromTile, values);
	}

	private Cell cell(CellSampler.Cache2d cells, WorldLookup lookup, long quart) {
		return cells.sampleQuart(lookup, QuartPos.toBlock(PosUtil.unpackLeft(quart)), QuartPos.toBlock(PosUtil.unpackRight(quart)),
			true, this.loadsTiles);
	}
}
