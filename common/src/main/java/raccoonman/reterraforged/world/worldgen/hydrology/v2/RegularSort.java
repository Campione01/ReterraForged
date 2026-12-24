package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Collections;

/** Coordinator sorts over the admitted regular-flow and publication columns. */
final class RegularSort {
    private RegularSort() {}

    interface Later { boolean test(int a, int b); }
    interface Swap { void swap(int a, int b); }

    static void heap(int count, SolveControl control, Later later, Swap swap) {
        // One sift descends at most 30 levels in an int-indexed heap.
        for (int root = count / 2 - 1; root >= 0; root--) {
            if ((root & 1023) == 0) control.check();
            sift(root, count, later, swap);
        }
        for (int end = count - 1; end > 0; end--) {
            if ((end & 1023) == 0) control.check();
            swap.swap(end, 0);
            sift(0, end, later, swap);
        }
        control.check();
    }

    private static void sift(int i, int end, Later later, Swap swap) {
        while (i < end / 2) {
            int child = 2 * i + 1;
            if (child + 1 < end && later.test(child + 1, child)) child++;
            if (!later.test(child, i)) break;
            swap.swap(i, child);
            i = child;
        }
    }

    static int anchors(long[] keys, int[] slots, SolveControl control) {
        heap(keys.length, control, (a, b) -> keys[a] > keys[b], (a, b) -> {
            long key = keys[a];
            keys[a] = keys[b];
            keys[b] = key;
        });
        int distinct = 0;
        for (int i = 0; i < keys.length; i++) {
            if ((i & 16383) == 0) control.check();
            if (distinct > 0 && keys[i] == keys[distinct - 1]) continue;
            keys[distinct] = keys[i];
            slots[distinct++] = -1;
        }
        return distinct;
    }

    static void spans(ArrayList<FineCorridor.Span> mapped, int[] ordinal, SolveControl control) {
        for (int i = 0; i < mapped.size(); i++) {
            if ((i & 16383) == 0) control.check();
            ordinal[i] = i;
        }
        heap(mapped.size(), control, (a, b) -> {
            long x = mapped.get(a).reach(), y = mapped.get(b).reach();
            return x == y ? ordinal[a] > ordinal[b] : x > y;
        }, (a, b) -> {
            Collections.swap(mapped, a, b);
            int at = ordinal[a];
            ordinal[a] = ordinal[b];
            ordinal[b] = at;
        });
    }
}
