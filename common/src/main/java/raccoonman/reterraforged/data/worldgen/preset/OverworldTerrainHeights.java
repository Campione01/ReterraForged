package raccoonman.reterraforged.data.worldgen.preset;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Predicate;

import com.google.common.collect.MapMaker;
import com.mojang.serialization.Decoder;

import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.WritableRegistry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import raccoonman.reterraforged.data.worldgen.preset.OverworldTerrainDiscovery.Scan;
import raccoonman.reterraforged.data.worldgen.preset.settings.OverworldTerrainOverride;
import raccoonman.reterraforged.data.worldgen.preset.settings.OverworldTerrainOverride.Kind;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldHeight;

public final class OverworldTerrainHeights {

	static final ResourceLocation OVERWORLD = ResourceLocation.withDefaultNamespace("overworld");
	private static final ThreadLocal<TypeLoad> TYPE_LOAD = new ThreadLocal<>();
	// Rebuilt layer access objects share the same type registry. Values must stay detached from that registry.
	private static final ConcurrentMap<Registry<?>, Snapshot> SNAPSHOTS = new MapMaker().weakKeys().makeMap();

	public enum Source {
		DATAPACK, SAVED_OR_CODE, EXPORT_OWNER
	}

	public enum Reason {
		OWNER, UNRELATED, OWNER_SETTINGS_UNAVAILABLE, EXCLUDED, INLINE_TYPE, INLINE_SETTINGS, SAVED_OR_CODE_ONLY,
		RAW_SOURCE_UNSUPPORTED, SHARED_OVERWORLD_TYPE, TYPE_ONLY_CONTAINED, TYPE_ONLY_CLIPPED, TYPE_ONLY_BASELINE_UNAVAILABLE,
		OWN_TYPE_WIDENED, OWN_TYPE_ALREADY_CONTAINS, SHARED_TYPE_CONFLICT, BUILTIN_TYPE_PROTECTED, WIDENING_OUT_OF_RANGE
	}

	public record Interval(int minY, int maxYExclusive) {
		Interval intersect(Bounds bounds) {
			int min = Math.max(this.minY, bounds.minY());
			return new Interval(min, Math.max(min, Math.min(this.maxYExclusive, bounds.maxYExclusive())));
		}
	}

	public record Bounds(int minY, int maxYExclusive, int logicalHeight) {
		static Bounds of(DimensionType type) {
			return new Bounds(type.minY(), type.minY() + type.height(), type.logicalHeight());
		}

		Bounds containing(Bounds target) {
			return new Bounds(Math.min(this.minY, target.minY), Math.max(this.maxYExclusive, target.maxYExclusive),
				Math.max(this.logicalHeight, target.logicalHeight));
		}

		Interval interval() {
			return new Interval(this.minY, this.maxYExclusive);
		}

		boolean valid() {
			int height = this.maxYExclusive - this.minY;
			return this.minY >= DimensionType.MIN_Y && this.maxYExclusive <= DimensionType.MAX_Y + 1
				&& height >= DimensionType.MIN_HEIGHT && height <= DimensionType.Y_SIZE
				&& height % 16 == 0 && this.minY % 16 == 0 && this.logicalHeight >= 0 && this.logicalHeight <= height;
		}
	}

	/** The floor fields are the noise generation floor anchor, before evaluating any bedrock rule. */
	public record Row(ResourceLocation stemId, Source source, ResourceLocation typeId, ResourceLocation noiseSettingsId,
			Kind kind, Reason reason, Bounds oldType, Bounds newType, Interval noise, Interval oldFill, Interval newFill,
			Integer oldFloor, Integer newFloor, List<ResourceLocation> blockingStems) {}

	@FunctionalInterface
	public interface StockLoader {
		<E> void load(ResourceManager resources, RegistryOps.RegistryInfoLookup lookup, WritableRegistry<E> registry,
			Decoder<E> decoder, Map<ResourceKey<?>, Exception> errors);
	}

