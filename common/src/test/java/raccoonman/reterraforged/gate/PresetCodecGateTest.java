package raccoonman.reterraforged.gate;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonElement;
import com.google.gson.stream.JsonWriter;
import com.mojang.serialization.JsonOps;

import net.minecraft.util.GsonHelper;
import raccoonman.reterraforged.test.TestJvm;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/**
 * Gate G1: with REALISTIC off, every built-in preset encodes to the same preset file bytes and the same datapack file bytes
 * as at the reference commit. The preset file is written exactly as PresetListPage.PresetEntry.save writes it. The datapack
 * files come from GateDatapackMain in a child JVM.
 */
class PresetCodecGateTest {
	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void presetFilesMatchTheReference() throws Exception {
		Map<String, String> entries = new TreeMap<>();
		for (CellTileGateTest.Fixture fixture : CellTileGateTest.PRESETS) {
			Preset preset = fixture.preset().get();
			String text = presetFile(preset);
			Preset decoded = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, GsonHelper.parse(text)).getOrThrow();
			assertEquals(text, presetFile(decoded), fixture.name() + " does not survive a decode and encode");
			byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
			entries.put("preset/" + fixture.name(), "sha256=" + GateDatapackMain.sha256(bytes) + " bytes=" + bytes.length);
		}
		GateGolden.check("g1-preset-files", entries);
	}

	@Test
	void datapackFilesMatchTheReference() throws Exception {
		Path result = Files.createTempFile("rtf-gate-datapack", ".txt");
		Path output = result.resolveSibling(result.getFileName() + ".log");
		try {
			List<String> command = TestJvm.command("preset-datapack-gate", 3072);
			command.add("-cp");
			command.add(System.getProperty("java.class.path"));
			command.add(GateDatapackMain.class.getName());
			command.add(result.toString());
			// A Windows child inherits a below-normal priority class and the CPU affinity of this JVM.
			Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output.toFile()).start();
			try {
				if (!TestDeadlines.await(process, 10, TimeUnit.MINUTES) || process.exitValue() != 0) {
					throw new AssertionError("Datapack gate JVM failed; " + TestDeadlines.processState(process)
						+ "\n" + Files.readString(output));
				}
			} finally {
				if (process.isAlive()) process.destroyForcibly().waitFor();
			}
			Map<String, String> entries = new LinkedHashMap<>();
			for (String line : Files.readAllLines(result, StandardCharsets.UTF_8)) {
				if (!line.isBlank()) {
					int space = line.indexOf(' ');
					entries.put(line.substring(0, space), line.substring(space + 1));
				}
			}
			GateGolden.check("g1-datapack-files", entries);
		} finally {
			Files.deleteIfExists(output);
			Files.deleteIfExists(result);
		}
	}

	static String presetFile(Preset preset) throws IOException {
		JsonElement element = Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset).result().orElseThrow();
		StringWriter writer = new StringWriter();
		try (JsonWriter jsonWriter = new JsonWriter(writer)) {
			jsonWriter.setSerializeNulls(false);
			jsonWriter.setIndent("  ");
			GsonHelper.writeValue(jsonWriter, element, null);
		}
		return writer.toString();
	}
}
