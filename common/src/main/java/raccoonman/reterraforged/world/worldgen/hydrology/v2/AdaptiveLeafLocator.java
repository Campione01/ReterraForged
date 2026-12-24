package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.function.LongConsumer;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.GraphAdmission;

/** One ordinal per visited node. Siblings occupy consecutive slots; a negative entry names the first child. */
final class AdaptiveLeafLocator {
    private static final long FIXED_BYTES = 128;
    private final Bounds frame;
    private final AdaptiveLeaves leaves;
    private AdaptiveIntPages slots;
    private int nextFree;
    private int nextLeaf;

    AdaptiveLeafLocator(Bounds frame, AdaptiveLeaves leaves, int sampled, LongConsumer admission, SolveControl control) {
        this.frame = frame;
        this.leaves = leaves;
        GraphAdmission.reserve(admission, leaves.retainedBytes() + buildBytes(sampled), leaves.payloadBytes());
        slots = new AdaptiveIntPages(sampled);
        fill(frame.x0(), frame.z0(), frame.x1(), frame.z1(), 0, control);
        if (nextFree != sampled || nextLeaf != leaves.size()) {
            throw new IllegalStateException("adaptive locator disagrees with sampled hierarchy");
        }
    }

    static long buildBytes(int nodes) {
        // The index builder recurses over the four sampling tiers.
        return FIXED_BYTES + AdaptiveIntPages.bytes(nodes) + 512;
    }

    long retainedBytes() { return slots == null ? 0 : FIXED_BYTES + AdaptiveIntPages.bytes(slots.length); }
    long payloadBytes() { return slots == null ? 0 : slots.payloadBytes(); }
    void release() { slots = null; }

    /** A child range is addressed by its clipped parent's width, including partial cells on either axis. */
    private int fill(int x0, int z0, int x1, int z1, int level, SolveControl control) {
        int shift = leaves.shiftForLevel(level), step = 1 << shift;
        int width = ((x1 - 1) >> shift) - (x0 >> shift) + 1;
        int depth = ((z1 - 1) >> shift) - (z0 >> shift) + 1;
        int first = nextFree;
        nextFree += width * depth;
        int at = first;
        for (long z = z0 & -step; z < z1; z += step) {
            for (long x = x0 & -step; x < x1; x += step) {
                if ((at & 1023) == 0) control.check();
                if (leaves.level(nextLeaf) == level) {
                    slots.set(at++, nextLeaf++);
                } else {
                    int child = fill((int) Math.max(x, x0), (int) Math.max(z, z0),
                        (int) Math.min(x + step, x1), (int) Math.min(z + step, z1), level + 1, control);
                    slots.set(at++, ~child);
                }
            }
        }
        return first;
    }

    int find(int x, int z) {
        if (!frame.contains(x, z)) return -1;
        int x0 = frame.x0(), z0 = frame.z0(), x1 = frame.x1(), first = 0;
        for (int level = 0; ; level++) {
            int shift = leaves.shiftForLevel(level);
            int column = (x >> shift) - (x0 >> shift), row = (z >> shift) - (z0 >> shift);
            int width = ((x1 - 1) >> shift) - (x0 >> shift) + 1;
            int entry = slots.get(first + row * width + column);
            if (entry >= 0) return entry;
            int step = 1 << shift, startX = x & -step;
            x0 = Math.max(x0, startX);
            z0 = Math.max(z0, z & -step);
            x1 = (int) Math.min((long) startX + step, x1);
            first = ~entry;
        }
    }
}
