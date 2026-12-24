package raccoonman.reterraforged.world.worldgen.noise.domain;

import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

/** Package access to the actual post-visitor fields used by the native domains. */
public final class CensusDomain {
    private CensusDomain() {}

    public static Noise mappedX(Domain d) {
        return d instanceof DomainWarp w ? w.mappedX() : null;
    }

    public static Noise mappedZ(Domain d) {
        return d instanceof DomainWarp w ? w.mappedZ() : null;
    }

    public static Noise direction(Domain d) {
        return d instanceof DirectionWarp w ? w.direction() : null;
    }

    public static Noise distance(Domain d) {
        if (d instanceof DomainWarp w) return w.distance();
        return d instanceof DirectionWarp w ? w.strength() : null;
    }
}
