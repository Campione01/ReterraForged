package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/** On epoch treads the two drainage views have one raster. Only the incision can change the packed lines. */
record RiverPacking(ChannelVectors beforeIncision) {
    static RiverPacking shared(HydrologyInput in, ErosionSolver.Result solved, ChannelNetwork net, boolean treads) {
        if (in.network.naturalCourses && RiverPieces.LEVEES.on() && Boolean.getBoolean("rtf.fluvial.memoryMetrics")) {
            int cells = 0;
            if (net.terraces != null) for (int[] row : net.terraces.counts) cells += row[6] + row[7];
            System.err.println("RTF_SHARED_TERRACES epoch=" + treads + " latticeCells=" + cells);
        }
        if (!treads || !in.network.naturalCourses || net.planformRun != null || net.entrenched != null
                || solved.epochEvents == null || !RiverPieces.table()) return null;
        var plan = solved.epochPlanform;
        return new RiverPacking(plan == null || plan.incision().isEmpty() ? null
            : ChannelVectors.build(net, solved.state, in.read, in.originX, in.originZ));
    }

    StoredForm reference(StoredForm raw, StoredForm finalForm, ChannelNetwork net, HydrologyInput in) {
        var h = finalForm.header;
        boolean separate = beforeIncision != null && !sameLines(beforeIncision, raw.vectors);
        var read = (separate ? raw : finalForm).header.read.copy();
        read.cliffBands = 0;
        var header = new StoredForm.Header(h.version, h.originX, h.originZ, h.spacing, h.width, h.height, h.seaLevel, read);
        var before = new StoredForm(header, raw.tiles, separate ? beforeIncision : finalForm.vectors, raw.captures);
        return separate ? RiverTable.reference(before, finalForm, net, in) : before;
    }

    // The two views of the same network may share a partition into wet and dry lines only before any geometry differs.
    private static boolean sameLines(ChannelVectors a, ChannelVectors b) {
        return Arrays.equals(a.start, b.start) && Arrays.equals(a.x, b.x) && Arrays.equals(a.z, b.z)
            && Arrays.equals(a.water, b.water) && Arrays.equals(a.width, b.width) && Arrays.equals(a.depth, b.depth)
            && Arrays.equals(a.shoulder, b.shoulder);
    }
}
