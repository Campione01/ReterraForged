package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import com.google.gson.JsonObject;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionForcing;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionOverrides;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;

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

    /** Algorithm 9 identifies the production values; only departures are appended to the settings identity. */
    public static ArtifactFingerprint of(FluvialErosionSettings settings, ErosionForcing forcing, ErosionOverrides overrides) {
        FluvialSettingDescriptor.validate(settings).ifPresent(error -> { throw new IllegalArgumentException(error); });
        var bytes = ByteBuffer.allocate(40);
        bytes.putInt(0x52544653).putInt(VERSION).putInt(FluvialInputFingerprint.PUBLIC_PARAMETERS_VERSION);
        bytes.putDouble(settings.erosionStrength).putDouble(settings.valleyWidth).putDouble(settings.lakeAmount);
        bytes.putInt(settings.evolutionSeed);
        String suffix = forcing == ErosionForcing.PRODUCTION ? "" : "erosionForcing=" + forcing.name();
        if (!overrides.values().isEmpty()) {
            JsonObject changed = new JsonObject();
            overrides.values().forEach(changed::addProperty);
            suffix += changed;
        }
        if (suffix.isEmpty()) return ArtifactFingerprint.hash(bytes.array());
        byte[] extra = suffix.getBytes(StandardCharsets.UTF_8);
        return ArtifactFingerprint.hash(ByteBuffer.allocate(bytes.capacity() + extra.length).put(bytes.array()).put(extra).array());
    }
}
