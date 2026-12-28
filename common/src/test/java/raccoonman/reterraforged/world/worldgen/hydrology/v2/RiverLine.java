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

    /** Project a measured form onto the river-plan header without changing any solved row, tile or fact. */
    public static StoredForm withRiverPlanHeader(StoredForm form) {
        var h = form.header;
        var read = h.read.copy();
        read.headHollows = read.riffleFronts = read.looseBanks = read.variedBars = false;
        var header = new StoredForm.Header(h.version, h.originX, h.originZ, h.spacing, h.width, h.height, h.seaLevel, read)
            .withTerraceDrainage(h.terraceDrainage).withDrainageJoins(h.drainageJoins);
        return new StoredForm(header, form.tiles, form.vectors, form.captures, form.adaptiveFacts());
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
