package raccoonman.reterraforged.world.worldgen.feature;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.feature.SurfaceErosion.Ground;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ValueNoise;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

/** Soil and exposed beds on the dry ground between a river and the shoulder of its valley. */
public final class ValleyCover {
	private static final int SPACING = 12;

	private ValleyCover() {}

	/** The cover before the biome and snow exclusions. KEEP leaves the local turf in place. */
	public static Ground ground(short marks, int x, int z) {
		if ((marks & ColumnClass.SIDE) == 0 || (marks & ColumnClass.LEDGE) != 0) return Ground.KEEP;
		if (ColumnClass.place(marks) == ColumnClass.PLACE_SCREE) return Ground.SCREE;

		// Both kinds of rock share a pattern, so a change of stratum need not end an outcrop.
		double exposure = exposure(731, x, z, 27, 0);
		double bare = (marks & ColumnClass.HARD_SIDE) == 0 ? 0.53 : 0.34;
		if (exposure < bare - 0.13 && (marks & ColumnClass.GULLY) == 0) return Ground.KEEP;
		// Turn the centres away from the axes of the river survey.
		if (betweenOutcrops((12.0 * x + 5.0 * z) / 13, (12.0 * z - 5.0 * x) / 13)) return Ground.KEEP;
		return exposure >= bare ? Ground.ROCK : Ground.DIRT;
	}

	/** The profile can reach a meadow without cutting it. Only the part on a low stream bank has loose cover. */
	static Ground apron(Cell cell, int x, int z) {
		int band = ColumnClass.band(cell.fluvialClass);
		int reach = cell.fluvialReach;
		if (band == ColumnClass.BAND_WET_EDGE || RiverDeposit.shore(reach) || (reach & RiverDeposit.DRY) != 0
				|| cell.terrain.isLake() || (cell.fluvialClass & ColumnClass.HARD_SIDE) != 0) {
			return Ground.SCREE;
		}
		if (band != ColumnClass.BAND_FLOODED || cell.fluvialLandform != FluvialLandform.BANK
				|| !Float.isFinite(cell.fluvialBankBaseHeight)) return Ground.KEEP;

		// LOW reaches three blocks, FLOODED six. Keep fewer stones in the outer band.
		// The rotated axes have length five, so the two fields span six and three blocks.
		double cover = 0.75 * exposure(731, x, z, 30, 0) + 0.25 * exposure(617, x, z, 15, 0);
		return cover > ((reach & RiverDeposit.LOW) != 0 ? 0.38 : 0.72) ? Ground.SCREE : Ground.KEEP;
	}

	// Rotation keeps patches off the block axes. A height offset shortens them across contours.
	static double exposure(int seed, int x, int z, double scale, double height) {
		return ValueNoise.at(seed, (3.0 * x + 4.0 * z) / scale, (4.0 * x - 3.0 * z) / scale + height);
	}

	// A centre in the middle half of each square is at most 9 sqrt(2) blocks away.
	// Leave turf at ties wide enough that even diagonal neighbours cannot belong to
	// different outcrops. This bounds the span in every direction, including on bends.
	private static boolean betweenOutcrops(double x, double z) {
		int u = (int) Math.floor(x / SPACING), v = (int) Math.floor(z / SPACING);
		double nearest = Double.POSITIVE_INFINITY, second = Double.POSITIVE_INFINITY;
		for (int j = v - 1; j <= v + 1; j++) {
			for (int i = u - 1; i <= u + 1; i++) {
				int key = NoiseUtil.hash2D(1733, i, j);
				double dx = x - i * SPACING - 3 - (key & 255) * (6.0 / 255);
				double dz = z - j * SPACING - 3 - (key >>> 11 & 255) * (6.0 / 255);
				double distance = dx * dx + dz * dz;
				if (distance < nearest) {
					second = nearest;
					nearest = distance;
				} else if (distance < second) {
					second = distance;
				}
			}
		}
		return Math.sqrt(second) - Math.sqrt(nearest) <= 1.5;
	}
}
