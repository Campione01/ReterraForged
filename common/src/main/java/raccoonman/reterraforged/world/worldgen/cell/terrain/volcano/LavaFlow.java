package raccoonman.reterraforged.world.worldgen.cell.terrain.volcano;

import java.util.Arrays;

import static raccoonman.reterraforged.world.worldgen.cell.terrain.volcano.Massif.*;

/** A pulse of lava on the surface of its own epoch, before the next rains. */
record LavaFlow(int pass, float x, float z, float run, float yieldDepth, float scale) {
    static LavaFlow[] eruptions(Massif m) {
        int key = m.vent.seed() + 600;
        float draw = roll(key);
        int count = draw < .16f ? 0 : draw < .74f ? 1 : draw < .94f ? 2 : 3;
        var flows = new LavaFlow[count];
        for (int i = 0; i < count; i++) {
            int seed = key + 11 + i * 17;
            boolean early = count > 1 && i == 0;
            boolean flank = count == 3 && i == 1 || count == 1 && roll(seed) < .34f;
            Axis axis = flank ? new Axis(roll(seed + 1)) : m.outlet();
            float start = 1.67f * m.vent.rim();
            if (flank) start = (.19f + .19f * roll(seed + 2)) * m.radius;
            if (early) start += (.039f + .08f * roll(seed + 2)) * m.radius;
            float supply = (.37f + .42f * roll(seed + 4)) * m.radius;
            int pass = early ? 3 : i < count - 1 ? Drainage.PASSES / 2 : Drainage.PASSES - 2;
            flows[i] = new LavaFlow(pass, axis.x() * start, axis.z() * start, supply,
                15 + 4 * roll(seed + 3), Math.min(1, m.peak / 440));
        }
        return flows;
    }

    static void olderLobes(Drainage grid, Massif m, Axis direction, int seed) {
        for (int i = 0; i < 3; i++) {
            float d = (.14f + .28f * roll(seed + 3 * i)) * m.radius;
            float b = (.22f * roll(seed + 3 * i + 1) - .11f) * d;
            float reach = (.13f + .35f * roll(seed + 3 * i + 2)) * m.radius;
            var pulse = new LavaFlow(0, d * direction.x() - b * direction.z(), d * direction.z() + b * direction.x(),
                reach, 14, Math.min(.4f, m.peak / 1200));
            pulse.emplace(grid);
        }
    }

    void emplace(Drainage grid) {
        int side = grid.side, step = grid.step;
        int source = (side / 2 + Math.round(z / step)) * side + side / 2 + Math.round(x / step);
        float[] bed = grid.height;
        // Receiver links survive the flood. Its water levels are now free to store the hot layer.
        float[] hot = grid.filled;
        Arrays.fill(hot, 0);
        float left = run;
        for (int i = source; grid.receiver[i] >= 0 && left > 0; i = grid.receiver[i]) {
            int j = grid.receiver[i];
            float reach = grid.distanceTo(i, j);
            float grade = (bed[i] - bed[j]) / reach;
            float pond = 1 - smooth(.04f, .32f, grade);
            float depth = Math.min(20, yieldDepth + 4 * pond + 4 * (1 - smooth(0, .12f * run, left)));
            offer(grid, i, depth * scale);
            left -= reach * (.86f + .6f * pond);
        }

        // Process the deepest head first. Across a slope the edge arrests at the yield gradient.
        // On steeper reaches the head loses more to forward motion, leaving a narrower tongue.
        while (!grid.front.isEmpty()) {
            long item = grid.front.dequeueLong();
            int i = (int) item;
            float depth = Float.intBitsToFloat((int) ~(item >>> 32));
            if (depth < hot[i]) continue;
            int to = grid.receiver[i];
            float grade = (bed[i] - bed[to]) / grid.distanceTo(i, to);
            float loss = (.082f + .124f * smooth(.04f, .38f, grade)) * scale;
            if (depth >= 19 * scale) loss *= .52f;
            for (int k = 0; k < grid.links.length; k++) {
                int j = i + grid.links[k];
                if (grid.receiver[j] < 0) continue;
                float head = depth - loss * grid.distanceTo(i, j) - .57f * scale * Math.max(0, bed[j] - bed[i]);
                if (head > hot[j]) offer(grid, j, head);
            }
        }
        for (int i = 0; i < hot.length; i++) {
            if (hot[i] == 0) continue;
            // A chilled margin stays high as the fluid core drains out into the terminal lobes.
            int j = grid.receiver[i];
            float grade = (bed[i] - bed[j]) / grid.distanceTo(i, j);
            float fraction = hot[i] / scale;
            float channel = smooth(.09f, .26f, grade) * smooth(10, 16, fraction);
            float lip = smooth(2, 9, fraction) * (1 - smooth(10, 14, fraction));
            hot[i] += scale * (6 * lip - 9 * channel);
        }
        int epoch = pass < Drainage.PASSES / 2 ? 1 : pass == Drainage.PASSES / 2 ? 2 : 3;
        for (int i = 0; i < hot.length; i++) {
            if (hot[i] > 0) grid.deposits[i] = (byte) (grid.deposits[i] & Flank.SECTOR | epoch << 4);
            bed[i] += hot[i];
            grid.rock[i] += hot[i];
        }
    }

    private static void offer(Drainage grid, int i, float depth) {
        grid.filled[i] = depth;
        grid.front.enqueue((long) ~Float.floatToRawIntBits(depth) << 32 | i);
    }
}
