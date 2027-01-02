package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.security.DigestOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;
import java.util.List;

/** SHA-256 of a stored form: header, read parameters, every tile (present flag, then its arrays; the optional revision-5b
 * rasters tagged, only where present), the vectors and any final adaptive facts. */
public final class ContentHash {
    // Domain and format marker for forms with effective optional read settings.
    private static final int READ_OPTIONS_V1 = 0x52505301;

    private ContentHash() {
    }

    public static String of(StoredForm s) {
        return of(s, AdaptiveFacts::digestPayload);
    }

    /** The same hash. The payload of the adaptive facts, by far the largest part, reaches the digest through the caller. */
    public static String of(StoredForm s, AdaptiveFacts.PayloadDigest payload) {
        return java.util.HexFormat.of().formatHex(logical(s, payload).digest());
    }

    /**
     * The legacy digest certifies support counts, not the locations within a mixed leaf.
     * Bind that digest to maximal world runs from the census on write and the decoded
     * pages on read. Transport cuts, traversal batches and page padding are immaterial.
     */
    public static byte[] coverage(byte[] canonical, AdaptiveDrainage.Bounds frame, BlockFacts facts,
                                  AdaptiveCoverage.RunSource source) {
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        md.update("exact-coverage".getBytes(StandardCharsets.US_ASCII));
        md.update(canonical);
        var word = ByteBuffer.allocate(16);
        md.update(word.putInt(frame.x0()).putInt(frame.z0()).putInt(frame.x1()).putInt(frame.z1()).array());
        class Runs implements AdaptiveCoverage.RunConsumer {
            int row = frame.z0(), from = frame.x0(), next = frame.x0(), unattachedRuns;
            int code;

            void emit() {
                if (code == 0) return;
                if (code == 5 && !facts.matchesUnattachedRun(unattachedRuns++, row, from, next))
                    throw new IllegalArgumentException("Unattached coverage differs at " + from + "," + row);
                word.clear();
                md.update(word.putInt(row).putInt(from).putInt(next).putInt(code).array());
                from = next;
                code = 0;
            }

            @Override public void accept(int z, int left, int right, AdaptiveDrainage.Kind kind, boolean unattached) {
                if (z != row || row >= frame.z1() || left != next || left >= right || right > frame.x1()
                        || unattached && kind != AdaptiveDrainage.Kind.OWNED)
                    throw new IllegalArgumentException("Invalid coverage run at " + left + "," + z);
                int value = switch (kind) {
                    case OWNED -> unattached ? 5 : 1;
                    case SEA -> 2;
                    case FOREIGN -> 3;
                    case GUARD -> 4;
                };
                if (value != code) emit();
                code = value;
                next = right;
                if (right == frame.x1()) {
                    emit();
                    row++;
                    from = next = frame.x0();
                }
            }
        }
        var runs = new Runs();
        source.visit(frame, runs);
        if (runs.row != frame.z1() || runs.unattachedRuns != facts.unattachedRunCount())
            throw new IllegalArgumentException("Incomplete coverage or unattached runs");
        return md.digest();
    }

    /** Same core, coverage, exact rows and X/Z shores as the legacy hash. Bind only
     * semantic versions and the actual applied world coordinates with their raw base bits.
     * Neither working generation nor dictionary, page or transfer identity participates. */
    public static byte[] canonical(StoredForm form, ChangeSet.Identity identity, List<BaseOverridePage> bases) {
        MessageDigest md = logical(form, AdaptiveFacts::digestPayload);
        try (var out = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), md))) {
            out.writeInt(0x434F4C53); // COLS, separate from the existing terminal adaptive stream
            out.writeInt(identity.algorithm());
            out.writeInt(identity.canonicalVersion());
            BaseOverridePage.canonical(bases, out);
        } catch (IOException impossible) {
            throw new AssertionError(impossible);
        }
        return md.digest();
    }

    private static MessageDigest logical(StoredForm s, AdaptiveFacts.PayloadDigest payload) {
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
        if (v.deltas != null) {
            md.update((byte) 'D');
            ints(md, v.deltas.cells());
            shorts(md, v.deltas.columns());
            md.update(v.deltas.widths());
            if (v.deltas.mouths() != null) {
                md.update((byte) 'M');
                ints(md, v.deltas.mouths());
                shorts(md, v.deltas.cellMouths());
            }
        }
        if (v.fans != null) {
            md.update((byte) 'F');
            ints(md, v.fans.words);
        }
        if (v.tapers != null) {
            md.update((byte) 'U');
            floats(md, v.tapers);
        }
        if (v.glaciers != null) {
            md.update((byte) 'I');
            ByteBuffer bytes = ByteBuffer.allocate(8192);
            for (long word : v.glaciers.words()) {
                if (!bytes.hasRemaining()) {
                    md.update(bytes.array());
                    bytes.clear();
                }
                bytes.putLong(word);
            }
            md.update(bytes.array(), 0, bytes.position());
        }
        if (v.table != null) {
            md.update((byte) 'T');
            // Their number tells a landmass with second islands from one without.
            md.update((byte) v.table.columns().length);
            for (byte[] column : v.table.columns()) md.update(column);
            ints(md, v.table.types.firstRow());
            md.update(v.table.types.type());
            md.update(v.table.types.strength());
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
        s.adaptiveFacts().hash(md, payload);
        return md;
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
