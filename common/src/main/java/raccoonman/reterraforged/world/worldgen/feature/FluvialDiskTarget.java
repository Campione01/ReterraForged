package raccoonman.reterraforged.world.worldgen.feature;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.features.MiscOverworldFeatures;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.levelgen.blockpredicates.BlockPredicate;
import net.minecraft.world.level.levelgen.blockpredicates.BlockPredicateType;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.configurations.DiskConfiguration;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;

/** Both disk features visit a column's blocks together. One placement owns this predicate and its last column. */
public final class FluvialDiskTarget implements BlockPredicate {
	private final GeneratorContext context;
	private final FluvialOverlay overlay;
	private final BlockPredicate target;
	private Cell cell;
	private int lastX, lastZ;
	private boolean sampled, allowed;

	private FluvialDiskTarget(GeneratorContext context, FluvialOverlay overlay, BlockPredicate target) {
		this.context = context;
		this.overlay = overlay;
		this.target = target;
	}

	/** A placement-only configuration for the game's sediment disks, or null to let the configured feature run unchanged. */
	@Nullable
	public static DiskConfiguration vanilla(GeneratorContext context, WorldGenLevel level, ConfiguredFeature<?, ?> feature) {
		var registry = level.registryAccess().registryOrThrow(Registries.CONFIGURED_FEATURE);
		var key = registry.getResourceKey(feature).orElse(null);
		if (key != MiscOverworldFeatures.DISK_CLAY && key != MiscOverworldFeatures.DISK_SAND && key != MiscOverworldFeatures.DISK_GRAVEL) {
			return null;
		}
		if (registry.get(key) != feature || !(feature.config() instanceof DiskConfiguration disk)) return null;
		var target = filter(context, disk.target());
		return target == disk.target() ? null : new DiskConfiguration(disk.stateProvider(), target, disk.radius(), disk.halfHeight());
	}

	static BlockPredicate rtf(WorldGenLevel level, BlockPredicate target) {
		if ((level instanceof WorldGenRegion || level instanceof ServerLevel)
				&& (Object) level.getLevel().getChunkSource().randomState() instanceof RTFRandomState state) {
			return filter(state.generatorContext(), target);
		}
		return target;
	}

	private static BlockPredicate filter(@Nullable GeneratorContext context, BlockPredicate target) {
		FluvialOverlay overlay = context == null ? null : context.fluvialOverlay();
		return overlay == null ? target : new FluvialDiskTarget(context, overlay, target);
	}

	@Override
	public boolean test(WorldGenLevel level, BlockPos pos) {
		if (!this.target.test(level, pos)) return false;
		int x = pos.getX(), z = pos.getZ();
		if (!this.sampled || this.lastX != x || this.lastZ != z) {
			this.allowed = this.allowsColumn(x, z);
			this.lastX = x;
			this.lastZ = z;
			this.sampled = true;
		}
		return this.allowed;
	}

	private boolean allowsColumn(int x, int z) {
		if (!this.overlay.riverSurface(x, z)) return true;
		if (this.cell == null) this.cell = new Cell();
		this.context.lookup.applyCell(this.cell.reset(), x, z, false, false);
		return !FluvialLandform.holdsWater(this.cell.fluvialLandform) && !this.overlay.nearMouth(x, z);
	}

	@Override
	public BlockPredicateType<?> type() {
		return this.target.type();
	}
}
