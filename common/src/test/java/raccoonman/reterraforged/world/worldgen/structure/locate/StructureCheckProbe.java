package raccoonman.reterraforged.world.worldgen.structure.locate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import net.minecraft.core.HolderSet;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureCheck;
import net.minecraft.world.level.levelgen.structure.StructureCheckResult;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadType;
import raccoonman.reterraforged.test.othermod.OtherMod;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/**
 * A program of {@link StructureLocateCommandTest}: what the game asks about a place before it loads a chunk for a structure there. Without
 * Realistic Hydrology the answer needs no tile; with it, and for the start itself, the tile is made as ever.
 */
public final class StructureCheckProbe {
	/** Every place is in a tile of its own. */
	private static final int PLACES_PER_AXIS = 9, CHUNKS_APART = 1 << TestContexts.TILE_SIZE;

	private final RandomSpreadStructurePlacement everyChunk = new RandomSpreadStructurePlacement(1, 0, RandomSpreadType.LINEAR, 0);
	private final StructureLocateWorld world;

	private StructureCheckProbe(StructureLocateWorld world) {
		this.world = world;
	}

	public static void main(String[] args) throws Exception {
		try (var world = new StructureLocateWorld(Path.of("world"))) {
			world.bindRandomState();
			var program = new StructureCheckProbe(world);
			program.usesTheTileWithHydrology();
			var context = world.context;
			context.generator = GeneratorContext.makeCached(context.preset, context.noiseLookup, (int) StructureLocateWorld.SEED,
				TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, null).generator;
			for (boolean otherMod : new boolean[] {false, true}) {
				OtherMod.answersChecks = otherMod;
				program.needsNoTileWithoutHydrology();
			}
			program.leavesTheProbeWhenTheCheckFails();
		}
	}

	private void usesTheTileWithHydrology() {
		this.world.use();
		ChunkPos place = new ChunkPos(3750, 3844);
		this.check(this.structure(BuiltinStructures.VILLAGE_PLAINS), List.of(place));
		assertNotNull(this.world.context.cache.provideAtChunkIfPresent(place.x, place.z));
	}

	private void needsNoTileWithoutHydrology() {
		var village = this.world.structure(BuiltinStructures.VILLAGE_PLAINS);
		this.world.use(new StructureSet(village, this.everyChunk));
		var tiles = this.world.context.cache;
		int before = tiles.changes();
		this.check(this.structure(BuiltinStructures.SHIPWRECK), around(new ChunkPos(110, 446)));
		this.check(this.structure(BuiltinStructures.BURIED_TREASURE), around(new ChunkPos(110, 446)));
		ChunkPos place = this.check(village.value(), around(new ChunkPos(3750, 3844))).getFirst();
		assertEquals(before, tiles.changes(), "no place needs a tile");

		assertNull(tiles.provideAtChunkIfPresent(place.x, place.z));
		var chunk = this.world.level.getChunkSource().getChunk(place.x, place.z, ChunkStatus.STRUCTURE_STARTS, true);
		assertTrue(chunk.getAllStarts().containsKey(village.value()));
		assertNotNull(tiles.provideAtChunkIfPresent(place.x, place.z), "the start itself is made from the tile");
	}

	private void leavesTheProbeWhenTheCheckFails() {
		this.world.use();
		ChunkPos place = new ChunkPos(3750, 3844);
		var broken = new Structure(new Structure.StructureSettings.Builder(HolderSet.direct()).build()) {
			@Override
			protected Optional<GenerationStub> findGenerationPoint(GenerationContext context) {
				throw new IllegalStateException("This structure cannot be checked");
			}

			@Override
			public StructureType<?> type() {
				return StructureType.JIGSAW;
			}
		};
		assertThrows(IllegalStateException.class, () -> this.check(broken, List.of(place)));
		this.world.generator.getBaseHeight(place.getMinBlockX(), place.getMinBlockZ(), Heightmap.Types.WORLD_SURFACE_WG, this.world.level, this.world.random);
		assertNotNull(this.world.context.cache.provideAtChunkIfPresent(place.x, place.z), "any other query needs the tile again");
	}

	private Structure structure(ResourceKey<Structure> name) {
		return this.world.structure(name).value();
	}

	private static List<ChunkPos> around(ChunkPos centre) {
		var places = new ArrayList<ChunkPos>();
		for (int i = 0; i < PLACES_PER_AXIS * PLACES_PER_AXIS; i++) {
			places.add(new ChunkPos(centre.x + (i % PLACES_PER_AXIS - PLACES_PER_AXIS / 2) * CHUNKS_APART,
				centre.z + (i / PLACES_PER_AXIS - PLACES_PER_AXIS / 2) * CHUNKS_APART));
		}
		return places;
	}

	/** Asks as a search of the game does, and returns the places for which it would load the chunk. */
	private List<ChunkPos> check(Structure structure, List<ChunkPos> places) {
		var check = new StructureCheck(this.world.level.getChunkSource().chunkScanner(), this.world.registries, this.world.templates, Level.OVERWORLD,
			this.world.generator, this.world.random, this.world.level, this.world.generator.getBiomeSource(), StructureLocateWorld.SEED,
			DataFixers.getDataFixer());
		return places.stream().filter(place -> check.checkStart(place, structure, this.everyChunk, false) == StructureCheckResult.CHUNK_LOAD_NEEDED).toList();
	}
}
