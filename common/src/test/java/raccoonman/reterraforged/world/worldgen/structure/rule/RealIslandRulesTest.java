package raccoonman.reterraforged.world.worldgen.structure.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealIslandFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SideSteps;

/**
 * The W8 rules on the real island: river terrain and climate on channels at least 8 blocks wide outside wide ocean mouths,
 * and structure starts refused on and within 8 blocks of the read layer's channels and lakes. Expectations come from the read layer.
 */
class RealIslandRulesTest {
	static final CellTest RULE = StructureRules.cellTest(0.225F, TerrainType.MOUNTAIN_CHAIN, TerrainType.MOUNTAINS_1, TerrainType.MOUNTAINS_2, TerrainType.MOUNTAINS_3);

	private static boolean wetted(RealIslandFixture f, BlockSample sample, Cell land, int x, int z) {
		// The final shore and inlet depend on placement and on the local height of a divide.
		f.heightmap.applyLand(land.reset(), x, z, true);
		f.reader.sampleForPlacement(x, z, land.height * (double) f.levels.worldHeight, sample, SideSteps.snowy(land));
		return sample.owned && (sample.landform == BlockSample.CHANNEL || sample.landform == BlockSample.LAKE);
	}

	// This island has no delta arms. Independently locate the 25-block plumes of its wide ocean outlets.
	private static boolean mouth(RealIslandFixture f, int x, int z) {
		if (!f.reader.header().read.riverSurface) return false;
		var v = f.reader.vectors();
		for (int s = 0; s < v.streamCount; s++) {
			if (v.end[s] != ChannelVectors.END_OCEAN || v.isDry(s)) continue;
			int last = v.start[s + 1] - 1;
			if (v.width[last] < 12 || v.water[last] > f.reader.header().seaLevel + 0.01) continue;
			double dx = x - (double) v.x[last], dz = z - (double) v.z[last];
			if (dx * dx + dz * dz <= 25 * 25) return true;
		}
		return false;
	}

	@Test
	void riverTerrainOnlyOnWideChannelsAndStartsKeptOffTheWater() {
		RealIslandFixture f = RealIslandFixture.get();
		GeneratorContext context = f.context();
		BlockSample sample = new BlockSample();
		Cell cell = new Cell(), land = new Cell();
		int mouths = 0, wide = 0, narrow = 0, accepted = 0, refusedOn = 0, refusedNear = 0;
		try {
			for (int z = f.box[1]; z <= f.box[3]; z += 3) {
				for (int x = f.box[0]; x <= f.box[2]; x += 3) {
					if (!f.overlay.owns(x, z)) {
						continue;
					}
					boolean onWater = wetted(f, sample, land, x, z);
					double width = sample.channelWidth;
					boolean channel = onWater && sample.landform == BlockSample.CHANNEL;
					boolean nearWater = onWater;
					for (int dz = -FluvialStructureClearance.RADIUS; dz <= FluvialStructureClearance.RADIUS && !nearWater; dz += FluvialStructureClearance.STEP) {
						for (int dx = -FluvialStructureClearance.RADIUS; dx <= FluvialStructureClearance.RADIUS && !nearWater; dx += FluvialStructureClearance.STEP) {
							nearWater = wetted(f, sample, land, x + dx, z + dz);
						}
					}
					boolean verdict = RULE.test(context, x, z);
					context.lookup.applyCell(cell.reset(), x, z, false);
					boolean legacy = cell.fakeWaterBiome == raccoonman.reterraforged.world.worldgen.cell.terrain.fakewater.FakeWaterBiomeTarget.NONE && cell.riverMask >= 0.225F;
					assertEquals(legacy && !nearWater, verdict, "structure verdict at " + x + "," + z);
					if (verdict) {
						assertFalse(FluvialLandform.holdsWater(cell.fluvialLandform), "wet start at " + x + "," + z);
						accepted++;
					} else if (onWater) {
						refusedOn++;
					} else {
						refusedNear++;
					}
					if (channel) {
						context.lookup.applyCell(cell.reset(), x, z, false, true);
						assertEquals(FluvialLandform.CHANNEL, cell.fluvialLandform);
						boolean plume = mouth(f, x, z);
						assertEquals(plume, cell.fluvialMouthWater(), "mouth at " + x + "," + z);
						if (plume) {
							assertSame(TerrainType.SHALLOW_OCEAN, cell.terrain, "wide mouth at " + x + "," + z);
							mouths++;
						} else if (width >= FluvialMarks.RIVER_BIOME_MIN_WIDTH) {
							assertSame(TerrainType.RIVER, cell.terrain, "a wide channel without river terrain at " + x + "," + z);
							assertEquals(Float.floatToRawIntBits(-0.05F), Float.floatToRawIntBits(cell.erosion));
							assertEquals(Float.floatToRawIntBits(-0.03F), Float.floatToRawIntBits(cell.weirdness));
							wide++;
						} else {
							assertTrue(cell.terrain != TerrainType.RIVER, "a narrow channel took river terrain at " + x + "," + z);
							narrow++;
						}
					}
				}
			}
		} finally {
			context.close();
		}
		System.out.printf("[rules] real island, 3-block grid: wide channel cells %d, narrow %d, mouths %d; starts accepted %d, refused on water %d, near water %d%n",
			wide, narrow, mouths, accepted, refusedOn, refusedNear);
		assertTrue(refusedOn > 0 && accepted > 0 && wide > 0 && narrow > 0 && mouths > 0);
	}
}
