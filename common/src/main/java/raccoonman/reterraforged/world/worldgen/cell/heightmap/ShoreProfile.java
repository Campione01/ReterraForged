package raccoonman.reterraforged.world.worldgen.cell.heightmap;

/**
 * The shore slope of WorldSettings.Properties.shoreDepth. A height under the water line by d < D is moved to the depth
 * d + (sqrt(d * D) - d) * (1 - d / D): 0 stays 0, D stays D with slope 1, and the slope is infinite at the water line, so broad
 * flats no longer settle in the last block under it (only d < about 1 / D stays one block deep at D = 8 or more). Heights at or
 * above the water line, and from D down, are returned unchanged, so the water line itself does not move.
 */
public final class ShoreProfile {

	private ShoreProfile() {}

	/** All arguments in the same unit (normalized heights in the terrain, blocks in tests); depth <= 0 is off. */
	public static float deepen(float height, float water, float depth) {
		float d = water - height;
		if (d <= 0.0F || d >= depth) {
			return height;
		}
		return water - (d + ((float) Math.sqrt(d * depth) - d) * (1.0F - d / depth));
	}
}
