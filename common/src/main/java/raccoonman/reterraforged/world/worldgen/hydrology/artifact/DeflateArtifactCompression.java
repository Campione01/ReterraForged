package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

public final class DeflateArtifactCompression implements ArtifactCompression {
	public static final int DEFAULT_LEVEL = 1;
	private final int level;

	public DeflateArtifactCompression(int level) {
		this.level = level;
	}

	int level() {
		return this.level;
	}

	@Override
	public CompressionCodec codec() {
		return CompressionCodec.DEFLATE;
	}

	@Override
	public boolean available() {
		return true;
	}

	@Override
	public byte[] compress(byte[] payload, ArtifactLimits limits) throws IOException {
		long maximum = limits.maximumEncodedBytes();
		ByteArrayOutputStream output = new ByteArrayOutputStream((int) Math.min(8192L, maximum));
		byte[] buffer = new byte[8192];
		Deflater deflater = new Deflater(this.level);
		try {
			deflater.setInput(payload);
			deflater.finish();
			while (!deflater.finished()) {
				int count = deflater.deflate(buffer);
				if (output.size() + (long) count > maximum) {
					throw new IOException("Compressed hydrology artifact exceeds configured limit");
				}
				output.write(buffer, 0, count);
			}
			return output.toByteArray();
		} finally {
			deflater.end();
		}
	}

	@Override
	public byte[] decompress(byte[] payload, int expectedLength, ArtifactLimits limits) throws IOException {
		if (expectedLength < 0 || expectedLength > limits.maximumUncompressedBytes()) {
			throw new ArtifactRejectedException("DEFLATE artifact decoded length exceeds configured limit");
		}

		byte[] decoded = new byte[expectedLength];
		Inflater inflater = new Inflater();
		try {
			inflater.setInput(payload);
			int offset = 0;
			while (offset < decoded.length && !inflater.finished()) {
				int count = inflater.inflate(decoded, offset, decoded.length - offset);
				if (count == 0) break;
				offset += count;
			}
			// Allow the trailer to be read while checking for output beyond the envelope length.
			if (offset != decoded.length || (!inflater.finished() && inflater.inflate(new byte[1]) != 0)) {
				throw new ArtifactRejectedException("DEFLATE artifact decoded length does not match its envelope");
			}
			if (!inflater.finished() || inflater.getRemaining() != 0) {
				throw new ArtifactRejectedException("DEFLATE artifact frame is incomplete or has trailing data");
			}
			return decoded;
		} catch (DataFormatException invalid) {
			throw new ArtifactRejectedException("DEFLATE artifact frame is invalid", invalid);
		} finally {
			inflater.end();
		}
	}
}
