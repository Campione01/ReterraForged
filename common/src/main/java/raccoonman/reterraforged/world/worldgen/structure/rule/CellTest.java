package raccoonman.reterraforged.world.worldgen.structure.rule;

import java.util.List;
import java.util.Set;

import com.mojang.serialization.MapCodec;
import org.jetbrains.annotations.Nullable;

import com.google.common.collect.ImmutableSet;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.levelgen.RandomState;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Terrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.fakewater.FakeWaterBiomeTarget;

record CellTest(float cutoff, Set<Terrain> terrainTypeBlacklist) implements StructureRule {
	public static final MapCodec<CellTest> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		Codec.FLOAT.fieldOf("cutoff").forGetter(CellTest::cutoff),
		Codec.STRING.xmap(TerrainType::get, Terrain::getName).listOf().fieldOf("terrain_type_blacklist").forGetter((set) -> set.terrainTypeBlacklist().stream().toList())
	).apply(instance, CellTest::new));

	public CellTest(float cutoff, List<Terrain> terrainTypeBlacklist) {
		this(cutoff, ImmutableSet.copyOf(terrainTypeBlacklist));
	}
	
	@Override
	public boolean test(RandomState randomState, BlockPos pos) {
		if((Object) randomState instanceof RTFRandomState rtfRandomState) {
			@Nullable
			GeneratorContext generatorContext = rtfRandomState.generatorContext();
			if(generatorContext != null) {
				return this.test(generatorContext, pos.getX(), pos.getZ());
			}
			return true;
		} else {
			throw new IllegalStateException();
		}
	}

	// The legacy checks everywhere; on a node a fluvial overlay owns, also a clearance from its channels and lakes. The cells come
	// through the lookup without loading tiles, as structure starts are tested before their chunks are generated.
	boolean test(GeneratorContext generatorContext, int x, int z) {
		WorldLookup worldLookup = generatorContext.lookup;
		Cell cell = new Cell();
		worldLookup.applyCell(cell.reset(), x, z, false);
		if(cell.fakeWaterBiome != FakeWaterBiomeTarget.NONE) {
			return false;
		}
		if(cell.riverMask < this.cutoff) {//FIXME this breaks ancient city generation || this.terrainTypeBlacklist.contains(cell.terrain)) {
			return false;
		}
		// The land without rivers has no channel to keep clear of.
		if (HydrologySearch.readsLand()) {
			return true;
		}
		@Nullable
		FluvialOverlay overlay = generatorContext.fluvialOverlay();
		return overlay == null || !overlay.owns(x, z) || FluvialStructureClearance.isClear(worldLookup, cell, x, z);
	}

	@Override
	public MapCodec<CellTest> codec() {
		return CODEC;
	}
}
