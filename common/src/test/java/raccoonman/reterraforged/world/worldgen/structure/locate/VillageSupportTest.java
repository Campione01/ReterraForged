package raccoonman.reterraforged.world.worldgen.structure.locate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.util.VersionNumber;

import com.llamalad7.mixinextras.MixinExtrasBootstrap;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Lifecycle;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.Pools;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.heightproviders.ConstantHeight;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.pools.DimensionPadding;
import net.minecraft.world.level.levelgen.structure.pools.EmptyPoolElement;
import net.minecraft.world.level.levelgen.structure.pools.JigsawPlacement;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool.Projection;
import net.minecraft.world.level.levelgen.structure.pools.alias.PoolAliasLookup;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import net.minecraft.world.level.levelgen.structure.templatesystem.LiquidSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.test.WovenGame;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.structure.VillageSupport;
import raccoonman.reterraforged.world.worldgen.surface.VolcanoCaldera;
import raccoonman.reterraforged.world.worldgen.surface.VolcanoCalderaTest;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.LakeDivideTest;

public class VillageSupportTest {
	private static final String PLACER = "net/minecraft/world/level/levelgen/structure/pools/JigsawPlacement$Placer";

	@Test
	void wovenTestsUseMixinExtrasWithDeferredLocalInjection() {
		String version = MixinExtrasBootstrap.getVersion();
		assertTrue(VersionNumber.parse(version).compareTo(VersionNumber.parse("0.5")) >= 0, "MixinExtras " + version);
	}

	@Test
	void villageUsesTheFirstSupportedHouseOrTheOriginalPlacement(@TempDir Path folder) throws Exception {
		WovenGame.run(folder, VillageSupportTest.class, "reterraforged-common.mixins.json");
		assertFalse(Files.readString(folder.resolve("output.txt")).contains("Incomplete village slope hooks"));
	}

	@Test
	void replacedRandomReadsDisableAllVillageHooks(@TempDir Path folder) throws Exception {
		String name = PLACER;
		var placer = new ClassNode();
		try (var input = VillageSupportTest.class.getResourceAsStream("/" + name + ".class")) {
			new ClassReader(input).accept(placer, 0);
		}
		var random = placer.fields.stream().filter(field -> field.name.equals("random")).findFirst().orElseThrow();
		var getter = new MethodNode(Opcodes.ACC_PRIVATE, "readRandom", "()" + random.desc, null, null);
		getter.visitVarInsn(Opcodes.ALOAD, 0);
		getter.visitFieldInsn(Opcodes.GETFIELD, name, random.name, random.desc);
		getter.visitInsn(Opcodes.ARETURN);
		getter.visitMaxs(1, 1);
		placer.methods.add(getter);
		var place = placer.methods.stream().filter(method -> method.name.equals("tryPlacingChildren")).findFirst().orElseThrow();
		for (var insn : place.instructions.toArray()) {
			if (insn instanceof FieldInsnNode field && field.getOpcode() == Opcodes.GETFIELD
					&& field.owner.equals(name) && field.name.equals(random.name)) {
				place.instructions.set(insn, new MethodInsnNode(Opcodes.INVOKESPECIAL, name, getter.name, getter.desc, false));
			}
		}
		var writer = new ClassWriter(0);
		placer.accept(writer);
		var output = WovenGame.transformed(folder, name);
		Files.createDirectories(output.getParent());
		Files.write(output, writer.toByteArray());
		WovenGame.run(folder, MissingOrder.class, "reterraforged-common.mixins.json");
		var warnings = Files.readAllLines(folder.resolve("output.txt")).stream()
			.filter(line -> line.contains("Incomplete village slope hooks")).toList();
		assertEquals(1, warnings.size());
		assertTrue(warnings.getFirst().contains("houseChoices 1/1, trialOrder 0/2, fitHouse 1/1), village slope fitting disabled"));
	}

	public static class MissingOrder {
		public static void main(String[] args) throws Exception {
			checkPlacement(false);
			// Weave the original bytes again in the same server JVM. The modified
			// class's missing reads must not keep another copy switched off.
			String name = PLACER.replace('/', '.');
			var transformer = (IMixinTransformer) MixinEnvironment.getCurrentEnvironment().getActiveTransformer();
			var second = new ClassNode();
			try (var input = VillageSupportTest.class.getResourceAsStream("/" + PLACER + ".class")) {
				new ClassReader(transformer.transformClassBytes(name, name, input.readAllBytes())).accept(second, 0);
			}
			var flag = second.fields.stream().filter(field -> field.name.equals("reterraforged$villageHooks")).findFirst().orElseThrow();
			assertEquals(1, flag.value);
			assertTrue((flag.access & Opcodes.ACC_FINAL) != 0);
		}
	}

