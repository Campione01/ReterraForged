package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.surface.StrataBiomeExclusions.quart;
import static raccoonman.reterraforged.world.worldgen.surface.fluvial.SurfaceSectionsProbe.SEED;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.data.worldgen.SurfaceRuleData;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeManager.NoiseBiomeSource;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterList;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.surface.CornerBiomes;
import raccoonman.reterraforged.world.worldgen.surface.StrataBiomeExclusions;

/** The manager reaching the game's surface rules, with the three sets of mixins of {@link CornerBiomesTest}. */
public final class CornerBiomesProbe {
	private static final long ZOOM = BiomeManager.obfuscateSeed(SEED);
	private final SurfaceSectionsProbe game;
	private final GeneratorContext context;
	private final Field terrain;
	private final Holder<Biome> plains;
	private final Holder<Biome> desert;

	public static void main(String[] args) throws Exception {
		run(CornerBiomesProbe.class);
	}

	public static final class Changed {
		public static void main(String[] args) throws Exception {
			run(Changed.class);
		}
	}

	public static final class Cached {
		public static void main(String[] args) throws Exception {
			run(Cached.class);
		}
	}

	private static void run(Class<?> program) throws Exception {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), SEED, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, null);
		try {
			var probe = new CornerBiomesProbe(context);
			if (program == CornerBiomesProbe.class) probe.compare();
			else probe.untouched(program == Changed.class);
		} finally {
			context.close();
		}
	}

	private CornerBiomesProbe(GeneratorContext context) throws ReflectiveOperationException {
		this.game = new SurfaceSectionsProbe();
		this.context = context;
		this.terrain = RandomState.class.getDeclaredField("generatorContext");
		this.terrain.setAccessible(true);
		this.plains = this.game.biomes.getHolderOrThrow(Biomes.PLAINS);
		this.desert = this.game.biomes.getHolderOrThrow(Biomes.DESERT);
	}

	private ProtoChunk fill(ChunkPos pos) throws IllegalAccessException {
		this.terrain.set(this.game.randomState, null);
		var chunk = this.game.fill(new ProtoChunk(pos, UpgradeData.EMPTY, this.game.height(), this.game.biomes, null));
		this.terrain.set(this.game.randomState, this.context);
		return chunk;
	}

	private void untouched(boolean changed) throws Exception {
		var manager = new BiomeManager((x, y, z) -> x == 1000 ? this.desert : this.plains, ZOOM);
		var rule = SurfaceRules.ifTrue(SurfaceRules.isBiome(Biomes.DESERT), SurfaceRules.state(Blocks.GLASS.defaultBlockState()));
		for (int i = 0; i < 2; i++) {
			var chunk = this.fill(new ChunkPos(i, 0));
			var pos = new BlockPos(chunk.getPos().getMinBlockX(), 100, 0);
			chunk.setBlockState(pos, Blocks.STONE.defaultBlockState(), false);
			assertSame(manager, this.surface(chunk, manager, rule));
			assertSame(changed ? Blocks.GLASS : Blocks.STONE, chunk.getBlockState(pos).getBlock());
		}
	}

	private void compare() throws Exception {
		try (var inputs = new StrataInputs(this.context, this.game.randomState)) {
			var rules = SurfaceRules.sequence(SurfaceRuleData.overworld(), inputs.rule);
			var uniform = this.compare(new ChunkPos(0, 0), (x, y, z) -> this.plains, true, rules);
			assertEquals(0, uniform.calls);

			var table = new MultiNoiseBiomeSourceParameterList(MultiNoiseBiomeSourceParameterList.Preset.OVERWORLD, this.game.biomes.asLookup());
			var overworld = MultiNoiseBiomeSource.createFromPreset(Holder.direct(table));
			var sampler = this.game.randomState.sampler();
			// Like the biome palettes, give both passes the same stored answer for each quart.
			var palette = new HashMap<BlockPos, Holder<Biome>>();
			NoiseBiomeSource climate = (x, y, z) -> palette.computeIfAbsent(new BlockPos(x, y, z), p -> overworld.getNoiseBiome(x, y, z, sampler));
			int borders = 0, caves = 0, calls = 0, kept = 0, all = 0;
			for (int i = 1; i <= 512 && (borders < 3 || caves < 3); i++) {
				var pos = new ChunkPos(61 * i, -61 * i);
				int x = pos.x * 4, z = pos.z * 4;
				var below = climate.getNoiseBiome(x, -8, z);
				if (caves < 3 && (below.is(Biomes.LUSH_CAVES) || below.is(Biomes.DRIPSTONE_CAVES) || below.is(Biomes.DEEP_DARK))) {
					caves++;
				} else if (borders < 3 && climate.getNoiseBiome(x, 16, z) != climate.getNoiseBiome(x + 3, 16, z + 3)) {
					borders++;
				} else {
					continue;
				}
				var result = this.compare(pos, climate, false, rules);
				calls += result.calls;
				kept += result.kept;
				all += result.all;
			}
			assertEquals(3, borders);
			assertEquals(3, caves);
			int inside = calls - (all - kept);
			assertTrue(inside > 0 && inside < kept);
			System.err.printf(Locale.ROOT, "[corners] real getBiome, overworld: %d/%d (%.2f%%) in kept heights, %d/%d (%.2f%%) at all heights%n",
				inside, kept, 100.0 * inside / kept, calls, all, 100.0 * calls / all);

			var different = List.of(this.plains, this.desert, this.game.biomes.getHolderOrThrow(Biomes.FOREST), this.game.biomes.getHolderOrThrow(Biomes.TAIGA),
				this.game.biomes.getHolderOrThrow(Biomes.BEACH), this.game.biomes.getHolderOrThrow(Biomes.SWAMP),
				this.game.biomes.getHolderOrThrow(Biomes.SAVANNA), this.game.biomes.getHolderOrThrow(Biomes.SNOWY_PLAINS));
			var mixed = this.compare(new ChunkPos(-2, 3), (x, y, z) -> different.get((x & 1) * 4 + (y & 1) * 2 + (z & 1)), false, rules);
			assertEquals(mixed.all, mixed.calls);
		}
	}

	private record Counts(int calls, int kept, int all) {}

	private Counts compare(ChunkPos pos, NoiseBiomeSource source, boolean uniform, SurfaceRules.RuleSource rules) throws Exception {
		var before = this.fill(pos);
		var after = this.fill(pos);
		if (uniform) {
			// Include every height in the zero-call case. The other chunks exercise the upper cutoff.
			var high = new BlockPos(pos.getMinBlockX(), before.getMaxBuildHeight() - 1, pos.getMinBlockZ());
			before.setBlockState(high, Blocks.STONE.defaultBlockState(), false);
			after.setBlockState(high, Blocks.STONE.defaultBlockState(), false);
		}
		int top = after.getHighestSectionPosition() + 16;
		// A subclass with the game's own methods takes the unwrapped path under exactly the same terrain and rules.
		var original = new BiomeManager(source, ZOOM) {};
		assertSame(original, this.surface(before, original, rules));
		var counted = new CountedSource(source);
		var manager = new BiomeManager(counted, ZOOM);
		var actual = assertInstanceOf(CornerBiomes.class, this.surface(after, manager, rules));
		var sourceField = BiomeManager.class.getDeclaredField("noiseBiomeSource");
		var seedField = BiomeManager.class.getDeclaredField("biomeZoomSeed");
		sourceField.setAccessible(true);
		seedField.setAccessible(true);
		assertSame(sourceField.get(manager), sourceField.get(actual));
		assertEquals(seedField.getLong(manager), seedField.getLong(actual));
		assertTrue(StrataBiomeExclusions.hasVanillaBounds(actual));
		SurfaceSectionsProbe.assertSameChunk(before, after);

		// Once every corner is present, each remaining source read is exactly one call to the game's getBiome.
		int bottom = after.getMinBuildHeight(), end = after.getMaxBuildHeight();
		for (int x = quart(pos.getMinBlockX()); x <= quart(pos.getMaxBlockX()) + 1; x++) {
			for (int z = quart(pos.getMinBlockZ()); z <= quart(pos.getMaxBlockZ()) + 1; z++) {
				for (int y = quart(bottom); y <= quart(top - 1) + 1; y++) {
					assertSame(original.getNoiseBiomeAtQuart(x, y, z), actual.getNoiseBiomeAtQuart(x, y, z));
				}
			}
		}
		if (uniform) {
			int reads = counted.reads;
			StrataBiomeExclusions.forChunk(actual, after);
			assertEquals(reads, counted.reads, "strata asked twice");
		}
		var block = new BlockPos.MutableBlockPos();
		int calls = 0, rim = 0;
		for (int dx = -8; dx < 24; dx++) {
			for (int dz = -8; dz < 24; dz++) {
				boolean outside = dx < 0 || dx >= 16 || dz < 0 || dz >= 16;
				int start = counted.reads;
				for (int y = bottom; y < end; y++) {
					block.set(pos.getMinBlockX() + dx, y, pos.getMinBlockZ() + dz);
					int prior = counted.reads;
					assertSame(original.getBiome(block), actual.getBiome(block), block::toString);
					if (outside || y >= top) assertEquals(prior + 1, counted.reads, block::toString);
				}
				if (outside) rim += counted.reads - start;
				else calls += counted.reads - start;
			}
		}
		var result = new Counts(calls, 256 * (top - bottom), 256 * (end - bottom));
		System.err.printf("[corners] %s: %d/%d real, %d kept, %d rim%n", pos, calls, result.all, result.kept, rim);
		return result;
	}

	private BiomeManager surface(ProtoChunk chunk, BiomeManager manager, SurfaceRules.RuleSource rules) throws ReflectiveOperationException {
		var seen = new Watch(rules);
		this.game.surface(chunk, manager, seen);
		var field = SurfaceRules.Context.class.getDeclaredField("reterraforged$strataManager");
		field.setAccessible(true);
		return (BiomeManager) field.get(seen.context);
	}

	private static final class Watch implements SurfaceRules.RuleSource {
		private final SurfaceRules.RuleSource rules;
		private SurfaceRules.Context context;

		private Watch(SurfaceRules.RuleSource rules) {
			this.rules = rules;
		}

		@Override
		public SurfaceRules.SurfaceRule apply(SurfaceRules.Context context) {
			this.context = context;
			return this.rules.apply(context);
		}

		@Override
		public KeyDispatchDataCodec<? extends SurfaceRules.RuleSource> codec() {
			throw new UnsupportedOperationException("no data");
		}
	}

	private static final class CountedSource implements NoiseBiomeSource {
		private final NoiseBiomeSource source;
		private int reads;

		private CountedSource(NoiseBiomeSource source) {
			this.source = source;
		}

		@Override
		public Holder<Biome> getNoiseBiome(int x, int y, int z) {
			this.reads++;
			return this.source.getNoiseBiome(x, y, z);
		}
	}
}
