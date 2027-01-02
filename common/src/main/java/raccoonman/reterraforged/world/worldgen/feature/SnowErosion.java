package raccoonman.reterraforged.world.worldgen.feature;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.terrain.ConeTerrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.GlacierBlocks;

/**
 * Natural snow on droplet terrain: steep ground where {@link SurfaceErosion} shows rock or scree carries none. The debris and the cracks of a
 * glacier carry none either, whatever the settings of the snow are. Generation takes the snow away, and
 * whoever shows a column without its chunk asks {@link #bares} for the same answer. It keeps the preset's values of the moment it was
 * made, never changes, and any thread may use it.
 */
public final class SnowErosion {
	/** Above {@link #HIGH} snow leaves from this slope on, whatever the preset says of rock and dirt. */
	private static final float STEEP = 0.45F;
	private static final float HIGH = 95.0F / 255.0F;
	private static final float VOLCANO = 0.15F;

	/** Null where natural snow is off. */
	@Nullable
	private final SurfaceErosion ground;
	/** Null in a world without glaciers. */
	@Nullable
	private final FluvialOverlay ice;

	private SnowErosion(@Nullable SurfaceErosion ground, @Nullable FluvialOverlay ice) {
		this.ground = ground;
		this.ice = ice;
	}

	/** What keeps snow off the ground of a world, or null where nothing does: no RTF terrain, or neither {@link #isOn} nor glaciers in its preset. */
	@Nullable
	public static SnowErosion of(@Nullable GeneratorContext context) {
		if (context == null) return null;
		FluvialOverlay ice = ice(context);
		boolean slopes = isOn(context.preset);
		return slopes || ice != null ? new SnowErosion(slopes ? new SurfaceErosion(context) : null, ice) : null;
	}

	/** What knows the glaciers of a world, or null in a world without them. */
	@Nullable
	static FluvialOverlay ice(GeneratorContext context) {
		return context.preset.glaciersEnabled() ? context.fluvialOverlay() : null;
	}

	/** Whether a world with this preset, never null, has natural snow: one that is eroded, with the setting switched on. */
	public static boolean isOn(Preset preset) {
		return SurfaceErosion.isOn(preset) && preset.miscellaneous().naturalSnowDecorator;
	}

	/**
	 * Whether snow that falls on a column does not stay. It does not know whether snow falls there, nor what the ground is made of:
	 * {@link SurfaceErosion#ground} says that.
	 *
	 * @param cell the column's finished cell, as a tile gives it
	 */
	public boolean bares(int blockX, int blockZ, Cell cell) {
		if (cell.fluvialLandform == FluvialLandform.GLACIER) return this.ice != null && GlacierBlocks.showsThroughSnow(this.ice.glacier(blockX, blockZ));
		if (this.ground == null || this.ground.phacelle || SurfaceErosion.riverBank(cell) || SurfaceErosion.apron(cell)
				|| !slides(this.ground.config, this.ground.random, cell, blockX, blockZ)) return false;
		return switch (this.ground.at(blockX, blockZ, cell)) {
			case ROCK, SCREE -> true;
			// Where snow falls there is no coarse dirt, see SurfaceErosion.snowy.
			case KEEP, DIRT -> false;
		};
	}

	/** Whether a slope is too steep for snow at its height, whatever its ground is. */
	static boolean slides(ErodeFeature.Config config, Noise random, Cell cell, int x, int z) {
		boolean flank = cell.terrain instanceof ConeTerrain;
		if (flank && ConeCover.dry(cell)) return false;
		float volcano = flank || cell.terrain == TerrainType.VOLCANO ? VOLCANO : 0.0F;
		// The noise adds no more than this, so most of the snow needs none.
		if (cell.gradient + volcano + config.slopeModifier() <= Math.min(STEEP, Math.min(config.rockSteepness(), config.dirtSteepness()))) return false;
		float variance = -ColumnDecorator.sampleNoise(x, z, 16, 0);
		float height = cell.height + variance + random.compute(x, z, 4) * config.heightModifier() + volcano;
		float steepness = cell.gradient + variance + random.compute(x, z, 5) * config.slopeModifier() + volcano;
		return steepness > config.rockSteepness() || steepness > STEEP && height > HIGH
			|| steepness > config.dirtSteepness() && height > ColumnDecorator.sampleNoise(x, z, config.dirtVar(), config.dirtMin());
	}
}