	public static void main(String[] args) throws Exception {
		checkPlacement(true);
	}

	private static void checkPlacement(boolean complete) throws Exception {
		try (var world = new StructureLocateWorld(Path.of("world"), false, preset -> {
			var settings = preset.terrain().stratovolcano;
			settings.chance = settings.oceanicChance = settings.activeCraterChance = 1;
		})) {
			world.bindRandomState();
			checkTemplates();
			var small = StructurePoolElement.legacy("village/plains/houses/plains_small_house_1").apply(Projection.RIGID);
			var big = StructurePoolElement.legacy("village/plains/houses/plains_big_house_1").apply(Projection.RIGID);
			var empty = world.registries.registryOrThrow(Registries.TEMPLATE_POOL).getHolderOrThrow(Pools.EMPTY);
			// The small house's single outward socket asks for streets. Put the big house there and the small one in its fallback.
			var root = Holder.direct(new StructureTemplatePool(empty, List.of(Pair.of(small, 1))));
			var pools = new MappedRegistry<>(Registries.TEMPLATE_POOL, Lifecycle.stable());
			pools.register(Pools.EMPTY, empty.value(), RegistrationInfo.BUILT_IN);
			pools.register(Pools.createKey("village/plains/streets"), new StructureTemplatePool(root, List.of(Pair.of(big, 1))), RegistrationInfo.BUILT_IN);
			pools.register(Pools.createKey("village/plains/villagers"),
				new StructureTemplatePool(empty, List.of(Pair.of(EmptyPoolElement.INSTANCE, 1))), RegistrationInfo.BUILT_IN);
			var origin = new BlockPos(0, world.level.getMinBuildHeight() + 12, 0);
			var vanilla = world.structure(BuiltinStructures.VILLAGE_PLAINS).value();
			var village = new JigsawStructure(new Structure.StructureSettings(vanilla.biomes()), root, 1,
				ConstantHeight.of(VerticalAnchor.absolute(origin.getY())), false);
			var structures = new MappedRegistry<>(Registries.STRUCTURE, Lifecycle.stable());
			var mod = structures.register(ResourceKey.create(Registries.STRUCTURE, ResourceLocation.parse("example:hill_town")),
				village, RegistrationInfo.BUILT_IN);
			structures.register(BuiltinStructures.VILLAGE_PLAINS, vanilla, RegistrationInfo.BUILT_IN);
			structures.freeze();
			structures.bindTags(Map.of(StructureTags.VILLAGE, List.of(mod)));
			RegistryAccess registry = new RegistryAccess.ImmutableRegistryAccess(List.of(pools.freeze(), structures));
			var plan = new Plan(world, registry, root, origin);
			var context = plan.context();
			assertSame(PoolAliasLookup.EMPTY, VillageSupport.forStart(vanilla, context, PoolAliasLookup.EMPTY));
			assertInstanceOf(VillageSupport.class, VillageSupport.forStart(village, context, PoolAliasLookup.EMPTY));
			assertFalse(TestContexts.withRules(world.context.preset, WorldRules.BEACH_TURF).fitVillageSlope());
			world.context.preset.structures().fitVillageSlope = false;
			assertSame(PoolAliasLookup.EMPTY, VillageSupport.forStart(village, context, PoolAliasLookup.EMPTY));
			world.context.preset.structures().fitVillageSlope = true;

			var original = plan.assemble(PoolAliasLookup.EMPTY);
			assertSame(big, original.house.element);
			if (!complete) {
				var inactive = new VillageSupport(PoolAliasLookup.EMPTY, (x, z) -> {
					throw new AssertionError("Partial hooks must not try another house");
				});
				assertEquals(original, plan.assemble(inactive), "same pieces, junctions and next random draw");
				return;
			}
			checkChannelBetweenProbes(small, big);
			checkLakeTip(small, big);
			checkLinedCorner(world, small, big);
			var box = original.house.box;
			var flatReads = new AtomicInteger();
			assertEquals(original, plan.assemble(new VillageSupport(PoolAliasLookup.EMPTY, (x, z) -> {
				flatReads.incrementAndGet();
				return box.minY() - 2;
			})));
			assertEquals(9, flatReads.get(), "only the child foundation, never the start");
			assertEquals(original, plan.assemble(new VillageSupport(PoolAliasLookup.EMPTY, (x, z) -> Integer.MIN_VALUE)));

			// Only the midpoint of the longer footprint's outer edge hangs by three blocks.
			int edgeX = box.getXSpan() > box.getZSpan() ? box.minX() : box.getCenter().getX();
			int edgeZ = box.getZSpan() > box.getXSpan() ? box.minZ() : box.getCenter().getZ();
			var fitted = plan.assemble(new VillageSupport(PoolAliasLookup.EMPTY,
				(x, z) -> x == edgeX && z == edgeZ ? box.minY() - 3 : box.minY()));
			assertSame(small, fitted.house.element);
			assertEquals(original.start.box, fitted.start.box);

			// A registered start still uses the two owning filtered tiles with hydrology off.
			var actual = village.findGenerationPoint(context).orElseThrow().getPiecesBuilder().build().pieces();
			assertEquals(2, actual.size());
			var tiles = world.context.cache;
			assertTrue(tiles.chunkToTile(box.minX() >> 4) != tiles.chunkToTile(box.maxX() >> 4)
				|| tiles.chunkToTile(box.minZ() >> 4) != tiles.chunkToTile(box.maxZ() >> 4));
			assertNotNull(tiles.provideAtChunkIfPresent(box.minX() >> 4, box.minZ() >> 4));
			assertNotNull(tiles.provideAtChunkIfPresent(box.maxX() >> 4, box.maxZ() >> 4));
		}
	}

