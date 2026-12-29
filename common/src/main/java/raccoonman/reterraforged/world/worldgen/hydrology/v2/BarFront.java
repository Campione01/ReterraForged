package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/** The gravel tongue lies inside the bar. Both flanks return to sand before the tip does. */
final class BarFront {
    private static final double STEP = RiverTable.ROW_BLOCKS;

    private BarFront() {}

    static int grain(RiverTable table, ChannelVectors lines, double[] arc, int stream, byte[] widths, byte[] centers,
                     byte[] tops, int i, double f, double offset, double radius, double wave, int original) {
        int first = table.start[stream];
        int front = boundary(tops, first, table.start[stream + 1], i);
        if (front < 0) return original;
        int half = Math.max(widths[front - 1] & 255, widths[front] & 255);
        double beam = 2 * half * RiverTable.ISLAND_HALF_BLOCKS;
        if (beam < 8) return original;
        double down = (i - front + f + 0.5) * STEP;
        double amplitude = Math.min(14, beam * 0.5);
        // Leave the full mix in front of a raised core. On bare bars straddle the old station.
        double tip = (tops[front] & 127) == MiddleBars.OLD ? -2 : amplitude * 0.5;
        if (down >= tip + 4) return ColumnClass.BAR_TAIL;
        if (down <= tip - amplitude - 4) return ColumnClass.BAR_HEAD;
        int head = front - 1;
        while (head > first && head > front - 5 && tops[head - 1] == MiddleBars.GRAVEL) head--;
        amplitude = Math.min(amplitude, Math.max(0, (front - head - 0.5) * STEP + tip - 2));
        int side = stronger(table, lines, arc, stream, centers, front);
        double distance = down - tongue(side * offset, radius, tip, amplitude) + 1.75 * wave;
        if (distance < -2) return ColumnClass.BAR_HEAD;
        if (distance >= 2) return ColumnClass.BAR_TAIL;
        return distance < 0 ? ColumnClass.BAR_GRAVEL_MIX : ColumnClass.BAR_SAND_MIX;
    }

    private static int boundary(byte[] tops, int first, int end, int i) {
        // Fourteen blocks of relief, two of wave and two of mixed cover reach at most six stations upstream.
        int front = i;
        if (tops[i] == MiddleBars.GRAVEL) {
            int stop = Math.min(i + 7, end);
            do front++; while (front < stop && tops[front] == MiddleBars.GRAVEL);
            if (front == stop || tops[front] == 0) return -1;
        } else {
            if (i <= first || tops[i] == 0) return -1;
            while (tops[front - 1] != MiddleBars.GRAVEL) {
                if (front <= first + 1 || front <= i - 2 || tops[front - 1] == 0) return -1;
                front--;
            }
        }
        return front;
    }

    static double tongue(double across, double radius, double tip, double amplitude) {
        // The tip is a quarter beam off centre. Leave a sandy margin in the lee.
        double peak = 0.5 * radius;
        double flank = across - peak;
        double room = flank < 0 ? 1.25 * radius : Math.max(0.5, peak - 0.5);
        double t = flank / room;
        return tip - amplitude * Math.min(1, t * t);
    }

    private static int stronger(RiverTable table, ChannelVectors lines, double[] arc, int stream, byte[] centers, int front) {
        int a = front - 1;
        double center = (centers[a] + centers[front]) * 0.5 * RiverTable.ISLAND_AT_BLOCKS;
        // The two half widths cancel. Neither bank can move more than three blocks.
        double gap = ((table.barLeft[a] & 255) + (table.barLeft[front] & 255)
            - (table.barRight[a] & 255) - (table.barRight[front] & 255)) * 0.5 * RiverTable.FINE_BLOCKS - 2 * center;
        if (table.island2Half != null && (table.island2Half[a] | table.island2Half[front]) != 0
            || Math.abs(gap) <= 6 && (table.causes[a] | table.causes[front]) != 0) {
            int start = lines.start[stream], last = lines.start[stream + 1] - 1;
            double station = front - 0.5;
            double at = arc[start] + (station - table.start[stream]) * STEP;
            int hit = Arrays.binarySearch(arc, start, last + 1, at);
            int q = Math.clamp(hit < 0 ? -hit - 2 : hit, start, last - 1);
            double span = arc[q + 1] - arc[q];
            double half = RiverSection.width(lines, q, span > 0 ? (at - arc[q]) / span : 0) * 0.5;
            double left = center - RiverSection.edge(table, stream, station, half, center - 0.01, false);
            double right = RiverSection.edge(table, stream, station, half, center + 0.01, true) - center;
            gap = right - left;
        }
        return gap == 0 ? (table.deepAt[front] < 0 ? -1 : 1) : gap > 0 ? 1 : -1;
    }
}
