package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Objects;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativeAdaptivePlacementBase.Layout;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SurfaceView;

/**
 * Identity of one FULL placement view, before composition. SurfaceView includes the
 * terrain, sampler, epoch/rights, overlay, marker, stage, layout and slot generation.
 * Capture at the same barrier as the renderer, which snapshots its filter settings.
 * A null arithmetic snapshot admits renderer evidence only.
 */
record FiniteProofKey(SurfaceView.Key surface, Layout layout, String ownership,
                      @Nullable Inputs inputs, int proofVersion) {
    static final int VERSION = 1;

    // Advance for any change to brush, modifier, droplet, smoothing or coastal arithmetic.
    static String filterVersion() {
        return "placement-full/erosion-r4-mod15-smooth120-coast32/v1";
    }

    FiniteProofKey {
        Objects.requireNonNull(surface);
        Objects.requireNonNull(layout);
        if (surface.layer() != SurfaceView.Layer.FILTERED || surface.unit() != SurfaceView.Unit.NORMALIZED_FLOAT
                || !surface.context().layout().equals(layout.toString())
                || surface.context().halo() != layout.blocks().border() || ownership.isBlank()) {
            throw new IllegalArgumentException("Expected the filtered core and its exact padded layout");
        }
    }

    static FiniteProofKey capture(SurfaceView.Key surface, Layout layout, String ownership, GeneratorContext context) {
        return new FiniteProofKey(surface, layout, ownership, Inputs.capture(context), VERSION);
    }

    /** Diagnostic digest only. Cache comparisons use the entire record and the live lease. */
    String fingerprint() {
        return ArtifactFingerprint.hashUtf8(toString()).value();
    }

    record Inputs(int drops, int lifetime, float volume, float velocity, float erosion, float deposition,
                  int iterations, float radius, float smoothing, int units, int waterY,
                  float deep, float shallow, float coast, float inland, float frequency, float shoreDepth,
                  boolean profile, boolean unclamped, int types, boolean boundedStrength, String strengths) {
        static Inputs capture(GeneratorContext context) {
            var e = context.preset.filters().erosion;
            var s = context.preset.filters().smoothing;
            var map = context.generator.getHeightmap();
            var p = map.controlPoints();
            var table = new StringBuilder();
            int[] size = {0};
            boolean[] bounded = {true};
            TerrainType.forEach(t -> {
                float c = t.erosionModifier();
                bounded[0] &= t.getId() == size[0] && c >= 0.25F && c <= 1.0F;
                size[0]++;
                table.append(t.getId()).append('/').append(t.getName()).append('/')
                    .append(Float.floatToRawIntBits(c)).append('\n');
            });
            return new Inputs(e.dropletsPerChunk, e.dropletLifetime, e.dropletVolume, e.dropletVelocity,
                e.erosionRate, e.depositeRate, s.iterations, s.smoothingRadius, s.smoothingRate,
                map.levels().worldHeight, map.levels().waterY, p.deepOcean, p.shallowOcean, p.coast, p.inland,
                map.terrainFrequency(), map.shoreDepth(), map.coastalProfile() != null, map.unclampedSeabed(),
                size[0], bounded[0], ArtifactFingerprint.hashUtf8(table.toString()).value());
        }

        // Terrain types are immutable after registration. The registry is append-only.
        boolean current(Heightmap map, FilterSettings settings) {
            var p = map.controlPoints();
            var e = settings.erosion;
            var s = settings.smoothing;
            return TerrainType.get(types) == TerrainType.NONE
                && units == map.levels().worldHeight && waterY == map.levels().waterY
                && deep == p.deepOcean && shallow == p.shallowOcean && coast == p.coast && inland == p.inland
                && drops == e.dropletsPerChunk && lifetime == e.dropletLifetime && volume == e.dropletVolume
                && velocity == e.dropletVelocity && erosion == e.erosionRate
                && Float.compare(deposition, e.depositeRate) == 0 && iterations == s.iterations
                && radius == s.smoothingRadius && smoothing == s.smoothingRate;
        }
    }
}
