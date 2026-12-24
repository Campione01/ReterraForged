package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PitWorkspaceTest {
    @Test
    void checkpointReleasesBothColumnsBeforeFloodGrowsTheHeap() {
        var lattice = new Lattice(512, 512, 1);
        int n = lattice.size;
        float[] ground = new float[n], driver = new float[n];
        byte[] land = new byte[n];
        Arrays.fill(driver, 1f);
        // The low rows enqueue both high neighbours. All 173,400 high cells are
        // waiting after 88,744 pops, between the first and second checkpoints.
        for (int z = 1; z < lattice.height - 1; z++) {
            for (int x = 1; x < lattice.width - 1; x++) {
                int node = z * lattice.width + x;
                land[node] = 1;
                ground[node] = z % 3 == 0 ? x : 1024;
            }
        }
        var state = new ErosionState(lattice, ground, land, driver, driver, 0);
        class Observer implements SolveControl {
            final List<Integer> capacities = new ArrayList<>();
            int[] live;
            int firstNode;

            @Override public void liveWorkspace(int[] nodes, Object... columns) {
                if (nodes == null) {
                    if (live != null) assertEquals(firstNode, live[0], "a pop ran before the checkpoint released its columns");
                    live = null;
                    return;
                }
                assertNull(live, "the preceding heap columns are still pinned");
                assertEquals(nodes.length, ((float[]) columns[0]).length);
                assertEquals(n, ((byte[]) columns[1]).length);
                assertEquals(n, ((float[]) columns[2]).length);
                firstNode = nodes[0];
                live = nodes;
            }

            @Override public boolean cancelled() {
                assertNotNull(live);
                capacities.add(live.length);
                return false;
            }

            @Override public void progress(String stage, double fraction) {}
        }
        var observer = new Observer();
        PitCheck.check(state, observer);
        assertNull(observer.live);
        assertEquals(List.of(131_072, 262_144, 262_144, 262_144), observer.capacities);
        // At peak, closed, level, both new heap columns and the old nodes array coexist.
        // All five payloads are already 16-byte aligned. Each array adds a 32-byte allowance.
        long payload = 5L * n + 8L * 262_144 + 4L * 131_072;
        assertEquals(payload + 5L * 32, PitCheck.workspace(n));
    }
}
