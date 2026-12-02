package raccoonman.reterraforged.data.worldgen.preset;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.core.RegistryAccess;
import net.minecraft.data.CachedOutput;
import net.minecraft.data.DataProvider;
import net.minecraft.data.PackOutput;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import org.jetbrains.annotations.Nullable;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.data.worldgen.preset.OverworldTerrainHeights.Bounds;
import raccoonman.reterraforged.data.worldgen.preset.OverworldTerrainHeights.Interval;
import raccoonman.reterraforged.data.worldgen.preset.OverworldTerrainHeights.Reason;
import raccoonman.reterraforged.data.worldgen.preset.OverworldTerrainHeights.Row;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;

public final class OverworldTerrainCensus {
	private OverworldTerrainCensus() {
	}

	public static DataProvider export(Preset preset, RegistryAccess registries, PackOutput output) {
		var rows = OverworldTerrainHeights.exportRows(registries, preset);
		return new DataProvider() {
			@Override
			public CompletableFuture<?> run(CachedOutput cache) {
				return DataProvider.saveStable(cache, encode(rows), output.getOutputFolder().resolve("rtf-overworld-terrain-census.json"));
			}

			@Override
			public String getName() {
				return "RTF Overworld terrain census";
			}
		};
	}

	public static void levelLoaded(ServerLevel level, boolean mirror, @Nullable String reason) {
		var id = level.dimension().location();
		var row = OverworldTerrainHeights.loadedRow(level.registryAccess(), id).orElse(null);
		if (row == null) {
			if (reason != null) {
				RTFCommon.LOGGER.info("RTF dimension census {} kind=terrain reason={}", id, describe(reason));
			}
			return;
		}

		if (!isCensusStem(row) && reason == null) {
			return;
		}
		String classification = classification(row);
		String kind = row.reason() == Reason.OWNER ? "owner"
			: classification.startsWith("type-only") ? "foreign" : mirror ? "mirror" : "terrain";
		String actualReason = reason == null ? plannedReason(row) : describe(reason);
		RTFCommon.LOGGER.info("RTF dimension census {} class={} kind={} reason={} type={} -> {} fill={} -> {} floor={} -> {} climate={}",
			id, classification, kind, actualReason, row.oldType(), row.newType(), row.oldFill(), row.newFill(),
			row.oldFloor(), row.newFloor(), mirror || row.reason() == Reason.OWNER ? "overworld" : "local");
	}

	static JsonObject encode(List<Row> rows) {
		var entries = new JsonArray();
		for (var row : rows) {
			if (!isCensusStem(row)) continue;
			var entry = new JsonObject();
			entry.addProperty("stem", row.stemId().toString());
			entry.addProperty("source", name(row.source()));
			if (row.typeId() != null) {
				entry.addProperty("type", row.typeId().toString());
			}
			if (row.noiseSettingsId() != null) {
				entry.addProperty("noise_settings", row.noiseSettingsId().toString());
			}
			entry.addProperty("class", classification(row));
			entry.addProperty("kind", row.reason() == Reason.OWNER ? "owner" : classification(row).startsWith("type-only") ? "foreign" : name(row.kind()));
			entry.addProperty("reason", plannedReason(row));
			entry.addProperty("climate", row.reason() == Reason.OWNER || "mirror".equals(name(row.kind())) ? "overworld" : "local");
			putBounds(entry, "old_type", row.oldType());
			putBounds(entry, "new_type", row.newType());
			putInterval(entry, "noise", row.noise());
			putInterval(entry, "old_fill", row.oldFill());
			putInterval(entry, "new_fill", row.newFill());
			if (row.oldFloor() != null) entry.addProperty("old_floor", row.oldFloor());
			if (row.newFloor() != null) entry.addProperty("new_floor", row.newFloor());
			if (!row.blockingStems().isEmpty()) {
				var blockers = new JsonArray();
				row.blockingStems().forEach(id -> blockers.add(id.toString()));
				entry.add("blocking_stems", blockers);
			}
			entries.add(entry);
		}
		var root = new JsonObject();
		root.add("stems", entries);
		return root;
	}

	private static boolean isCensusStem(Row row) {
		return row.reason() != Reason.UNRELATED && row.reason() != Reason.OWNER_SETTINGS_UNAVAILABLE;
	}

	private static String classification(Row row) {
		if (NoiseGeneratorSettings.OVERWORLD.location().equals(row.noiseSettingsId())) {
			return "overworld-terrain";
		}
		if (BuiltinDimensionTypes.OVERWORLD.location().equals(row.typeId())) {
			return switch (row.reason()) {
				case TYPE_ONLY_CONTAINED -> "type-only-contained";
				case TYPE_ONLY_CLIPPED -> "type-only-clipped";
				default -> "type-only";
			};
		}
		return "foreign";
	}

	private static String plannedReason(Row row) {
		return switch (classification(row)) {
			case "type-only-contained" -> "taller type; generator range unchanged";
			case "type-only-clipped" -> "taller type; generator interval un-clipped";
			default -> describe(name(row.reason()));
		};
	}

	private static String name(@Nullable Enum<?> value) {
		return value == null ? "" : value.name().toLowerCase(Locale.ROOT);
	}

	private static String describe(String reason) {
		return "excluded".equalsIgnoreCase(reason) ? reason + " (shared RTF noise settings retained)" : reason;
	}

	private static void putBounds(JsonObject object, String field, @Nullable Bounds bounds) {
		if (bounds == null) return;
		var value = new JsonObject();
		value.addProperty("min_y", bounds.minY());
		value.addProperty("height", bounds.maxYExclusive() - bounds.minY());
		value.addProperty("logical_height", bounds.logicalHeight());
		object.add(field, value);
	}

	private static void putInterval(JsonObject object, String field, @Nullable Interval interval) {
		if (interval == null) return;
		var value = new JsonObject();
		value.addProperty("min_y", interval.minY());
		value.addProperty("max_y_exclusive", interval.maxYExclusive());
		object.add(field, value);
	}
}