	public static void load(ResourceManager resources, RegistryOps.RegistryInfoLookup lookup, WritableRegistry<?> registry,
			StockLoader stock, Runnable loadOriginal) {
		if (!Registries.DIMENSION_TYPE.equals(registry.key()) || OverworldTerrainDiscovery.isProjection(registry)) {
			loadOriginal.run();
			return;
		}
		var scan = OverworldTerrainDiscovery.scan(resources, lookup, stock);
		var active = new TypeLoad(registry, new Plan(scan, scan.owner(), scan.overrides()), new LinkedHashMap<>());
		var previous = TYPE_LOAD.get();
		TYPE_LOAD.set(active);
		try {
			loadOriginal.run();
			SNAPSHOTS.put(registry, new Snapshot(active.plan(), Map.copyOf(active.oldTypes()), Map.of()));
		} finally {
			if (previous == null) {
				TYPE_LOAD.remove();
			} else {
				TYPE_LOAD.set(previous);
			}
		}
	}

	public static DimensionType widen(WritableRegistry<?> registry, ResourceKey<?> key, DimensionType original) {
		var active = TYPE_LOAD.get();
		if (active == null || active.registry() != registry) {
			return original;
		}
		var old = Bounds.of(original);
		var next = active.plan().heightDecision(key.location(), old).bounds();
		if (next.equals(old)) {
			return original;
		}
		active.oldTypes().put(key.location(), old);
		return new DimensionType(original.fixedTime(), original.hasSkyLight(), original.hasCeiling(), original.ultraWarm(),
			original.natural(), original.coordinateScale(), original.bedWorks(), original.respawnAnchorWorks(),
			next.minY(), next.maxYExclusive() - next.minY(), next.logicalHeight(), original.infiniburn(),
			original.effectsLocation(), original.ambientLight(), original.monsterSettings());
	}

	public static void capture(RegistryAccess worldgen, RegistryAccess rawDimensions, RegistryAccess finalDimensions) {
		worldgen.registry(Registries.DIMENSION_TYPE).ifPresent(registry -> {
			var snapshot = SNAPSHOTS.getOrDefault(registry, Snapshot.EMPTY);
			var raw = rawDimensions.registry(Registries.LEVEL_STEM);
			var actual = finalDimensions.registry(Registries.LEVEL_STEM).or(() -> raw);
			if (actual.isPresent()) {
				var stems = detach(actual.get(), id -> raw.map(entry -> entry.getOptional(id).isPresent()).orElse(false));
				SNAPSHOTS.put(registry, new Snapshot(snapshot.plan(), snapshot.oldTypes(), stems));
			}
		});
	}

	public static List<Row> exportRows(RegistryAccess registries, Preset preset) {
		var snapshot = snapshot(registries);
		var properties = preset.world().properties;
		var target = new Bounds(-properties.worldDepth, WorldHeight.get(properties), WorldHeight.span(properties));
		var plan = new Plan(snapshot.plan().scan(), target, Map.copyOf(preset.overworldTerrainOverrides()));
		var inputs = new LinkedHashMap<>(inputs(registries, snapshot));
		var previousOwner = inputs.get(OVERWORLD);
		if (previousOwner == null) {
			var current = registries.registry(Registries.DIMENSION_TYPE).flatMap(types -> types.getOptional(BuiltinDimensionTypes.OVERWORLD));
			inputs.put(OVERWORLD, new LoadedStem(Source.EXPORT_OWNER, OVERWORLD, OVERWORLD, current.map(Bounds::of).orElse(null), target.interval()));
		}
		return inputs.entrySet().stream().sorted(Map.Entry.comparingByKey())
			.map(entry -> row(entry.getKey(), entry.getValue(), snapshot, plan, true)).toList();
	}

	public static List<Row> loadedRows(RegistryAccess registries) {
		var snapshot = snapshot(registries);
		return inputs(registries, snapshot).entrySet().stream().sorted(Map.Entry.comparingByKey())
			.map(entry -> row(entry.getKey(), entry.getValue(), snapshot, snapshot.plan(), false)).toList();
	}

	public static Optional<Row> loadedRow(RegistryAccess registries, ResourceLocation stemId) {
		var snapshot = snapshot(registries);
		var stem = registries.registry(Registries.LEVEL_STEM).flatMap(stems -> stems.getOptional(stemId));
		var cached = snapshot.stems().get(stemId);
		if (stem.isPresent()) {
			var source = fromDatapack(snapshot, stemId) ? Source.DATAPACK : Source.SAVED_OR_CODE;
			return Optional.of(row(stemId, detach(stem.get(), source), snapshot, snapshot.plan(), false));
		}
		return Optional.ofNullable(cached).map(value -> row(stemId, value, snapshot, snapshot.plan(), false));
	}

	private static Snapshot snapshot(RegistryAccess access) {
		return access.registry(Registries.DIMENSION_TYPE).map(registry -> SNAPSHOTS.getOrDefault(registry, Snapshot.EMPTY)).orElse(Snapshot.EMPTY);
	}

