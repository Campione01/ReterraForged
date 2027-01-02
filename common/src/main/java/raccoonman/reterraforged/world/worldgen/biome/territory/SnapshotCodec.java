package raccoonman.reterraforged.world.worldgen.biome.territory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.LongStream;
import java.util.stream.Stream;

import org.jetbrains.annotations.Nullable;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.ResourceLocationException;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeSettings;
import raccoonman.reterraforged.world.worldgen.biome.territory.SurfaceBiomes.Snapshot;

/**
 * Writes a {@link Snapshot} small: the thousands of rows of a table share some hundred names and ranges, so each of those stands in a list
 * once, and everything else counts them from 0. The rows follow each other in one list of numbers.
 */
final class SnapshotCodec {
	private static final Codec<List<Long>> NUMBERS = Codec.LONG.listOf();
	private static final long NONE = -1;
	private static final Codec<Snapshot.Caves> RULE_OF_THE_CAVES = RecordCodecBuilder.create(instance -> instance.group(
		Codec.intRange(1, Integer.MAX_VALUE).fieldOf("squareBlocks").forGetter(Snapshot.Caves::squareBlocks),
		Codec.intRange(1, Integer.MAX_VALUE).fieldOf("layerBlocks").forGetter(Snapshot.Caves::layerBlocks),
		Codec.intRange(0, Snapshot.PER_MILLE).fieldOf("coveragePerMille").forGetter(Snapshot.Caves::coveragePerMille),
		Codec.intRange(0, Snapshot.PER_MILLE).fieldOf("climateInfluencePerMille").forGetter(Snapshot.Caves::climateInfluencePerMille),
		Codec.BOOL.fieldOf("layered").forGetter(Snapshot.Caves::layered),
		Codec.intRange(0, Integer.MAX_VALUE).optionalFieldOf("worldDepth", -1).forGetter(Snapshot.Caves::worldDepth)
	).apply(instance, Snapshot.Caves::new));

	static final Codec<Snapshot> CODEC = RecordCodecBuilder.<Packed>create(instance -> instance.group(
		Codec.STRING.listOf().fieldOf("names").forGetter(Packed::names),
		NUMBERS.fieldOf("ranges").forGetter(Packed::ranges),
		NUMBERS.fieldOf("land").forGetter(Packed::land),
		NUMBERS.fieldOf("volcanic").forGetter(Packed::volcanic),
		NUMBERS.fieldOf("game").forGetter(Packed::game),
		NUMBERS.fieldOf("otherSurface").forGetter(Packed::otherSurface),
		NUMBERS.fieldOf("kept").forGetter(Packed::kept),
		NUMBERS.fieldOf("caves").forGetter(Packed::caves),
		BiomeSettings.CODEC.fieldOf("settings").forGetter(Packed::settings),
		Codec.intRange(1, Integer.MAX_VALUE).fieldOf("terrainHeightBlocks").forGetter(Packed::terrainHeightBlocks),
		Codec.INT.fieldOf("seaLevel").forGetter(Packed::seaLevel),
		Codec.intRange(0, Snapshot.PER_MILLE).fieldOf("mountainUsagePerMille").forGetter(Packed::mountainUsagePerMille),
		Codec.intRange(0, Snapshot.PER_MILLE).fieldOf("volcanoUsagePerMille").forGetter(Packed::volcanoUsagePerMille),
		RULE_OF_THE_CAVES.optionalFieldOf("ruleOfTheCaves").forGetter(Packed::ruleOfTheCaves)
	).apply(instance, Packed::new)).comapFlatMap(Packed::unpack, Packed::pack);

	private SnapshotCodec() {
	}

	private record Packed(List<String> names, List<Long> ranges, List<Long> land, List<Long> volcanic, List<Long> game, List<Long> otherSurface, List<Long> kept,
			List<Long> caves, BiomeSettings settings, int terrainHeightBlocks, int seaLevel, int mountainUsagePerMille, int volcanoUsagePerMille,
			Optional<Snapshot.Caves> ruleOfTheCaves) {
		private static Packed pack(Snapshot snapshot) {
			LandBiomes biomes = snapshot.land();
			var writer = new Writer();
			List<Long> land = writer.all(biomes.biomes(), writer::biome), volcanic = writer.all(biomes.volcanic(), writer::biome);
			List<Long> game = writer.all(biomes.game(), row -> LongStream.concat(LongStream.of(writer.name(row.biome()), row.land() ? 1 : 0), writer.point(row.range())));
			List<Long> otherSurface = writer.all(biomes.otherSurface(), biome -> LongStream.of(writer.name(biome)));
			List<Long> kept = writer.all(biomes.kept(), placement -> LongStream.concat(LongStream.of(writer.name(placement.biome()), writer.name(placement.target())),
				writer.point(placement.range())));
			List<Long> caves = writer.all(biomes.caves(), cave -> LongStream.concat(LongStream.of(writer.name(cave.biome()), cave.ranges().size()),
				cave.ranges().stream().flatMapToLong(writer::point)));
			return new Packed(List.copyOf(writer.names.keySet()), writer.ranges.keySet().stream().flatMap(range -> List.of(range.min(), range.max()).stream()).toList(),
				land, volcanic, game, otherSurface, kept, caves, snapshot.settings(), snapshot.terrainHeightBlocks(), snapshot.seaLevel(), snapshot.mountainUsagePerMille(),
				snapshot.volcanoUsagePerMille(), Optional.ofNullable(snapshot.caves()));
		}

		private DataResult<Snapshot> unpack() {
			try {
				LandBiomes biomes = new LandBiomes(this.read(this.land, Reader::biome), this.read(this.volcanic, Reader::biome),
					this.read(this.game, reader -> {
						ResourceKey<Biome> biome = reader.name();
						boolean land = reader.next() != 0;
						return new LandBiomes.GameRow(reader.point(), biome, land);
					}),
					this.read(this.otherSurface, Reader::knownName),
					this.read(this.kept, reader -> {
						ResourceKey<Biome> biome = reader.knownName(), target = reader.name();
						return new LandBiomes.Kept(biome, target, reader.point());
					}),
					this.read(this.caves, reader -> {
						ResourceKey<Biome> biome = reader.knownName();
						List<Climate.ParameterPoint> ranges = new ArrayList<>();
						for (long left = reader.next(); left > 0; left--) {
							ranges.add(reader.point());
						}
						return new LandBiomes.Cave(biome, List.copyOf(ranges));
					}));
				return DataResult.success(new Snapshot(biomes, this.settings, this.terrainHeightBlocks, this.seaLevel, this.mountainUsagePerMille, this.volcanoUsagePerMille,
					this.ruleOfTheCaves.orElse(null)));
			} catch (IndexOutOfBoundsException | ArithmeticException | ResourceLocationException wrong) {
				return DataResult.error(() -> "Not the biomes of a dimension: " + wrong.getMessage());
			}
		}

		private <T> List<T> read(List<Long> numbers, Function<Reader, T> entry) {
			var reader = new Reader(this, numbers);
			List<T> entries = new ArrayList<>();
			while (reader.next < numbers.size()) {
				entries.add(entry.apply(reader));
			}
			return List.copyOf(entries);
		}
	}

