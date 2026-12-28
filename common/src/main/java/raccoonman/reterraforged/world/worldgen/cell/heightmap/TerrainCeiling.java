package raccoonman.reterraforged.world.worldgen.cell.heightmap;

import raccoonman.reterraforged.data.worldgen.preset.settings.WorldHeight;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;

/** Compress the blended surface once before the shore profile. */
public record TerrainCeiling(float start, float tail, float maximum) {
	static TerrainCeiling make(WorldSettings.Properties world) {
		int available = Math.max(1, WorldHeight.ground(world) - world.seaLevel);
		int headroom = Math.clamp(available / 8, 1, 16);
		int band = Math.clamp(available / 2, 1, 112);
		int tailRoom = Math.clamp(band / 8, 1, 8);
		int top = WorldHeight.ground(world) - headroom;
		float scale = Math.max(1, world.terrainScaler());
		return new TerrainCeiling((top - band) / scale, (top - tailRoom) / scale, top / scale);
	}

	float apply(float height) {
		if (height <= this.start) return height;
		float slope = this.tail - this.start;
		if (slope <= 0.0F) return Math.min(height, this.maximum);
		float excess = height - (this.start + 1.0F);
		if (excess <= 0.0F) return this.start + (height - this.start) * slope;
		float room = this.maximum - this.tail;
		return this.tail + room * (excess / (room / slope + excess));
	}
}
