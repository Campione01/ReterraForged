package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;
import java.util.List;

/** A loop's rim is the dry ring outside the chords the reader will actually see, including the wetland caps. */
final class CourseRim {
    private CourseRim() {}

    static double lowest(List<Planform.Relict> pieces, CourseRules rules, CourseLine.Ground ground, double land) {
        // The vector writer thins each unpinned run separately. The datum cancels in a flat run.
        var parameters = new ChannelNetwork.Parameters();
        parameters.naturalCourses = true;
        var loop = ChannelNetwork.loopGeometry(parameters);
        double minX = Double.POSITIVE_INFINITY, minZ = minX, maxX = -minX, maxZ = -minX, widest = 0;
        for (var piece : pieces) {
            var stream = new ChannelNetwork.Stream();
            stream.x = piece.x;
            stream.z = piece.z;
            stream.width = piece.width;
            stream.water = new double[piece.x.length];
            stream.bed = new double[piece.x.length];
            stream.reaches = new int[] {loop.reaches.size()};
            stream.mouthVertex = piece.x.length - 1;
            loop.reaches.add(new ChannelNetwork.Reach());
            loop.streams.add(stream);
            for (int i = 0; i < piece.x.length; i++) {
                stream.bed[i] = -piece.depth[i];
                widest = Math.max(widest, (float) piece.width[i]);
                minX = Math.min(minX, (float) piece.x[i]);
                minZ = Math.min(minZ, (float) piece.z[i]);
                maxX = Math.max(maxX, (float) piece.x[i]);
                maxZ = Math.max(maxZ, (float) piece.z[i]);
            }
        }
        double pad = rules.halfWidth(widest) + land + 1;
        int x0 = (int) Math.floor(minX - pad), z0 = (int) Math.floor(minZ - pad);
        int stride = (int) Math.ceil(maxX + pad) - x0 + 1, height = (int) Math.ceil(maxZ + pad) - z0 + 1;
        var reader = reader(loop, rules, x0, z0, stride, height);
        ChannelVectors v = reader.v;
        var candidates = new BitSet();
        for (int s = 0; s < v.streamCount; s++) {
            for (int q = v.start[s]; q + 1 < v.start[s + 1]; q++) {
                double r = rules.halfWidth(Math.max(v.width[q], v.width[q + 1])) + land;
                int left = (int) Math.ceil(Math.min(v.x[q], v.x[q + 1]) - r) - x0;
                int right = (int) Math.floor(Math.max(v.x[q], v.x[q + 1]) + r) - x0;
                int top = (int) Math.ceil(Math.min(v.z[q], v.z[q + 1]) - r);
                int bottom = (int) Math.floor(Math.max(v.z[q], v.z[q + 1]) + r);
                for (int z = top; z <= bottom; z++) {
                    int row = (z - z0) * stride;
                    candidates.set(row + left, row + right + 1);
                }
            }
        }
        var wet = new BitSet();
        var sample = new BlockSample();
        for (int i = candidates.nextSetBit(0); i >= 0; i = candidates.nextSetBit(i + 1)) {
            int x = i % stride, z = i / stride;
            int cell = z / ChannelVectors.INDEX_CELL * v.cellsX + x / ChannelVectors.INDEX_CELL;
            var window = ChannelWindow.at(reader, x + x0, z + z0, cell, sample);
            if (window.nearestWater(reader, x + x0, z + z0, sample) < 1.0) wet.set(i);
            if (ground.refusal(x + x0, z + z0) != null) {
                if (wet.get(i)) return Double.NaN;
                window.measureDry(reader, x + x0, z + z0, 0, sample);
                if (window.nearestEdge <= land) return Double.NaN;
            }
        }
        double lowest = Double.POSITIVE_INFINITY;
        for (int i = wet.nextSetBit(0); i >= 0; i = wet.nextSetBit(i + 1)) {
            for (int k = 0; k < 8; k++) {
                int neighbour = i + Lattice.DX[k] + stride * Lattice.DZ[k];
                if (!wet.get(neighbour)) lowest = Math.min(lowest, ground.height(x0 + neighbour % stride, z0 + neighbour / stride));
            }
        }
        return lowest;
    }

    private static FluvialReader reader(ChannelNetwork loop, CourseRules rules, int x0, int z0, int width, int height) {
        // Only the extent and the empty lake list are needed by the vector writer. No terrain is packed.
        var grid = new Lattice(3, 3, 0.5 * Math.max(width, height));
        float[] empty = new float[grid.size];
        var domain = new ErosionState(grid, empty, new byte[grid.size], empty, empty, 0);
        var read = new ReadParameters();
        read.minHalfWidth = rules.minHalfWidth;
        var header = new StoredForm.Header(x0, z0, grid.spacing, grid.width, grid.height, 0, read);
        var vectors = ChannelVectors.build(loop, domain, read, x0, z0);
        return new FluvialReader(header, (tx, tz) -> null, vectors);
    }
}
