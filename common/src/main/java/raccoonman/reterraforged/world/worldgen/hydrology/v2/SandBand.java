package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/** Dry cover only. The river table has already settled the water, islands and bank heights. */
public final class SandBand {
    // The two unused cover codes in WetBed. Zero leaves the original surface decision alone.
    public static final int SOIL = 6, BEACH = 7;

    private SandBand() {}

    static int cover(FluvialReader r, BlockSample out, int x, int z, int type, int stream, int q, double t,
                     double row, double width, int shift) {
        if (width < 5 && FallRules.enabled(r.rp) && out.landform == BlockSample.BANK
                && out.distanceToWater < 2 && out.height - out.edgeLevel < 2 && !out.cliffBand
                && ColumnClass.place(out.columnClass) == ColumnClass.PLACE_NONE
                && (out.columnClass & (ColumnClass.HARD_SIDE | ColumnClass.GULLY | ColumnClass.LEDGE)) == 0
                && BrookCourse.low(r.v.table, stream, row, shift != 0)) return SOIL;
        if (type != RiverTypes.DESERT_GUEST && type != RiverTypes.MEANDERING
                && type != RiverTypes.POOL_RIFFLE && type != RiverTypes.BRAIDED) return 0;
        if (!out.owned || out.waterSegment >= 0 || Double.isFinite(out.water) || !Double.isFinite(out.edgeLevel)
                || out.lake >= 0 || out.relict >= 0 || out.entrenched >= 0 || out.terraceLevel != 0 || out.cliffBand
                || out.creekSide() || out.landform == BlockSample.DELTA || out.landform == BlockSample.WETLAND
                || (out.columnClass & (ColumnClass.LEDGE | ColumnClass.HARD_SIDE | ColumnClass.GULLY)) != 0
                || ColumnClass.band(out.columnClass) == ColumnClass.BAND_NONE) return 0;
        int place = ColumnClass.place(out.columnClass);
        if (place != ColumnClass.PLACE_NONE && place != ColumnClass.PLACE_BAR && place != ColumnClass.PLACE_WATERING_PLACE
                && place != ColumnClass.PLACE_SCREE) return 0;
        var v = r.v;
        var table = v.table;
        double across = place == ColumnClass.PLACE_BAR ? RiverSection.offset(v, q, t, x, z) : 0;
        if (place == ColumnClass.PLACE_BAR && Double.isFinite(RiverSection.island(table, stream, row, across))) return 0;
        double rise = Math.floor(out.height) - Math.floor(out.edgeLevel);
        if (type != RiverTypes.DESERT_GUEST && (rise > 2 || width < 8 && place != ColumnClass.PLACE_SCREE)) return 0;
        boolean right = shift != 0;
        int cause = RiverSection.feature(table, stream, row, right);
        if (cause == RiverTable.CAUSE_SPIT || cause == RiverTable.CAUSE_ROCK || cause == RiverTable.CAUSE_ROOTS) return 0;

        // An attached point bar is dry inside the nominal channel. Its stored distance is zero across the whole beach.
        double distance = out.distanceToWater;
        if (cause == RiverTable.CAUSE_BAR || place == ColumnClass.PLACE_BAR) {
            double half = RiverSection.halfWidth(width, r.rp.minHalfWidth);
            if (place != ColumnClass.PLACE_BAR) across = RiverSection.offset(v, q, t, x, z);
            double edge = RiverSection.edge(table, stream, row, half, across, right);
            distance = Math.max(0, right ? across - edge : edge - across);
        }
        boolean scree = place == ColumnClass.PLACE_SCREE && type != RiverTypes.DESERT_GUEST;
        if (!scree && (rise < -1 || rise > 0)) return SOIL;
        double along = r.arcAt[q] + t * (r.arcAt[q + 1] - r.arcAt[q]);
        int first = v.start[stream], end = v.start[stream + 1];
        int seed = Math.round(v.x[first]) * 73856093 ^ Math.round(v.z[first]) * 19349663 ^ shift * 977;
        double lobe = ValueNoise.along(seed, along / Math.clamp(width, 11, 32));
        double ripple = ValueNoise.at(seed + 73, (3.0 * x + 4.0 * z) / 28, (4.0 * x - 3.0 * z) / 28) - 0.5;
        // Keep the loose foot of a slope narrow where the apron meets a flat bank.
        if (scree) return distance > 2 + 3 * lobe + ripple ? SOIL : 0;
        int i = (int) row, j = Math.min(i + 1, table.start[stream + 1] - 1);
        double deep = (table.deepAt[i] + (row - i) * (table.deepAt[j] - table.deepAt[i])) * RiverTable.DEEP_AT_SHARE;
        double turn = turn(v, r.arcAt, first, end, q, t, along, width);
        double beach = width(width, right ? turn : -turn, right ? deep : -deep, lobe, ripple);
        if (rise >= -1 && rise <= 0 && distance < beach) return BEACH;
        if (r.rp.softWaters && rise == 0 && distance <= 1 && place == ColumnClass.PLACE_NONE
                && DepositEdge.isolated(r, stream, x, z, out)) return BEACH;
        return SOIL;
    }

    // A positive turn puts the bar on the right. A pool toward this bank takes room away from the beach.
    static double width(double span, double bend, double depth, double lobe, double ripple) {
        double scale = Math.min(12, span * 0.45);
        double straight = scale * Math.max(0, 0.58 * lobe - 0.13);
        double inside = Planform.smooth(Math.clamp(bend * 3.5 - 0.35 * depth, 0, 1));
        double outside = Planform.smooth(Math.clamp(-bend * 10, 0, 1));
        double deposit = straight + inside * (scale * (0.64 + 0.36 * lobe) - straight);
        return Math.clamp(deposit * (1 - outside) + lobe * outside + 1.6 * ripple, 0, scale);
    }

    private static double turn(ChannelVectors v, double[] arc, int first, int end, int q, double t, double at, double width) {
        double x = v.x[q] + t * ((double) v.x[q + 1] - v.x[q]);
        double z = v.z[q] + t * ((double) v.z[q + 1] - v.z[q]);
        int a = segment(arc, first, end, at - width), b = segment(arc, first, end, at + width);
        double ax = x - position(v.x, arc, a, at - width), az = z - position(v.z, arc, a, at - width);
        double bx = position(v.x, arc, b, at + width) - x, bz = position(v.z, arc, b, at + width) - z;
        double length = Math.sqrt((ax * ax + az * az) * (bx * bx + bz * bz));
        return length > 0 ? (ax * bz - az * bx) / length : 0;
    }

    private static int segment(double[] arc, int first, int end, double at) {
        int i = Arrays.binarySearch(arc, first, end, at);
        return Math.clamp(i < 0 ? -i - 2 : i, first, end - 2);
    }

    private static double position(float[] p, double[] arc, int i, double at) {
        double span = arc[i + 1] - arc[i];
        double f = span > 0 ? Math.clamp((at - arc[i]) / span, 0, 1) : 0;
        return p[i] + f * ((double) p[i + 1] - p[i]);
    }
}