	private static final class Writer {
		private final Map<String, Long> names = new LinkedHashMap<>();
		private final Map<Climate.Parameter, Long> ranges = new LinkedHashMap<>();

		private <T> List<Long> all(List<T> entries, Function<T, LongStream> numbers) {
			return entries.stream().flatMap(entry -> numbers.apply(entry).boxed()).toList();
		}

		private long name(String name) {
			return this.names.computeIfAbsent(name, key -> (long) this.names.size());
		}

		private long name(@Nullable ResourceKey<Biome> biome) {
			return biome == null ? NONE : this.name(biome.location().toString());
		}

		private long range(Climate.Parameter range) {
			return this.ranges.computeIfAbsent(range, key -> (long) this.ranges.size());
		}

		private LongStream point(Climate.ParameterPoint point) {
			return LongStream.of(this.range(point.temperature()), this.range(point.humidity()), this.range(point.continentalness()), this.range(point.erosion()),
				this.range(point.depth()), this.range(point.weirdness()), point.offset());
		}

		private LongStream biome(LandBiome biome) {
			long homes = biome.homes().stream().mapToLong(climate -> 1L << climate.ordinal()).sum();
			return Stream.of(LongStream.of(this.name(biome.biome()), this.name(biome.modId()), biome.level(), homes), parts(biome.plains()), parts(biome.highGround()),
				LongStream.of(biome.grounds().size()), biome.grounds().stream().flatMapToLong(this::ground)).flatMapToLong(Function.identity());
		}

		private LongStream ground(LandBiome.Ground ground) {
			return LongStream.concat(LongStream.of(this.range(ground.continentalness()), this.range(ground.erosion()), this.range(ground.weirdness())), parts(ground.parts()));
		}

		private static LongStream parts(List<Integer> parts) {
			return parts.stream().mapToLong(Integer::longValue);
		}
	}

	private static final class Reader {
		private final Packed packed;
		private final List<Long> numbers;
		private int next;

		private Reader(Packed packed, List<Long> numbers) {
			this.packed = packed;
			this.numbers = numbers;
		}

		private long next() {
			return this.numbers.get(this.next++);
		}

		private String text(long index) {
			return this.packed.names.get(Math.toIntExact(index));
		}

		@Nullable
		private ResourceKey<Biome> name() {
			long index = this.next();
			return index == NONE ? null : ResourceKey.create(Registries.BIOME, ResourceLocation.parse(this.text(index)));
		}

		private ResourceKey<Biome> knownName() {
			return ResourceKey.create(Registries.BIOME, ResourceLocation.parse(this.text(this.next())));
		}

		private Climate.Parameter range() {
			int index = Math.multiplyExact(2, Math.toIntExact(this.next()));
			return new Climate.Parameter(this.packed.ranges.get(index), this.packed.ranges.get(index + 1));
		}

		private Climate.ParameterPoint point() {
			return new Climate.ParameterPoint(this.range(), this.range(), this.range(), this.range(), this.range(), this.range(), this.next());
		}

		private LandBiome biome() {
			ResourceKey<Biome> biome = this.knownName();
			String modId = this.text(this.next());
			int level = Math.toIntExact(this.next());
			long homes = this.next();
			List<LandClimate> climates = Arrays.stream(LandClimate.values()).filter(climate -> (homes & 1L << climate.ordinal()) != 0).toList();
			List<Integer> plains = this.parts(), highGround = this.parts();
			long count = this.next();
			List<LandBiome.Ground> grounds = new ArrayList<>();
			for (long i = 0; i < count; i++) {
				grounds.add(new LandBiome.Ground(this.range(), this.range(), this.range(), this.parts()));
			}
			return new LandBiome(biome, modId, level, climates, plains, highGround, List.copyOf(grounds));
		}

		private List<Integer> parts() {
			List<Integer> parts = new ArrayList<>();
			for (int climate = 0; climate < LandClimate.values().length; climate++) {
				parts.add(Math.toIntExact(this.next()));
			}
			return List.copyOf(parts);
		}
	}
}
