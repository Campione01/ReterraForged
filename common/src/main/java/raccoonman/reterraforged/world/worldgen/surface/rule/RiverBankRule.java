package raccoonman.reterraforged.world.worldgen.surface.rule;

import com.mojang.serialization.MapCodec;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.SurfaceRules;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.rivermap.RiverBankProtection;

/**
 * Protects the surface band of ordinary river and lake banks from the later strata rule.
 * REALISTIC hydrology owns its surface through the fluvial overlay and is deliberately left alone.
 */
public final class RiverBankRule implements SurfaceRules.RuleSource {
	public static final MapCodec<RiverBankRule> CODEC = MapCodec.unit(new RiverBankRule());

	private RiverBankRule() {
	}

	public static RiverBankRule create() {
		return new RiverBankRule();
	}

	@Override
	public SurfaceRules.SurfaceRule apply(SurfaceRules.Context context) {
		if (!((Object) context.randomState instanceof RTFRandomState randomState)) {
			return (x, y, z) -> null;
		}
		GeneratorContext generatorContext = randomState.generatorContext();
		if (generatorContext == null || generatorContext.fluvialOverlay() != null) {
			return (x, y, z) -> null;
		}
		return new Source(context, generatorContext);
	}

	@Override
	public KeyDispatchDataCodec<RiverBankRule> codec() {
		return new KeyDispatchDataCodec<>(CODEC);
	}

	private static final class Source implements SurfaceRules.SurfaceRule {
		private final SurfaceRules.Context surfaceContext;
		private final GeneratorContext generatorContext;
		private final Cell cell = new Cell();
		private long lastUpdateXZ = Long.MIN_VALUE;
		private boolean bank;
		private int surfaceY;

		private Source(SurfaceRules.Context surfaceContext, GeneratorContext generatorContext) {
			this.surfaceContext = surfaceContext;
			this.generatorContext = generatorContext;
		}

		@Override
		public BlockState tryApply(int x, int y, int z) {
			if (this.lastUpdateXZ != this.surfaceContext.lastUpdateXZ) {
				this.lastUpdateXZ = this.surfaceContext.lastUpdateXZ;
				int localX = this.surfaceContext.blockX & 15;
				int localZ = this.surfaceContext.blockZ & 15;
				this.surfaceY = this.surfaceContext.chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, localX, localZ);
				this.generatorContext.lookup.applyCell(this.cell.reset(), x, z, false, false);
				this.bank = RiverBankProtection.isBank(this.cell);
			}
			return RiverBankProtection.bankSurfaceMaterial(this.bank, y, this.surfaceY);
		}
	}
}
