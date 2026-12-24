package raccoonman.reterraforged.world.worldgen.hydrology.rill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderSet;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.QuartPos;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.CheckerboardColumnBiomeSource;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.heightproviders.ConstantHeight;
import net.minecraft.world.level.levelgen.heightproviders.HeightProvider;
import net.minecraft.world.level.levelgen.heightproviders.UniformHeight;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadType;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import net.minecraft.world.level.levelgen.structure.pools.DimensionPadding;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.structures.BuriedTreasureStructure;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import net.minecraft.world.level.levelgen.structure.templatesystem.LiquidSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

class RillStructureMaskTest {
	private static final long SEED = -0x1537_acbd_7123_578aL;
	private static final ResourceLocation ANCHOR = id("anchor");
	private static final Vec3i WIDE = new Vec3i(17, 6, 5);
	private static final ResourceLocation FIRST = id("first");
	private static final ResourceLocation SECOND = id("second");
	private static HolderLookup.Provider vanilla;
	private static MappedRegistry<Biome> biomes;
	private static MappedRegistry<StructureTemplatePool> pools;
	private static Holder<StructureTemplatePool> startPool;
	private static StructurePoolElement first;
	private static Holder<Biome> plains;
	private static Holder<Biome> forest;

	@BeforeAll
	static void bootstrapMinecraft() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		vanilla = VanillaRegistries.createLookup();
		var vanillaBiomes = vanilla.lookupOrThrow(Registries.BIOME);
		biomes = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
		plains = biomes.register(Biomes.PLAINS, vanillaBiomes.getOrThrow(Biomes.PLAINS).value(), RegistrationInfo.BUILT_IN);
		forest = biomes.register(Biomes.FOREST, vanillaBiomes.getOrThrow(Biomes.FOREST).value(), RegistrationInfo.BUILT_IN);
		biomes.freeze();

