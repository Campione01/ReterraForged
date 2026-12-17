package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;

/** SHA-256 of a stored form: header, read parameters, every tile (present flag, then its arrays; the optional revision-5b
 * rasters tagged, only where present), the vectors and any final adaptive facts. */
public final class ContentHash {
    // Domain and format marker for forms with effective optional read settings.
    private static final int READ_OPTIONS_V1 = 0x52505301;

    private ContentHash() {
    }

    public static String of(StoredForm s) {
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        StoredForm.Header h = s.header;
        Map<String, Object> read = h.read.legacyMap();
        boolean bandProfile = h.read.sideReach > 0.0 && (h.read.cliffBands > 0.0 || hasIndexedGorge(s.vectors));
        Map<String, Object> options = h.read.effectiveOptions(bandProfile);
        int fixedHeaderBytes = 6 * Integer.BYTES + 4 * Double.BYTES;
        // The leading marker distinguishes this domain from the legacy stream, which starts with the store version.
        int markerBytes = options.isEmpty() ? 0 : Integer.BYTES;
        ByteBuffer b = ByteBuffer.allocate(markerBytes + fixedHeaderBytes + Double.BYTES * read.size());
        if (markerBytes != 0) b.putInt(READ_OPTIONS_V1);
        b.putInt(h.version).putDouble(h.originX).putDouble(h.originZ).putDouble(h.spacing).putInt(h.width).putInt(h.height)
            .putDouble(h.seaLevel).putInt(StoredForm.TILE).putInt(StoredForm.APRON_LO).putInt(StoredForm.APRON_HI);
        for (Object value : read.values()) b.putDouble(((Number) value).doubleValue());
        md.update(b.array());
        if (!options.isEmpty()) hashOptions(md, options);
        if (h.terraceDrainage != null) h.terraceDrainage.hash(md);
        for (StoredForm.Tile t : s.tiles) {
            md.update((byte) (t == null ? 0 : 1));
            if (t == null) continue;
            shorts(md, t.dz);
            md.update(t.flags);
            md.update((byte) (t.zFinal == null ? 0 : 1));
            if (t.zFinal != null) shorts(md, t.zFinal);
            md.update((byte) (t.lake == null ? 0 : 1));
            if (t.lake != null) shorts(md, t.lake);
            md.update((byte) (t.rock == null ? 0 : 1));
            if (t.rock != null) md.update(t.rock);
            // Revision 5b: the optional rasters are hashed only where present, so a form without them hashes as in 5a.
            if (t.alluvium != null) {
                md.update((byte) 'A');
                md.update(t.alluvium);
            }
            if (t.flags2 != null) {
                md.update((byte) 'F');
                md.update(t.flags2);
            }
            if (t.landLaid != null) {
                md.update((byte) 'E');
                floats(md, t.landLaid);
            }
            if (t.beltCorrection != null) {
                md.update((byte) 'B');
                shorts(md, t.beltCorrection);
            }
            if (t.joins != null) t.joins.hash(md);
        }
        ChannelVectors v = s.vectors;
        ints(md, v.start);
        floats(md, v.x);
        floats(md, v.z);
        floats(md, v.water);
        floats(md, v.depth);
        floats(md, v.width);
        ints(md, v.order);
        ints(md, v.receiving);
        md.update(v.end);
        // Revision 5c: present only when the network has relict reaches, so a form without them hashes as before.
        if (v.kind != null) {
            md.update(v.kind);
            ints(md, v.parent);
            floats(md, v.age);
        }
        if (v.shoulder != null) {
            md.update((byte) 'G');
            floats(md, v.shoulder);
        }
        floats(md, v.lakeLevel);
        ints(md, v.lakeNodes);
        ints(md, v.cellStart);
        ints(md, v.cellSegment);
        StoredForm.CaptureTable c = s.captures;
        if (c != null) {
            md.update((byte) 'C');
            ints(md, c.step);
            ints(md, c.capturePoint);
            ints(md, c.aggressorHead);
            ints(md, c.passVictim);
            ints(md, c.passAggressor);
            floats(md, c.areaMoved);
            ints(md, c.oldOutlet);
            ints(md, c.newOutlet);
        }
        s.adaptiveFacts().hash(md);
        StringBuilder sb = new StringBuilder();
        for (byte x : md.digest()) sb.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
        return sb.toString();
    }

    private static boolean hasIndexedGorge(ChannelVectors vectors) {
        if (vectors.shoulder == null) return false;
        for (int q : vectors.cellSegment) {
            if (Float.isFinite(vectors.shoulder[q]) && Float.isFinite(vectors.shoulder[q + 1])) return true;
        }
        return false;
    }

    private static void hashOptions(MessageDigest md, Map<String, Object> options) {
        md.update(ByteBuffer.allocate(Integer.BYTES).putInt(options.size()).array());
        for (Map.Entry<String, Object> e : options.entrySet()) {
            byte[] name = e.getKey().getBytes(StandardCharsets.UTF_8);
            ByteBuffer entry = ByteBuffer.allocate(Integer.BYTES + name.length + Double.BYTES);
            entry.putInt(name.length).put(name).putDouble(((Number) e.getValue()).doubleValue());
            md.update(entry.array());
        }
    }

    private static void shorts(MessageDigest md, short[] a) {
        ByteBuffer b = ByteBuffer.allocate(a.length * 2);
        b.asShortBuffer().put(a);
        md.update(b.array());
    }

    private static void ints(MessageDigest md, int[] a) {
        ByteBuffer b = ByteBuffer.allocate(a.length * 4);
        b.asIntBuffer().put(a);
        md.update(b.array());
    }

    private static void floats(MessageDigest md, float[] a) {
        ByteBuffer b = ByteBuffer.allocate(a.length * 4);
        for (float f : a) b.putInt(Float.floatToRawIntBits(f));
        md.update(b.array());
    }
}