	private static Map<ResourceLocation, LoadedStem> inputs(RegistryAccess access, Snapshot snapshot) {
		return access.registry(Registries.LEVEL_STEM).map(registry -> detach(registry, id -> fromDatapack(snapshot, id))).orElse(snapshot.stems());
	}

	private static boolean fromDatapack(Snapshot snapshot, ResourceLocation id) {
		var captured = snapshot.stems().get(id);
		return captured == null ? snapshot.plan().scan().stems().containsKey(id) : captured.source() == Source.DATAPACK;
	}

	private static Map<ResourceLocation, LoadedStem> detach(Registry<LevelStem> registry, Predicate<ResourceLocation> fromPack) {
		Map<ResourceLocation, LoadedStem> values = new LinkedHashMap<>();
		registry.entrySet().forEach(entry -> {
			var id = entry.getKey().location();
			values.put(id, detach(entry.getValue(), fromPack.test(id) ? Source.DATAPACK : Source.SAVED_OR_CODE));
		});
		return Map.copyOf(values);
	}

	private static LoadedStem detach(LevelStem stem, Source source) {
		var type = stem.type().unwrapKey().map(ResourceKey::location).orElse(null);
		ResourceLocation settingsId = null;
		Interval noise = null;
		if (stem.generator() instanceof NoiseBasedChunkGenerator generator) {
			var settings = generator.generatorSettings();
			settingsId = settings.unwrapKey().map(ResourceKey::location).orElse(null);
			var range = settings.value().noiseSettings();
			noise = new Interval(range.minY(), range.minY() + range.height());
		}
		return new LoadedStem(source, type, settingsId, Bounds.of(stem.type().value()), noise);
	}

	private static Row row(ResourceLocation id, LoadedStem stem, Snapshot snapshot, Plan plan, boolean export) {
		boolean owner = OVERWORLD.equals(id) && plan.target() != null && (export || OVERWORLD.equals(stem.settingsId()));
		var typeId = owner && export ? OVERWORLD : stem.typeId();
		var settingsId = owner && export ? OVERWORLD : stem.settingsId();
		var isOverworldType = OVERWORLD.equals(typeId);
		var isOverworldNoise = OVERWORLD.equals(settingsId);
		var noise = (export && isOverworldNoise) ? plan.target().interval() : stem.noise();
		var old = authoredBounds(typeId, stem.bounds(), snapshot);
		var next = stem.bounds();
		Reason reason;
		List<ResourceLocation> blocking = List.of();
		var override = plan.overrides().get(id);
		Kind kind = !owner && isOverworldNoise ? (override == null ? Kind.MIRROR : override.kind()) : null;
		var raw = plan.scan().stems().get(id);
		if (owner) {
			reason = Reason.OWNER;
			if (export) {
				next = plan.target();
			}
		} else if (isOverworldNoise && override != null && override.exclude()) {
			reason = Reason.EXCLUDED;
			kind = Kind.TERRAIN;
			if (export && isOverworldType) {
				next = plan.target();
			}
		} else if (!isOverworldType && raw != null && raw.noiseGenerator() && raw.inlineSettings()) {
			reason = Reason.INLINE_SETTINGS;
		} else if (!isOverworldNoise && !isOverworldType) {
			reason = Reason.UNRELATED;
		} else if (plan.target() == null) {
			reason = Reason.OWNER_SETTINGS_UNAVAILABLE;
		} else if (!isOverworldNoise) {
			if (export) {
				next = plan.target();
			}
			reason = old == null || noise == null ? Reason.TYPE_ONLY_BASELINE_UNAVAILABLE
				: noise.intersect(old).equals(noise) ? Reason.TYPE_ONLY_CONTAINED : Reason.TYPE_ONLY_CLIPPED;
		} else {
			if (export && isOverworldType) {
				next = plan.target();
			}
			if (typeId == null) {
				reason = Reason.INLINE_TYPE;
			} else if (stem.source() == Source.SAVED_OR_CODE) {
				reason = Reason.SAVED_OR_CODE_ONLY;
			} else if (raw == null || !raw.directOverworldNoise() || !typeId.equals(raw.typeId())) {
				reason = Reason.RAW_SOURCE_UNSUPPORTED;
			} else if (isOverworldType) {
				reason = Reason.SHARED_OVERWORLD_TYPE;
			} else {
				var decision = plan.heightDecision(typeId, old);
				blocking = decision.blockers();
				reason = decision.reason();
				if (export) {
					next = decision.bounds();
				}
			}
		}
		var oldFill = old == null || noise == null ? null : noise.intersect(old);
		var newFill = next == null || noise == null ? null : noise.intersect(next);
		return new Row(id, stem.source(), typeId, settingsId, kind, reason, old, next, noise, oldFill, newFill,
			oldFill == null ? null : oldFill.minY(), newFill == null ? null : newFill.minY(), blocking);
	}

