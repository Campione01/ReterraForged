package raccoonman.reterraforged.world.worldgen.hydrology.rill;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import org.jetbrains.annotations.Nullable;

import com.google.gson.JsonElement;
import com.mojang.serialization.JsonOps;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.QuartPos;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.CheckerboardColumnBiomeSource;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.TheEndBiomeSource;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import net.minecraft.world.level.levelgen.structure.structures.RuinedPortalStructure;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.LandTemperature;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillTemplateBounds.Bounds;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialLandTemperature;

/** Reservations for terrain-adapted Jigsaws, villages and outposts in normal generation. */
public final class RillStructureMask {
	private static final int CHUNK_SIZE = 16;
	private static final int RING_SEARCH_RADIUS = 112;
	private static final int RING_SEARCH_CHUNKS = RING_SEARCH_RADIUS / CHUNK_SIZE;
	private static final int SURVEY_CACHE_SIZE = 1024;
	private static final Set<ResourceKey<Structure>> SETTLEMENTS = Set.of(BuiltinStructures.VILLAGE_PLAINS,
		BuiltinStructures.VILLAGE_DESERT, BuiltinStructures.VILLAGE_SAVANNA, BuiltinStructures.VILLAGE_SNOWY,
		BuiltinStructures.VILLAGE_TAIGA, BuiltinStructures.PILLAGER_OUTPOST);
	private static final Set<ResourceKey<Structure>> EXCLUDED = Set.of(BuiltinStructures.TRAIL_RUINS,
		BuiltinStructures.RUINED_PORTAL_STANDARD, BuiltinStructures.RUINED_PORTAL_DESERT, BuiltinStructures.RUINED_PORTAL_JUNGLE,
		BuiltinStructures.RUINED_PORTAL_SWAMP, BuiltinStructures.RUINED_PORTAL_MOUNTAIN, BuiltinStructures.RUINED_PORTAL_OCEAN,
		BuiltinStructures.RUINED_PORTAL_NETHER);
	private final long seed;
	private final Map<ResourceLocation, Rule> rules;
	private final List<Rule> active;
	private final boolean closed;
	private final @Nullable LandTemperature landTemperature;
	private final @Nullable ColumnBiomes columns;

	private RillStructureMask(long seed, Map<ResourceLocation, Rule> rules, boolean closed, @Nullable LandTemperature landTemperature,
		@Nullable ColumnBiomes columns) {
		this.seed = seed;
		this.rules = Map.copyOf(rules);
		this.active = rules.values().stream().filter(rule -> rule.bounds != null).toList();
		this.closed = closed;
		this.landTemperature = landTemperature;
		this.columns = columns;
	}

	public @Nullable LandTemperature landTemperature() {
		return this.landTemperature;
	}

	/** True includes uncertainty, so callers reject a route that touches a reserved column. */
	public boolean contains(int blockX, int blockZ) {
		return this.contains(blockX, blockZ, null);
	}

	/** The currently certified reservations protect their entire horizontal footprint. */
	public boolean contains(int blockX, int blockZ, int originalGroundY) {
		return this.contains(blockX, blockZ);
	}

	@FunctionalInterface
	public interface Survey {
		boolean contains(int blockX, int blockZ, int originalGroundY);
	}

	/** One planning worker's bounded cache of candidate footprints and eligible start columns. */
	public Survey survey() {
		Map<StartKey, List<RillTemplateBounds.Site>> starts = new LinkedHashMap<>();
		return (x, z, ground) -> this.contains(x, z, starts);
	}

	private boolean contains(int blockX, int blockZ, @Nullable Map<StartKey, List<RillTemplateBounds.Site>> cache) {
		if (this.closed) return true;
		for (Rule rule : this.active) {
			Bounds bounds = rule.bounds;
			ChunkRange starts = new ChunkRange(
				firstStart(blockX, bounds.maxX()), firstStart(blockZ, bounds.maxZ()),
				lastStart(blockX, bounds.minX()), lastStart(blockZ, bounds.minZ()));
			if (this.any(rule, starts, false, (x, z) -> this.reserves(rule.entries, x, z, blockX, blockZ, cache))) return true;
		}
		return false;
	}

	private boolean reserves(List<Entry> entries, int startX, int startZ, int blockX, int blockZ,
		@Nullable Map<StartKey, List<RillTemplateBounds.Site>> cache) {
		long x = blockX - (long) startX * CHUNK_SIZE;
		long z = blockZ - (long) startZ * CHUNK_SIZE;
		for (Entry entry : entries) {
			if (!entry.bounds.contains(x, z)) continue;
			if (entry.layout == null) return true;
			for (var site : this.sites(entry, startX, startZ, cache)) {
				if (site.bounds().contains(x, z)) return true;
			}
		}
		return false;
	}

