package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import java.util.Locale;

import net.minecraft.network.chat.Component;

/** Player text for an export refused because a size or count limit was exceeded. */
final class ExportLimitMessages {
	static final String LIMIT = "reterraforged.server.hydrology.export.limit";

	private ExportLimitMessages() {
	}

	static Component refusal(ExportResult.LimitExceeded limit) {
		return Component.translatableWithFallback(LIMIT,
			"Cannot export: %s Export fewer landmasses with /rtf hydrology export selected.", detail(limit));
	}

	static String key(ExportResult.Limit kind) {
		return switch (kind) {
			case ISLANDS -> LIMIT + ".islands";
			case ZIP_BYTES -> LIMIT + ".zipBytes";
			case BUNDLE_BYTES -> LIMIT + ".bundleBytes";
			case DECODED_BYTES -> LIMIT + ".decodedBytes";
			case GEOMETRY_REFERENCES -> LIMIT + ".geometryReferences";
		};
	}

	private static Component detail(ExportResult.LimitExceeded limit) {
		String key = key(limit.kind());
		return switch (limit.kind()) {
			case ISLANDS -> Component.translatableWithFallback(key,
				"%s landmasses selected; at most %s can be exported.", limit.actual(), limit.maximum());
			case ZIP_BYTES -> Component.translatableWithFallback(key,
				"The datapack would be %s MB, over the %s MB limit.", megabytesUp(limit.actual()), megabytesDown(limit.maximum()));
			case BUNDLE_BYTES -> Component.translatableWithFallback(key,
				"The river data to export is %s MB, over the %s MB limit.", megabytesUp(limit.actual()), megabytesDown(limit.maximum()));
			case DECODED_BYTES -> Component.translatableWithFallback(key,
				"The river data would take %s MB once unpacked, over the %s MB limit.", megabytesUp(limit.actual()), megabytesDown(limit.maximum()));
			case GEOMETRY_REFERENCES -> Component.translatableWithFallback(key,
				"The selected landmasses have too many terrain pieces (%s; at most %s).", limit.actual(), limit.maximum());
		};
	}

	/** Rounded up, so a size over its limit never reads as equal to the limit. */
	static String megabytesUp(long bytes) {
		long whole = bytes >> 20;
		long tenths = ((bytes & ((1L << 20) - 1)) * 10 + (1L << 20) - 1) >> 20;
		if (tenths == 10) {
			whole++;
			tenths = 0;
		}
		return megabytes(whole, tenths);
	}

	static String megabytesDown(long bytes) {
		return megabytes(bytes >> 20, ((bytes & ((1L << 20) - 1)) * 10) >> 20);
	}

	private static String megabytes(long whole, long tenths) {
		return tenths == 0 ? Long.toString(whole) : String.format(Locale.ROOT, "%d.%d", whole, tenths);
	}
}
