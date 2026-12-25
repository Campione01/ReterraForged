package raccoonman.reterraforged.server.hydrology;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import com.google.gson.GsonBuilder;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.platform.ConfigUtil;
import raccoonman.reterraforged.registries.RTFRegistries;

/** Read-only access to the preset bound to the server's effective worldgen registries. */
final class EffectivePresetCommands {
	private static final Pattern SAFE_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9 _-]{0,63}");
	private static final com.google.gson.Gson PRETTY_GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();

	private EffectivePresetCommands() {
	}

	static int show(CommandSourceStack source) {
		Preset preset = effectivePreset(source);
		if (preset == null) {
			source.sendFailure(Component.literal("No RTF preset is registered in the active server worldgen registries."));
			return 0;
		}
		String json = encode(preset);
		if (json == null) {
			source.sendFailure(Component.literal("The active RTF preset could not be encoded."));
			return 0;
		}
		source.sendSuccess(() -> Component.literal("Active RTF preset (read-only):\n" + json), false);
		return 1;
	}

	static int copy(CommandSourceStack source, String name) {
		if (!source.hasPermission(2)) {
			source.sendFailure(Component.literal("Only an operator can copy the active server preset."));
			return 0;
		}
		if (!isSafeName(name)) {
			source.sendFailure(Component.literal("Preset name must be 1-64 letters, digits, spaces, '_' or '-' and start with a letter or digit."));
			return 0;
		}
		Preset preset = effectivePreset(source);
		if (preset == null) {
			source.sendFailure(Component.literal("No RTF preset is registered in the active server worldgen registries."));
			return 0;
		}
		String json = encode(preset);
		if (json == null) {
			source.sendFailure(Component.literal("The active RTF preset could not be encoded."));
			return 0;
		}
		Path directory = ConfigUtil.rtf("presets");
		Path target = directory.resolve(name + ".json").normalize();
		if (!target.getParent().equals(directory.normalize())) {
			source.sendFailure(Component.literal("Invalid preset path."));
			return 0;
		}
		try {
			Files.createDirectories(directory);
			writeNew(target, json);
			source.sendSuccess(() -> Component.literal("Copied the active server preset to " + target.toAbsolutePath()), false);
			return 1;
		} catch (IOException | RuntimeException failure) {
			String reason = failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
			source.sendFailure(Component.literal("Could not copy the active preset: " + reason));
			return 0;
		}
	}

	private static Preset effectivePreset(CommandSourceStack source) {
		return source.getServer().registryAccess().lookup(RTFRegistries.PRESET)
			.flatMap(registry -> registry.get(Preset.KEY)).map(holder -> holder.value()).orElse(null);
	}

	private static String encode(Preset preset) {
		DataResult<com.google.gson.JsonElement> result = Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset);
		Optional<com.google.gson.JsonElement> value = result.result();
		return value.map(PRETTY_GSON::toJson).orElse(null);
	}

	static boolean isSafeName(String name) {
		return SAFE_NAME.matcher(name).matches() && !name.equals(".") && !name.equals("..");
	}

	static void writeNew(Path target, String text) throws IOException {
		Path temporary = target.resolveSibling("." + target.getFileName() + "." + java.util.UUID.randomUUID() + ".tmp");
		byte[] bytes = (text + System.lineSeparator()).getBytes(StandardCharsets.UTF_8);
		try {
			try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
				ByteBuffer buffer = ByteBuffer.wrap(bytes);
				while (buffer.hasRemaining()) channel.write(buffer);
				channel.force(true);
			}
			// No REPLACE_EXISTING: a copied preset must never overwrite an existing user file.
			Files.move(temporary, target);
		} catch (IOException | RuntimeException failure) {
			try {
				Files.deleteIfExists(temporary);
			} catch (IOException cleanup) {
				failure.addSuppressed(cleanup);
			}
			throw failure;
		}
	}
}
