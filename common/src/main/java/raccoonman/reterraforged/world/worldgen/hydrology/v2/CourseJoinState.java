package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

/**
 * One set of course rows for all rounds of a drawing. A refused join changes its own holds and
 * its receiver's. Other decisions survive until an input they read changes.
 */
abstract class CourseJoinState {
    List<RiverCourses.River> rivers;
    final CourseRules rules;
    private final CourseLine.Drawn[] drawn;
    final double[][][] rows;
    final double[][] arc;
    final int[][] index;
    final int[] open, joins, bends;
    final double[] alone;
    final int[][] failed;
    final int[] prior;
    private final int[] order;
    private BitSet changed;

    // Four bounds on all positions seen so far and four on the last decision's clearance queries.
    // Both sides of the broad test round to float. This can only add candidates to the exact double test.
    private final float[][] boxes;

    CourseJoinState(List<RiverCourses.River> rivers, CourseLine.Drawn[] drawn, CourseRules rules, boolean byPlace) {
        this.rivers = rivers;
        this.drawn = drawn;
        this.rules = rules;
        int count = rivers.size();
        rows = new double[count][][];
        arc = new double[count][];
        index = new int[count][];
        open = new int[count];
        boxes = new float[count][8];
        joins = new int[count];
        bends = new int[count];
        alone = new double[count];
        failed = new int[count][CourseJoins.Refusal.values().length];
        prior = byPlace ? new int[count] : null;
        order = new int[count];
        for (int k = 0; k < count; k++) {
            clear(boxes[k], 0);
            reset(k);
        }
        if (byPlace) CourseJoinOrder.byPlace(rivers, prior, order, null);
        else CourseJoinOrder.byNetwork(rivers, order);
    }

    final int[] receiversFirst() { return order; }

    /** Let the drawing lanes reuse the space of profiles whose holds have changed. */
    final void release(List<RiverCourses.River> next, BitSet affected) {
        rivers = next;
        for (int k = affected.nextSetBit(0); k >= 0; k = affected.nextSetBit(k + 1)) {
            rows[k] = null;
            arc[k] = null;
            index[k] = null;
            drawn[k] = null;
        }
    }

    /** The caller has redrawn exactly the streams in affected. Use its mask for the dependency closure. */
    final void retry(BitSet affected) {
        changed = affected;
        // Only a shared pin uses the moving start of a tail as an ordering key.
        if (prior != null) {
            for (int k = 0; k < prior.length; k++) {
                if (prior[k] >= 0 && (changed.get(k) || changed.get(prior[k]))) {
                    CourseJoinOrder.byPlace(rivers, prior, order, changed);
                    break;
                }
            }
        }
        for (int k = 0; k < rows.length; k++) {
            if (changed.get(k)) reset(k);
            else if (bends[k] >= 0) {
                // An earlier tributary must still see just the original prefix, even if this bend is reused.
                open[k] = ~prefix(k);
            }
        }
    }

    /** Called in receiver order. An earlier decision must be published before testing its new bounds. */
    final boolean settled(int k, int receiver, BitSet rejected, CourseTrials batch) {
        if (changed == null || changed.get(k)) return false;
        if (joins[k] >= 0 && !changed.get(receiver) && (prior == null || prior[k] < 0 || !changed.get(prior[k]))) {
            if (batch != null) batch.publish();
            if (!nearChange(k)) {
                if (bends[k] >= 0) open[k] = rows[k][0].length;
                else if (rivers.get(k).tail() >= 0) rejected.set(k);
                return true;
            }
        }
        changed.set(k);
        reset(k);
        return false;
    }

    final void blocked(int k) {
        if (changed != null && joins[k] >= 0) {
            changed.set(k);
            reset(k);
        }
    }

    private boolean nearChange(int k) {
        float[] area = boxes[k];
        if (area[4] > area[6]) return false;
        for (int other = changed.nextSetBit(0); other >= 0; other = changed.nextSetBit(other + 1)) {
            if (!outside(other, area[4], area[5], area[6], area[7])) return true;
        }
        return false;
    }

    private double[][] input(int k) { return drawn[k] == null ? rivers.get(k).rows() : drawn[k].rows(); }

    private int prefix(int k) {
        int tail = rivers.get(k).tail();
        return tail < 0 ? rows[k][0].length : drawn[k] == null ? tail : drawn[k].index()[tail];
    }

    final double[][] obstacle(int k) { return open[k] < 0 ? input(k) : rows[k]; }

    final int segments(int k) {
        return open[k] < 0 ? ~open[k] : Math.min(rows[k][0].length - 1, open[k]);
    }

    private void reset(int k) {
        var river = rivers.get(k);
        if (drawn[k] == null) {
            index[k] = new int[river.rows()[0].length];
            for (int i = 0; i < index[k].length; i++) index[k][i] = i;
        } else index[k] = drawn[k].index();
        replace(k, input(k));
        open[k] = prefix(k);
        joins[k] = bends[k] = -1;
        alone[k] = arc[k][index[k][river.mouth()]];
        Arrays.fill(failed[k], 0);
        clear(boxes[k], 4);
    }

    final void replace(int k, double[][] line) {
        rows[k] = line;
        arc[k] = ChannelNetwork.arc(line);
        double left = Double.POSITIVE_INFINITY, top = left, right = Double.NEGATIVE_INFINITY, bottom = right, half = 0;
        for (int i = 0; i < line[0].length; i++) {
            left = Math.min(left, line[CourseLine.X][i]);
            right = Math.max(right, line[CourseLine.X][i]);
            top = Math.min(top, line[CourseLine.Z][i]);
            bottom = Math.max(bottom, line[CourseLine.Z][i]);
            half = Math.max(half, rules.halfWidth(line[CourseLine.WIDTH][i]));
        }
        // Include a vanished obstacle too. Moving it away can make a formerly refused bend the winner.
        include(boxes[k], 0, left - half, top - half, right + half, bottom + half);
    }

    final void queried(int river, double left, double top, double right, double bottom) {
        include(boxes[river], 4, left, top, right, bottom);
    }

    final boolean outside(int other, double left, double top, double right, double bottom) {
        float[] box = boxes[other];
        return box[0] > (float) right || box[2] < (float) left || box[1] > (float) bottom || box[3] < (float) top;
    }

    private static void clear(float[] b, int i) {
        b[i] = b[i + 1] = Float.POSITIVE_INFINITY;
        b[i + 2] = b[i + 3] = Float.NEGATIVE_INFINITY;
    }

    private static void include(float[] b, int i, double left, double top, double right, double bottom) {
        b[i] = Math.min(b[i], (float) left);
        b[i + 1] = Math.min(b[i + 1], (float) top);
        b[i + 2] = Math.max(b[i + 2], (float) right);
        b[i + 3] = Math.max(b[i + 3], (float) bottom);
    }
}
