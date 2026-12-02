package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;

public record HydrologyDomainId(String value) {
	public HydrologyDomainId {
		if (value == null || value.length() != 32) {
			throw new IllegalArgumentException("Hydrology domain id must be a 128-bit hex string");
		}
	}

	public static HydrologyDomainId create(long seed, IslandDomainFingerprint preset, int canonicalAnchorX, int canonicalAnchorZ, int algorithmVersion) {
		String source = seed + ":" + preset.value() + ":" + canonicalAnchorX + ":" + canonicalAnchorZ + ":" + algorithmVersion;
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8));
			StringBuilder value = new StringBuilder(32);
			for (int i = 0; i < 16; i++) {
				value.append(String.format("%02x", digest[i] & 0xFF));
			}
			return new HydrologyDomainId(value.toString());
		} catch (NoSuchAlgorithmException impossible) {
			throw new IllegalStateException("SHA-256 is unavailable", impossible);
		}
	}
}