	private List<RillTemplateBounds.Site> sites(Entry entry, int startX, int startZ,
		@Nullable Map<StartKey, List<RillTemplateBounds.Site>> cache) {
		var key = new StartKey(entry.number, ChunkPos.asLong(startX, startZ));
		var sites = cache == null ? null : cache.get(key);
		if (sites != null) return sites;
		sites = entry.layout.sites(this.seed, startX, startZ);
		if (this.columns != null && entry.biomes != null) {
			sites = sites.stream().filter(site -> entry.biomes.includes(this.columns.at(site.blockX(), site.blockZ()))).toList();
		}
		if (cache != null) {
			if (cache.size() == SURVEY_CACHE_SIZE) cache.remove(cache.keySet().iterator().next());
			cache.put(key, sites);
		}
		return sites;
	}

	private record StartKey(int entry, long chunk) {}

	private static int firstStart(int block, int offset) {
		return (int) -Math.floorDiv((long) offset - block, CHUNK_SIZE);
	}

	private static int lastStart(int block, int offset) {
		return (int) Math.floorDiv((long) block - offset, CHUNK_SIZE);
	}

	/** Visits one vanilla random candidate per grid cell, or the bounded candidates around nearby ring centers. */
	private boolean any(Rule rule, ChunkRange range, boolean certain, ChunkFilter filter) {
		if (range.minX > range.maxX || range.minZ > range.maxZ) {
			return false;
		}
		if (rule.placementUnknown()) {
			// Every nearby origin is possible. A certified footprint or biome can still clear the column.
			if (certain) return false;
			for (int z = range.minZ; z <= range.maxZ; z++) {
				for (int x = range.minX; x <= range.maxX; x++) {
					if (filter.test(x, z)) return true;
				}
			}
			return false;
		}
		if (rule.placement instanceof RandomSpreadStructurePlacement spread) {
			int spacing = spread.spacing();
			for (int gz = Math.floorDiv(range.minZ, spacing); gz <= Math.floorDiv(range.maxZ, spacing); gz++) {
				for (int gx = Math.floorDiv(range.minX, spacing); gx <= Math.floorDiv(range.maxX, spacing); gx++) {
					int x = gx * spacing;
					int z = gz * spacing;
					if (spacing - spread.separation() > 1) {
						ChunkPos candidate = spread.getPotentialStructureChunk(this.seed, x, z);
						x = candidate.x;
						z = candidate.z;
					}
					if (range.contains(x, z) && this.eligible(rule, x, z, certain) && filter.test(x, z)) {
						return true;
					}
				}
			}
			return false;
		}
		int drift = rule.ringDrift;
		if (certain && drift > 0) {
			return false;
		}
		for (ChunkPos center : rule.rings) {
			if (center.x > range.maxX + drift) {
				break;
			}
			int maxX = Math.min(range.maxX, center.x + drift);
			int maxZ = Math.min(range.maxZ, center.z + drift);
			for (int z = Math.max(range.minZ, center.z - drift); z <= maxZ; z++) {
				for (int x = Math.max(range.minX, center.x - drift); x <= maxX; x++) {
					if (this.eligible(rule, x, z, certain) && filter.test(x, z)) {
						return true;
					}
				}
			}
		}
		return false;
	}

	private boolean eligible(Rule rule, int x, int z, boolean certain) {
		if (!rule.placement.applyAdditionalChunkRestrictions(x, z, this.seed)) {
			return false;
		}
		Exclusion exclusion = rule.exclusion;
		if (exclusion == null) {
			return true;
		}
		Rule other = exclusion.otherSet == null ? null : this.rules.get(exclusion.otherSet);
		if (other == null) {
			return !certain;
		}
		int radius = exclusion.radius;
		// A possible start is ruled out only by a certain excluding start, and vice versa.
		return !this.any(other, new ChunkRange(x - radius, z - radius, x + radius, z + radius), !certain, ChunkFilter.ALL);
	}

	private interface ChunkFilter {
		ChunkFilter ALL = (x, z) -> true;

		boolean test(int x, int z);
	}

	private record ChunkRange(int minX, int minZ, int maxX, int maxZ) {
		boolean contains(int x, int z) {
			return x >= this.minX && x <= this.maxX && z >= this.minZ && z <= this.maxZ;
		}
	}

	private record Exclusion(@Nullable ResourceLocation otherSet, int radius) {
		private static final Exclusion UNKNOWN = new Exclusion(null, 0);
	}

