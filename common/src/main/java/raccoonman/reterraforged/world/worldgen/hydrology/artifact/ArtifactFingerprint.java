package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

public final class ArtifactFingerprint {
	public static final int BYTE_LENGTH = 32;
	private static final char[] HEX = "0123456789abcdef".toCharArray();

	private final byte[] value;
	private final int hashCode;

	private ArtifactFingerprint(byte[] value) {
		if (value.length != BYTE_LENGTH) {
			throw new IllegalArgumentException("Artifact fingerprint must contain 32 bytes");
		}
		this.value = value.clone();
		this.hashCode = Arrays.hashCode(this.value);
	}

	public static ArtifactFingerprint ofBytes(byte[] value) {
		return new ArtifactFingerprint(value);
	}

	public static ArtifactFingerprint parse(String value) {
		if (value == null || value.length() != BYTE_LENGTH * 2) {
			throw new IllegalArgumentException("Artifact fingerprint must be a SHA-256 hex string");
		}
		byte[] bytes = new byte[BYTE_LENGTH];
		for (int i = 0; i < bytes.length; i++) {
			int high = Character.digit(value.charAt(i * 2), 16);
			int low = Character.digit(value.charAt(i * 2 + 1), 16);
			if (high < 0 || low < 0) throw new IllegalArgumentException("Artifact fingerprint contains non-hex characters");
			bytes[i] = (byte) ((high << 4) | low);
		}
		return new ArtifactFingerprint(bytes);
	}

	public static ArtifactFingerprint hashUtf8(String value) {
		return hash(value.getBytes(StandardCharsets.UTF_8));
	}

	public static ArtifactFingerprint hash(byte[] value) {
		return new ArtifactFingerprint(sha256().digest(value));
	}

	public byte[] bytes() {
		return this.value.clone();
	}

	public String value() {
		char[] chars = new char[this.value.length * 2];
		for (int i = 0; i < this.value.length; i++) {
			int part = this.value[i] & 0xFF;
			chars[i * 2] = HEX[part >>> 4];
			chars[i * 2 + 1] = HEX[part & 0x0F];
		}
		return new String(chars);
	}

	@Override
	public boolean equals(Object object) {
		return object == this || object instanceof ArtifactFingerprint other && Arrays.equals(this.value, other.value);
	}

	@Override
	public int hashCode() {
		return this.hashCode;
	}

	@Override
	public String toString() {
		return this.value();
	}

	public static MessageDigest sha256() {
		try {
			return MessageDigest.getInstance("SHA-256");
		} catch (NoSuchAlgorithmException impossible) {
			throw new IllegalStateException("SHA-256 is unavailable", impossible);
		}
	}
}
