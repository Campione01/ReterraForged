package raccoonman.reterraforged.world.worldgen.structure;

import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Function;
import java.util.function.IntBinaryOperator;
import java.util.function.IntSupplier;
import java.util.function.Predicate;

import org.jetbrains.annotations.Nullable;

import com.mojang.datafixers.util.Either;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.Structure.GenerationContext;
import net.minecraft.world.level.levelgen.structure.Structure.GenerationStub;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePiecesBuilder;
import net.minecraft.world.level.levelgen.structure.pools.DimensionPadding;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import raccoonman.reterraforged.compat.hooks.OptionalHooks;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.structure.locate.StructureLocate;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;

public final class PresetStructurePlacement {
	private static final int COVER = 10;
	private static final int BURY_RADIUS = 6;
	public static final int TRAIL_RADIUS = 32;
	private static final int TRAIL_ATTEMPTS = 16;

	private PresetStructurePlacement() {}

	public static boolean usesStructureRules(Preset preset, Structure structure) {
		if (preset.rulesVersion() < WorldRules.STRUCTURE_PLACES) return true;
		if (structure.step() != GenerationStep.Decoration.SURFACE_STRUCTURES) return false;
		var type = structure.type();
		return type != StructureType.SWAMP_HUT && type != StructureType.STRONGHOLD && type != StructureType.OCEAN_MONUMENT
			&& type != StructureType.OCEAN_RUIN && type != StructureType.SHIPWRECK;
	}

	static @Nullable GeneratorContext active(RandomState state) {
		var context = (Object) state instanceof RTFRandomState rtf ? rtf.generatorContext() : null;
		return context != null && context.preset.rulesVersion() >= WorldRules.STRUCTURE_PLACES ? context : null;
	}

	private static @Nullable ResourceKey<Structure> key(RegistryAccess registry, Structure structure) {
		return registry.registry(Registries.STRUCTURE).flatMap(entries -> entries.getResourceKey(structure)).orElse(null);
	}

	private static boolean underground(@Nullable ResourceKey<Structure> key) {
		return BuiltinStructures.ANCIENT_CITY.equals(key) || BuiltinStructures.TRIAL_CHAMBERS.equals(key);
	}

	public static boolean checksCover(Preset preset, RegistryAccess registry, Structure structure) {
		return preset.rulesVersion() >= WorldRules.STRUCTURE_PLACES && structure instanceof JigsawStructure
			&& underground(key(registry, structure));
	}

	/** The biome predicate goes through the generation context and back to the footprint check of this one start. */
	public static final class CoverCheck implements Predicate<Holder<Biome>> {
		private final Predicate<Holder<Biome>> biomes;
		private boolean passed;

		public CoverCheck(Predicate<Holder<Biome>> biomes) {
			this.biomes = biomes;
		}

		@Override
		public boolean test(Holder<Biome> biome) {
			return this.biomes.test(biome);
		}
	}

	public static boolean covered(Predicate<Holder<Biome>> biomes) {
		if (!(biomes instanceof CoverCheck check)) return false;
		if (!check.passed) OptionalHooks.missingJigsawCover();
		return check.passed;
	}

	public static Optional<GenerationStub> place(Structure structure, GenerationContext context, BlockPos origin,
			DimensionPadding padding, IntSupplier sampleY, Function<BlockPos, Optional<GenerationStub>> generate) {
		if (StructureLocate.asksForColumn(context.chunkGenerator())) return generate.apply(origin);
		GeneratorContext generator = active(context.randomState());
		if (generator == null) return generate.apply(origin);
		var key = key(context.registryAccess(), structure);
		if (BuiltinStructures.TRAIL_RUINS.equals(key)) {
			if (StructureProbe.searching()) return generate.apply(origin);
			var ground = new Ground(generator);
			return retryTrail(origin, context.random(), sampleY, pos -> checked(context, generate.apply(pos),
				pieces -> supported(pieces, ground::drySurface)));
		}
		if (!underground(key)) return generate.apply(origin);

		int bottom = context.heightAccessor().getMinBuildHeight() + padding.bottom() + 8;
		int top = context.heightAccessor().getMaxBuildHeight() - padding.top();
		int bed = context.chunkGenerator().getFirstOccupiedHeight(origin.getX(), origin.getZ(), Heightmap.Types.OCEAN_FLOOR_WG,
			context.heightAccessor(), context.randomState());
		OptionalInt target = undergroundTarget(origin.getY(), bottom, top, bed);
		if (target.isEmpty()) return Optional.empty();
		var candidate = generate.apply(origin.atY(target.getAsInt()));
		if (StructureProbe.searching()) return candidate;
		return checked(context, candidate, pieces -> {
			var floor = new Ground(generator);
			for (var piece : pieces.build().pieces()) {
				if (!fits(piece.getBoundingBox(), bottom, top, floor)) return false;
			}
			if (context.validBiome() instanceof CoverCheck check) check.passed = true;
			return true;
		});
	}