	private record Entry(int number, Bounds bounds, @Nullable RillTemplateBounds.Layout layout, @Nullable BiomeMembership biomes) {}

	private record Rule(@Nullable StructurePlacement placement, @Nullable Exclusion exclusion, List<ChunkPos> rings,
		int ringDrift, List<Entry> entries, @Nullable Bounds bounds) {
		boolean placementUnknown() {
			return this.placement == null || this.ringDrift < 0;
		}
	}

	private enum RingSearch {
		UNSUPPORTED, INACTIVE, CENTER, FIXED, BOUNDED
	}

	private static boolean protectedStructure(Holder<Structure> holder) {
		var key = holder.unwrapKey().orElse(null);
		Structure structure = holder.value();
		if (structure instanceof RuinedPortalStructure || key != null && EXCLUDED.contains(key)) return false;
		return (structure instanceof JigsawStructure || key != null && SETTLEMENTS.contains(key)) && switch (structure.terrainAdaptation()) {
			case BEARD_THIN, BEARD_BOX, BURY, ENCAPSULATE -> true;
			case NONE -> false;
		};
	}

	/** A snapshot keeps vanilla placement values and copied reservation inputs from the generation registries. */
	public static final class Snapshot {
		private final Map<ResourceLocation, Definition> definitions;
		private final boolean missing;
		private final @Nullable LandTemperature landTemperature;
		private final @Nullable ColumnBiomes columns;

		private Snapshot(Map<ResourceLocation, Definition> definitions, boolean missing, @Nullable LandTemperature landTemperature,
			@Nullable ColumnBiomes columns) {
			this.definitions = Map.copyOf(definitions);
			this.missing = missing;
			this.landTemperature = landTemperature;
			this.columns = columns;
		}

		public static Snapshot capture(HolderLookup.Provider registries, @Nullable BiomeSource source) {
			return captureWithTemplates(registries, source, null);
		}

		/** A sizes-only lookup can certify pools whose start is at the chunk origin. */
		public static Snapshot capture(HolderLookup.Provider registries, @Nullable BiomeSource source,
			@Nullable Function<ResourceLocation, Optional<Vec3i>> templates) {
			return captureWithTemplates(registries, source, templates == null ? null
				: id -> templates.apply(id).map(size -> new RillTemplateSizes.Template(size, Map.of())));
		}

		/** Copies native start-pool geometry and supported biome sources before the survey. */
		public static Snapshot captureWithTemplates(HolderLookup.Provider registries, @Nullable BiomeSource source,
			@Nullable Function<ResourceLocation, Optional<RillTemplateSizes.Template>> templates) {
			var structures = registries.lookup(Registries.STRUCTURE_SET);
			LandTemperature landTemperature = FluvialLandTemperature.of(source);
			if (structures.isEmpty()) return new Snapshot(Map.of(), true, landTemperature, null);
			BiomeMembership biomes = source == null ? null : BiomeMembership.of(source.possibleBiomes());
			var ops = registries.createSerializationContext(JsonOps.INSTANCE);
			var templateBounds = templates == null ? null : new RillTemplateBounds(registries, ops, templates);
			Map<ResourceLocation, Definition> definitions = new HashMap<>();
			int entryNumber = 0;
			for (var holder : structures.orElseThrow().listElements().toList()) {
				StructureSet set = holder.value();
				var entries = new ArrayList<Entry>();
				Bounds bounds = null;
				boolean exactBiomeMember = false;
				for (var entry : set.structures()) {
					var structure = entry.structure();
					var allowed = structureBiomes(structure.value());
					if (biomes != null && allowed != null) {
						if (allowed.holders.stream().noneMatch(biomes::includes)) continue;
						exactBiomeMember |= allowed.holders.stream().anyMatch(biomes.holders::contains);
					}
					if (!protectedStructure(structure)) continue;
					RillTemplateBounds.Layout layout = null;
					if (templateBounds != null && structure.value().getClass() == JigsawStructure.class) {
						layout = templateBounds.layout((JigsawStructure) structure.value());
					}
					var envelope = layout == null ? RillTemplateBounds.NATIVE_WRITES : layout.envelope();
					entries.add(new Entry(entryNumber++, envelope, layout, allowed));
					bounds = bounds == null ? envelope : bounds.union(envelope);
				}
				StructurePlacement placement = set.placement();
				Exclusion exclusion = null;
				RingSearch search = RingSearch.INACTIVE;
				if (placement.getClass() == RandomSpreadStructurePlacement.class) {
					RandomSpreadStructurePlacement spread = (RandomSpreadStructurePlacement) placement;
					if (spread.separation() >= 0 && spread.spacing() > spread.separation() && spread.spacing() <= 4096) {
						exclusion = exclusion(RandomSpreadStructurePlacement.CODEC.codec().encodeStart(ops, spread).result().orElse(null));
					} else {
						placement = null;
					}
				} else if (placement.getClass() == ConcentricRingsStructurePlacement.class) {
					ConcentricRingsStructurePlacement rings = (ConcentricRingsStructurePlacement) placement;
					exclusion = exclusion(ConcentricRingsStructurePlacement.CODEC.codec().encodeStart(ops, rings).result().orElse(null));
					search = ringSearch(rings, exactBiomeMember, biomes, source);
				} else {
					placement = null;
				}
				definitions.put(holder.key().location(), new Definition(placement, exclusion, search, List.copyOf(entries), bounds));
			}
			return new Snapshot(definitions, false, landTemperature, ColumnBiomes.capture(source, ops));
		}

