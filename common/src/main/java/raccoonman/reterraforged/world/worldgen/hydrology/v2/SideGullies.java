package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Arc coordinates give a groove its neighbours without walking the river or storing a channel. */
final class SideGullies {
    private static final int PERIOD = 190;
    private SideGullies() {}

    private static int mix(int x) {
        x ^= x >>> 16;
        x *= 0x7feb352d;
        x ^= x >>> 15;
        return x * 0x846ca68b;
    }

    // Three to six axes, 11..20 apart before the individual offsets. Even at the
    // closest group centres the two longest groups leave more than 60 clear blocks.
    static double cut(int seed, double along, double edge, double apronEnd, double rise, double relief) {
        if (relief <= 20 || edge <= 10 || apronEnd <= 10) return 0;
        double u = along + (seed & 255);
        int group = (int) Math.floor(u / PERIOD);
        double place = u - (group + 0.5) * PERIOD;
        if (Math.abs(place) > 61) return 0;
        int h = mix(seed ^ group * 0x9e3779b9);
        int count = 3 + (h & 3);
        double pitch = 11 + (h >>> 2 & 255) * (9.0 / 255);
        double first = (h >>> 10 & 15) - 7.5 - (count - 1) * pitch * 0.5;
        double lane = (place - first) / pitch;
        int i = (int) Math.floor(lane + 0.5);
        if (i < 0 || i >= count) return 0;
        double side = (lane - i) * pitch;
        int pair = (h >>> 14 & 7);
        boolean branch = pair + 1 < count && (i == pair || i == pair + 1);
        if (!branch && Math.abs(side) > 3) return 0;
        // Measure length up the slope. The bottom of a pair follows a common line.
        int key = mix(h + (branch ? pair : i) * 73);
        double end = 10 + Math.min(3, apronEnd - 10) * (key & 15) / 16;
        double run = edge - end;
        if (run <= 0) return 0;
        double length = 20 + (key >>> 4 & 255) * (40.0 / 255);
        double up = Math.max(0, rise - 0.6 * (end - 2));
        double distance = Math.sqrt(run * run + up * up);
        if (distance >= length) return 0;
        double f = distance / length;
        if (branch) side += (i == pair ? -0.5 : 0.5) * pitch * (1 - Planform.smooth((f - 0.12) * 2));
        side += ((key >>> 12 & 31) - 15.5) / 20.0 + ((key >>> 17 & 31) - 15.5) * f * (1 - f) / 6;
        double radius = 0.5 + (key >>> 22 & 31) / 31.0;
        double depth = 1 + (key >>> 27) / 31.0;
        double taper = Planform.smooth(Math.min(distance, length - distance) / 3);
        return depth * taper * Planform.smooth(radius + 0.5 - Math.abs(side)) * Planform.smooth((relief - 20) / 3);
    }
}
