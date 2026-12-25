package raccoonman.reterraforged.client.gui.screen.presetconfig;

import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

/** Snapshot for one displayed frame. Levels.worldHeight is the terrain scaler, not the build ceiling. */
final class PreviewLevels extends Levels {
	static final int CLIPPED = 0xFFFF00FF;
	private final int ceiling;
	private final int floor;

	PreviewLevels(WorldSettings.Properties properties) {
		super(properties.terrainScaler(), properties.seaLevel);
		this.ceiling = properties.worldHeight;
		this.floor = -properties.worldDepth;
		// The base Levels caps this at the terrain scaler, even for an elevated sea.
		this.waterY = this.waterLevel - 1;
		this.water = this.scale(this.waterY);
	}

	@Override
	public float elevation(float height) {
		float t = Math.clamp((this.scale(height) - (float) this.waterLevel) / Math.max(1, this.ceiling - this.waterLevel), 0F, 1F);
		// FTF #193: Hermite with endpoint slopes 2 and 0.
		return t * (2F - t);
	}

	float depth(float height) {
		return Math.clamp((this.waterLevel - (float) this.scale(height)) / Math.max(1, this.waterLevel - this.floor), 0F, 1F);
	}

	boolean clipped(Cell cell) {
		return this.scale(cell.height) > this.ceiling;
	}

	int lift(Cell cell, boolean realistic, float pixelsPerUnit) {
		float top = PreviewSurfaceHeight.top(cell, realistic);
		return NoiseUtil.round(Math.clamp(top, this.scale(this.floor), this.scale(this.ceiling)) * pixelsPerUnit);
	}
}
