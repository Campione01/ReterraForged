package raccoonman.reterraforged.world.worldgen.cell.terrain.volcano;

import raccoonman.reterraforged.world.worldgen.noise.module.Simplex;

// Follows StratovolcanoFeature.java c2ad2d5e, MIT, FreeTerraForged Contributors.
final class Massif {
    // All displacements, including the drainage grid, use the original model's block units.
    final Massif model;
    final float scale;
    final VolcanoField.Vent vent;
    final boolean active;
    final float radius;
    final boolean marine;
    final float peak, erosion, detail;
    private final float aspect;
    private final Axis axis;
    private final Summit summit;
    final Spur[] spurs;

    Massif(int x, int z, int seed, float radius, boolean marine, float peak, VolcanoField.Shape shape) {
        model = this;
        scale = 1;
        this.radius = radius;
        this.marine = marine;
        this.peak = peak;
        active = roll(seed + 3) < shape.live();
        float rim = radius * (active ? .036f + .016f * roll(seed + 4) : .026f + .014f * roll(seed + 4));
        vent = new VolcanoField.Vent(x, z, seed, rim);
        erosion = shape.erosion();
        aspect = .91f + .08f * roll(seed + 6);
        axis = new Axis(roll(seed + 7));
        detail = shape.detail() ? smooth(1.05f, 2.8f, shape.baseRadius() / 1920) : 0;

        float breach = roll(seed + 5);
        Axis scar = new Axis(breach);
        summit = new Summit(scar, seed, rim, active);

        boolean remnant = roll(seed + 70) < shape.remnant();
        var sides = new Spur[MOST_CONES + 1];
        int count = shape.cones() > 0 ? cones(seed, shape.cones(), sides) : 0;
        if (remnant) sides[count++] = new Spur(new Axis(roll(seed + 110)), .82f, .47f, .31f, seed + 310, true);
        spurs = java.util.Arrays.copyOf(sides, count);
    }

    static final int MOST_CONES = 6;

    /**
     * Side vents open along a fissure through the mountain, on either flank, and seldom away from it. Most stay small. Their feet never
     * cross, so no two of them add up to more than the summit, where alone the height is measured against the world's top.
     */
    private static int cones(int seed, float height, Spur[] found) {
        float fissure = roll(seed + 140);
        int wanted = 1 + (int) (MOST_CONES * roll(seed + 141)), count = 0;
        for (int i = 0; i < 4 * MOST_CONES && count < wanted; i++) {
            int key = seed + 144 + 5 * i;
            float stray = roll(key + 1) - .5f;
            float turn = fissure + (roll(key) < .5f ? 0 : .5f) + stray * (roll(key + 2) < .75f ? .07f : .5f);
            float size = roll(key + 3);
            var cone = new Spur(new Axis(turn), .36f + .44f * roll(key + 4), .07f + .095f * size * size, seed + 300 + count, height);
            boolean free = true;
            for (int j = 0; j < count; j++) free &= cone.clear(found[j]);
            if (free) found[count++] = cone;
        }
        return count;
    }


    Massif(Massif model, float scale) {
        this.model = model;
        this.scale = scale;
        var v = model.vent;
        vent = new VolcanoField.Vent(v.x(), v.z(), v.seed(), v.rim() * scale);
        radius = model.radius * scale;
        peak = model.peak * scale;
        active = model.active;
        marine = model.marine;
        erosion = model.erosion;
        detail = model.detail;
        aspect = model.aspect;
        axis = model.axis;
        summit = model.summit;
        spurs = model.spurs;
    }

    record Axis(float x, float z) {
        Axis(float turn) {
            this((float) StrictMath.cos(turn * 2 * Math.PI), (float) StrictMath.sin(turn * 2 * Math.PI));
        }

        float along(float a, float b) { return a * x + b * z; }
        float across(float a, float b) { return b * x - a * z; }
    }

    static float roll(int key) {
        key = (key ^ key >>> 16) * 0x7feb352d;
        key = (key ^ key >>> 15) * 0x846ca68b;
        return ((key ^ key >>> 16) >>> 8) * 0x1p-24f;
    }

