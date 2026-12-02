package raccoonman.reterraforged.world.worldgen.structure.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

/**
 * The W8 rules on the real island: river terrain and climate exactly on channels the read layer gives 8 blocks of width or more,
 * and structure starts refused on and within 8 blocks of the read layer's channels and lakes. Expectations come from the read layer.
 */
class RealIslandRulesTest {
	static final CellTest RULE = StructureRules.cellTest(0.225F, TerrainType.MOUNTAIN_CHAIN, TerrainType.MOUNTAINS_1, TerrainType.MOUNTAINS_2, TerrainType.MOUNTAINS_3);

	static boolean wetted(RealIslandFixture f, BlockSample sample, int x, int z) {
		// Wetted cells do not depend on the base height.
		f.reader.sample(x, z, 200.0, sample);
		return sample.owned && (sample.landform == BlockSample.CHANNEL || sample.landform == BlockSample.LAKE);
	}

	@Test
	void riverTerrainOnlyOnWideChannelsAndStartsKeptOffTheWater() {
		RealIslandFixture f = RealIslandFixture.get();
		GeneratorContext context = f.context();
		BlockSample sample = new BlockSample();
		Cell cell = new Cell();
		int wide = 0, narrow = 0, accepted = 0, refusedOn = 0, refusedNear = 0;
		try {
			for (int z = f.box[1]; z <= f.box[3]; z += 3) {
				for (int x = f.box[0]; x <= f.box[2]; x += 3) {
					if (!f.overlay.owns(x, z)) {
						continue;
					}
					boolean onWater = wetted(f, sample, x, z);
					double width = sample.channelWidth;
					boolean channel = onWater && sample.landform == BlockSample.CHANNEL;
					boolean nearWater = onWater;
					for (int dz = -FluvialStructureClearance.RADIUS; dz <= FluvialStructureClearance.RADIUS && !nearWater; dz += FluvialStructureClearance.STEP) {
						for (int dx = -FluvialStructureClearance.RADIUS; dx <= FluvialStructureClearance.RADIUS && !nearWater; dx += FluvialStructureClearance.STEP) {
							nearWater = wetted(f, sample, x + dx, z + dz);
						}
					}
					boolean verdict = RULE.test(context, x, z);
					context.lookup.applyCell(cell.reset(), x, z, false);
					boolean legacy = cell.fakeWaterBiome == raccoonman.reterraforged.world.worldgen.cell.terrain.fakewater.FakeWaterBiomeTarget.NONE && cell.riverMask >= 0.225F;
					assertEquals(legacy && !nearWater, verdict, "structure verdict at " + x + "," + z);
					if (verdict) {
						accepted++;
					} else if (onWater) {
						refusedOn++;
					} else {
						refusedNear++;
					}
					if (channel) {
						context.lookup.applyCell(cell.reset(), x, z, false, true);
						assertEquals(FluvialLandform.CHANNEL, cell.fluvialLandform);
						if (width >= FluvialMarks.RIVER_BIOME_MIN_WIDTH) {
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
		System.out.printf("[rules] real island, 3-block grid: wide channel cells %d, narrow %d; starts accepted %d, refused on water %d, near water %d%n",
			wide, narrow, accepted, refusedOn, refusedNear);
		assertTrue(refusedOn > 0 && accepted > 0 && wide + narrow > 0);
	}
}
