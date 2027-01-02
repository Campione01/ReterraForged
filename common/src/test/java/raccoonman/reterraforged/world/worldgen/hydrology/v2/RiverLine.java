package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;

/** Historical fixtures opt into individual pieces from the all-off line. */
public final class RiverLine implements BeforeEachCallback, AfterEachCallback, AutoCloseable {
    // Select the process writer before a historical fixture temporarily disables the pieces.
    static final int WRITER = StoredFormFiles.PROD_ALGORITHM_VERSION;

    private final Map<String, String> saved = new HashMap<>();

    /** Keep all of producer 34's content, including its mouth fans and tapers. */
    public static StoredForm withSoftWatersHeader(StoredForm form) {
        return withMarks(form, softWatersRead(form));
    }

    private static ReadParameters softWatersRead(StoredForm form) {
        var read = form.header.read.copy();
        read.waterfalls = read.tallFalls = read.glaciers = false;
        return read;
    }

    /** Project a measured form onto the river-plan header without changing any solved row, tile or fact. */
    public static StoredForm withRiverPlanHeader(StoredForm form) {
        var read = softWatersRead(form);
        read.headHollows = read.riffleFronts = read.looseBanks = read.variedBars = read.softWaters = false;
        return withMarks(form, read);
    }

    /** The same form under the header of producers 32 and 33, which has no place for the fans and tapers of the mouths. */
    public static StoredForm withOpenMouthsHeader(StoredForm form) {
        var read = softWatersRead(form);
        read.softWaters = false;
        return withMarks(form, form.vectors.withMouthFans(new int[0]).withMouthTapers(new float[0]), read);
    }

    private static StoredForm withMarks(StoredForm form, ReadParameters read) {
        return withMarks(form, form.vectors, read);
    }

    private static StoredForm withMarks(StoredForm form, ChannelVectors vectors, ReadParameters read) {
        var h = form.header;
        var header = new StoredForm.Header(h.version, h.originX, h.originZ, h.spacing, h.width, h.height, h.seaLevel, read)
            .withTerraceDrainage(h.terraceDrainage).withDrainageJoins(h.drainageJoins);
        return new StoredForm(header, form.tiles, vectors, form.captures, form.adaptiveFacts());
    }

    public static RiverLine open() {
        var line = new RiverLine();
        line.select();
        return line;
    }

    @Override public void beforeEach(ExtensionContext context) { select(); }

    private void select() {
        for (var piece : RiverPieces.values()) {
            String key = "rtf.fluvial." + piece.key();
            saved.put(key, System.setProperty(key, "false"));
        }
    }

    @Override public void afterEach(ExtensionContext context) { close(); }

    @Override public void close() {
        saved.forEach((key, value) -> {
            if (value == null) System.clearProperty(key);
            else System.setProperty(key, value);
        });
        saved.clear();
    }
}