	private static void checkLinedCorner(StructureLocateWorld world, StructurePoolElement small, StructurePoolElement big) {
		var map = world.context.generator.getHeightmap();
		var corner = VolcanoCalderaTest.dryCorner(map);
		int x = corner.getX(), z = corner.getZ();
		var first = new BoundingBox(x + 3, 108, z, x + 7, 114, z + 4);
		var lined = new BoundingBox(x, 108, z, x + 8, 114, z + 8);
		var clear = new BoundingBox(x + 2, 108, z + 1, x + 8, 114, z + 7);
		var third = StructurePoolElement.legacy("village/plains/houses/plains_small_house_2").apply(Projection.RIGID);
		var entrance = new StructureBlockInfo(BlockPos.ZERO, Blocks.JIGSAW.defaultBlockState(), null);
		var support = new VillageSupport(PoolAliasLookup.EMPTY, (a, b) -> a == x + 3 && b == z + 4 ? 105 : 108,
			null, false, false, box -> VolcanoCaldera.intersects(map, world.level, box));
		assertFalse(VolcanoCaldera.intersects(map, world.level, first));
		for (var pool : List.of(List.of(small, big, third), List.of(small, big))) {
			var choices = support.candidates(pool.iterator());
			assertSame(small, choices.next());
			assertTrue(support.defer(first, Rotation.NONE, entrance));
			assertSame(big, choices.next());
			assertTrue(support.defer(lined, Rotation.NONE, entrance), "dry foundation meets the lining at 108");
			boolean replay = pool.size() == 2;
			assertSame(replay ? small : third, choices.next());
			assertFalse(support.defer(replay ? first : clear, Rotation.NONE, entrance));
		}
	}

	private static void checkLakeTip(StructurePoolElement small, StructurePoolElement big) {
		try (var reader = new FluvialReader(LakeDivideTest.shore(63))) {
			var island = new RealisticFluvialOverlay.Island(reader, -32, -32, 31, 31);
			var lake = new RealisticFluvialOverlay(List.of(island), 256);
			var support = new VillageSupport(PoolAliasLookup.EMPTY, (x, z) -> 100, lake, true, false, box -> false,
				(cell, x, z) -> cell.height = (x == 0 && z == 5 ? 100F : 101F) / 256);
			var entrance = new StructureBlockInfo(BlockPos.ZERO, Blocks.JIGSAW.defaultBlockState(), null);
			var choices = support.candidates(List.of(small, big).iterator());
			assertSame(small, choices.next());
			assertTrue(support.defer(new BoundingBox(-8, 100, 4, 0, 101, 5), Rotation.NONE, entrance));
			assertSame(big, choices.next());
			assertFalse(support.defer(new BoundingBox(-9, 100, 4, -1, 101, 5), Rotation.NONE, entrance));
		}
	}

