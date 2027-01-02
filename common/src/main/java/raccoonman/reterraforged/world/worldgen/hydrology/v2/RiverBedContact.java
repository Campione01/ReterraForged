package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Only a final karst piece needs an exposed bed. Use the same bend levels and graded centre depth as placement. */
final class RiverBedContact {
    private final FluvialReader profile;
    private final HydrologyInput.PaleRock rock;
    private final BlockSample scratch = new BlockSample();
    private int chord;

    RiverBedContact(FluvialReader profile, HydrologyInput.PaleRock rock) {
        this.profile = profile;
        this.rock = rock;
    }

    void confirm(RiverKinds kinds, int piece, RiverTypes out, int index, int stream, int[] rows, int end) {
        if ((out.type()[index] & 127) != RiverTypes.KARST || !kinds.needsBedContact()) return;
        var v = profile.v;
        int first = rows[stream], last = v.start[stream + 1] - 1;
        double length = profile.arcAt[last];
        double start = Math.min(length, (out.firstRow()[index] - first) * (double) RiverTable.ROW_BLOCKS);
        double stop = end == rows[stream + 1] ? Double.POSITIVE_INFINITY
            : Math.min(length, (end - first) * (double) RiverTable.ROW_BLOCKS);
        chord = Math.max(chord, v.start[stream]);
        // Follow the final chords, including the shortened last interval and the cap itself.
        for (double at = start; at < stop; at = Math.min(length, at + 1)) {
            while (chord + 1 < last && profile.arcAt[chord + 1] <= at) chord++;
            int q = chord;
            double span = profile.arcAt[q + 1] - profile.arcAt[q];
            double t = span > 0 ? (at - profile.arcAt[q]) / span : 0;
            int x = (int) Math.round(v.x[q] + t * ((double) v.x[q + 1] - v.x[q]));
            int z = (int) Math.round(v.z[q] + t * ((double) v.z[q + 1] - v.z[q]));
            double level = profile.effectiveLevel(q, t);
            double bed = RiverSection.bed(profile, q, t, level, 0, x, z, scratch);
            if ((rock.below(x, z, (int) Math.floor(level), (int) Math.floor(bed)) & 1) != 0) return;
            if (at == length) break;
        }
        out.type()[index] = kinds.withoutPale(piece);
    }
}