		private static @Nullable BiomeMembership structureBiomes(Structure structure) {
			try {
				return BiomeMembership.of(structure.biomes().stream().toList());
			} catch (UnsupportedOperationException unresolved) {
				return null;
			}
		}

		/** Runs on the preparation worker. Ring positions depend on the world's full 64-bit seed. */
		public RillStructureMask forSeed(long seed) {
			Map<ResourceLocation, Rule> rules = new HashMap<>();
			this.definitions.forEach((id, definition) -> {
				Exclusion exclusion = this.cyclic(id) ? Exclusion.UNKNOWN : definition.exclusion;
				int drift = switch (definition.ringSearch) {
					case UNSUPPORTED -> -1;
					case BOUNDED -> RING_SEARCH_CHUNKS;
					default -> 0;
				};
				var positions = definition.placement instanceof ConcentricRingsStructurePlacement rings
					? ringPositions(seed, rings, definition.ringSearch) : List.<ChunkPos>of();
				rules.put(id, new Rule(definition.placement, exclusion, positions, drift, definition.entries, definition.bounds));
			});
			return new RillStructureMask(seed, rules, this.missing, this.landTemperature, this.columns);
		}

		public RillStructureMask forSeed(long seed, int seaLevel, int minimumY) {
			return this.forSeed(seed);
		}

		private boolean cyclic(ResourceLocation id) {
			Set<ResourceLocation> seen = new HashSet<>();
			while (id != null) {
				if (!seen.add(id)) return true;
				Definition definition = this.definitions.get(id);
				id = definition == null || definition.exclusion == null ? null : definition.exclusion.otherSet;
			}
			return false;
		}
	}

	private record Definition(@Nullable StructurePlacement placement, @Nullable Exclusion exclusion, RingSearch ringSearch,
		List<Entry> entries, @Nullable Bounds bounds) {}

	private record BiomeMembership(Set<Holder<Biome>> holders, Set<ResourceKey<Biome>> keys) {
		static BiomeMembership of(Collection<Holder<Biome>> values) {
			Set<Holder<Biome>> holders = Set.copyOf(values);
			Set<ResourceKey<Biome>> keys = new HashSet<>();
			holders.forEach(holder -> holder.unwrapKey().ifPresent(keys::add));
			return new BiomeMembership(holders, Set.copyOf(keys));
		}

		boolean includes(Holder<Biome> biome) {
			// The editor's rebuilt source and inherited set registry may have different owners for the same biome key.
			return this.holders.contains(biome) || biome.unwrapKey().filter(this.keys::contains).isPresent();
		}
	}

	private record ColumnBiomes(List<Holder<Biome>> allowed, int shift) {
		static @Nullable ColumnBiomes capture(@Nullable BiomeSource source, RegistryOps<JsonElement> ops) {
			if (source == null) return null;
			if (source.getClass() == FixedBiomeSource.class) {
				return new ColumnBiomes(List.copyOf(source.possibleBiomes()), 0);
			}
			if (source.getClass() != CheckerboardColumnBiomeSource.class) return null;
			try {
				var data = CheckerboardColumnBiomeSource.CODEC.codec().encodeStart(ops, (CheckerboardColumnBiomeSource) source)
					.result().orElseThrow().getAsJsonObject();
				var holderSet = Biome.LIST_CODEC.parse(ops, data.get("biomes")).result().orElseThrow();
				var values = holderSet.stream().toList();
				int scale = data.has("scale") ? data.get("scale").getAsInt() : 2;
				return values.isEmpty() ? null : new ColumnBiomes(values, scale + 2);
			} catch (RuntimeException unavailable) {
				return null;
			}
		}

