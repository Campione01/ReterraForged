package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.concurrent.atomic.AtomicBoolean;

/** A sampler for one lane, as the real one with its own cell: it throws when a second thread comes in. */
final class LoneSampler implements HeightColumns {
    private final TerraceDrainage.HeightSource heights;
    private final AtomicBoolean busy = new AtomicBoolean();

    LoneSampler(TerraceDrainage.HeightSource heights) { this.heights = heights; }

    @Override public float height(int x, int z) {
        enter();
        try {
            return heights.height(x, z);
        } finally {
            busy.set(false);
        }
    }

    @Override public void heights(int[] x, int[] z, int count, float[] heights) {
        enter();
        try {
            for (int i = 0; i < count; i++) heights[i] = this.heights.height(x[i], z[i]);
        } finally {
            busy.set(false);
        }
    }

    private void enter() {
        if (!busy.compareAndSet(false, true)) throw new IllegalStateException("two lanes in one sampler");
    }
}
