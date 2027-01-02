package raccoonman.reterraforged.world.worldgen.cell.terrain.volcano;

import static raccoonman.reterraforged.world.worldgen.cell.terrain.volcano.Massif.*;

/** A breached headwall over two overlapping pits. The wall and its beds are sampled at block resolution. */
final class Summit {
    private final Axis axis;
    private final int seed;
    private final float rim, side, cut, bottom, slope, wavelength;
    private final Bed[] beds;
    private final Outcrops outcrops;
    private final Axis[] chutes;

    Summit(Axis axis, int seed, float rim, boolean active) {
        this.axis = axis;
        this.seed = seed;
        this.rim = rim;
        side = roll(seed + 17) < .5f ? -1 : 1;
        cut = .235f + .095f * roll(seed + 18);
        bottom = active ? .569f : .681f;
        slope = .625f + .128f * roll(seed + 16);
        wavelength = 300 + 300 * roll(seed + 33);
        outcrops = new Outcrops(seed, rim);
        // Two disjoint caps and one broken former floor. A chute buries all three.
        float turn = .31f + .11f * roll(seed + 52);
        beds = new Bed[] {
            new Bed(new Axis(turn), .43f, .76f + .13f * roll(seed + 53), 5 + 5 * roll(seed + 54),
                -.084f, 5 + 4 * roll(seed + 55)),
            new Bed(new Axis(turn + .46f), .46f, .61f + .12f * roll(seed + 56), 15 + 10 * roll(seed + 57),
                .12f, 6 + 3 * roll(seed + 58)),
            new Bed(new Axis(turn + .085f), .49f, .47f, 10 + 4 * roll(seed + 59),
                .047f, Math.min(19, .145f * rim))
        };
        chutes = new Axis[3 + (int) (4 * roll(seed + 78))];
        for (int i = 0; i < chutes.length; i++) {
            chutes[i] = new Axis(.09f + .82f * (i + .21f + .58f * roll(seed + 90 + i)) / chutes.length);
        }
    }

    /** A tilted contact, confined to its own patch of exposed headwall. */
    private record Bed(Axis direction, float edge, float level, float thickness, float dip, float retreat) {
        float setback(float x, float z, float distance, float y, float base, float rise, float grade) {
            float along = direction.along(x, z);
            if (along < edge * distance) return 0;
            float arc = smooth(edge, edge + .19f, along / distance);
            float top = base + level * rise + dip * direction.across(x, z);
            float ledge = retreat * arc;
            return ledge * Math.clamp((top - y) / (thickness + grade * ledge), 0, 1);
        }
    }

    private static float lower(float a, float b, float span) {
        float overlap = Math.max(0, span - Math.abs(a - b));
        return Math.min(a, b) - .25f * overlap * overlap / span;
    }

    private float bend(float x) {
        float turn = (float) StrictMath.sin((x - 1) * rim * (2 * Math.PI / wavelength));
        return .14f * wave(x, 0, seed + 20, .78f) + smooth(.9f, 2.7f, x)
            * (.35f * side * turn + .16f * x * wave(x, .4f, seed + 75, .218f));
    }

    float transition(float dx, float dz, float distance) {
        float border = 1.29f * rim + Math.min(63, .44f * rim) * wave(dx, dz, seed + 77, .0047f);
        float slot = axis.along(dx, dz) / rim;
        float breach = smooth(.65f, 1.3f, slot) * lobe((axis.across(dx, dz) / rim - bend(slot)) / .8f);
        return smooth(border - .28f * rim * breach, border + .83f * rim, distance);
    }

    Axis outlet() {
        float b = bend(1.2f);
        float len = distance(1.2f, b);
        return new Axis((1.2f * axis.x() - b * axis.z()) / len, (1.2f * axis.z() + b * axis.x()) / len);
    }