	static Optional<GenerationStub> retryTrail(BlockPos origin, RandomSource random, IntSupplier sampleY,
			Function<BlockPos, Optional<GenerationStub>> attempt) {
		for (int i = 0; i < TRAIL_ATTEMPTS; i++) {
			BlockPos pos = origin;
			if (i != 0) {
				int x = origin.getX() + random.nextIntBetweenInclusive(-TRAIL_RADIUS, TRAIL_RADIUS);
				int z = origin.getZ() + random.nextIntBetweenInclusive(-TRAIL_RADIUS, TRAIL_RADIUS);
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
		// A single channel column can cut through the support plane.
		for (int x = box.minX() - BURY_RADIUS + 1; x < box.maxX() + BURY_RADIUS; x++) {
			int dx = Math.max(0, Math.max(box.minX() - x, x - box.maxX()));
			for (int z = box.minZ() - BURY_RADIUS + 1; z < box.maxZ() + BURY_RADIUS; z++) {
				int dz = Math.max(0, Math.max(box.minZ() - z, z - box.maxZ()));
				if (dx * dx + dz * dz < BURY_RADIUS * BURY_RADIUS && surface.applyAsInt(x, z) < plane) return false;
			}
		}
		return true;
	}

	static OptionalInt undergroundTarget(int sampled, int bottom, int top, int bed) {
		int highest = Math.min(top - 1, bed - COVER);
		if (bottom > highest) return OptionalInt.empty();
		return OptionalInt.of(sampled < bottom || sampled > highest ? (bottom + highest) / 2 : sampled);
	}

	static boolean fits(BoundingBox box, int bottom, int top, IntBinaryOperator floor) {
		if (box.minY() < bottom || box.maxY() >= top) return false;
		for (int z = box.minZ(); z <= box.maxZ(); z++) {
			for (int x = box.minX(); x <= box.maxX(); x++) {
				if (floor.applyAsInt(x, z) - box.maxY() < COVER) return false;
			}
		}
		return true;
	}

	private static Optional<GenerationStub> checked(GenerationContext context, Optional<GenerationStub> candidate,
			Predicate<StructurePiecesBuilder> accept) {
		if (candidate.isEmpty()) return Optional.empty();
		BlockPos pos = candidate.get().position();
		if (!context.validBiome().test(context.chunkGenerator().getBiomeSource().getNoiseBiome(
				QuartPos.fromBlock(pos.getX()), QuartPos.fromBlock(pos.getY()), QuartPos.fromBlock(pos.getZ()),
				context.randomState().sampler()))) return Optional.empty();
		// Reassembling the pieces would advance the random stream and change the footprint we checked.
		StructurePiecesBuilder pieces = candidate.get().getPiecesBuilder();
		if (pieces.isEmpty() || !accept.test(pieces)) return Optional.empty();
		return Optional.of(new GenerationStub(pos, Either.right(pieces)));
	}

	/** One footprint can cross tile boundaries. Read each column from its own filtered tile, never the border of another. */
	static final class Ground implements IntBinaryOperator {
		private final GeneratorContext context;
		private final Cell cell = new Cell();
		private Tile tile;

		Ground(GeneratorContext context) {
			this.context = context;
		}

		int drySurface(int x, int z) {
			int floor = this.applyAsInt(x, z);
			return FluvialLandform.holdsWater(this.cell.fluvialLandform) ? Integer.MIN_VALUE : floor;
		}

		@Override
		public int applyAsInt(int x, int z) {
			var cache = this.context.cache;
			if (this.tile == null || this.tile.getX() != cache.chunkToTile(x >> 4) || this.tile.getZ() != cache.chunkToTile(z >> 4)) {
				this.tile = cache.provideAtChunk(x >> 4, z >> 4);
			}
			this.tile.read(x, z, this.cell);
			return WaterSurfaceResolver.floorY(this.cell, this.context.levels);
		}
	}
}
