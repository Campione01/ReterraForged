package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.ExportResult.Limit;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.ExportResult.LimitExceeded;

class ExportLimitMessagesTest {
	@Test
	void aCountLimitNamesLandmassesAndTheRemedy() {
		Component message = ExportLimitMessages.refusal(new LimitExceeded(Limit.ISLANDS, 70, 64));
		TranslatableContents outer = assertInstanceOf(TranslatableContents.class, message.getContents());
		assertEquals("reterraforged.server.hydrology.export.limit", outer.getKey());
		TranslatableContents kind = assertInstanceOf(TranslatableContents.class, ((Component) outer.getArgs()[0]).getContents());
		assertEquals("reterraforged.server.hydrology.export.limit.islands", kind.getKey());
		assertEquals("70 landmasses selected; at most 64 can be exported.", render(kind));
		assertEquals("Cannot export: 70 landmasses selected; at most 64 can be exported. Export fewer landmasses with /rtf hydrology export selected.",
			render(outer));
	}

	@Test
	void aByteLimitShowsMegabytesAndNeverReadsAsEqualToItsLimit() {
		Component message = ExportLimitMessages.refusal(new LimitExceeded(Limit.ZIP_BYTES, 536870913L, 536870912L));
		TranslatableContents outer = assertInstanceOf(TranslatableContents.class, message.getContents());
		TranslatableContents kind = assertInstanceOf(TranslatableContents.class, ((Component) outer.getArgs()[0]).getContents());
		assertEquals("reterraforged.server.hydrology.export.limit.zipBytes", kind.getKey());
		assertEquals("The datapack would be 512.1 MB, over the 512 MB limit.", render(kind));
		assertEquals("4096", ExportLimitMessages.megabytesDown(4L << 30));
		assertEquals("1.5", ExportLimitMessages.megabytesUp(3L << 19));
		assertEquals("0.1", ExportLimitMessages.megabytesUp(1));
		assertEquals("2", ExportLimitMessages.megabytesUp((2L << 20) - 1));
	}

	@Test
	void everyLimitKindHasItsOwnKeyAndTheEnglishTextMatchesTheFallback() throws Exception {
		JsonObject english;
		try (var reader = new InputStreamReader(ExportLimitMessagesTest.class.getResourceAsStream("/assets/reterraforged/lang/en_us.json"), StandardCharsets.UTF_8)) {
			english = JsonParser.parseReader(reader).getAsJsonObject();
		}
		Set<String> keys = new HashSet<>();
		for (Limit kind : Limit.values()) {
			Component message = ExportLimitMessages.refusal(new LimitExceeded(kind, 10, 5));
			TranslatableContents outer = (TranslatableContents) message.getContents();
			TranslatableContents detail = (TranslatableContents) ((Component) outer.getArgs()[0]).getContents();
			assertTrue(keys.add(detail.getKey()), "key of " + kind);
			assertEquals(detail.getKey(), ExportLimitMessages.key(kind));
			assertEquals(english.get(detail.getKey()).getAsString(), detail.getFallback(), "en_us text of " + kind);
			assertEquals(english.get(outer.getKey()).getAsString(), outer.getFallback(), "en_us text of the message");
		}
		assertEquals(Limit.values().length, keys.size());
	}

	private static String render(TranslatableContents contents) {
		Object[] args = contents.getArgs().clone();
		for (int i = 0; i < args.length; i++) {
			if (args[i] instanceof Component nested) args[i] = render((TranslatableContents) nested.getContents());
		}
		return String.format(Locale.ROOT, contents.getFallback(), args);
	}
}
