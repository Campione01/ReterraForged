package raccoonman.reterraforged.world.worldgen.biome.territory;

import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;

/** All the outcomes of one column's neighbourhood vote, tried without reading its neighbours. */
public final class BiomeGlance implements HydrologySearch.Scope {
	private static final int PLAIN = 1, SITE = 2, EDGE = 4;
	private int current, remaining;

	public boolean active() {
		return this.current != 0;
	}

	public BiomeGlance begin() {
		this.current = PLAIN;
		this.remaining = 0;
		return this;
	}

	public BiomeGround ground(Cell cell, Heightmap map, int x, int z, boolean solved, boolean edge) {
		Site candidate = solved ? Site.candidate(cell) : Site.NONE;
		if (this.current == PLAIN) {
			if (candidate != Site.NONE) this.remaining |= SITE;
			if (edge) this.remaining |= EDGE;
			return BiomeGround.UNCHANGED;
		}
		return BiomeGround.proposal(cell, map, x, z, this.current == SITE ? candidate : Site.NONE, this.current == EDGE && edge);
	}

	public boolean advance() {
		if (this.remaining == 0) return false;
		this.current = Integer.lowestOneBit(this.remaining);
		this.remaining ^= this.current;
		return true;
	}

	@Override
	public void close() {
		this.current = this.remaining = 0;
	}
}
