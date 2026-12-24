package raccoonman.reterraforged.world.worldgen.densityfunction;

import java.util.concurrent.atomic.AtomicReferenceArray;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.QuartPos;
import net.minecraft.core.SectionPos;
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
	private static final int MAX_BYTES = 96 * 1024;
	private static final Field[] FIELDS = Field.values();
	/** A slot, its sample and the values of that. */
	private static final int SAMPLE_BYTES = 4 + 32 + 16 + Float.BYTES * FIELDS.length;
	private static final int SLOT_BITS = 31 - Integer.numberOfLeadingZeros(MAX_BYTES / SAMPLE_BYTES);
	private static final long SPREAD = 0x9E3779B97F4A7C15L;

	/**
	 * @param tileChanges {@link TileCache#changes} from before the cell was read
	 * @param values of all {@link Field}s, by ordinal
	 */
	private record Sample(long quart, int tileChanges, boolean fromTile, float[] values) { }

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

	/** The field at a block's quart position, as {@link CellSampler.Cache2d} would read it now. */
	float read(Field field, WorldLookup lookup, int blockX, int blockZ) {
		// Also for a sample that is kept: this refuses a dimension whose landscape is gone.
		Heightmap heightmap = lookup.getHeightmap();
		long quart = PosUtil.pack(QuartPos.fromBlock(blockX), QuartPos.fromBlock(blockZ));
		int slot = (int) (quart * SPREAD >>> Long.SIZE - SLOT_BITS);
		Sample sample = this.samples.getAcquire(slot);
		int tileChanges = this.tiles == null ? 0 : this.tiles.changes();
		if (sample == null || sample.quart != quart || sample.tileChanges != tileChanges) {
			boolean stillWithoutTile = sample != null && sample.quart == quart && !sample.fromTile
				&& this.tiles.provideAtChunkIfPresent(SectionPos.blockToSectionCoord(blockX), SectionPos.blockToSectionCoord(blockZ)) == null;
			sample = stillWithoutTile ? new Sample(quart, tileChanges, false, sample.values)
				: this.evaluate(lookup, heightmap, quart, tileChanges);
			if (sample.fromTile || !this.loadsTiles) this.samples.setRelease(slot, sample);
		}
		return sample.values[field.ordinal()];
	}

	private Sample evaluate(WorldLookup lookup, Heightmap heightmap, long quart, int tileChanges) {
		var cells = new CellSampler.Cache2d();
		Cell cell = cells.sampleQuart(lookup, QuartPos.toBlock(PosUtil.unpackLeft(quart)), QuartPos.toBlock(PosUtil.unpackRight(quart)),
			true, this.loadsTiles);
		float[] values = new float[FIELDS.length];
		for (Field field : FIELDS) values[field.ordinal()] = field.read(cell, heightmap);
		return new Sample(quart, tileChanges, cells.fromTile, values);
	}
}
