package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import com.google.gson.JsonObject;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialRunoffProfile;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionForcing;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionOverrides;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseRules;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EpochDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NativeStrata;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeltas;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverPieces;

/** Export/world identity names shaping settings; each committed landmass retains its own preparation quality. */
public final class CanonicalSettingsFingerprint {
    public static final int VERSION = 1;

    private CanonicalSettingsFingerprint() {}

    /** Production's identity (forcing {@link ErosionForcing#PRODUCTION}). */
    public static ArtifactFingerprint of(FluvialErosionSettings settings) {
        return of(settings, ErosionForcing.PRODUCTION);
    }

    /**
     * Production's forcing is identified by PROD_ALGORITHM_VERSION, so its identity is the one of the build before it; any other
     * forcing is named, so a control run's landmasses are never recalled for production's.
     */
    public static ArtifactFingerprint of(FluvialErosionSettings settings, ErosionForcing forcing) {
        return of(settings, forcing, ErosionOverrides.PRODUCTION);
    }

    /** The frozen settings preimage is extended when forcing, overrides or the runoff profile select different inputs. */
    public static ArtifactFingerprint of(FluvialErosionSettings settings, ErosionForcing forcing, ErosionOverrides overrides) {
        return of(settings, forcing, overrides, NativeStrata.Model.active());
    }

    /**
     * The identity a sealed world whose record names {@code producer} carries for these settings, or null when this build opens no
     * world of that producer. Development builds between the release 0.0.9 and producer 26 also wrote 25; their rules, and with them
     * this identity, were others, so number and identity only fit together.
     */
    public static @Nullable ArtifactFingerprint ofWorld(FluvialErosionSettings settings, int producer) {
        return switch (producer) {
            case StoredFormFiles.WATERFALLS_PROD_ALGORITHM_VERSION, StoredFormFiles.ICE_SHORE_PROD_ALGORITHM_VERSION -> of(settings);
            case StoredFormFiles.SOFT_WATERS_PROD_ALGORITHM_VERSION, StoredFormFiles.OPEN_MOUTHS_PROD_ALGORITHM_VERSION,
                StoredFormFiles.FINER_RIVERS_PROD_ALGORITHM_VERSION -> {
                validate(settings);
                yield ReleasedSettingsFingerprint.ofFinerRivers(settings);
            }
            case StoredFormFiles.RIVER_PLAN_PROD_ALGORITHM_VERSION -> ReleasedSettingsFingerprint.ofRiverPlan(settings);
            case StoredFormFiles.POOL_LIPS_PROD_ALGORITHM_VERSION -> ReleasedSettingsFingerprint.ofPoolLips(settings);
            case StoredFormFiles.RIVER_KINDS_PROD_ALGORITHM_VERSION -> ReleasedSettingsFingerprint.ofRiverKinds(settings);
            case StoredFormFiles.COMPACT_FILES_PROD_ALGORITHM_VERSION, StoredFormFiles.RIVER_DELTAS_PROD_ALGORITHM_VERSION ->
                ReleasedSettingsFingerprint.ofRiverDeltas(settings);
            case StoredFormFiles.NATURAL_RIVERS_PROD_ALGORITHM_VERSION -> ReleasedSettingsFingerprint.ofNaturalRivers(settings);
            case StoredFormFiles.BANK_AND_LAKE_PROD_ALGORITHM_VERSION -> ReleasedSettingsFingerprint.of(settings);
            default -> null;
        };
    }

    private static void validate(FluvialErosionSettings settings) {
        FluvialSettingDescriptor.validate(settings).ifPresent(error -> { throw new IllegalArgumentException(error); });
    }

    static ArtifactFingerprint of(FluvialErosionSettings settings, ErosionForcing forcing, ErosionOverrides overrides,
            NativeStrata.Model model) {
        validate(settings);
        var bytes = ByteBuffer.allocate(40);
		bytes.putInt(0x52544653).putInt(VERSION).putInt(FluvialInputFingerprint.publicParametersVersion(forcing));
        bytes.putDouble(settings.erosionStrength).putDouble(settings.valleyWidth).putDouble(settings.lakeAmount);
        bytes.putInt(settings.evolutionSeed);
        String suffix = forcing == ErosionForcing.PRODUCTION ? "" : "erosionForcing=" + forcing.name();
		if (forcing == ErosionForcing.PRODUCTION) {
			suffix = "round6=" + settings.landscapeAge + "/" + settings.sedimentTicks + "/" + settings.meanderTicks
				+ "/" + settings.historyTicks + "/" + settings.densityTicks + "\n";
		}
        if (!overrides.values().isEmpty()) {
            JsonObject changed = new JsonObject();
            overrides.values().forEach(changed::addProperty);
            suffix += changed;
        }
        if (settings.runoffProfile != FluvialRunoffProfile.LEGACY) {
            suffix += "\nrunoffProfile=" + settings.runoffProfile.getSerializedName();
        }
        JsonObject shaping = forcing == ErosionForcing.PRODUCTION ? modelOverrides(model) : controlOverrides();
        if (shaping.size() != 0) suffix += "\nstrata=" + shaping;
        if (suffix.isEmpty()) return ArtifactFingerprint.hash(bytes.array());
        byte[] extra = suffix.getBytes(StandardCharsets.UTF_8);
        return ArtifactFingerprint.hash(ByteBuffer.allocate(bytes.capacity() + extra.length).put(bytes.array()).put(extra).array());
    }

    /**
     * Rock constants are named where they differ from those of the original Bk0 producer. The river rules are always named, also once
     * their switches are gone: without them the identity would again be the one of an earlier release. A river piece is named where it
     * is on.
     */
    public static JsonObject modelOverrides(NativeStrata.Model model) {
        JsonObject changed = new JsonObject();
        if (model.hardRate() != 0.20) changed.addProperty("hardRate", model.hardRate());
        if (model.weakRetreat()) changed.addProperty("weakRetreat", true);
        if (!model.sideCut().equals("LEGACY")) changed.addProperty("sideCut", model.sideCut());
        if (!model.layered()) changed.addProperty("layeredIncision", false);
        changed.addProperty("naturalCourses", CourseRules.enabled());
        changed.addProperty("naturalReceivers", EpochDrainage.naturalReceivers());
        changed.addProperty("riverDeltas", RiverDeltas.enabled());
        return riverPieces(changed);
    }

    /** Controls can opt into the same pieces without opting into production's strata and course rules. */
    public static JsonObject controlOverrides() { return riverPieces(new JsonObject()); }

    private static JsonObject riverPieces(JsonObject changed) {
        for (var piece : RiverPieces.values()) if (piece.on()) changed.addProperty(piece.key(), true);
        if (RiverPieces.guidedJoins()) changed.addProperty("guidedJoins", true);
        if (RiverPieces.headHollows()) changed.addProperty("headHollows", true);
        if (RiverPieces.riffleFronts()) changed.addProperty("riffleFronts", true);
        if (RiverPieces.looseBanks()) changed.addProperty("looseBanks", true);
        if (RiverPieces.lakeRidges()) changed.addProperty("lakeRidges", true);
        if (RiverPieces.MIDDLE_BARS.on()) changed.addProperty("variedBars", true);
        return changed;
    }
}
