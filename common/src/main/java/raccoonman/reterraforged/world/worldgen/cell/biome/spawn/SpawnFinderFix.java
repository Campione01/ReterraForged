package raccoonman.reterraforged.world.worldgen.cell.biome.spawn;

import java.util.List;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.QuartPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.biome.Climate.ParameterPoint;
import net.minecraft.world.level.biome.Climate.Sampler;
import net.minecraft.world.level.biome.Climate.TargetPoint;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.world.worldgen.biome.RTFClimateSampler;

@Deprecated(forRemoval = true)
public class SpawnFinderFix {
	public Result result;

	public SpawnFinderFix(List<ParameterPoint> list, Sampler sampler) {
		if ((Object) sampler instanceof RTFClimateSampler rtfClimateSampler) {
			RTFClimateSampler.SpawnLand land = takeSpawnLand(rtfClimateSampler);
			this.search(rtfClimateSampler.getSpawnSearchCenter(), rtfClimateSampler.getSpawnPenaltyOrigin(), (i, j) -> climateFitness(list, sampler, i, j), land);
			this.settle(land);
		}
	}

	/** The sampler's spawn land, released from it: the initial spawn is settled once, and nothing it resolved stays with the server. */
	@Nullable
	static RTFClimateSampler.SpawnLand takeSpawnLand(RTFClimateSampler sampler) {
		RTFClimateSampler.SpawnLand land = sampler.getSpawnLand();
		if (land != null) {
			sampler.setSpawnLand(null);
		}
		return land;
	}

	SpawnFinderFix(BlockPos center, BlockPos penaltyOrigin, ClimateFitness climate) {
		this(center, penaltyOrigin, climate, null);
	}

	SpawnFinderFix(BlockPos center, BlockPos penaltyOrigin, ClimateFitness climate, @Nullable RTFClimateSampler.SpawnLand land) {
		this.search(center, penaltyOrigin, climate, land);
		this.settle(land);
	}

	private void search(BlockPos center, BlockPos penaltyOrigin, ClimateFitness climate, @Nullable RTFClimateSampler.SpawnLand land) {
		if (land == null) {
			this.search(center, penaltyOrigin, climate);
		} else {
			land.search(() -> this.search(center, penaltyOrigin, climate));
		}
	}

	// The climate search knows nothing of height: a REALISTIC world moves its result onto the land its landscape was computed for.
	private void settle(@Nullable RTFClimateSampler.SpawnLand land) {
		if (land == null) {
			return;
		}
		BlockPos settled = land.settle(this.result.location());
		if (!settled.equals(this.result.location())) {
			this.result = new Result(settled, this.result.fitness());
		}
	}

	/**
	 * Where the search measures its distance penalty from. The first release measures it from the world origin wherever the search
	 * is centred, which moves the spawn up to 2,560 blocks from a far centre towards the origin; worlds made that way keep it. A
	 * selected spawn and a REALISTIC world measure from the search centre: the player starts where the spawn was put, on the island
	 * the landscape was computed for.
	 */
	public static BlockPos penaltyOrigin(Preset preset, BlockPos searchCenter) {
		boolean fromCenter = preset.world().properties.spawnType == SpawnType.USER_SELECTED || preset.rivers().hydrologyMode == HydrologyMode.REALISTIC;
		return fromCenter ? searchCenter : BlockPos.ZERO;
	}

	/** A REALISTIC world without a selected spawn: its spawn is moved onto the landmass the landscape was computed for. */
	public static boolean settlesOnLandscape(Preset preset) {
		return preset.rivers().hydrologyMode == HydrologyMode.REALISTIC && preset.world().properties.spawnType != SpawnType.USER_SELECTED;
	}

	private void search(BlockPos center, BlockPos penaltyOrigin, ClimateFitness climate) {
		this.result = SpawnFinderFix.getSpawnPositionAndFitness(climate, penaltyOrigin, center.getX(), center.getZ());
		this.radialSearch(climate, penaltyOrigin, 2048.0f, 512.0f);
		this.radialSearch(climate, penaltyOrigin, 512.0f, 32.0f);
	}

	private void radialSearch(ClimateFitness climate, BlockPos penaltyOrigin, float f, float g) {
		float h = 0.0f;
		float i = g;
		BlockPos blockPos = this.result.location();
		while (i <= f) {
			int j = blockPos.getX() + (int) (Math.sin(h) * (double) i);
			Result result = SpawnFinderFix.getSpawnPositionAndFitness(climate, penaltyOrigin, j,
					blockPos.getZ() + (int) (Math.cos(h) * (double) i));
			if (result.fitness() < this.result.fitness()) {
				this.result = result;
			}
			if (!((double) (h += g / i) > Math.PI * 2))
				continue;
			h = 0.0f;
			i += g;
		}
	}

	private static Result getSpawnPositionAndFitness(ClimateFitness climate, BlockPos penaltyOrigin, int i, int j) {
		double d = Mth.square(2500.0);
		long l = (long) ((double) Mth.square(10000.0f)
				* Math.pow((double) (Mth.square((long) i - penaltyOrigin.getX()) + Mth.square((long) j - penaltyOrigin.getZ())) / d, 2.0));
		return new Result(new BlockPos(i, 0, j), l + climate.at(i, j));
	}

	static long climateFitness(List<ParameterPoint> list, Sampler sampler, int i, int j) {
		TargetPoint targetPoint = sampler.sample(QuartPos.fromBlock(i), 0, QuartPos.fromBlock(j));
		TargetPoint targetPoint2 = new TargetPoint(targetPoint.temperature(), targetPoint.humidity(),
				targetPoint.continentalness(), targetPoint.erosion(), 0L, targetPoint.weirdness());
		long m = Long.MAX_VALUE;
		for (ParameterPoint parameterPoint : list) {
			m = Math.min(m, parameterPoint.fitness(targetPoint2));
		}
		return m;
	}

	@FunctionalInterface
	interface ClimateFitness {
		long at(int x, int z);
	}

	public record Result(BlockPos location, long fitness) {
	}
}
