package raccoonman.reterraforged.world.worldgen.noise.domain;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.module.AffineBox;
import raccoonman.reterraforged.world.worldgen.noise.module.AffineForm;
import raccoonman.reterraforged.world.worldgen.noise.module.AffineNoise;

/** Evaluate both axes with the original tile's common u,v coordinates, including nested domains. */
public final class AffineDomain {
    private AffineDomain() {}

    /**
     * Where the domain samples the tile: the box itself for a direct domain, otherwise a box from the lane's stack that is
     * left to the caller to put back. Unknown where there is no finite bound.
     */
    public static AffineBox warp(Domain domain, AffineBox box, int seed) {
        var work = box.work();
        if (domain instanceof DirectWarp && box.finite()) return box;
        var moved = work.box();
        long mark = work.mark();
        AffineForm x = work.form(), z = work.form();
        // Domain.getX/getZ use one rounded addition after the complete offset calculation.
        if (box.finite() && offset(domain, box, seed, x, z)) moved.set(x.plus(box.x()), z.plus(box.z()));
        else moved.unknown();
        work.release(mark);
        return moved;
    }

    /** False when there is no finite bound of both offsets. The forms then hold nothing. */
    private static boolean offset(Domain domain, AffineBox box, int seed, AffineForm x, AffineForm z) {
        var work = box.work();
        if (domain instanceof DirectWarp) {
            x.point(0);
            z.point(0);
            return true;
        }
        if (domain instanceof DomainWarp w) {
            // A visitor can replace the two mapped fields independently of the unmapped source axes.
            var distance = AffineNoise.of(w.distance(), box, seed, work.form());
            if (!distance.finite()) return false;
            AffineNoise.axes(w.mappedX(), w.mappedZ(), box, seed, x, z);
            return x.finite() && x.times(distance).finite() && z.times(distance).finite();
        }
        if (domain instanceof DirectionWarp w) {
            var angle = AffineNoise.of(w.direction(), box, seed, work.form()).times(6.2831855F);
            var distance = AffineNoise.of(w.strength(), box, seed, work.form());
            if (!angle.finite() || !distance.finite()) return false;
            // NoiseUtil.cos is a second sine lookup with a rounded binary32 phase shift.
            sine(x.set(angle)).times(distance);
            sine(z.set(angle).plus(1.5708F)).times(distance);
            return x.finite() && z.finite();
        }
        if (domain instanceof AddWarp w) {
            if (!offset(w.input1(), box, seed, x, z)) return false;
            AffineForm dx = x, dz = z;
            if (w.input1() != w.input2() && !offset(w.input2(), box, seed, dx = work.form(), dz = work.form())) return false;
            return x.plus(dx).finite() && z.plus(dz).finite();
        }
        if (domain instanceof CompoundWarp w) {
            // The inner warp moves the sampling position only. The outer offset is added to the
            // original tile by warp(), so composing two absolute coordinate maps would be wrong.
            var moved = warp(w.input1(), box, seed);
            return moved.finite() && offset(w.input2(), moved, seed, x, z);
        }
        return false;
    }

    private static AffineForm sine(AffineForm a) {
        if (!a.finite()) return a.unknown();
        if (a.lo() == a.hi()) return a.point(NoiseUtil.sin(a.lo()));
        if (a.lo() < -16 || a.hi() > 16) return a.range(-1, 1);
        double radius = Math.abs((double) a.u()) + Math.abs((double) a.v()) + a.r();
        if (radius >= 1) return a.range(-1, 1);
        // Table bins are 2*pi/4096 wide. Truncation (including negative angles), bin centering
        // and the four cardinal replacements cost at most 2.5 bins. For |a| <= 16, conversion,
        // table generation, float storage and double fit errors together cost < 0.0001.
        // |sin''| <= 1 gives the remaining Taylor error. The linear residual is independent.
        double d = Math.cos(a.c());
        return a.fit(Math.sin(a.c()), d * a.u(), d * a.v(), Math.abs(d) * a.r() + 0.5 * radius * radius + 0.004).intersect(-1, 1);
    }
}
