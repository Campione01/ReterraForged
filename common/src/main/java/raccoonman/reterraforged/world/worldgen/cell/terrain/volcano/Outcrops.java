package raccoonman.reterraforged.world.worldgen.cell.terrain.volcano;

import static raccoonman.reterraforged.world.worldgen.cell.terrain.volcano.Massif.*;

/** Isolated crags and dykes on the upper cone. Only their own footprints displace the ash. */
final class Outcrops {
    private final Crag[] crags;
    private final Rib[] ribs;
    private final int seed;
    private final float extent;

    Outcrops(int seed, float rim) {
        this.seed = seed;
        float scale = Math.min(1, rim / 90);
        crags = new Crag[6 + (int) (9 * roll(seed + 500))];
        for (int i = 0; i < crags.length; i++) {
            int k = seed + 1500 + i * 13;
            Axis normal = new Axis(roll(k));
            float range = rim + scale * (18 + 290 * roll(k + 1));
            float tilt = (float) StrictMath.tan((5 + roll(k + 2) * 15) * Math.PI / 180);
            crags[i] = new Crag(normal, range, scale * (10 + 35 * roll(k + 3)),
                (3 + 6 * roll(k + 4)) * scale, roll(k + 5) < .5f ? tilt : -tilt);
        }
        ribs = new Rib[4 + (int) (5 * roll(seed + 501))];
        for (int i = 0; i < ribs.length; i++) {
            int k = seed + 1800 + i * 17;
            float first = rim + scale * (6 + 167 * roll(k + 1));
            float length = scale * (30 + 220 * roll(k + 2));
            ribs[i] = new Rib(new Axis(roll(k)), first, length, scale * (4 + 12 * roll(k + 3)),
                scale * (2 + 6 * roll(k + 4)), .62f * (roll(k + 5) - .5f),
                (.10f + .12f * roll(k + 6)) * (roll(k + 7) < .5f ? -1 : 1));
        }
        extent = rim + 492 * scale + 5;
    }

    float height(float x, float z, float r) {
        if (r >= extent) return 0;
        float rock = 0;
        for (Crag crag : crags) rock = Math.max(rock, crag.relief(x, z, seed));
        for (Rib rib : ribs) rock = Math.max(rock, rib.relief(x, z, seed));
        return rock;
    }

    private record Crag(Axis normal, float range, float half, float height, float tilt) {
        float relief(float x, float z, int seed) {
            float along = normal.across(x, z);
            if (Math.abs(along) >= half) return 0;
            float down = normal.along(x, z) - range - along * tilt;
            if (down < -19 || down > 40) return 0;
            float joint = wave(x, z, seed + 1, .038f);
            float edge = down + 1.65f * joint;
            float shelf = smooth(-1 - 2 * height, -1, edge) * (1 - smooth(-1, 1.45f, edge));
            float tail = smooth(0, 3, edge) * (1 - smooth(3, 3 + 4 * height, edge));
            float toes = .39f + .18f * wave(x, z, seed + 2, .13f);
            return height * (1 - smooth(.51f, 1, Math.abs(along) / half))
                * (shelf * (.91f + .14f * joint) + tail * toes);
        }
    }

    private record Rib(Axis normal, float first, float length, float width, float height, float drift, float bend) {
        float relief(float x, float z, int seed) {
            float t = (normal.along(x, z) - first) / length;
            if (t <= 0 || t >= 1) return 0;
            float offset = normal.across(x, z) - length * t * (drift + 4 * bend * (1 - t));
            if (Math.abs(offset) >= 1.55f * width) return 0;
            float joint = wave(x, z, seed + 3, .014f);
            float across = (offset / width + .28f * joint) / (.96f + .24f * joint);
            float broken = .77f + .27f * joint + .18f * wave(x, z, seed + 4, .055f);
            return height * broken * lobe(across) * smooth(0, .19f, t) * (1 - smooth(.62f, 1, t));
        }
    }
}
