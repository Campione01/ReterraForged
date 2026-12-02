package raccoonman.reterraforged.data.worldgen.preset.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.world.worldgen.TestContexts;

class StructureSettingsOrderTest {
    @BeforeAll
    static void bootstrap() {
        TestContexts.bootstrapMinecraft();
    }

    @Test
    void structuresAreSavedInTheOrderTheyWereRead() {
        List<String> order = new ArrayList<>();
        JsonObject structures = new JsonObject();
        // A fixed scramble of 32 ids; a map ordered by identity hash would not keep it.
        for (int k = 0; k < 32; k++) {
            String id = "reterraforged:order_test_" + ((k * 13 + 7) % 32);
            order.add(id);
            JsonObject entry = new JsonObject();
            entry.addProperty("spacing", 10 + k);
            entry.addProperty("separation", k % 7);
            entry.addProperty("salt", 1000 + k);
            entry.addProperty("disabled", k % 3 == 0);
            structures.add(id, entry);
        }
        JsonObject saved = new JsonObject();
        saved.add("structures", structures);

        StructureSettings read = StructureSettings.CODEC.parse(JsonOps.INSTANCE, saved).getOrThrow();
        assertEquals(order, keys(encode(read)), "decoded and saved");
        assertEquals(order, keys(encode(read.copy())), "copied and saved");
        StructureSettings again = StructureSettings.CODEC.parse(JsonOps.INSTANCE, encode(read)).getOrThrow();
        assertEquals(encode(read).toString(), encode(again).toString(), "saved twice");
    }

    private static JsonElement encode(StructureSettings settings) {
        return StructureSettings.CODEC.encodeStart(JsonOps.INSTANCE, settings).getOrThrow();
    }

    private static List<String> keys(JsonElement json) {
        return new ArrayList<>(json.getAsJsonObject().getAsJsonObject("structures").keySet());
    }
}
