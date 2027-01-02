package raccoonman.reterraforged.world.worldgen;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.Vec3i;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.Climate;

/** The planner can miss a building, but must never keep a prediction on the strength of an unfiltered read. */
public final class RoadPrediction {
	private record Answer(BiomeResolver source, Climate.Sampler sampler, Holder<Biome> biome) {}

	private final Map<BlockPos, Answer> answers = new HashMap<>();
	private boolean replay;

	private RoadPrediction() {}

	public static <T> List<T> run(Supplier<List<T>> host, Function<T, Vec3i> position) {
		if (HydrologySearch.active() || HydrologySearch.road() != null) return host.get();
		var prediction = new RoadPrediction();
		try (var scope = HydrologySearch.predicting(prediction)) {
			List<T> first = host.get();
			if (prediction.answers.isEmpty() || first.isEmpty() || prediction.confirm(first, position)) return first;
			prediction.replay = true;
			return host.get();
		}
	}

	public static Holder<Biome> biome(BiomeResolver source, int x, int y, int z, Climate.Sampler sampler, Supplier<Holder<Biome>> ordinary) {
		RoadPrediction prediction = HydrologySearch.prediction();
		if (prediction == null) return certifiedOrOrdinary(ordinary);
		var quart = new BlockPos(x, y, z);
		if (prediction.replay) {
			var exact = prediction.answers.get(quart);
			return exact != null && exact.source == source && exact.sampler == sampler ? exact.biome : certifiedOrOrdinary(ordinary);
		}
		// The pack can first list places using a placeholder. Always let its actual read replace that pass.
		Holder<Biome> found = HydrologySearch.roadCost(ordinary);
		prediction.answers.put(quart, new Answer(source, sampler, found));
		return found;
	}

	private static Holder<Biome> certifiedOrOrdinary(Supplier<Holder<Biome>> read) {
		try (var scope = HydrologySearch.roadBiome()) {
			return read.get();
		}
	}

	private <T> boolean confirm(List<T> accepted, Function<T, Vec3i> position) {
		var chunks = new HashSet<Long>();
		for (T result : accepted) {
			Vec3i pos = position.apply(result);
			if (pos == null) {
				this.answers.clear();
				return false;
			}
			chunks.add(ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4));
		}
		// One candidate chunk may have several places and heights. Check all, even after a mismatch.
		var checked = new HashSet<Long>();
		boolean same = true;
		var it = this.answers.entrySet().iterator();
		while (it.hasNext()) {
			var entry = it.next();
			BlockPos q = entry.getKey();
			long key = ChunkPos.asLong(QuartPos.toSection(q.getX()), QuartPos.toSection(q.getZ()));
			if (!chunks.contains(key)) {
				it.remove();
				continue;
			}
			var read = entry.getValue();
			var actual = certifiedOrOrdinary(() -> read.source.getNoiseBiome(q.getX(), q.getY(), q.getZ(), read.sampler));
			checked.add(key);
			if (actual != read.biome) {
				same = false;
				entry.setValue(new Answer(read.source, read.sampler, actual));
			}
		}
		// A position we cannot match requires an ordinary host pass, including previously rejected points.
		return same && checked.equals(chunks);
	}
}