		Holder<Biome> at(long x, long z) {
			int quartX = QuartPos.fromBlock((int) x);
			int quartZ = QuartPos.fromBlock((int) z);
			return this.allowed.get(Math.floorMod((quartX >> this.shift) + (quartZ >> this.shift), this.allowed.size()));
		}
	}

	private static @Nullable Exclusion exclusion(@Nullable JsonElement serialized) {
		if (serialized == null || !serialized.isJsonObject()) {
			return Exclusion.UNKNOWN;
		}
		var zone = serialized.getAsJsonObject().getAsJsonObject("exclusion_zone");
		if (zone == null) {
			return null;
		}
		var target = zone.get("other_set");
		if (target == null || !target.isJsonPrimitive() || !target.getAsJsonPrimitive().isString()) {
			return Exclusion.UNKNOWN;
		}
		ResourceLocation id = ResourceLocation.tryParse(target.getAsString());
		int radius = zone.get("chunk_count").getAsInt();
		return id == null || radius < 1 || radius > 16 ? Exclusion.UNKNOWN : new Exclusion(id, radius);
	}

	private static RingSearch ringSearch(ConcentricRingsStructurePlacement rings, boolean exactBiomeMember,
		@Nullable BiomeMembership biomes, @Nullable BiomeSource source) {
		if (rings.count() == 0) {
			return RingSearch.INACTIVE;
		}
		if (source == null || biomes == null || rings.count() < 0 || rings.count() > 4095 || rings.distance() < 0 || rings.distance() > 1023
			|| rings.spread() < 0 || rings.spread() > 1023) {
			return RingSearch.UNSUPPORTED;
		}
		if (!exactBiomeMember) {
			// The editor can have key-only matches. Another set can also share a ring placement object.
			return RingSearch.BOUNDED;
		}
		Class<?> sourceType = source.getClass();
		if (sourceType != FixedBiomeSource.class && sourceType != MultiNoiseBiomeSource.class
			&& sourceType != CheckerboardColumnBiomeSource.class && sourceType != TheEndBiomeSource.class) {
			// A custom horizontal search may return coordinates outside the vanilla radius.
			return RingSearch.UNSUPPORTED;
		}
		if (rings.preferredBiomes().stream().noneMatch(biomes::includes)) {
			return RingSearch.CENTER;
		}
		if (sourceType == FixedBiomeSource.class && biomes.holders.stream().anyMatch(rings.preferredBiomes()::contains)) {
			return RingSearch.FIXED;
		}
		return RingSearch.BOUNDED;
	}

	private static List<ChunkPos> ringPositions(long seed, ConcentricRingsStructurePlacement placement, RingSearch search) {
		if (search == RingSearch.INACTIVE || search == RingSearch.UNSUPPORTED) {
			return List.of();
		}
		// ChunkGeneratorStructureState.generateRingPositions seeds with the world seed and forks per biome search.
		RandomSource random = RandomSource.create(seed);
		int spread = placement.spread();
		int ring = 0;
		int inRing = 0;
		double angle = random.nextDouble() * Math.PI * 2;
		List<ChunkPos> positions = new ArrayList<>(placement.count());
		for (int i = 0; i < placement.count(); i++) {
			int distance = placement.distance();
			double radius = 4 * distance + 6 * distance * ring + (random.nextDouble() - 0.5) * distance * 2.5;
			int x = (int) Math.round(Math.cos(angle) * radius);
			int z = (int) Math.round(Math.sin(angle) * radius);
			long biomeSearchSeed = random.nextLong();
			if (search == RingSearch.FIXED) {
				RandomSource fixed = RandomSource.create(biomeSearchSeed);
				x += Math.floorDiv(8 - RING_SEARCH_RADIUS + fixed.nextInt(2 * RING_SEARCH_RADIUS + 1), CHUNK_SIZE);
				z += Math.floorDiv(8 - RING_SEARCH_RADIUS + fixed.nextInt(2 * RING_SEARCH_RADIUS + 1), CHUNK_SIZE);
			}
			positions.add(new ChunkPos(x, z));
			angle += (Math.PI * 2) / spread;
			if (++inRing == spread) {
				inRing = 0;
				ring++;
				spread += 2 * spread / (ring + 1);
				spread = Math.min(spread, placement.count() - i);
				angle += random.nextDouble() * Math.PI * 2;
			}
		}
		positions.sort(Comparator.comparingInt(chunk -> chunk.x));
		return List.copyOf(positions);
	}
}
