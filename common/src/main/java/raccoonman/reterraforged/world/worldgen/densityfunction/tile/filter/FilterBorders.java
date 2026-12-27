package raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter;

import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;

/** Padding for the world tile and for the corresponding placement view. */
public final class FilterBorders {
	private FilterBorders() {}

	/** Chunks on each side, including the final beach stencil. */
	public static int chunks(FilterSettings filters) {
		return filters.erosion.isPhacelle() ? Math.ceilDiv(PhacelleErosion.requiredRadius(filters) + BeachDetect.REACH, 16)
			: dropletChunks(filters.erosion.dropletLifetime);
	}

	/** The original layout in chunks is part of each droplet world's terrain. */
	public static int dropletChunks(int dropletLifetime) {
		return Math.clamp(dropletLifetime / 16, 1, 2);
	}
}
