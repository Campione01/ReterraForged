package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Supplier;

/**
 * Finds the selected panels in which the two surfaces really read differently, before any whole frame is read. The footprint
 * holds every column at which the two forms can read differently: the panels outside it are not selected at all, and here its
 * cells bound the columns to read inside a selected panel. A selected panel that reads the same is no different from an
 * unselected one. The certification still reaches it where a level on its border differs.
 */
final class SeamCompare {
    /** World-aligned with the raw height pages when the grid is. */
    static final int CELL = DrainageFootprint.CELL;
    /** Rows of cells between two progress reports. A row is short, so the wait for the last of them is too. */
    private static final int ROWS_PER_DISPATCH = 512;

    private final RegionalSpill.Grid grid;
    private final RegionalSpill.Surface earlier, formed;
    private final RegionalSpill.Workers workers;
    private final Supplier<RegionalSpill.Panel> arrays;
    private final int rows;
    private final ConcurrentLinkedQueue<Lane> idle = new ConcurrentLinkedQueue<>();

    /** One worker's arrays and readers. */
    private final class Lane {
        final RegionalSpill.Panel panel = arrays.get();
        final RegionalSpill.Sampler before = earlier.sampler(), after = formed.sampler();
        final TerraceDrainage.HeightSource heights = workers.base() == null ? null
            : ((TerraceDrainage.ParallelHeightSource) workers.base()).pointSampler();
    }

    /** The supplier lends a panel of at least {@link #window} columns to each worker until {@link #differing} returns. */
    SeamCompare(RegionalSpill.Grid grid, RegionalSpill.Surface earlier, RegionalSpill.Surface formed,
                RegionalSpill.Workers workers, Supplier<RegionalSpill.Panel> arrays) {
        this.grid = grid;
        this.earlier = earlier;
        this.formed = formed;
        this.workers = workers;
        this.arrays = arrays;
        rows = Math.ceilDiv(grid.edge(), CELL);
    }

    /** Edge of the largest window that is read at once. */
    static int window(RegionalSpill.Grid grid) {
        return Math.min(CELL, grid.edge());
    }

    /** Coordinator only. The given panels, in ascending order, that hold a column which reads differently. */
    int[] differing(int[] panels) {
        var proof = workers.proof();
        var footprint = proof.footprint;
        var tasks = new int[Math.multiplyExact(panels.length, rows)];
        int count = 0;
        for (int p : panels) {
            for (int row = 0; row < rows; row++) {
                if (footprint == null || touches(footprint[p], row)) tasks[count++] = p * rows + row;
            }
        }
        var found = new int[panels.length];
        int[] size = new int[1];
        for (int first = 0; first < count; first += ROWS_PER_DISPATCH) {
            workers.control().check();
            int from = first, n = Math.min(ROWS_PER_DISPATCH, count - first);
            var windows = new int[n];
            var differs = new boolean[n];
            SeamTasks.run(workers.pool(), n, i -> {
                Lane lane = idle.poll();
                if (lane == null) lane = new Lane();
                int task = tasks[from + i];
                windows[i] = row(task / rows, task % rows, footprint, lane, differs, i);
                idle.add(lane);
            }, i -> {
                proof.stats.windows += windows[i];
                int p = tasks[from + i] / rows;
                if (differs[i] && (size[0] == 0 || found[size[0] - 1] != p)) found[size[0]++] = p;
            });
            // The panel of the next row is not finished, even if it is already known to differ.
            int next = first + n == count ? panels.length : Arrays.binarySearch(panels, tasks[first + n] / rows);
            int behind = size[0];
            if (behind != 0 && next < panels.length && found[behind - 1] == panels[next]) behind--;
            PublicationProgress.report(workers.control(), PublicationProgress.Step.JOIN_BUILD, next - behind, panels.length);
        }
        return Arrays.copyOf(found, size[0]);
    }

    private boolean touches(DrainageFootprint.Frame frame, int row) {
        for (int x = 0; x < grid.edge(); x += CELL) {
            if (frame.includes(x, row * CELL)) return true;
        }
        return false;
    }

    /** Reads one row of cells up to the first difference. Returns the windows read. */
    private int row(int p, int row, DrainageFootprint.Frame[] footprint, Lane lane, boolean[] differs, int at) {
        int edge = grid.edge(), read = 0;
        int x0 = grid.x0() + p % grid.tilesX() * grid.stride();
        int z0 = grid.z0() + p / grid.tilesX() * grid.stride() + row * CELL;
        int height = Math.min(CELL, edge - row * CELL);
        for (int x = 0; x < edge; x += CELL) {
            if (footprint != null && !footprint[p].includes(x, row * CELL)) continue;
            int width = Math.min(CELL, edge - x);
            // The last row and column of cells hold only the border that the next panels own.
            int step = width == height ? width : 1;
            for (int dz = 0; dz < height; dz += step) {
                for (int dx = 0; dx < width; dx += step) {
                    read++;
                    if (differs(x0 + x + dx, z0 + dz, step, lane)) {
                        differs[at] = true;
                        return read;
                    }
                }
            }
        }
        return read;
    }

    private boolean differs(int x, int z, int edge, Lane lane) {
        var p = lane.panel;
        float[] raw = null;
        if (lane.heights != null) {
            raw = p.level;
            var trace = workers.demand();
            long start = trace == null ? 0 : trace.cpu();
            if (edge == 1) raw[0] = lane.heights.height(x, z);
            else lane.heights.loadFrame(x, z, edge, raw);
            if (trace != null) trace.window(SeamDemand.Reason.SELECTED, x, z, edge, raw, trace.cpu() - start);
        }
        lane.before.read(x, z, edge, raw, p.oldGround, p.oldWater, p.oldType);
        lane.after.read(x, z, edge, raw, p.ownGround, p.ownWater, p.ownType);
        return RegionalSpill.differ(p, edge * edge);
    }
}
