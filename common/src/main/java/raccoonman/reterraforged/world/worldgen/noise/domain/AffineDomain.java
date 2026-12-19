package raccoonman.reterraforged.world.worldgen.noise.domain;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.module.AffineNoise;
import raccoonman.reterraforged.world.worldgen.noise.module.RAA2D;
import raccoonman.reterraforged.world.worldgen.noise.module.RAA2D.Box;

import static raccoonman.reterraforged.world.worldgen.noise.module.RAA2D.UNKNOWN;
import static raccoonman.reterraforged.world.worldgen.noise.module.RAA2D.point;

/** Evaluate both axes with the original tile's common u,v coordinates, including nested domains. */
public final class AffineDomain {
    private static final RAA2D SINE = new RAA2D(-1, 1);

    private AffineDomain() {}

    public static Box warp(Domain domain, Box box, int seed) {
        if (!valid(box)) return failed(box);
        if (domain instanceof DirectWarp) return box;
        // Domain.getX/getZ use one rounded addition after the complete offset calculation.
        return add(box, offset(domain, box, seed));
    }

    private static boolean valid(Box b) {
        return b != null && b.work() != null && b.x().finite() && b.z().finite();
    }

    private static Box failed(Box box) {
        return new Box(UNKNOWN, UNKNOWN, box == null ? null : box.work());
    }

    private static Box pair(Box box, RAA2D x, RAA2D z) {
        return x.finite() && z.finite() ? new Box(x, z, box.work()) : failed(box);
    }

    private static Box add(Box a, Box b) {
        if (!valid(a) || !valid(b)) return failed(a);
        return pair(a, a.x().plus(b.x()), a.z().plus(b.z()));
    }

    private static Box offset(Domain domain, Box box, int seed) {
        if (domain instanceof DirectWarp) return new Box(point(0), point(0), box.work());
        if (domain instanceof DomainWarp w) {
            // A visitor can replace the two mapped fields independently of the unmapped source axes.
            var distance = AffineNoise.of(w.distance(), box, seed);
            if (!distance.finite()) return failed(box);
            var dx = AffineNoise.of(w.mappedX(), box, seed);
            if (!dx.finite()) return failed(box);
            var dz = w.mappedX() == w.mappedZ() ? dx : AffineNoise.of(w.mappedZ(), box, seed);
            return pair(box, dx.times(distance), dz.times(distance));
        }
        if (domain instanceof DirectionWarp w) {
            var angle = AffineNoise.of(w.direction(), box, seed).times(6.2831855F);
            var distance = AffineNoise.of(w.strength(), box, seed);
            if (!angle.finite() || !distance.finite()) return failed(box);
            // NoiseUtil.cos is a second sine lookup with a rounded binary32 phase shift.
            return pair(box, sine(angle).times(distance), sine(angle.plus(point(1.5708F))).times(distance));
        }
        if (domain instanceof AddWarp w) {
            var a = offset(w.input1(), box, seed);
            if (!valid(a)) return a;
            return add(a, w.input1() == w.input2() ? a : offset(w.input2(), box, seed));
        }
        if (domain instanceof CompoundWarp w) {
            // The inner warp moves the sampling position only. The outer offset is added to the
            // original tile by warp(), so composing two absolute coordinate maps would be wrong.
            var moved = warp(w.input1(), box, seed);
            return valid(moved) ? offset(w.input2(), moved, seed) : moved;
        }
        return failed(box);
    }

    private static RAA2D sine(RAA2D a) {
        if (!a.finite()) return UNKNOWN;
        if (a.lo() == a.hi()) return point(NoiseUtil.sin(a.lo()));
        if (a.lo() < -16 || a.hi() > 16) return SINE;
        double radius = Math.abs((double) a.u()) + Math.abs((double) a.v()) + a.r();
        if (radius >= 1) return SINE;
        // Table bins are 2*pi/4096 wide. Truncation (including negative angles), bin centering
        // and the four cardinal replacements cost at most 2.5 bins. For |a| <= 16, conversion,
        // table generation, float storage and double fit errors together cost < 0.0001.
        // |sin''| <= 1 gives the remaining Taylor error. The linear residual is independent.
        double d = Math.cos(a.c());
        return RAA2D.fit(Math.sin(a.c()), d * a.u(), d * a.v(),
            Math.abs(d) * a.r() + 0.5 * radius * radius + 0.004).intersect(SINE);
    }
}