    static float smooth(float from, float to, float v) {
        float t = Math.clamp((v - from) / (to - from), 0f, 1f);
        return t * t * (3 - 2 * t);
    }

    static float distance(float x, float z) {
        return (float) StrictMath.sqrt(x * x + z * z);
    }

    static float wave(float x, float z, int key, float rate) {
        return Simplex.sample(x * rate, z * rate, key);
    }

    static float lobe(float t) {
        float q = Math.max(0, 1 - t * t);
        return q * q;
    }

    /** Integral of the diminishing fall from the high cone to its apron, in shares of the total rise. */
    private float profile(float run) {
        float q = 1 - run;
        float foot = marine ? -.065f : .036f;
        float p = Math.max(0, q);
        return foot + (1 - foot) * (.29f * q + p * p * (.12f + .59f * p));
    }

    // On the crest the breach cuts downwards and the pit takes a smooth minimum.
    // Only the rim noise, one outcrop and a contact in the breach can add height.
    float crestBound(float distance) {
        float run = Math.min(0, (distance * aspect - vent.rim()) / (.75f * radius));
        return peak * profile(run) + 40 * Math.min(1, peak / 460);
    }

    float surface(float dx, float dz) {
        int s = vent.seed();
        float x = dx / radius, z = dz / radius;
        float r = distance(x, z);
        float u = distance(axis.along(x, z) * aspect, axis.across(x, z) / aspect);
        float span = .838f + .055f * wave(x, z, s + 2, 1.12f) + .022f * wave(x, z, s + 3, 2.37f);
        float run = (u - vent.rim() / radius) / span;
        float rise = profile(run);

        if (r < .37f) rise = summit.shape(dx, dz, radius, peak, rise);
        for (Spur spur : spurs) rise += spur.relief(x, z);
        return peak * rise;
    }

    /** A side cone or the remnant of an older range. Offset and width in shares of the radius, height in shares of the rise. */
    record Spur(Axis axis, float offset, float width, float height, int seed, boolean remnant) {
        // The widest cone lies between .17 and .99 of the radius: clear of the summit and inside the foot.
        // Small cones are heaps of cinder and steeper than large ones, or the gullies of the flank would swallow them.
        Spur(Axis axis, float offset, float width, int seed, float height) {
            this(axis, offset, width, height * (.075f + 1.1f * width), seed, false);
        }

        // The warp of the outline can carry a foot a ninth beyond its width.
        boolean clear(Spur other) {
            float dx = axis.x * offset - other.axis.x * other.offset, dz = axis.z * offset - other.axis.z * other.offset;
            return distance(dx, dz) >= 1.12f * (width + other.width);
        }

        float relief(float x, float z) {
            float a = (axis.along(x, z) - offset) / width;
            float b = axis.across(x, z) / width;
            if (a * a + b * b >= 1.44f) return 0;
            if (remnant) {
                float d = distance(1.4f * a + .16f * wave(a, b, seed, 1.7f), b);
                float ribs = wave(a, b, seed + 1, 3.2f) + .31f * wave(a, b, seed + 2, 10);
                return height * lobe(d) * (.87f + .26f * ribs);
            }
            float r = distance(a, b);
            float warped = r * (1 + .10f * wave(a, b, seed, 2.4f));
            float cone = Math.max(0, 1 - warped);
            float notch = distance(a - .035f, b + .018f) / .14f;
            float cut = 0;
            if (roll(seed + 5) < .5f) {
                float cross = b - .45f * (roll(seed + 6) - .5f) * a - .04f * wave(a, 0, seed + 7, 2);
                cut = smooth(.01f, .15f, a) * (1 - smooth(.19f, .76f, a)) * lobe(cross / (.11f + .31f * Math.max(0, a)));
            }
            return height * (cone * cone * (1 + .57f * warped) - .23f * lobe(notch) - .26f * cut);
        }
    }

    /** The vent is below the notch. Its first step follows the scar, even if the rim itself is closed. */
    Axis outlet() {
        return summit.outlet();
    }

    float transition(float x, float z, float distance) {
        if (distance >= 2.85f * vent.rim()) return 1;
        return summit.transition(x, z, distance);
    }
}
