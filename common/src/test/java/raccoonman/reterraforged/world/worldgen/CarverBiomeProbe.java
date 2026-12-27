package raccoonman.reterraforged.world.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;
import java.util.function.IntSupplier;

import org.jetbrains.annotations.Nullable;

import com.mojang.serialization.Lifecycle;

import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import sun.misc.Unsafe;

/** The program of {@link CarverBiomeTest}. */
public final class CarverBiomeProbe {
	private static final int SEED = 42;

	private final Registry<Biome> biomes;
	private final BiomeGenerationSettings before, after;
	private final TestLevel level = allocate(TestLevel.class);
	private int asked;

	public static void main(String[] args) throws Exception {
		TestContexts.bootstrapMinecraft();
		new CarverBiomeProbe().run();
	}

	private CarverBiomeProbe() throws ReflectiveOperationException {
		var vanilla = VanillaRegistries.createLookup();
		var registry = new MappedRegistry<Biome>(Registries.BIOME, Lifecycle.stable());
		vanilla.lookupOrThrow(Registries.BIOME).listElements().forEach(biome -> registry.register(biome.key(), biome.value(), RegistrationInfo.BUILT_IN));
		this.biomes = registry.freeze();
		this.before = this.biomes.getOrThrow(Biomes.PLAINS).getGenerationSettings();
		this.after = this.biomes.getOrThrow(Biomes.DEEP_OCEAN).getGenerationSettings();
		this.level.registries = new RegistryAccess.ImmutableRegistryAccess(List.of(this.biomes));
		this.level.source = allocate(TestChunks.class);
		this.level.source.random = RandomState.create(NoiseGeneratorSettings.dummy(), vanilla.lookupOrThrow(Registries.NOISE), SEED);
	}

	private void run() throws Exception {
		assertEquals(1, this.with(new NoWater(), this::asked), "with hydrology");
		assertEquals(1, this.with(new NoWater(), this::askedWhenFull), "a chunk that no carver had asked before it was full");
		assertEquals(2, this.with(null, this::asked), "without hydrology a later answer may differ");
		assertEquals(2, this.asked(), "without RTF terrain");
	}

	private int with(@Nullable FluvialOverlay overlay, IntSupplier question) throws ReflectiveOperationException {
		var preset = TestContexts.preset();
		var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), SEED, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, overlay);
		var terrain = RandomState.class.getDeclaredField("generatorContext");
		terrain.setAccessible(true);
		try {
			terrain.set(this.level.source.random, context);
			return question.getAsInt();
		} finally {
			terrain.set(this.level.source.random, null);
			context.close();
		}
	}

	private int askedWhenFull() {
		this.asked = 0;
		var full = new ImposterProtoChunk(this.full(this.proto()), false);
		assertSame(this.after, this.ask(full, this.after));
		assertSame(this.after, this.ask(full, this.before));
		return this.asked;
	}

	/** How often the biome is looked up for a chunk that is asked twice before it is full and twice after. */
	private int asked() {
		this.asked = 0;
		ProtoChunk proto = this.proto();
		assertSame(this.before, this.ask(proto, this.before));
		assertSame(this.before, this.ask(proto, this.after));
		assertEquals(1, this.asked);
		var full = new ImposterProtoChunk(this.full(proto), false);
		var answer = this.ask(full, this.after);
		assertSame(this.asked == 1 ? this.before : this.after, answer);
		assertSame(answer, this.ask(full, this.before));
		return this.asked;
	}

	private ProtoChunk proto() {
		return new ProtoChunk(new ChunkPos(3, -5), UpgradeData.EMPTY, this.level, this.biomes, null);
	}

	private LevelChunk full(ProtoChunk proto) {
		return new LevelChunk(this.level, proto, null);
	}

	@SuppressWarnings("deprecation")
	private BiomeGenerationSettings ask(ChunkAccess chunk, BiomeGenerationSettings answer) {
		return chunk.carverBiome(() -> {
			this.asked++;
			return answer;
		});
	}

	private static <T> T allocate(Class<T> type) throws ReflectiveOperationException {
		var unsafe = Unsafe.class.getDeclaredField("theUnsafe");
		unsafe.setAccessible(true);
		return type.cast(((Unsafe) unsafe.get(null)).allocateInstance(type));
	}

	private static final class NoWater implements FluvialOverlay {
		@Override public boolean owns(float x, float z) { return false; }
		@Override public void mark(Cell cell, float x, float z) { }
		@Override public boolean compose(Cell cell, float x, float z) { return false; }
	}

	private static final class TestChunks extends ServerChunkCache {
		RandomState random;

		private TestChunks() { super(null, null, null, null, null, null, 0, 0, false, null, null, null); }
		@Override public RandomState randomState() { return this.random; }
	}

	private static final class TestLevel extends ServerLevel {
		RegistryAccess registries;
		TestChunks source;

		private TestLevel() { super(null, null, null, null, null, null, null, false, 0L, null, false, null); }
		@Override public int getMinBuildHeight() { return -64; }
		@Override public int getHeight() { return 384; }
		@Override public RegistryAccess registryAccess() { return this.registries; }
		@Override public ServerChunkCache getChunkSource() { return this.source; }
	}
}