	private static void checkChannelBetweenProbes(StructurePoolElement small, StructurePoolElement big) {
		var first = new BoundingBox(2, 70, 0, 6, 76, 4);
		var wet = new BoundingBox(0, 70, 0, 8, 76, 8);
		var dry = new BoundingBox(0, 70, 0, 8, 76, 5);
		var third = StructurePoolElement.legacy("village/plains/houses/plains_small_house_2").apply(Projection.RIGID);
		var entrance = new StructureBlockInfo(BlockPos.ZERO, Blocks.JIGSAW.defaultBlockState(), null);
		var channel = new FluvialOverlay() {
			int reads;

			@Override public boolean owns(float x, float z) { return true; }
			@Override public void mark(Cell cell, float x, float z) {
				this.reads++;
				if (z == 6 || z == 7) cell.fluvialLandform = FluvialLandform.CHANNEL;
			}
			@Override public boolean compose(Cell cell, float x, float z) { throw new AssertionError(); }
		};
		var support = new VillageSupport(PoolAliasLookup.EMPTY, (x, z) -> x == 2 && z == 4 ? 67 : 70, channel);
		var choices = support.candidates(List.of(small, big).iterator());
		assertSame(small, choices.next());
		assertTrue(support.defer(first, Rotation.NONE, entrance));
		assertSame(big, choices.next());
		assertTrue(support.defer(wet, Rotation.NONE, entrance), "the channel falls between the nine probes");
		assertTrue(channel.reads > 0);
		assertSame(small, choices.next());
		assertFalse(support.defer(first, Rotation.NONE, entrance), "replay the first placement");
		assertFalse(choices.hasNext());

		choices = support.candidates(List.of(small, big, third).iterator());
		assertSame(small, choices.next());
		assertTrue(support.defer(first, Rotation.NONE, entrance));
		assertSame(big, choices.next());
		assertTrue(support.defer(wet, Rotation.NONE, entrance));
		assertSame(third, choices.next());
		channel.reads = 0;
		assertFalse(support.defer(dry, Rotation.CLOCKWISE_90, entrance), "keep trying until a dry placement fits");
		assertEquals(dry.getXSpan() * dry.getZSpan(), channel.reads);

		choices = support.candidates(List.of(big, third).iterator());
		assertSame(big, choices.next());
		assertTrue(support.defer(wet, Rotation.NONE, entrance), "a wet first choice also gets a dry alternative");
		assertSame(third, choices.next());
		assertFalse(support.defer(dry, Rotation.NONE, entrance));
	}

	private static void checkTemplates() {
		for (String name : List.of("houses/plains_cartographer_1", "houses/desert_tool_smith_1", "houses/snowy_tannery_1", "hill/red_house")) {
			var template = StructurePoolElement.single("example:" + name);
			assertTrue(VillageSupport.house(template.apply(Projection.RIGID)), name);
			assertFalse(VillageSupport.house(template.apply(Projection.TERRAIN_MATCHING)), name);
		}
		for (String name : List.of("plains_meeting_point_4", "bridge_house", "road", "street", "town_center", "farm", "animal_pen", "unknown")) {
			assertFalse(VillageSupport.house(StructurePoolElement.legacy("example:houses/" + name).apply(Projection.RIGID)), name);
		}
	}

	private record Plan(StructureLocateWorld world, RegistryAccess registry, Holder<StructureTemplatePool> root, BlockPos origin) {
		Structure.GenerationContext context() {
			return new Structure.GenerationContext(registry, world.generator, world.generator.getBiomeSource(), world.random,
				world.templates, StructureLocateWorld.SEED, new ChunkPos(origin), world.level, biome -> true);
		}

		Layout assemble(PoolAliasLookup aliases) {
			var context = context();
			var pieces = JigsawPlacement.addPieces(context, root, Optional.empty(), 1, origin, false, Optional.empty(), 80, aliases,
				DimensionPadding.ZERO, LiquidSettings.APPLY_WATERLOGGING).orElseThrow().getPiecesBuilder().build().pieces();
			assertEquals(2, pieces.size());
			return new Layout(piece((PoolElementStructurePiece) pieces.getFirst()), piece((PoolElementStructurePiece) pieces.getLast()),
				context.random().nextLong());
		}

		private static Piece piece(PoolElementStructurePiece piece) {
			assertEquals(1, piece.getJunctions().size());
			return new Piece(piece.getElement(), piece.getBoundingBox(), piece.getRotation(), piece.getPosition(),
				piece.getGroundLevelDelta(), piece.getJunctions().getFirst().toString());
		}
	}

	private record Piece(StructurePoolElement element, BoundingBox box, Rotation rotation, BlockPos position, int groundDelta, String junction) {}
	private record Layout(Piece start, Piece house, long nextDraw) {}
}