	private static Bounds authoredBounds(ResourceLocation typeId, Bounds actual, Snapshot snapshot) {
		if (OVERWORLD.equals(typeId) && snapshot.plan().scan().replacedOverworldType()) {
			return snapshot.plan().scan().lowerOverworldType();
		}
		return typeId == null ? actual : snapshot.oldTypes().getOrDefault(typeId, actual);
	}

	private record LoadedStem(Source source, ResourceLocation typeId, ResourceLocation settingsId, Bounds bounds, Interval noise) {}

	private record TypeLoad(WritableRegistry<?> registry, Plan plan, Map<ResourceLocation, Bounds> oldTypes) {}

	private record Snapshot(Plan plan, Map<ResourceLocation, Bounds> oldTypes, Map<ResourceLocation, LoadedStem> stems) {
		static final Snapshot EMPTY = new Snapshot(new Plan(Scan.EMPTY, null, Map.of()), Map.of(), Map.of());
	}

	record Decision(Bounds bounds, Reason reason, List<ResourceLocation> blockers) {}

	record Plan(Scan scan, Bounds target, Map<ResourceLocation, OverworldTerrainOverride> overrides,
			Map<ResourceLocation, List<ResourceLocation>> blockersByType) {
		Plan(Scan scan, Bounds target, Map<ResourceLocation, OverworldTerrainOverride> overrides) {
			this(scan, target, overrides, collectBlockers(scan, overrides));
		}

		Decision heightDecision(ResourceLocation typeId, Bounds old) {
			if (this.target == null || old == null || !this.scan.complete() || !this.blockersByType.containsKey(typeId)) {
				return new Decision(old, Reason.RAW_SOURCE_UNSUPPORTED, List.of());
			}
			var next = old.containing(this.target);
			if (next.equals(old)) {
				return new Decision(old, Reason.OWN_TYPE_ALREADY_CONTAINS, List.of());
			}
			if (typeId.equals(OVERWORLD) || typeId.equals(BuiltinDimensionTypes.NETHER.location()) || typeId.equals(BuiltinDimensionTypes.END.location())
					|| typeId.equals(BuiltinDimensionTypes.OVERWORLD_CAVES.location())) {
				return new Decision(old, Reason.BUILTIN_TYPE_PROTECTED, List.of());
			}
			var blockers = this.blockersByType.get(typeId);
			if (!blockers.isEmpty()) {
				return new Decision(old, Reason.SHARED_TYPE_CONFLICT, blockers);
			}
			return next.valid() ? new Decision(next, Reason.OWN_TYPE_WIDENED, List.of())
				: new Decision(old, Reason.WIDENING_OUT_OF_RANGE, List.of());
		}

		private static Map<ResourceLocation, List<ResourceLocation>> collectBlockers(Scan scan, Map<ResourceLocation, OverworldTerrainOverride> overrides) {
			Map<ResourceLocation, List<ResourceLocation>> candidates = new LinkedHashMap<>();
			scan.stems().forEach((id, stem) -> {
				if (eligible(id, stem, overrides)) {
					candidates.putIfAbsent(stem.typeId(), new ArrayList<>());
				}
			});
			scan.stems().forEach((id, stem) -> {
				var blockers = candidates.get(stem.typeId());
				if (blockers != null && !eligible(id, stem, overrides)) {
					blockers.add(id);
				}
			});
			candidates.replaceAll((id, blockers) -> blockers.stream().sorted().toList());
			return Map.copyOf(candidates);
		}

		private static boolean eligible(ResourceLocation id, OverworldTerrainDiscovery.Stem stem, Map<ResourceLocation, OverworldTerrainOverride> overrides) {
			var override = overrides.get(id);
			return stem.typeId() != null && stem.directOverworldNoise() && (override == null || !override.exclude());
		}
	}

	private OverworldTerrainHeights() {}
}
