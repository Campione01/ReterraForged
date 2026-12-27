package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.mojang.serialization.Lifecycle;

import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.data.worldgen.SurfaceRuleData;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.blending.Blender;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.surface.SurfaceSections;

/** The program of {@link SurfaceSectionsTest}: chunks of the game's terrain with its surface rules and the strata, written in both ways. */
public final class SurfaceSectionsProbe {
	static final int SEED = 42;
	private static final int PLACES = 8, CHUNKS_BETWEEN = 61;

	final Registry<Biome> biomes;
	private final List<Holder<Biome>> stripes;
	private final NoiseGeneratorSettings settings;
	private final NoiseBasedChunkGenerator generator;
	final RandomState randomState;
	private final Aquifer.FluidPicker fluids;

	public static void main(String[] args) throws Exception {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), SEED, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, null);
		try {
			new SurfaceSectionsProbe().run(context);
		} finally {
			context.close();
		}
	}

	SurfaceSectionsProbe() throws ReflectiveOperationException {
		var vanilla = VanillaRegistries.createLookup();
		var registry = new MappedRegistry<Biome>(Registries.BIOME, Lifecycle.stable());
		vanilla.lookupOrThrow(Registries.BIOME).listElements().forEach(biome -> registry.register(biome.key(), biome.value(), RegistrationInfo.BUILT_IN));
		this.biomes = registry.freeze();
		// Two of them write through the column before or after its blocks are dressed.
		this.stripes = List.of(this.biomes.getHolderOrThrow(Biomes.PLAINS), this.biomes.getHolderOrThrow(Biomes.ERODED_BADLANDS),
			this.biomes.getHolderOrThrow(Biomes.DEEP_FROZEN_OCEAN), this.biomes.getHolderOrThrow(Biomes.STONY_PEAKS));
		this.settings = vanilla.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD).value();
		this.generator = new NoiseBasedChunkGenerator(new FixedBiomeSource(this.stripes.getFirst()), Holder.direct(this.settings));
		this.randomState = RandomState.create(this.settings, vanilla.lookupOrThrow(Registries.NOISE), SEED);
		var fluidPicker = NoiseBasedChunkGenerator.class.getDeclaredMethod("createFluidPicker", NoiseGeneratorSettings.class);
		fluidPicker.setAccessible(true);
		this.fluids = (Aquifer.FluidPicker) fluidPicker.invoke(null, this.settings);
	}

	private void run(GeneratorContext context) throws Exception {
		Set<Block> ground = new HashSet<>();
		var terrain = RandomState.class.getDeclaredField("generatorContext");
		terrain.setAccessible(true);
		try (var inputs = new StrataInputs(context, this.randomState)) {
			var rules = SurfaceRules.sequence(SurfaceRuleData.overworld(), inputs.rule);
			for (int i = 0; i < PLACES; i++) {
				var pos = new ChunkPos(i * CHUNKS_BETWEEN, -i * CHUNKS_BETWEEN);
				terrain.set(this.randomState, null);
				ProtoChunk held = this.fill(new ProtoChunk(pos, UpgradeData.EMPTY, this.height(), this.biomes, null));
				ProtoChunk single = this.fill(new ProtoChunk(pos, UpgradeData.EMPTY, this.height(), this.biomes, null) { });
				ProtoChunk failing = this.fill(new ProtoChunk(pos, UpgradeData.EMPTY, this.height(), this.biomes, null));
				ProtoChunk foreignHeld = this.fill(new ProtoChunk(pos, UpgradeData.EMPTY, this.height(), this.biomes, null));
				ProtoChunk foreignSingle = this.fill(new ProtoChunk(pos, UpgradeData.EMPTY, this.height(), this.biomes, null) { });
				terrain.set(this.randomState, context);
				var inSections = new Watch(rules, Integer.MAX_VALUE);
				this.surface(held, inSections);
				var inBlocks = new Watch(rules, Integer.MAX_VALUE);
				this.surface(single, inBlocks);
				assertTrue(inSections.held > 0 && inSections.held == inSections.asked, pos + ": " + inSections.held + " of " + inSections.asked);
				assertEquals(0, inBlocks.held);
				assertEquals(inBlocks.asked, inSections.asked);
				assertSameChunk(single, held);
				assertFree(held);

				var failure = new Watch(rules, inSections.asked / 2);
				assertSame(failure.exception, assertThrows(IllegalStateException.class, () -> this.surface(failing, failure)));
				assertFree(failing);

				var foreignInSections = new ForeignWrite(rules, inSections.asked / 2);
				this.surface(foreignHeld, foreignInSections);
				var foreignInBlocks = new ForeignWrite(rules, inSections.asked / 2);
				this.surface(foreignSingle, foreignInBlocks);
				assertTrue(foreignInSections.heldBefore && !foreignInSections.heldAfter && foreignInSections.heldLater, pos + ": the column of a foreign write");
				assertTrue(foreignInBlocks.written != null && !foreignInBlocks.heldBefore);
				assertEquals(foreignInBlocks.written, foreignInSections.written);
				assertSame(Blocks.GLASS, foreignHeld.getBlockState(foreignInSections.written).getBlock());
				assertSameChunk(foreignSingle, foreignHeld);
				assertFree(foreignHeld);
				ground.addAll(inSections.ground);
				System.err.printf("[surface] %s: %d blocks dressed, top %d%n", pos, inSections.asked, held.getHeight(Heightmap.Types.WORLD_SURFACE_WG, 8, 8));
			}
		}
		assertTrue(ground.containsAll(Set.of(Blocks.GRASS_BLOCK, Blocks.DEEPSLATE, Blocks.GRANITE, Blocks.ANDESITE)), ground.toString());
	}

	LevelHeightAccessor height() {
		return LevelHeightAccessor.create(this.generator.getMinY(), this.generator.getGenDepth());
	}

	ProtoChunk fill(ProtoChunk chunk) {
		chunk.getOrCreateNoiseChunk(empty -> NoiseChunk.forChunk(empty, this.randomState, DensityFunctions.BeardifierMarker.INSTANCE, this.settings,
			this.fluids, Blender.empty()));
		this.generator.fillFromNoise(Blender.empty(), this.randomState, null, chunk).join();
		chunk.setPersistedStatus(ChunkStatus.NOISE);
		return chunk;
	}

	void surface(ProtoChunk chunk, SurfaceRules.RuleSource rules) {
		int bottom = chunk.getMinBuildHeight();
		// The step asks for the biome of a column before it dresses it. Other mods write into the chunk there.
		var manager = new BiomeManager((x, y, z) -> {
			if (SurfaceSections.ofColumn(chunk) == null) {
				for (int up = bottom; up < chunk.getMaxBuildHeight(); up += LevelChunkSection.SECTION_HEIGHT) {
					var pos = new BlockPos(chunk.getPos().getMinBlockX(), up, chunk.getPos().getMinBlockZ());
					chunk.setBlockState(pos, chunk.getBlockState(pos), false);
				}
			}
			return this.stripes.get(x & 3);
		}, SEED);
		this.surface(chunk, manager, rules);
	}

	void surface(ProtoChunk chunk, BiomeManager manager, SurfaceRules.RuleSource rules) {
		var noise = chunk.getOrCreateNoiseChunk(missing -> { throw new IllegalStateException("not filled"); });
		this.randomState.surfaceSystem().buildSurface(this.randomState, manager, this.biomes, this.settings.useLegacyRandomSource(),
			new WorldGenerationContext(this.generator, this.height()), chunk, noise, rules);
	}

	/** Also the order of the palettes and the counts, which other mods and the client read. */
	static void assertSameChunk(ProtoChunk expected, ProtoChunk actual) throws ReflectiveOperationException {
		for (int i = 0; i < expected.getSectionsCount(); i++) {
			String place = expected.getPos() + ", section " + i;
			assertArrayEquals(written(expected.getSection(i)), written(actual.getSection(i)), place);
			for (String count : List.of("nonEmptyBlockCount", "tickingBlockCount", "tickingFluidCount")) {
				var field = LevelChunkSection.class.getDeclaredField(count);
				field.setAccessible(true);
				assertEquals(field.getShort(expected.getSection(i)), field.getShort(actual.getSection(i)), place + ", " + count);
			}
		}
		assertEquals(expected.getHeightmaps().size(), actual.getHeightmaps().size());
		for (var heightmap : expected.getHeightmaps()) {
			assertArrayEquals(heightmap.getValue().getRawData(), actual.getOrCreateHeightmapUnprimed(heightmap.getKey()).getRawData(), heightmap.getKey().name());
		}
		assertArrayEquals(expected.getPostProcessing(), actual.getPostProcessing(), "water that has to flow");
	}

	private static byte[] written(LevelChunkSection section) {
		var buffer = new FriendlyByteBuf(Unpooled.buffer());
		section.write(buffer);
		return ByteBufUtil.getBytes(buffer);
	}

	/** A section that is still held refuses the second lock. */
	private static void assertFree(ProtoChunk chunk) {
		for (LevelChunkSection section : chunk.getSections()) {
			section.acquire();
			section.release();
		}
		assertNull(((SurfaceSections.Slot) chunk).reterraforged$surfaceSections());
	}

	/** The rules, and what the step does while they are asked. */
	private static final class Watch implements SurfaceRules.RuleSource {
		private final SurfaceRules.RuleSource rules;
		private final int failAt;
		private final IllegalStateException exception = new IllegalStateException("surface rules failed");
		private final Set<Block> ground = new HashSet<>();
		private int asked, held;

		private Watch(SurfaceRules.RuleSource rules, int failAt) {
			this.rules = rules;
			this.failAt = failAt;
		}

		@Override
		public SurfaceRules.SurfaceRule apply(SurfaceRules.Context context) {
			var rule = this.rules.apply(context);
			return (x, y, z) -> {
				if (++this.asked == this.failAt) throw this.exception;
				if (SurfaceSections.ofColumn(context.chunk) != null) this.held++;
				var state = rule.tryApply(x, y, z);
				if (state != null) this.ground.add(state.getBlock());
				return state;
			};
		}

		@Override
		public KeyDispatchDataCodec<? extends SurfaceRules.RuleSource> codec() {
			throw new UnsupportedOperationException("no data");
		}
	}

	/** The rules of a mod that writes one block through the chunk while a column is dressed, into a section that this column has written into. */
	private static final class ForeignWrite implements SurfaceRules.RuleSource {
		private final SurfaceRules.RuleSource rules;
		private final int earliest;
		private int asked;
		private BlockPos dressed, written;
		private boolean heldBefore, heldAfter, heldLater;

		private ForeignWrite(SurfaceRules.RuleSource rules, int earliest) {
			this.rules = rules;
			this.earliest = earliest;
		}

		@Override
		public SurfaceRules.SurfaceRule apply(SurfaceRules.Context context) {
			var rule = this.rules.apply(context);
			return (x, y, z) -> {
				var pos = new BlockPos(x, y, z);
				boolean held = SurfaceSections.ofColumn(context.chunk) != null;
				if (this.written != null) {
					this.heldLater |= held;
				} else if (++this.asked > this.earliest && this.dressed != null && SectionPos.of(this.dressed).equals(SectionPos.of(pos))
						&& this.dressed.getX() == x && this.dressed.getZ() == z) {
					this.written = this.dressed;
					this.heldBefore = held;
					context.chunk.setBlockState(this.written, Blocks.GLASS.defaultBlockState(), false);
					this.heldAfter = SurfaceSections.ofColumn(context.chunk) != null;
				}
				var state = rule.tryApply(x, y, z);
				this.dressed = state == null ? null : pos;
				return state;
			};
		}

		@Override
		public KeyDispatchDataCodec<? extends SurfaceRules.RuleSource> codec() {
			throw new UnsupportedOperationException("no data");
		}
	}
}
