package raccoonman.reterraforged.world.worldgen.noise.module;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

import raccoonman.reterraforged.world.worldgen.noise.domain.AddWarp;
import raccoonman.reterraforged.world.worldgen.noise.domain.CensusDomain;
import raccoonman.reterraforged.world.worldgen.noise.domain.CompoundWarp;
import raccoonman.reterraforged.world.worldgen.noise.domain.DirectWarp;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domain;

/**
 * Finds the nodes that a recipe reads from more than one place, such as the hills of the badlands. A node qualifies only
 * when nothing below it remembers a position: skipping the second read of a cache would change what it answers later.
 */
final class RepeatedNoise {
    static final Noise[] NONE = {};

    private final Set<Noise> met = identities(), plain = identities(), repeated = identities();

    /** The repeated nodes of one recipe, compared by identity. Never null. */
    static Noise[] in(Noise recipe) {
        var search = new RepeatedNoise();
        search.isPlain(recipe);
        return search.repeated.isEmpty() ? NONE : search.repeated.toArray(Noise[]::new);
    }

    // The plateau, the dales and the mountains use their shape again for weirdness.
    // Only an input without positional state can skip its second evaluation. A Cache2d
    // enclosing it still reads and writes its last position normally.
    static Noise[] shapes(Noise weirdness) {
        Noise lower = shape(weirdness instanceof Threshold w ? w.lower() : weirdness);
        Noise upper = weirdness instanceof Threshold w ? shape(w.upper()) : null;
        if (lower == null && upper == null) return NONE;
        return new Noise[]{lower, upper};
    }

    private static Noise shape(Noise curve) {
        Noise input;
        if (curve instanceof Min m && m.input1() instanceof Multiply scale) input = scale.input1();
        else if (curve instanceof Map m && m.alpha() instanceof Map range && range.alpha() instanceof Clamp c) input = c.input();
        else return null;
        if (input instanceof Cache2d c) input = c.noise();
        if (input instanceof Constant) return null;
        return new RepeatedNoise().isPlain(input) ? input : null;
    }

    /** Whether a value depends on nothing but the position and the seed. Meets every node below this one. */
    private boolean isPlain(Noise node) {
        if (node instanceof Constant) return true;
        if (!met.add(node)) {
            boolean known = plain.contains(node);
            if (known) repeated.add(node);
            return known;
        }
        boolean result = switch (node) {
            case Perlin n -> true;
            case Perlin2 n -> true;
            case PerlinRidge n -> true;
            case Billow n -> true;
            case Simplex n -> true;
            case Simplex2 n -> true;
            case Cubic n -> true;
            case WorleyEdge n -> true;
            case Warp n -> this.isPlain(n.domain()) & this.isPlain(n.input());
            case Multiply n -> this.arePlain(n.input1(), n.input2());
            case Add n -> this.arePlain(n.input1(), n.input2());
            case Max n -> this.arePlain(n.input1(), n.input2());
            case Min n -> this.arePlain(n.input1(), n.input2());
            case Blend n -> this.arePlain(n.alpha(), n.lower(), n.upper());
            case Threshold n -> this.arePlain(n.input(), n.lower(), n.upper(), n.threshold());
            case Clamp n -> this.arePlain(n.input(), n.min(), n.max());
            case Map n -> this.arePlain(n.alpha(), n.from(), n.to());
            case Alpha n -> this.arePlain(n.input(), n.alpha());
            case Steps n -> this.arePlain(n.input(), n.steps(), n.slopeMin(), n.slopeMax());
            case Terrace n -> this.arePlain(n.input(), n.ramp(), n.cliff(), n.rampHeight());
            case AdvancedTerrace n -> this.arePlain(n.source(), n.modulation(), n.mask(), n.slope());
            case Gradient n -> this.arePlain(n.input(), n.lower(), n.upper(), n.strength());
            case Frequency n -> this.arePlain(n.input(), n.xFreq(), n.zFreq());
            case Invert n -> this.isPlain(n.input());
            case Abs n -> this.isPlain(n.input());
            case Power n -> this.isPlain(n.input());
            case PowerCurve n -> this.isPlain(n.input());
            case Boost n -> this.isPlain(n.input());
            case Curve n -> this.isPlain(n.input());
            case ShiftSeed n -> this.isPlain(n.input());
            case Noises.HolderHolder n -> this.isPlain(n.holder().value());
            case Erosion n -> this.isPlain(n.input());
            // This memo compares the whole position and the seed, so it never answers for another one.
            case ErosionInputCache n -> this.isPlain(n.source());
            case Cache2d n -> {
                // The nodes below a cache can qualify, the cache itself and everything above it cannot.
                this.isPlain(n.noise());
                yield false;
            }
            default -> false;
        };
        if (result) plain.add(node);
        return result;
    }

    private static Set<Noise> identities() {
        return Collections.newSetFromMap(new IdentityHashMap<>());
    }

    private boolean arePlain(Noise... nodes) {
        boolean result = true;
        for (Noise node : nodes) result &= this.isPlain(node);
        return result;
    }

    private boolean isPlain(Domain domain) {
        if (domain instanceof DirectWarp) return true;
        if (domain instanceof AddWarp n) return this.isPlain(n.input1()) & this.isPlain(n.input2());
        if (domain instanceof CompoundWarp n) return this.isPlain(n.input1()) & this.isPlain(n.input2());
        Noise distance = CensusDomain.distance(domain);
        if (distance == null) return false;
        Noise direction = CensusDomain.direction(domain);
        return direction != null ? this.arePlain(direction, distance)
            : this.arePlain(CensusDomain.mappedX(domain), CensusDomain.mappedZ(domain), distance);
    }
}
