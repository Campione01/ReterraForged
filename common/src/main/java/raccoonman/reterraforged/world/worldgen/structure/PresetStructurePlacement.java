package raccoonman.reterraforged.world.worldgen.structure;

import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Function;
import java.util.function.IntBinaryOperator;
import java.util.function.IntSupplier;

import com.mojang.datafixers.util.Either;
import net.minecraft.core.BlockPos;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.Structure.GenerationContext;
import net.minecraft.world.level.levelgen.structure.Structure.GenerationStub;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePiecesBuilder;
import net.minecraft.world.level.levelgen.structure.pools.DimensionPadding;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;

public final class PresetStructurePlacement {
	private static final int COVER = 10;
	private static final int BURY_RADIUS = 6;
	private static final int TRAIL_ATTEMPTS = 16;

	private PresetStructurePlacement() {}

	static GeneratorContext active(RandomState state) {
		return (Object) state instanceof RTFRandomState rtf ? rtf.generatorContext() : null;
	}

	public static Optional<GenerationStub> place(Structure structure, GenerationContext context, BlockPos origin,
			int radius, DimensionPadding padding, IntSupplier sampleY, Function<BlockPos, Optional<GenerationStub>> generate) {
		GeneratorContext generator = active(context.randomState());
		if (generator == null) return generate.apply(origin);
		var key = context.registryAccess().registry(Registries.STRUCTURE).flatMap(r -> r.getResourceKey(structure)).orElse(null);
		if (BuiltinStructures.TRAIL_RUINS.equals(key)) {
			Cell cell = new Cell();
			IntBinaryOperator surface = (x, z) -> {
				generator.lookup.applyCell(cell.reset(), x, z, false, false);
				return FluvialLandform.holdsWater(cell.fluvialLandform) ? Integer.MIN_VALUE : generator.levels.scale(cell.height);
			};
			return retryTrail(origin, context.random(), sampleY, pos -> checked(context, generate.apply(pos),
				pieces -> supported(pieces, surface)));
		}
		if (!BuiltinStructures.TRIAL_CHAMBERS.equals(key) && !BuiltinStructures.ANCIENT_CITY.equals(key)) {
			return generate.apply(origin);
		}
		int bottom = context.heightAccessor().getMinBuildHeight() + padding.bottom() + 8;
		int top = context.heightAccessor().getMaxBuildHeight() - padding.top();
		IntBinaryOperator floor = floor(context);
		int x = origin.getX(), z = origin.getZ();
		Range range = sample(new BoundingBox(x - radius, 0, z - radius, x + radius, 0, z + radius), 6, floor);
		OptionalInt target = undergroundTarget(origin.getY(), bottom, top, range);
		if (target.isEmpty()) return Optional.empty();
		BlockPos pos = origin.atY(target.getAsInt());
		if (!validBiome(context, pos)) return Optional.empty();
		return checked(context, generate.apply(pos), pieces -> fits(pieces.getBoundingBox(), bottom, top, floor));
	}

	private static Optional<GenerationStub> checked(GenerationContext context, Optional<GenerationStub> candidate,
			java.util.function.Predicate<StructurePiecesBuilder> accept) {
		if (candidate.isEmpty() || !validBiome(context, candidate.get().position())) return Optional.empty();
		// Materialize once: regenerating the pieces advances the structure RNG and can change the tested footprint.
		StructurePiecesBuilder pieces = candidate.get().getPiecesBuilder();
		if (pieces.isEmpty() || !accept.test(pieces)) return Optional.empty();
		return Optional.of(new GenerationStub(candidate.get().position(), Either.right(pieces)));
	}

	private static boolean validBiome(GenerationContext context, BlockPos pos) {
		return context.validBiome().test(context.chunkGenerator().getBiomeSource().getNoiseBiome(
			QuartPos.fromBlock(pos.getX()), QuartPos.fromBlock(pos.getY()), QuartPos.fromBlock(pos.getZ()), context.randomState().sampler()));
	}

	static Optional<GenerationStub> retryTrail(BlockPos origin, RandomSource random, IntSupplier sampleY,
			Function<BlockPos, Optional<GenerationStub>> attempt) {
		for (int i = 0; i < TRAIL_ATTEMPTS; i++) {
			BlockPos pos = origin;
			if (i != 0) {
				int x = origin.getX() + random.nextIntBetweenInclusive(-32, 32);
				int z = origin.getZ() + random.nextIntBetweenInclusive(-32, 32);
				pos = new BlockPos(x, sampleY.getAsInt(), z);
			}
			var result = attempt.apply(pos);
			if (result.isPresent()) return result;
		}
		return Optional.empty();
	}

	private static boolean supported(StructurePiecesBuilder pieces, IntBinaryOperator surface) {
		for (var piece : pieces.build().pieces()) {
			if (piece instanceof PoolElementStructurePiece pool && pool.getElement().getProjection() == StructureTemplatePool.Projection.RIGID
					&& !supported(pool.getBoundingBox(), pool.getGroundLevelDelta(), surface)) return false;
		}
		return true;
	}

	static boolean supported(BoundingBox box, int groundDelta, IntBinaryOperator surface) {
		int plane = box.minY() + groundDelta;
		// Sample every block, as in PR 221. A stride of two can skip a one-block REALISTIC channel.
		for (int x = box.minX() - BURY_RADIUS + 1; x < box.maxX() + BURY_RADIUS; x++) {
			int dx = Math.max(0, Math.max(box.minX() - x, x - box.maxX()));
			for (int z = box.minZ() - BURY_RADIUS + 1; z < box.maxZ() + BURY_RADIUS; z++) {
				int dz = Math.max(0, Math.max(box.minZ() - z, z - box.maxZ()));
				if (dx * dx + dz * dz < BURY_RADIUS * BURY_RADIUS && surface.applyAsInt(x, z) < plane) return false;
			}
		}
		return true;
	}

	static OptionalInt undergroundTarget(int sampled, int bottom, int top, Range range) {
		int highest = Math.min(top - 1, range.high - COVER);
		if (bottom > highest) return OptionalInt.empty();
		int target = Math.min(sampled, range.low - COVER);
		return OptionalInt.of(target < bottom || target > highest ? (bottom + highest) / 2 : target);
	}

	static boolean fits(BoundingBox box, int bottom, int top, IntBinaryOperator floor) {
		return box.minY() > bottom && box.maxY() < top && box.maxY() < sample(box, 6, floor).low - COVER;
	}

	static IntBinaryOperator floor(GenerationContext context) {
		return (x, z) -> context.chunkGenerator().getFirstOccupiedHeight(x, z, Heightmap.Types.OCEAN_FLOOR_WG,
			context.heightAccessor(), context.randomState());
	}

	record Range(int low, int high) {}

	static Range sample(BoundingBox box, int steps, IntBinaryOperator floor) {
		int low = Integer.MAX_VALUE, high = Integer.MIN_VALUE;
		for (int i = 0; i <= steps; i++) {
			int x = box.minX() + Math.round((box.maxX() - box.minX()) * i / (float) steps);
			for (int j = 0; j <= steps; j++) {
				int z = box.minZ() + Math.round((box.maxZ() - box.minZ()) * j / (float) steps);
				int y = floor.applyAsInt(x, z);
				low = Math.min(low, y);
				high = Math.max(high, y);
			}
		}
		return new Range(low, high);
	}
}
