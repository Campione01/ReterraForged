package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.tags.RTFBlockTags;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.surface.RockBeds;
import raccoonman.reterraforged.world.worldgen.surface.rule.StrataRule;

/** The program of {@link StrataRuleTest}: one chunk of the game's terrain that asks the strata rule alone, in a world of each kind of rules. */
public final class StrataRuleProbe {
	private static final int SEED = 42;
	/** Dry land: below the sea there is no soil, as it hangs from the water's surface. */
	private static final ChunkPos PLACE = new ChunkPos(244, -244);
	/** More than the soil is thick anywhere in the chunk. */
	private static final int WATER_BLOCKS = 60;

	public static void main(String[] args) throws Exception {
		TestContexts.bootstrapMinecraft();
		var older = new World(WorldRules.SURFACE_SETTINGS);
		var beds = new World(WorldRules.ROCK_BEDS);
		assertEquals(older.answers.keySet(), beds.answers.keySet());
		int rock = 0, soil = 0;
		for (var place : beds.answers.entrySet()) {
			BlockState before = older.answers.get(place.getKey());
			if (older.isRock.contains(before)) {
				assertEquals(RockBeds.stoneAt(beds.context, place.getKey()), place.getValue(), place.getKey().toString());
				rock++;
			} else {
				assertEquals(before, place.getValue(), place.getKey().toString());
				soil++;
			}
		}
		assertTrue(rock > 10_000 && soil > 256, rock + " of rock, " + soil + " of soil");
		// What a far-view mod does that puts the water of a column on top of the ground it reads.
		for (World world : new World[] {older, beds}) {
			assertTrue(world.isRock.containsAll(world.answersUnderWater.values()), "soil hangs from the ground below the water");
			assertEquals(1, world.questions.size(), "places that ask for the height: " + world.questions);
		}
	}

	private static final class World {
		final GeneratorContext context;
		final Map<BlockPos, BlockState> answers, answersUnderWater;
		final Set<BlockState> isRock = new HashSet<>();
		final Set<String> questions = new HashSet<>();

		World(int rules) throws Exception {
			var preset = TestContexts.withRules(TestContexts.preset(), rules);
			// The game's terrain here is not the preset's, which the erosion would ask.
			preset.miscellaneous().erosionDecorator = false;
			this.context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), SEED, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, null);
			// The game keeps the layers of a world in its random state.
			var game = new SurfaceSectionsProbe();
			try (var inputs = new StrataInputs(this.context, game.randomState)) {
				this.answers = this.ask(game, inputs.rule, new ProtoChunk(PLACE, UpgradeData.EMPTY, game.height(), game.biomes, null));
				this.answersUnderWater = this.ask(game, inputs.rule, new WaterChunk(game.height(), game.biomes, this.questions));
				for (var state : this.answers.values()) if (state.is(RTFBlockTags.ROCK)) this.isRock.add(state);
			} finally {
				this.context.close();
			}
		}

		private Map<BlockPos, BlockState> ask(SurfaceSectionsProbe game, StrataRule rule, ProtoChunk chunk) throws ReflectiveOperationException {
			var terrain = RandomState.class.getDeclaredField("generatorContext");
			terrain.setAccessible(true);
			terrain.set(game.randomState, null);
			game.fill(chunk);
			terrain.set(game.randomState, this.context);
			var asked = new HashMap<BlockPos, BlockState>();
			game.surface(chunk, new SurfaceRules.RuleSource() {
				@Override
				public SurfaceRules.SurfaceRule apply(SurfaceRules.Context surface) {
					var source = rule.apply(surface);
					return (x, y, z) -> {
						var state = source.tryApply(x, y, z);
						asked.put(new BlockPos(x, y, z), state);
						return state;
					};
				}

				@Override
				public KeyDispatchDataCodec<? extends SurfaceRules.RuleSource> codec() {
					throw new UnsupportedOperationException("no data");
				}
			});
			return asked;
		}
	}

	/** Answers the strata rule with a higher ground, where the hook of a far-view mod stands: in {@code StrataRule$Source.initBuffer} only. */
	private static final class WaterChunk extends ProtoChunk {
		private final Set<String> questions;

		WaterChunk(LevelHeightAccessor height, Registry<Biome> biomes, Set<String> questions) {
			super(PLACE, UpgradeData.EMPTY, height, biomes, null);
			this.questions = questions;
		}

		@Override
		public int getHeight(Heightmap.Types type, int x, int z) {
			int height = super.getHeight(type, x, z);
			var asker = StackWalker.getInstance().walk(frames -> frames.skip(1).findFirst()).orElseThrow();
			if (!asker.getClassName().startsWith(StrataRule.class.getName())) return height;
			this.questions.add(asker.getClassName() + "." + asker.getMethodName() + " at " + asker.getByteCodeIndex());
			boolean hooked = asker.getClassName().equals(StrataRule.class.getName() + "$Source") && asker.getMethodName().equals("initBuffer");
			return hooked ? height + WATER_BLOCKS : height;
		}
	}
}
