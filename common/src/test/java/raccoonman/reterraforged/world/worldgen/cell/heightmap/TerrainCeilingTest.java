package raccoonman.reterraforged.world.worldgen.cell.heightmap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldHeight;
import raccoonman.reterraforged.world.worldgen.TestContexts;

class TerrainCeilingTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void preservesLowTerrainAndPeakOrderingEvenBeyondTheBuildLimit() {
		var world = TestContexts.preset().world().properties;
		world.worldHeight = 512;
		world.seaLevel = 63;
		var ceiling = TerrainCeiling.make(world);
		assertEquals(384 / 256.0F, ceiling.start());
		assertEquals(496 / 256.0F, ceiling.maximum());
		assertEquals(-0.2F, ceiling.apply(-0.2F));
		assertEquals(ceiling.start(), ceiling.apply(ceiling.start()));
		assertEquals(ceiling.tail(), ceiling.apply(ceiling.start() + 1.0F));
		assertTrue(ceiling.apply(449 / 256.0F) < ceiling.apply(486 / 256.0F));
		assertTrue(ceiling.apply(3.0F) < ceiling.apply(4.0F));
		assertTrue(ceiling.apply(1000.0F) < ceiling.maximum());
	}

	@Test
	void extendedReliefFitsSteepMountainsWithoutExtraSectionsAtEveryHeight() {
		var preset = TestContexts.preset();
		preset.terrain().general.regionalMountainVariation = 1.0F;
		preset.terrain().general.extendedRelief = true;
		preset.terrain().mountains.verticalScale = 10.0F;
		var world = preset.forNewWorld().world().properties;
		assertEquals(384, WorldHeight.ground(world));
		assertEquals(0, world.airSections);
		assertEquals(368 / 256.0F, TerrainCeiling.make(world).maximum());
		assertEquals(2032, WorldHeight.largest(world));
		WorldHeight.set(world, 512);
		assertEquals(0, world.airSections);
		world.airSections = 4;
		assertEquals(496 / 256.0F, TerrainCeiling.make(world).maximum());
		WorldHeight.set(world, 2032);
		assertEquals(0, world.airSections);
	}

	@Test
	void shortWorldReservesHeadroomAboveTheSurface() {
		var world = TestContexts.preset().world().properties;
		world.worldHeight = 128;
		world.seaLevel = 63;
		var ceiling = TerrainCeiling.make(world);
		float height = ceiling.apply(1.5F);
		assertTrue(height < 120.0F / 128);
		assertTrue(height > ceiling.start());
		assertEquals(63.0F / 128, ceiling.apply(63.0F / 128));
	}
}
