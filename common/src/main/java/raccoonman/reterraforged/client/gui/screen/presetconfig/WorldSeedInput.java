package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.OptionalLong;

/** Strict parser for the editor's world-seed field; accepts the full signed 64-bit range. */
final class WorldSeedInput {
	private WorldSeedInput() {
	}

	static final int MAX_LENGTH = Long.toString(Long.MIN_VALUE).length();

	static OptionalLong parse(String text) {
		if (text == null || text.length() > MAX_LENGTH || !text.matches("-?[0-9]+")) {
			return OptionalLong.empty();
		}
		try {
			return OptionalLong.of(Long.parseLong(text));
		} catch (NumberFormatException invalid) {
			return OptionalLong.empty();
		}
	}
}