    float shape(float dx, float dz, float radius, float peak, float flank) {
        float x = axis.along(dx, dz) / rim, z = axis.across(dx, dz) / rim;
        float d = distance(x, z);
        float reach = Math.min(.34f * radius, rim + 520);
        if (d > 2.3f && d * rim > reach && (x <= .06f || x * rim >= .295f * radius)) return flank;
        float cross = .92f * z - bend(x);
        float across = cross / (.38f + .24f * Math.max(0, x));
        float scar = lobe(across) * smooth(.06f, .88f, x)
            * (1 - smooth(.052f, .295f, x * rim / radius));
        float exposed = flank - cut * scar;
        // A surviving buttress in the breach diverts the younger flow.
        exposed += .065f * lobe((x - 4.05f) / .78f) * lobe(cross / .34f);
        if (d > .38f && d * rim < reach) {
            float shoulder = (1 - smooth(reach * .84f, reach, d * rim)) * smooth(.38f, .81f, d);
            float rock = outcrops.height(dx, dz, d * rim);
            if (scar > 0) rock += section(x * rim, across, scar, exposed * peak, peak);
            exposed += shoulder * rock / Math.max(460, peak);
        }
        if (d > 2.3f) return exposed;

        float a = x + .073f * wave(x, z, seed + 21, .60f);
        float b = z + .064f * wave(x, z, seed + 23, .54f);
        float primary = distance((a + .16f) * 1.04f, (b - .095f * side) * 1.28f);
        float second = distance((a - .56f) * 1.42f, (b + .22f * side) * 1.85f);
        float wall = lower(primary, second, .28f);
        float unit = 1 / Math.max(520, peak);
        float notch = lobe((z - .26f * side) / .28f) * lobe((x + .97f) / .46f);
        exposed += unit * (12 * wave(x, z, seed + 35, .38f) - 19 * notch) * lobe((wall - .94f) / .74f);
        float chute = 0;
        for (Axis channel : chutes) {
            float along = channel.along(x, z);
            if (along <= .13f) continue;
            float width = .12f + .26f * (1 - smooth(.23f, 1, wall));
            float offset = channel.across(x, z) + .084f * wave(x, z, seed + 81, .64f);
            float v = Math.max(0, 1 - distance(offset, .017f) / width);
            chute = Math.max(chute, v * smooth(.13f, .42f, along));
        }

        float run = lower(distance(x + .17f, z - .11f * side),
            .12f + distance(x - .54f, z + .22f * side), .19f);
        float scree = run * rim * slope + 3.8f * wave(dx, dz, seed + 82, .014f)
            + 1.2f * wave(dx, dz, seed + 83, .057f) + 22 * chute * lobe((wall - .51f) / .41f);
        float apron = bottom * peak + scree * Math.min(1, peak / (rim * 2.6f));
        float width = Math.min(.57f * rim, 35 + 33 * smooth(-.72f, .64f, wave(x, z, seed + 84, .37f)));
        float depth = (1 - wall) * rim + Math.min(22, rim * .18f) * chute;
        float grade = (.995f - bottom) * peak / width;
        float pit = 1.04f * peak - depth * grade;
        if (d > .12f && pit < 1.08f * peak) {
            float intact = Math.min(1, rim / 125) * (1 - smooth(.03f, .65f, chute)) * smooth(.12f, .43f, d);
            float base = bottom * peak, rise = peak - base;
            for (Bed bed : beds) {
                float setback = bed.setback(x * rim, z * rim, d * rim, pit, base, rise, grade);
                pit += grade * setback * intact;
            }
        }
        pit = -lower(-apron, -pit, .023f * peak);
        float rough = wave(dx + .41f * pit, dz - .29f * pit, seed + 85, .066f);
        pit += 1.7f * rough * smooth(apron, apron + 8, pit);
        float height = lower(exposed, pit / peak, .013f);
        return exposed + (height - exposed) * (1 - smooth(1.86f, 2.30f, d));
    }

    // Only the cut sides of the breach expose these three contacts. The lowest one crops
    // out again farther downhill on the other side of a long scree chute.
    private float section(float along, float across, float scar, float y, float peak) {
        float sidewall = smooth(.06f, .32f, scar) * smooth(.09f, .31f, Math.abs(across));
        if (sidewall == 0) return 0;
        float chips = wave(along, across * rim, seed + 241, .075f);
        float intact = wave(along, across * rim, seed + 242, .012f);
        float layer = y + 2.3f * intact + 1.1f * chips;
        float step;
        if (across > 0) {
            float upper = layer - .84f * peak + .073f * (along - 1.3f * rim);
            float lower = layer - .64f * peak - .046f * (along - 2.9f * rim);
            step = contact(upper, 8, 7) * lobe((along - 1.35f * rim) / (.81f * rim))
                + contact(lower, 21, 4) * lobe((along - 2.94f * rim) / (.73f * rim));
        } else {
            float middle = layer - .735f * peak + .066f * (along - 1.87f * rim);
            step = contact(middle, 14, 8) * lobe((along - 1.85f * rim) / (1.1f * rim));
        }
        return sidewall * (step * smooth(-.62f, .24f, intact) + 1.45f * chips + 2.5f * intact);
    }

    private static float contact(float above, float thickness, float height) {
        return height * smooth(-thickness, 0, above) * (1 - smooth(0, 1.6f * thickness, above));
    }
}
