package raccoonman.reterraforged.server.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

// The six travel lines WorldArrivals sends go out by key with an English fallback; both language files carry each key, the English
// one with exactly the fallback's text, so a client with RTF shows the line in its language and one without still reads English.
class TravelMessagesLangTest {
	private record Row(String key, String english, String chinese) {
	}

	private static final List<Row> ROWS = List.of(
		new Row("unavailable", "Hydrology travel: the destination is unavailable.",
			"水文传送：目的地不可用。"),
		new Row("queueFull", "Hydrology travel: the queue is full. Try again later.",
			"水文传送：队列已满，请稍后再试。"),
		new Row("queued", "Hydrology travel queued. You can keep playing while the destination is prepared.",
			"水文传送已排队。准备目的地期间可以继续游戏。"),
		new Row("prepareFailed", "Hydrology travel: the destination could not be prepared.",
			"水文传送：无法准备目的地。"),
		new Row("complete", "Hydrology travel complete.",
			"水文传送完成。"),
		new Row("rejected", "Hydrology travel: refused by the server.",
			"水文传送：服务器拒绝了此次传送。"));

	@Test
	void eachTravelLineIsInBothLanguageFiles() throws IOException {
		JsonObject english = lang("en_us");
		JsonObject chinese = lang("zh_cn");
		for (Row row : ROWS) {
			String key = "reterraforged.server.hydrology.travel." + row.key();
			assertTrue(english.has(key), key + " in en_us");
			assertTrue(chinese.has(key), key + " in zh_cn");
			assertEquals(row.english(), english.get(key).getAsString(), key);
			assertEquals(row.chinese(), chinese.get(key).getAsString(), key);
		}
	}

	@Test
	void theLineAboutRiversKeptForMemoryIsInBothLanguageFiles() throws IOException {
		assertEquals(MemoryRefusalNotice.ENGLISH, lang("en_us").get(MemoryRefusalNotice.KEY).getAsString());
		assertEquals("分配的内存不足，无法计算这个陆块，此处将保留 RTF 河流。", lang("zh_cn").get(MemoryRefusalNotice.KEY).getAsString());
	}

	private static JsonObject lang(String code) throws IOException {
		try (var in = TravelMessagesLangTest.class.getResourceAsStream("/assets/reterraforged/lang/" + code + ".json")) {
			assertNotNull(in, code);
			return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
		}
	}
}
