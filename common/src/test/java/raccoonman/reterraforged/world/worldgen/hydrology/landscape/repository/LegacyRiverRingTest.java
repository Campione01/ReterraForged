package raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/**
 * An island's own legacy rivers stay off in the sea of its lattice beyond the owned ring (item 3), on the larger real island,
 * where RTF runs them past the coast; everywhere else the legacy rivers are untouched.
 */
class LegacyRiverRingTest {

	static boolean marked(Cell cell) {
		return cell.riverMask < 1.0F || cell.terrain.isRiver() || cell.terrain.isLake() || cell.terrain.isWetland();
	}

	@Test
	void theIslandsLegacyRiversStayOffInTheSeaOfItsLattice() {
		RealIslandFixture f = RealIslandFixture.large();
		GeneratorContext with = f.context();
		GeneratorContext without = GeneratorContext.makeCached(f.preset, f.noise, RealIslandFixture.SEED, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, null);
		StoredForm.Header h = f.reader.header();
		Cell a = new Cell(), b = new Cell(), base = new Cell();
		Map<Integer, Long> removedByBand = new TreeMap<>();
		long suppressed = 0, removed = 0, unchanged = 0;
		int[] tileWithRemoval = null;
		try {
			for (int z = f.islandZ - 1200; z <= f.islandZ + f.islandH + 1200; z += 8) {
				for (int x = f.islandX - 1200; x <= f.islandX + f.islandW + 1200; x += 8) {
					if (f.overlay.owns(x, z)) {
						continue;
					}
					f.heightmap.applyTerrain(base.reset(), x, z);
					with.lookup.applyCell(a.reset(), x, z, false, true);
					without.lookup.applyCell(b.reset(), x, z, false, true);
					if (f.overlay.suppressesLegacyRivers(base, x, z)) {
						suppressed++;
						assertTrue(base.height * f.levels.worldHeight < h.seaLevel, "the rule reached land at " + x + "," + z);
						assertTrue(f.overlay.intersects(x, z, x, z), "intersects misses a cell the rule changes at " + x + "," + z);
						if (marked(a)) {
							fail("a legacy river mark in the island's sea at " + x + "," + z);
						}
						if (marked(b)) {
							removed++;
							int nodesOut = distanceToOwnedNodes(f, x, z);
							removedByBand.merge(nodesOut * f.spacing / 96, 1L, Long::sum);
							if (tileWithRemoval == null && b.terrain.isRiver()) {
								tileWithRemoval = new int[] { Math.floorDiv(x, RealIslandFixture.TILE_BLOCKS), Math.floorDiv(z, RealIslandFixture.TILE_BLOCKS), x, z };
							}
						}
					} else {
						RealisticFluvialOverlayTest.assertSameCell(b, a, "a cell the rule does not cover changed at " + x + "," + z);
						unchanged++;
					}
				}
			}
			System.out.printf("[ring] large island: %d sea cells of its lattice and continents beyond the ring (8-block grid), %d of them carry a legacy river mark without the rule, by 96-block band beyond the owned nodes %s; %d other cells unchanged%n",
				suppressed, removed, removedByBand, unchanged);
			assertTrue(removed > 0, "RTF puts none of the island's rivers into its sea here, so the rule is untested");
			// The Tile path drops them too.
			assertTrue(tileWithRemoval != null);
			try (Tile tile = with.generator.generate(tileWithRemoval[0], tileWithRemoval[1]).join()) {
				Cell cell = tile.lookup(tileWithRemoval[2], tileWithRemoval[3]);
				assertTrue(!cell.terrain.isRiver() && cell.riverMask == 1.0F, "the tile path kept a legacy river in the island's sea");
			}
		} finally {
			with.close();
			without.close();
		}
		assertTrue(h.width > 0);
	}

	// Lattice nodes (8-neighbour steps) from the nearest owned node, by brute force over a window.
	static int distanceToOwnedNodes(RealIslandFixture f, int x, int z) {
		int i = (int) Math.floor((x - f.originX) / (double) f.spacing + 0.5), j = (int) Math.floor((z - f.originZ) / (double) f.spacing + 0.5);
		for (int r = 0; r < 64; r++) {
			for (int dj = -r; dj <= r; dj++) {
				for (int di = -r; di <= r; di++) {
					if (Math.max(Math.abs(di), Math.abs(dj)) != r) {
						continue;
					}
					int a = i + di, b = j + dj;
					if (a >= 0 && b >= 0 && a < f.width && b < f.height && f.owned[b * f.width + a] != 0) {
						return r;
					}
				}
			}
		}
		return 64;
	}
}