		pools = new MappedRegistry<>(Registries.TEMPLATE_POOL, Lifecycle.stable());
		var emptyKey = ResourceKey.create(Registries.TEMPLATE_POOL, id("empty"));
		var empty = pools.createRegistrationLookup().getOrThrow(emptyKey);
		pools.register(emptyKey, new StructureTemplatePool(empty, List.of()), RegistrationInfo.BUILT_IN);
		var projection = StructureTemplatePool.Projection.RIGID;
		first = StructurePoolElement.single(FIRST.toString()).apply(projection);
		var second = StructurePoolElement.single(SECOND.toString()).apply(projection);
		startPool = pools.register(ResourceKey.create(Registries.TEMPLATE_POOL, id("start")),
			new StructureTemplatePool(empty, List.of(Pair.of(first, 3), Pair.of(second, 2))), RegistrationInfo.BUILT_IN);
		pools.freeze();
	}

	@Test
	void reservesOnlySettlementsAndTerrainAdaptedJigsaws() {
		var sets = sets();
		add(sets, "treasure", treasure(plains), grid());
		add(sets, "unadapted", jigsaw(plains, TerrainAdjustment.NONE), grid());
		add(sets, "unadapted_village", keyed(BuiltinStructures.VILLAGE_PLAINS, jigsaw(plains, TerrainAdjustment.NONE)), grid());
		add(sets, "trail_ruins", keyed(BuiltinStructures.TRAIL_RUINS, jigsaw(plains, TerrainAdjustment.BURY)), grid());
		add(sets, "ruined_portals", keyed(BuiltinStructures.RUINED_PORTAL_STANDARD, jigsaw(plains, TerrainAdjustment.BURY)), grid());
		assertFalse(mask(sets, new FixedBiomeSource(plains)).contains(0, 0));

		for (var adaptation : List.of(TerrainAdjustment.BEARD_THIN, TerrainAdjustment.BEARD_BOX,
			TerrainAdjustment.BURY, TerrainAdjustment.ENCAPSULATE)) {
			var adapted = sets();
			add(adapted, "adapted", jigsaw(plains, adaptation), grid());
			assertTrue(mask(adapted, new FixedBiomeSource(plains)).contains(0, 0), adaptation::getSerializedName);
		}

		var settlements = sets();
		add(settlements, "villages", keyed(BuiltinStructures.VILLAGE_PLAINS, jigsaw(plains, TerrainAdjustment.BEARD_THIN)), grid());
		add(settlements, "outposts", keyed(BuiltinStructures.PILLAGER_OUTPOST, jigsaw(plains, TerrainAdjustment.BEARD_THIN)), grid());
		assertTrue(mask(settlements, new FixedBiomeSource(plains)).contains(0, 0));
	}

	@Test
	void randomSpreadMatchesVanillaAtNegativeAndPositiveChunkCoordinates() {
		var sets = sets();
		var spread = new RandomSpreadStructurePlacement(Vec3i.ZERO, StructurePlacement.FrequencyReductionMethod.LEGACY_TYPE_2,
			0.37F, 5713, Optional.empty(), 32, 24, RandomSpreadType.TRIANGULAR);
		add(sets, "spread", jigsaw(plains, TerrainAdjustment.BEARD_THIN), spread);
		var registries = registry(sets);
		var source = new FixedBiomeSource(plains);
		var state = ChunkGeneratorStructureState.createForNormal(null, SEED, source, registries.lookupOrThrow(Registries.STRUCTURE_SET));
		var mask = RillStructureMask.Snapshot.capture(registries, source).forSeed(SEED);
		int starts = 0;
		for (int z = -16; z <= 16; z++) {
			for (int x = -16; x <= 16; x++) {
				var chunk = spread.getPotentialStructureChunk(SEED, x * 32, z * 32);
				boolean expected = spread.isStructureChunk(state, chunk.x, chunk.z);
				assertEquals(expected, mask.contains(chunk.getMiddleBlockX(), chunk.getMiddleBlockZ()), chunk::toString);
				starts += expected ? 1 : 0;
			}
		}
		assertTrue(starts > 20);
	}

	@Test
	void placementExclusionIgnoresTheOtherSetsMaskScopeAndBiome() {
		var sets = sets();
		var other = add(sets, "other", treasure(forest), grid());
		add(sets, "excluded", jigsaw(plains, TerrainAdjustment.BEARD_THIN), excluding(other));
		assertFalse(mask(sets, new FixedBiomeSource(plains)).contains(0, 0));
	}

	@Test
	void appliesTheExclusionTargetsOwnRestrictions() {
		var sets = sets();
		var blocked = add(sets, "third", treasure(forest), grid());
		var target = add(sets, "second", treasure(forest), excluding(blocked));
		add(sets, "first", jigsaw(plains, TerrainAdjustment.BEARD_THIN), excluding(target));
		assertTrue(mask(sets, new FixedBiomeSource(plains)).contains(0, 0));
	}

	@Test
	void opaqueStartUsesTheNativeReferenceAndFeatureWriteLimit() {
		var sets = sets();
		add(sets, "modded", jigsaw(plains, TerrainAdjustment.ENCAPSULATE), grid());
		var mask = mask(sets, new FixedBiomeSource(plains));
		assertTrue(mask.contains(159, -144));
		assertTrue(mask.contains(-144, 159));
		assertFalse(mask.contains(160, -144));
		assertFalse(mask.contains(-145, 159));
	}

	@Test
	void supportedTemplatesNarrowTheFallbackAndKeepTheNeighborWriteChunk() {
		var sets = sets();
		add(sets, "adapted", jigsaw(plains, TerrainAdjustment.BEARD_BOX), grid());
		var registries = registry(sets);
		var source = new FixedBiomeSource(plains);
		var complete = RillStructureMask.Snapshot.capture(registries, source, id -> Optional.of(new Vec3i(1, 2, 1))).forSeed(SEED);
		assertTrue(complete.contains(-32, 31));
		assertTrue(complete.contains(31, -32));
		assertFalse(complete.contains(-33, 31));
		assertFalse(complete.contains(32, -32));
		var partial = RillStructureMask.Snapshot.capture(registries, source,
			id -> id.equals(FIRST) ? Optional.of(new Vec3i(1, 2, 1)) : Optional.empty()).forSeed(SEED);
		assertTrue(partial.contains(-144, 159));
	}

	@Test
	void namedAndAliasedStockStartsHaveCertifiedPackBounds() {
		var packRepository = ServerPacksSource.createVanillaTrustedRepository();
		packRepository.reload();
		packRepository.setSelected(List.of("vanilla"));
		try (var resources = new MultiPackResourceManager(PackType.SERVER_DATA, packRepository.openAllSelected())) {
			var geometry = new RillTemplateBounds(vanilla, vanilla.createSerializationContext(JsonOps.INSTANCE),
				id -> RillTemplateSizes.readTemplate(resources, id));
			var structures = vanilla.lookupOrThrow(Registries.STRUCTURE);
			for (var key : List.of(BuiltinStructures.ANCIENT_CITY, BuiltinStructures.TRIAL_CHAMBERS)) {
				var layout = geometry.layout((JigsawStructure) structures.getOrThrow(key).value());
				assertNotNull(layout, key::toString);
				assertEquals(new RillTemplateBounds.Bounds(-144, -144, 143, 143), layout.envelope());
				assertEquals(1, layout.sites(SEED, -1, 1).size());
			}
			var anchor = RillTemplateSizes.readTemplate(resources, ResourceLocation.withDefaultNamespace("ancient_city/city_center/city_center_1"))
				.orElseThrow().anchors().get(ResourceLocation.withDefaultNamespace("city_anchor"));
			assertEquals(List.of(new BlockPos(13, 24, 20)), anchor);
		}
	}

	@Test
	void checkerboardChecksTheSeededStartAnchorAtSignedCoordinates() {
		var source = new CheckerboardColumnBiomeSource(HolderSet.direct(plains, forest), 0);
		var height = UniformHeight.of(VerticalAnchor.absolute(-40), VerticalAnchor.absolute(-20));
		var constant = ConstantHeight.of(VerticalAnchor.absolute(0));
		for (HeightProvider startHeight : List.of(height, constant)) {
			var sets = sets();
			var structure = jigsaw(HolderSet.direct(plains), TerrainAdjustment.BEARD_THIN, Optional.of(ANCHOR), startHeight);
			add(sets, "settlement", structure, grid());
			var snapshot = RillStructureMask.Snapshot.captureWithTemplates(registry(sets), source, template -> {
				var size = template.equals(FIRST) ? WIDE : new Vec3i(4, 4, 13);
				return Optional.of(new RillTemplateSizes.Template(size, Map.of(ANCHOR, List.of(marker(size)))));
			});
			var survey = snapshot.forSeed(SEED).survey();
			int matches = 0, rejected = 0, wrongCenter = 0;
			for (int cx = -160; cx <= 160; cx += 32) {
				for (int cz = -160; cz <= 160; cz += 32) {
					var random = new WorldgenRandom(new LegacyRandomSource(0));
					random.setLargeFeatureSeed(SEED, cx, cz);
					startHeight.sample(random, null);
					var rotation = Rotation.getRandom(random);
					var chosen = startPool.value().getRandomTemplate(random);
					var size = chosen == first ? WIDE : new Vec3i(4, 4, 13);
					var rotatedMarker = StructureTemplate.transform(marker(size), Mirror.NONE, rotation, BlockPos.ZERO);
					var far = StructureTemplate.transform(new BlockPos(size.getX() - 1, 0, size.getZ() - 1), Mirror.NONE, rotation, BlockPos.ZERO);
					int x = cx * 16, z = cz * 16;
					int anchorX = (2 * (x - rotatedMarker.getX()) + far.getX()) / 2;
					int anchorZ = (2 * (z - rotatedMarker.getZ()) + far.getZ()) / 2;
					boolean allowed = source.getNoiseBiome(QuartPos.fromBlock(anchorX), 0, QuartPos.fromBlock(anchorZ), null).is(Biomes.PLAINS);
					boolean center = source.getNoiseBiome(QuartPos.fromBlock(x + 8), 0, QuartPos.fromBlock(z + 8), null).is(Biomes.PLAINS);
					assertEquals(allowed, survey.contains(x + 8, z + 8, 100), "start chunk " + new ChunkPos(cx, cz));
					if (allowed) matches++;
					else rejected++;
					if (allowed != center) wrongCenter++;
				}
			}
			assertTrue(matches > 0 && rejected > 0 && wrongCenter > 0);
		}
	}

	@Test
	void unsupportedPlacementRetainsPossibleCandidatesWithoutCallingModdedMethods() {
		var sets = sets();
		var unknown = new RandomSpreadStructurePlacement(32, 31, RandomSpreadType.LINEAR, 0) {
			@Override
			public ChunkPos getPotentialStructureChunk(long seed, int x, int z) {
				throw new AssertionError("A custom placement must not be evaluated");
			}
		};
		add(sets, "unknown", jigsaw(plains, TerrainAdjustment.BEARD_THIN), unknown);
		var registries = registry(sets);
		assertTrue(RillStructureMask.Snapshot.capture(registries, new FixedBiomeSource(plains)).forSeed(SEED).contains(-3001, 7301));
		assertFalse(RillStructureMask.Snapshot.capture(registries, new FixedBiomeSource(forest)).forSeed(SEED).contains(0, 0));
	}

	@Test
	void unavailableBiomeMembershipKeepsCandidates() {
		var sets = sets();
		add(sets, "forest", jigsaw(forest, TerrainAdjustment.BEARD_THIN), grid());
		var registries = registry(sets);
		assertFalse(RillStructureMask.Snapshot.capture(registries, new FixedBiomeSource(plains)).forSeed(SEED).contains(0, 0));
		assertTrue(RillStructureMask.Snapshot.capture(registries, null).forSeed(SEED).contains(0, 0));
		assertTrue(RillStructureMask.Snapshot.capture(RegistryAccess.EMPTY, null).forSeed(SEED).contains(-91, 151));
	}

	@Test
	void boundedRingSearchIncludesSevenChunksOfPossibleRelocation() {
		var sets = sets();
		add(sets, "rings", jigsaw(plains, TerrainAdjustment.BEARD_BOX), new ConcentricRingsStructurePlacement(0, 1, 1, HolderSet.direct(plains)));
		var source = new CheckerboardColumnBiomeSource(HolderSet.direct(plains, forest), 0);
		var mask = mask(sets, source);
		assertTrue(mask.contains(-7 * 16 - 144, 7 * 16 + 159));
		assertTrue(mask.contains(7 * 16 + 159, -7 * 16 - 144));
		assertFalse(mask.contains(-7 * 16 - 145, 7 * 16 + 159));
		assertFalse(mask.contains(7 * 16 + 159, -7 * 16 - 145));
	}

	@Test
	void fixedBiomeRingRelocationsMatchVanillaAcrossRingTransitions() {
		var sets = sets();
		var rings = new ConcentricRingsStructurePlacement(32, 3, 17, HolderSet.direct(plains));
		add(sets, "rings", jigsaw(plains, TerrainAdjustment.BEARD_BOX), rings);
		var registries = registry(sets);
		var source = new FixedBiomeSource(plains);
		var settings = vanilla.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD).value();
		var random = RandomState.create(settings, vanilla.lookupOrThrow(Registries.NOISE), SEED);
		var state = ChunkGeneratorStructureState.createForNormal(random, SEED, source, registries.lookupOrThrow(Registries.STRUCTURE_SET));
		var positions = state.getRingPositionsFor(rings);
		var mask = RillStructureMask.Snapshot.capture(registries, source).forSeed(SEED);
		assertEquals(17, positions.size());
		for (var position : positions) assertTrue(mask.contains(position.getMiddleBlockX(), position.getMiddleBlockZ()), position::toString);
		assertFalse(mask.contains(0, 0));
	}

	private static BlockPos marker(Vec3i size) {
		return new BlockPos(Math.min(size.getX() - 1, 13), 1, 0);
	}

	private static Holder<Structure> keyed(ResourceKey<Structure> key, Structure structure) {
		var registry = new MappedRegistry<>(Registries.STRUCTURE, Lifecycle.stable());
		var holder = registry.register(key, structure, RegistrationInfo.BUILT_IN);
		registry.freeze();
		return holder;
	}

	private static Structure treasure(Holder<Biome> biome) {
		return new BuriedTreasureStructure(settings(HolderSet.direct(biome), TerrainAdjustment.BEARD_BOX));
	}

	private static JigsawStructure jigsaw(Holder<Biome> biome, TerrainAdjustment adjustment) {
		return jigsaw(HolderSet.direct(biome), adjustment, Optional.empty(), ConstantHeight.ZERO);
	}

	private static JigsawStructure jigsaw(HolderSet<Biome> biomes, TerrainAdjustment adjustment, Optional<ResourceLocation> anchor, HeightProvider height) {
		return new JigsawStructure(settings(biomes, adjustment), startPool, anchor, 1, height, false, Optional.empty(), 12,
			List.of(), DimensionPadding.ZERO, LiquidSettings.APPLY_WATERLOGGING);
	}

	private static Structure.StructureSettings settings(HolderSet<Biome> biomes, TerrainAdjustment adjustment) {
		return new Structure.StructureSettings(biomes, Map.of(), GenerationStep.Decoration.SURFACE_STRUCTURES, adjustment);
	}

	private static RandomSpreadStructurePlacement grid() {
		return new RandomSpreadStructurePlacement(32, 31, RandomSpreadType.LINEAR, 0);
	}

	private static RandomSpreadStructurePlacement excluding(Holder<StructureSet> other) {
		return new RandomSpreadStructurePlacement(Vec3i.ZERO, StructurePlacement.FrequencyReductionMethod.DEFAULT,
			1F, 0, Optional.of(new StructurePlacement.ExclusionZone(other, 1)), 32, 31, RandomSpreadType.LINEAR);
	}

	private static MappedRegistry<StructureSet> sets() {
		return new MappedRegistry<>(Registries.STRUCTURE_SET, Lifecycle.stable());
	}

	private static Holder<StructureSet> add(MappedRegistry<StructureSet> sets, String name, Structure structure, StructurePlacement placement) {
		return add(sets, name, Holder.direct(structure), placement);
	}

	private static Holder<StructureSet> add(MappedRegistry<StructureSet> sets, String name, Holder<Structure> structure, StructurePlacement placement) {
		var key = ResourceKey.create(Registries.STRUCTURE_SET, id(name));
		return sets.register(key, new StructureSet(structure, placement), RegistrationInfo.BUILT_IN);
	}

	private static RegistryAccess registry(MappedRegistry<StructureSet> sets) {
		return new RegistryAccess.ImmutableRegistryAccess(List.of(biomes, pools, sets)).freeze();
	}

	private static RillStructureMask mask(MappedRegistry<StructureSet> sets, BiomeSource source) {
		return RillStructureMask.Snapshot.capture(registry(sets), source).forSeed(SEED);
	}

	private static ResourceLocation id(String path) {
		return ResourceLocation.fromNamespaceAndPath("rill_test", path);
	}
}
