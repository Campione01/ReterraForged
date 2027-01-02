package raccoonman.reterraforged.mixin;

import java.util.Optional;
import java.util.function.Predicate;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup.RegistryLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.Structure.GenerationContext;
import net.minecraft.world.level.levelgen.structure.Structure.GenerationStub;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.structure.FluvialStructureFootprint;
import raccoonman.reterraforged.world.worldgen.structure.PresetStructurePlacement;
import raccoonman.reterraforged.world.worldgen.structure.StructureProbe;
import raccoonman.reterraforged.world.worldgen.structure.locate.StructureLocate;
import raccoonman.reterraforged.world.worldgen.structure.rule.StructureRule;
import raccoonman.reterraforged.world.worldgen.surface.VolcanoCaldera;

@Mixin(Structure.class)
public class MixinStructure {

	@ModifyVariable(method = "findValidGenerationPoint", at = @At("HEAD"), argsOnly = true)
	private GenerationContext reterraforged$allowBuriedTreasureOnRtfShores(GenerationContext generation) {
		if (!reterraforged$isBuriedTreasure((Structure) (Object) this)
				|| !((Object) generation.randomState() instanceof RTFRandomState state)) {
			return generation;
		}
		GeneratorContext context = state.generatorContext();
		if (context == null) return generation;

		// Retain the same biome predicate, generation point, and structure rules for both prediction and actual starts.
		return new GenerationContext(generation.registryAccess(), generation.chunkGenerator(), generation.biomeSource(),
			generation.randomState(), generation.structureTemplateManager(), generation.random(), generation.seed(),
			generation.chunkPos(), generation.heightAccessor(),
			reterraforged$treasureBiomes(context, generation.randomState(), generation.chunkPos(), generation.validBiome()));
	}

	@Unique
	private static boolean reterraforged$isBuriedTreasure(Structure structure) {
		return structure.type() == StructureType.BURIED_TREASURE;
	}

	@Unique
	private static Predicate<Holder<Biome>> reterraforged$treasureBiomes(GeneratorContext context, RandomState randomState, ChunkPos chunk,
			Predicate<Holder<Biome>> validBiome) {
		if (HydrologySearch.readsLand() || StructureProbe.bypass(randomState, 1, chunk.getMinBlockX(), chunk.getMinBlockZ())) {
			Cell land = new Cell();
			context.lookup.applyCell(land, chunk.getMiddleBlockX(), chunk.getMiddleBlockZ(), false);
			return biome -> validBiome.test(biome) || reterraforged$isTreasureShore(context, land);
		}
		// Both prediction and generation enter here before onTopOfChunkCenter. Keep the published tile
		// through the later biome check even if its cache entry expires or the last feature drops it.
		Tile tile = context.cache.provideAtChunk(chunk.x, chunk.z);
		return biome -> validBiome.test(biome) || reterraforged$isTreasureShore(context,
			tile.lookup(chunk.getMiddleBlockX(), chunk.getMiddleBlockZ()));
	}

	@Unique
	private static boolean reterraforged$isTreasureShore(GeneratorContext context, Cell cell) {
		if (cell.height < context.levels.water(-8) || cell.height > context.levels.water(8)) return false;
		return cell.terrain.isCoast() || cell.terrain == TerrainType.ISLAND_BEACH || cell.terrain.isShallowOcean();
	}

	@Inject(method = "findValidGenerationPoint", at = @At("RETURN"), cancellable = true)
	private void reterraforged$structureRules(GenerationContext generation, CallbackInfoReturnable<Optional<GenerationStub>> callback) {
		if (StructureLocate.asksForColumn(generation.chunkGenerator()) || callback.getReturnValue().isEmpty()
				|| !((Object) generation.randomState() instanceof RTFRandomState random)) return;
		GeneratorContext context = random.generatorContext();
		if (context == null || !PresetStructurePlacement.usesStructureRules(context.preset, (Structure) (Object) this)) return;

		RegistryLookup<StructureRule> rules = generation.registryAccess().lookupOrThrow(RTFRegistries.STRUCTURE_RULE);
		var position = callback.getReturnValue().get().position();
		if (rules.listElements().anyMatch(rule -> !rule.value().test(generation.randomState(), position))) {
			callback.setReturnValue(Optional.empty());
		}
	}

	@ModifyVariable(method = "generate", at = @At("HEAD"), argsOnly = true, require = 0)
	private Predicate<Holder<Biome>> reterraforged$trackCover(Predicate<Holder<Biome>> validBiome, RegistryAccess registry,
			ChunkGenerator generator, BiomeSource biomes, RandomState randomState) {
		if ((Object) randomState instanceof RTFRandomState rtf) {
			GeneratorContext context = rtf.generatorContext();
			if (context != null && context.fluvialOverlay() != null
					&& PresetStructurePlacement.checksCover(context.preset, registry, (Structure) (Object) this)) {
				return new PresetStructurePlacement.CoverCheck(validBiome);
			}
		}
		return validBiome;
	}

	// The start already contains its final pieces, and ChunkGenerator has yet to register it.
	@Inject(method = "generate", at = @At("RETURN"), cancellable = true)
	private void reterraforged$clearFluvialFootprint(RegistryAccess registry, ChunkGenerator generator, BiomeSource biomes,
			RandomState randomState, StructureTemplateManager templates, long seed, ChunkPos chunk, int references,
			LevelHeightAccessor height, Predicate<Holder<Biome>> validBiome, CallbackInfoReturnable<StructureStart> callback) {
		if ((Object) randomState instanceof RTFRandomState rtf) {
			GeneratorContext context = rtf.generatorContext();
			var start = callback.getReturnValue();
			// Even a covered underground room can break a magma chamber. Cover exempts water only.
			if (context != null && start.isValid() && (VolcanoCaldera.intersects(context.generator.getHeightmap(), height, start)
					|| !PresetStructurePlacement.covered(validBiome) &&
						FluvialStructureFootprint.overlaps(start, context.fluvialOverlay(), context.preset.glaciersEnabled(),
							context.generator.getHeightmap()::applyTerrain))) {
				callback.setReturnValue(StructureStart.INVALID_START);
			}
		}
	}
}
