package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/** Historical fixtures opt into individual pieces from the all-off line. */
public final class RiverLine implements BeforeEachCallback, AfterEachCallback, AutoCloseable {
    private final Map<String, String> saved = new HashMap<>();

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
