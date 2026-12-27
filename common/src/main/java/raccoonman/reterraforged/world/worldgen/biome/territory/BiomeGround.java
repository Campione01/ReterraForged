package raccoonman.reterraforged.world.worldgen.biome.territory;

import org.jetbrains.annotations.Nullable;

import net.minecraft.world.level.biome.Climate;
import raccoonman.reterraforged.world.worldgen.biome.Temperature;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellLookup;
import raccoonman.reterraforged.world.worldgen.cell.climate.Climate.Centre;
import raccoonman.reterraforged.world.worldgen.cell.climate.Climate.Centres;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;

/** The original climate remains on the column. Only the biome draw sees the preferred centre. */
public record BiomeGround(Site site, boolean lowGroundRule, @Nullable Neighbour neighbour) {
	public static final BiomeGround UNCHANGED = new BiomeGround(Site.NONE, true, null);
	private static final float EDGE = 0.4F;
	static final int NEAR_BLOCKS = 4;
	private static final BiomeGround STRIP = new BiomeGround(Site.GREEN_STRIP, true, null);
	private static final BiomeGround[] SITES = {UNCHANGED, new BiomeGround(Site.VALLEY_FLOOR, true, null),
		new BiomeGround(Site.WET_HOLLOW, true, null), STRIP};

	public static BiomeGround site(int index) {
		return SITES[index];
	}

	public record Neighbour(Climate.TargetPoint climate, float territory, float area, float warmth, int x, int z) {}

	@FunctionalInterface
	public interface Source {
		BiomeGround at(int x, int z);
	}

	public interface Frame extends CellLookup {
		int spacing();
		boolean solved(int x, int z);
		default CellLookup cells() { return this::worldCell; }
		default int worldX(int x) { return x * this.spacing(); }
		default int worldZ(int z) { return z * this.spacing(); }
		default Cell worldCell(int x, int z) {
			return x % this.spacing() == 0 && z % this.spacing() == 0 ? this.lookup(x / this.spacing(), z / this.spacing()) : null;
		}
	}

	/**
	 * The ground of one sample of a map. Up to {@link #NEAR_BLOCKS} between the samples it is that of the world. Farther out a sample covers
	 * more than the width of a strip, and its neighbourhood, which no other sample shares, would cost thousands of columns: it says what its
	 * own column shows.
	 */
	public static BiomeGround preview(Cell cell, Heightmap map, Frame frame, int x, int z) {
		int worldX = frame.worldX(x), worldZ = frame.worldZ(z);
		boolean solved = frame.solved(x, z);
		return frame.spacing() <= NEAR_BLOCKS ? read(cell, map, worldX, worldZ, solved, frame.cells()) : glance(cell, map, worldX, worldZ, solved);
	}

	/** What the column shows by itself, without its neighbours. */
	public static BiomeGround glance(Cell cell, Heightmap map, int x, int z, boolean solved) {
		BiomeTrials rules = map.levels().biomeRules;
		return proposal(cell, map, x, z, rules.sites() && solved ? Site.seen(cell) : Site.NONE, rules.borders());
	}

	public static BiomeGround read(Cell cell, Heightmap map, int x, int z, boolean solved, @Nullable CellLookup neighbours) {
		BiomeTrials rules = map.levels().biomeRules;
		if (rules.sites() && solved && neighbours instanceof BiomePatches.Window window && window.confirmingBiome()) {
			// The finished mask already includes the vote across the padded tile boundary.
			Site kind = Site.candidate(cell);
			Site confirmed = kind == Site.NONE ? Site.NONE : window.site(map, x, z, kind);
			if (confirmed != Site.NONE || !rules.borders()) return site(confirmed.ordinal());
			return decide(cell, map, x, z, true, true, true, neighbours, 1, Site.NONE);
		}
		return decide(cell, map, x, z, solved, rules.sites(), rules.borders(), neighbours, 1,
			rules.sites() ? Site.of(cell, map, solved, x, z, neighbours) : Site.NONE);
	}

	public static BiomeGround decide(Cell cell, Heightmap map, int x, int z, boolean solved, boolean sites, boolean borders,
			@Nullable CellLookup neighbours, int spacing, Site site) {
		BiomeGround centre = proposal(cell, map, x, z, sites && solved ? site : Site.NONE, borders);
		if (centre == UNCHANGED || neighbours == null) return UNCHANGED;
		if (centre == STRIP) return centre;
		return BiomePatches.vote(centre, x, z, (nx, nz) -> {
			if (nx == x && nz == z) return centre;
			Cell next = neighbours.lookup(nx, nz);
			return next == null ? UNCHANGED : proposal(next, map, nx, nz, solved, sites, borders, neighbours);
		});
	}

	static BiomeGround proposal(Cell cell, Heightmap map, int x, int z, boolean solved, boolean sites, boolean borders, CellLookup cells) {
		Site site = sites && solved ? Site.of(cell, map, true, x, z, cells) : Site.NONE;
		return proposal(cell, map, x, z, site, borders);
	}

	static BiomeGround proposal(Cell cell, Heightmap map, int x, int z, Site chosen, boolean borders) {
		if (chosen == Site.NONE && (!borders || !atEdge(cell))) return UNCHANGED;
		if (!Site.mainland(cell, map) || cell.height <= map.levels().water(3)
				&& LandChoice.wetLowland(FluvialMarks.landClimate(cell, map), cell.height * map.levels().worldHeight - map.levels().waterY, Formation.NONE)) return UNCHANGED;
		if (chosen != Site.NONE) return site(chosen.ordinal());
		Neighbour other = borders ? border(cell, map, x, z) : null;
		return other == null ? UNCHANGED : new BiomeGround(Site.NONE, true, other);
	}

	static Neighbour border(Cell cell, Heightmap map, int x, int z) {
		if (!atEdge(cell) || map.climate() == null) return null;
		Centres centres = map.climate().centres(map, x, z, cell.biomeRegionEdge);
		if (centres == null || !changesSide(centres, cell.height * map.levels().worldHeight)) return null;
		Centre other = centres.second();
		var point = FluvialMarks.landClimate(cell, map);
		var climate = new Climate.TargetPoint(Climate.quantizeCoord(other.temperature()), Climate.quantizeCoord(other.moisture()),
			point.continentalness(), point.erosion(), 0, point.weirdness());
		return new Neighbour(climate, other.territory(), other.area(),
			raccoonman.reterraforged.world.worldgen.cell.climate.Climate.placeInBelt(other.warmth()), other.x(), other.z());
	}

	static boolean changesSide(Centres centres, float heightBlocks) {
		Centre here = centres.nearest(), there = centres.second();
		if (here.temperature() < Temperature.LEVEL_0.max() || there.temperature() < Temperature.LEVEL_0.max()) return false;
		float mean = (here.heightBlocks() + there.heightBlocks()) * 0.5F;
		float d = Math.clamp((heightBlocks - mean) / 32.0F, -1.0F, 1.0F);
		int wetter = Float.compare(there.rain(), here.rain());
		if (wetter == 0) wetter = Float.compare(there.warmth(), here.warmth());
		return Math.abs(centres.signedEdge()) < -wetter * d * EDGE;
	}

	public static boolean atEdge(Cell cell) {
		return cell.biomeRegionEdge < EDGE && cell.temperature >= Temperature.LEVEL_0.max();
	}
}
