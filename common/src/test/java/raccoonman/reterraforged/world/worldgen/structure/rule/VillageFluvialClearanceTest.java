package raccoonman.reterraforged.world.worldgen.structure.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.mojang.serialization.Lifecycle;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderSet;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureType;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.WaterFixtureOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;

/**
 * #149: village starts are kept off REALISTIC channels and lakes by {@link VillageFluvialClearance}. Only structures in the
 * {@code minecraft:village} tag are checked, so a swamp hut keeps its vanilla verdict (#45); every block of the clearance square
 * is sampled, so a one-block stream or a lake shore between the legacy 4-block grid samples is found, including across a chunk
 * boundary; sea, floodplain, wall, bank and filled basins are accepted. Verdicts are read through the lookup, so no tile is
 * loaded before the start's chunk is generated.
 */
class VillageFluvialClearanceTest {
	static final int SEED = 0;
	static final int TILE_BLOCKS = 16 << TestContexts.TILE_SIZE;
	static Structure VILLAGE;
	static Structure SWAMP_HUT;
	static Preset preset;
	static WaterFixtureOverlay fixture;
	static RegistryAccess registries;
	static final List<GeneratorContext> CONTEXTS = new ArrayList<>();

	@BeforeAll
	static void setUp() {
		TestContexts.bootstrapMinecraft();
		// Structure instances are created after the bootstrap: constructing one reads the built-in registries.
		VILLAGE = new TestStructure();
		SWAMP_HUT = new TestStructure();
		preset = TestContexts.preset();
		GeneratorContext probe = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), SEED, TestContexts.TILE_SIZE, 1, TestContexts.BATCH_COUNT);
		Levels levels = probe.levels;
		Heightmap heightmap = probe.generator.getHeightmap();
		long centre = heightmap.continent().getNearestCenter(0, 0);
		int[] site = WaterFixtureOverlay.findSite(heightmap, levels, TILE_BLOCKS, PosUtil.unpackLeft(centre), PosUtil.unpackRight(centre));
		fixture = new WaterFixtureOverlay(heightmap, levels, site[0], site[1]);
		registries = registries(VILLAGE, SWAMP_HUT);
	}

	@AfterEach
	void closeContexts() {
		CONTEXTS.forEach(GeneratorContext::close);
		CONTEXTS.clear();
	}

	static GeneratorContext context(FluvialOverlay overlay) {
		GeneratorContext context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), SEED, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, overlay);
		CONTEXTS.add(context);
		return context;
	}

	/** The fixture's block at an offset from its origin. */
	static BlockPos at(float dx, float dz) {
		return new BlockPos(fixture.originX() + Math.round(dx), 64, fixture.originZ() + Math.round(dz));
	}

	/** A village start at an offset from the fixture's origin. */
	static boolean villageStartAt(GeneratorContext context, float dx, float dz) {
		return VillageFluvialClearance.allows(VILLAGE, registries, context, at(dx, dz));
	}

	/** The per-block square's verdict on the fixture, from the fixture alone. */
	static boolean expectedClear(float dx, float dz) {
		for (int sz = -VillageFluvialClearance.RADIUS; sz <= VillageFluvialClearance.RADIUS; sz++) {
			for (int sx = -VillageFluvialClearance.RADIUS; sx <= VillageFluvialClearance.RADIUS; sx++) {
				if (fixture.owns(fixture.originX() + dx + sx, fixture.originZ() + dz + sz) && FluvialLandform.holdsWater(fixture.landform(dx + sx, dz + sz))) {
					return false;
				}
			}
		}
		return true;
	}

	/** An overlay that owns one block of the fixture's layout and nothing else. */
	static FluvialOverlay single(float dx, float dz, byte landform) {
		BlockPos pos = at(dx, dz);
		return new SingleLandformOverlay(pos.getX(), pos.getZ(), landform);
	}

	static RegistryAccess registries(Structure village, Structure swampHut) {
		MappedRegistry<Structure> registry = new MappedRegistry<>(Registries.STRUCTURE, Lifecycle.stable());
		var villageHolder = registry.register(ResourceKey.create(Registries.STRUCTURE, ResourceLocation.fromNamespaceAndPath("rtf_test", "village")), village, RegistrationInfo.BUILT_IN);
		registry.register(ResourceKey.create(Registries.STRUCTURE, ResourceLocation.fromNamespaceAndPath("rtf_test", "swamp_hut")), swampHut, RegistrationInfo.BUILT_IN);
		registry.bindTags(Map.of(StructureTags.VILLAGE, List.of(villageHolder)));
		return new RegistryAccess.ImmutableRegistryAccess(List.of(registry.freeze())).freeze();
	}

	@Test
	void onlyVillageStructuresAreCheckedAndOnlyOnRealisticWater() {
		GeneratorContext withWater = context(fixture);
		float trunkX = -30.0F, trunkZ = WaterFixtureOverlay.trunkCentreZ(trunkX);
		assertEquals(FluvialLandform.CHANNEL, fixture.landform(trunkX, trunkZ));
		assertFalse(villageStartAt(withWater, trunkX, trunkZ), "a village on the channel");
		assertTrue(VillageFluvialClearance.allows(SWAMP_HUT, registries, withWater, at(trunkX, trunkZ)),
			"a swamp hut on the channel keeps the vanilla verdict (#45)");

		GeneratorContext withoutWater = context(null);
		assertNull(withoutWater.fluvialOverlay());
		assertTrue(villageStartAt(withoutWater, trunkX, trunkZ), "a village on the channel with REALISTIC off");
	}

	@Test
	void startsOnOrNearTheFixturesWaterAreRefusedAndDryGroundIsAccepted() {
		GeneratorContext context = context(fixture);
		float trunkZ = WaterFixtureOverlay.trunkCentreZ(-30.0F);
		assertEquals(FluvialLandform.CHANNEL, fixture.landform(WaterFixtureOverlay.TRIB_X, 40));
		assertFalse(villageStartAt(context, WaterFixtureOverlay.TRIB_X, 40), "a start on the narrow tributary");
		assertEquals(FluvialLandform.LAKE, fixture.landform(WaterFixtureOverlay.LAKE_X, WaterFixtureOverlay.LAKE_Z));
		assertFalse(villageStartAt(context, WaterFixtureOverlay.LAKE_X, WaterFixtureOverlay.LAKE_Z), "a start on the lake");
		assertEquals(FluvialLandform.FLOODPLAIN, fixture.landform(-30, trunkZ - 9));
		assertFalse(villageStartAt(context, -30, trunkZ - 9), "a start on the floodplain 4 blocks from the channel");
		assertEquals(FluvialLandform.WALL, fixture.landform(-30, trunkZ - 27));
		assertTrue(villageStartAt(context, -30, trunkZ - 27), "a start on a wall clear of the channel");

		int accepted = 0, refused = 0;
		for (int dz = -40; dz <= 70; dz += 12) {
			for (int dx = -70; dx <= 70; dx += 12) {
				boolean actual = villageStartAt(context, dx, dz);
				assertEquals(expectedClear(dx, dz), actual, "village verdict at offset " + dx + "," + dz);
				if (actual) {
					accepted++;
				} else {
					refused++;
				}
			}
		}
		assertTrue(accepted > 0 && refused > 0, "accepted " + accepted + ", refused " + refused);
	}

	@Test
	void everyBlockOfTheSquareIsSampledNotTheLegacyFourBlockGrid() {
		// A single channel block 7 blocks out: inside the square, but between the legacy grid's samples (multiples of 4).
		GeneratorContext offset = context(single(7.0F, 7.0F, FluvialLandform.CHANNEL));
		assertFalse(villageStartAt(offset, 0, 0), "a 1-block stream inside the square refuses the start");
		Cell start = new Cell();
		WorldLookup lookup = offset.lookup;
		lookup.applyCell(start.reset(), fixture.originX(), fixture.originZ(), false);
		assertFalse(FluvialLandform.holdsWater(start.fluvialLandform), "the start itself is dry");
		assertTrue(FluvialStructureClearance.isClear(lookup, start, fixture.originX(), fixture.originZ()),
			"the legacy 4-block grid alone would accept this start");

		// Chebyshev 8 is inside the square, 9 is outside it.
		assertFalse(villageStartAt(context(single(8.0F, 8.0F, FluvialLandform.CHANNEL)), 0, 0), "a channel at Chebyshev 8");
		assertTrue(villageStartAt(context(single(9.0F, 9.0F, FluvialLandform.CHANNEL)), 0, 0), "a channel at Chebyshev 9");
	}

	@Test
	void lakeShoresAndChunkBoundariesAreCovered() {
		assertFalse(villageStartAt(context(single(8.0F, 0.0F, FluvialLandform.LAKE)), 0, 0), "a lake shore at Chebyshev 8");
		assertTrue(villageStartAt(context(single(9.0F, 0.0F, FluvialLandform.LAKE)), 0, 0), "a lake shore at Chebyshev 9");

		// The first block of a chunk at x = 4096, with the channel one block before it, in the previous chunk.
		FluvialOverlay previousChunk = new SingleLandformOverlay(4095, 0, FluvialLandform.CHANNEL);
		GeneratorContext context = context(previousChunk);
		assertFalse(VillageFluvialClearance.allows(VILLAGE, registries, context, new BlockPos(4096, 64, 0)),
			"a channel in the previous chunk refuses a start on the boundary");
		assertFalse(VillageFluvialClearance.allows(VILLAGE, registries, context, new BlockPos(4095, 64, 0)),
			"the last block of the previous chunk is refused too");
		assertTrue(VillageFluvialClearance.allows(VILLAGE, registries, context, new BlockPos(4105, 64, 0)),
			"10 blocks along, the same channel is out of the square");
	}

	@Test
	void seaFloodplainWallBankAndFilledBasinAreAccepted() {
		assertTrue(villageStartAt(context(single(0.0F, 0.0F, FluvialLandform.SEA)), 0, 0), "a start on the overlay's sea");
		assertTrue(villageStartAt(context(single(0.0F, 0.0F, FluvialLandform.FLOODPLAIN)), 0, 0), "a floodplain");
		assertTrue(villageStartAt(context(single(0.0F, 0.0F, FluvialLandform.WALL)), 0, 0), "a wall");
		assertTrue(villageStartAt(context(single(0.0F, 0.0F, FluvialLandform.BANK)), 0, 0), "a bank");
		assertTrue(villageStartAt(context(single(0.0F, 0.0F, FluvialLandform.FILLED_BASIN)), 0, 0), "a filled basin");
	}

	@Test
	void missingInputsKeepTheVanillaVerdict() {
		GeneratorContext context = context(fixture);
		assertTrue(VillageFluvialClearance.allows(VILLAGE, null, context, at(0, 0)), "no registries");
		assertTrue(VillageFluvialClearance.allows(VILLAGE, registries, null, at(0, 0)), "no generator context");
		assertTrue(VillageFluvialClearance.allows(VILLAGE, registries, context, null), "no position");
		assertTrue(VillageFluvialClearance.allows(null, null, null), "no generation context at all");
	}

	@Test
	void positionsAreReadWithoutLoadingTiles() {
		GeneratorContext context = context(fixture);
		float trunkZ = WaterFixtureOverlay.trunkCentreZ(-30.0F);
		assertFalse(villageStartAt(context, -30, trunkZ));
		assertTrue(villageStartAt(context, -30, trunkZ - 27));
		for (int tz = Math.floorDiv(fixture.originZ() - 60, TILE_BLOCKS); tz <= Math.floorDiv(fixture.originZ() + 80, TILE_BLOCKS); tz++) {
			for (int tx = Math.floorDiv(fixture.originX() - 90, TILE_BLOCKS); tx <= Math.floorDiv(fixture.originX() + 90, TILE_BLOCKS); tx++) {
				assertNull(context.cache.provideIfPresent(tx, tz), "the village clearance loaded tile " + tx + "," + tz);
			}
		}
	}

	/** A structure without pieces; the fixture decides whether it is in the village tag. */
	static final class TestStructure extends Structure {
		TestStructure() {
			super(new Structure.StructureSettings(HolderSet.empty()));
		}

		@Override
		protected Optional<Structure.GenerationStub> findGenerationPoint(Structure.GenerationContext context) {
			return Optional.empty();
		}

		@Override
		public StructureType<?> type() {
			return StructureType.SWAMP_HUT;
		}
	}

	/** An overlay that owns a single block, of one landform, and nothing else. */
	record SingleLandformOverlay(int x, int z, byte landform) implements FluvialOverlay {
		@Override
		public boolean owns(float fx, float fz) {
			return Math.round(fx) == this.x && Math.round(fz) == this.z;
		}

		@Override
		public void mark(Cell cell, float fx, float fz) {
			if (!this.owns(fx, fz)) {
				return;
			}
			switch (this.landform) {
				case FluvialLandform.CHANNEL -> FluvialMarks.channel(cell, 1.0F);
				case FluvialLandform.LAKE -> FluvialMarks.lake(cell);
				default -> FluvialMarks.dry(cell, this.landform);
			}
		}

		@Override
		public boolean compose(Cell cell, float fx, float fz) {
			return false;
		}
	}
}
