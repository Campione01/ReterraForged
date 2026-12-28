package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.data.worldgen.SurfaceRuleData;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import terrablender.api.SurfaceRuleManager;
import terrablender.worldgen.surface.NamespacedSurfaceRuleSource;

import raccoonman.reterraforged.test.WovenGame;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.surface.DeepRock;

public class TerraBlenderRockTest {
	@Test
	void theDefaultNamespaceAndTheBaseAreBothProved(@TempDir Path folder) throws Exception {
		WovenGame.run(folder, TerraBlenderRockTest.class, List.of("terrablender"),
			"reterraforged-common.mixins.json", "terrablender.mixins.json");
	}

	public static void main(String[] args) throws Exception {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset().forNewWorld();
		preset.miscellaneous().erosionDecorator = false;
		preset.miscellaneous().strataDecorator = true;
		var world = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, 3, 2, false, null);
		try {
			var game = new SurfaceSectionsProbe();
			var pos = new ChunkPos(244, -244);
			var scalar = game.fill(new ProtoChunk(pos, UpgradeData.EMPTY, game.height(), game.biomes, null));
			var direct = game.fill(new ProtoChunk(pos, UpgradeData.EMPTY, game.height(), game.biomes, null));
			var terrain = RandomState.class.getDeclaredField("generatorContext");
			terrain.setAccessible(true);
			terrain.set(game.randomState, world);
			try (var inputs = new StrataInputs(world, game.randomState)) {
				var base = SurfaceRules.sequence(SurfaceRuleData.overworld(), inputs.rule);
				var source = assertInstanceOf(NamespacedSurfaceRuleSource.class,
					SurfaceRuleManager.getNamespacedRules(SurfaceRuleManager.RuleCategory.OVERWORLD, base));
				assertEquals(Set.of("minecraft"), source.sources().keySet());
				game.surface(scalar, new Binding(source, false));
				game.surface(direct, new Binding(source, true));
				SurfaceSectionsProbe.assertSameChunk(scalar, direct);
			} finally {
				terrain.set(game.randomState, null);
			}
		} finally {
			world.close();
		}
	}

	/** Hide both calls from the outer binder. Exercise the two bound shapes with one source and one cache. */
	private record Binding(NamespacedSurfaceRuleSource source, boolean direct) implements SurfaceRules.RuleSource {
		@Override
		public SurfaceRules.SurfaceRule apply(SurfaceRules.Context context) {
			var dispatch = this.source.apply(context);
			if (!this.direct) return dispatch;
			var proof = new DeepRock();
			assertNotSame(dispatch, proof.bind(this.source, context, dispatch));
			var minecraft = this.source.sources().get("minecraft");
			var flat = SurfaceRules.sequence(minecraft, this.source.base()).apply(context);
			var fast = proof.bind(this.source, context, flat);
			assertNotSame(flat, fast);
			var marker = SurfaceRules.state(Blocks.EMERALD_BLOCK.defaultBlockState());
			var unsafe = new NamespacedSurfaceRuleSource(this.source.base(), Map.of("minecraft", marker));
			var marked = SurfaceRules.sequence(marker, unsafe.base()).apply(context);
			assertSame(marked, proof.bind(unsafe, context, marked));
			return fast;
		}

		@Override public KeyDispatchDataCodec<? extends SurfaceRules.RuleSource> codec() { throw new UnsupportedOperationException(); }
	}
}
