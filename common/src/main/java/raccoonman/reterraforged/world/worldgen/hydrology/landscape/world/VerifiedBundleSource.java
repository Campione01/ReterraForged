package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CanonicalLandmassFile;

/** Pins what this bundle pass read, including the serialized envelope headers and compressed bytes. */
final class VerifiedBundleSource implements WorldFluvialRepositoryLoader.BundleSource {
	// One import's total retained serialized bytes. Frames beyond this budget keep just their proofs.
	private static final int RETAINED_BYTES = 4 << 20;

	private final WorldFluvialRepositoryLoader.BundleSource source;
	private final boolean requireNames;
	private final Map<String, Frame> frames = new HashMap<>();
	private int available = RETAINED_BYTES;

	VerifiedBundleSource(WorldFluvialRepositoryLoader.BundleSource source) {
		this.source = source;
		this.requireNames = false;
	}

	record Frame(long length, ArtifactFingerprint digest, @Nullable byte[] bytes) {}

	/** Only digests cross the boundary between the temporary packs and the world's live resources. */
	VerifiedBundleSource(WorldFluvialRepositoryLoader.BundleSource source, Map<String, Frame> checked) {
		this.source = source;
		this.requireNames = true;
		this.available = 0;
		this.frames.putAll(checked);
	}

	Map<String, Frame> proofs() {
		return Map.copyOf(this.frames);
	}

	@Override
	public @Nullable Set<String> names() throws IOException {
		var names = this.source.names();
		if (names == null && this.requireNames) throw new IOException("Missing selected datapack file list");
		return names;
	}

	@Override
	public InputStream open(String name) throws IOException {
		Frame frame = this.frames.get(name);
		if (frame != null) return this.reopen(name, frame);
		if (name.equals(WorldFluvialBinding.FILE_NAME) || name.equals(PreparationDispatchFile.FILE_NAME)) {
			return this.source.open(name); // Their original bytes are already retained by the metadata reader.
		}
		boolean smallFrame = name.equals(CanonicalLandmassFile.FILE_NAME)
			|| name.endsWith(ArtifactKey.suffix(ArtifactKind.MANIFEST))
			|| name.endsWith(ArtifactKey.suffix(ArtifactKind.VECTORS))
			|| name.endsWith(ArtifactKey.suffix(ArtifactKind.RILLS));
		return new FrameInput(this.source.open(name), name, null, smallFrame ? this.available : 0);
	}

	InputStream openVerified(String name) throws IOException {
		Frame frame = this.frames.get(name);
		if (frame == null) throw new IOException("The bundle file was not read to completion: " + name);
		return this.reopen(name, frame);
	}

	private InputStream reopen(String name, Frame frame) throws IOException {
		if (frame.bytes() != null) return new ByteArrayInputStream(frame.bytes());
		return new FrameInput(this.source.open(name), name, frame, 0);
	}

	static final class Changed extends IOException {
		private static final long serialVersionUID = 1L;

		Changed(String name) {
			super("The serialized bundle file changed after verification: " + name);
		}
	}

	private final class FrameInput extends InputStream {
		private final InputStream input;
		private final String name;
		private final @Nullable Frame expected;
		private final int capacity;
		private final MessageDigest digest = ArtifactFingerprint.sha256();
		private final byte[] one = new byte[1];
		private @Nullable ByteArrayOutputStream retained;
		private long length;
		private boolean complete;

		FrameInput(InputStream input, String name, @Nullable Frame expected, int capacity) {
			this.input = input;
			this.name = name;
			this.expected = expected;
			this.capacity = capacity;
			this.retained = capacity == 0 ? null : new ByteArrayOutputStream();
		}

		@Override
		public int read() throws IOException {
			int count = this.read(this.one, 0, 1);
			return count == -1 ? -1 : Byte.toUnsignedInt(this.one[0]);
		}

		@Override
		public int read(byte[] buffer, int offset, int length) throws IOException {
			int count = this.input.read(buffer, offset, length);
			if (count < 0) {
				this.finish();
			} else if (count > 0) {
				this.length += count;
				if (this.expected != null && this.length > this.expected.length()) throw new Changed(this.name);
				this.digest.update(buffer, offset, count);
				if (this.retained != null && this.length > this.capacity) this.retained = null;
				if (this.retained != null) this.retained.write(buffer, offset, count);
			}
			return count;
		}

		private void finish() throws IOException {
			if (this.complete) return;
			var seen = ArtifactFingerprint.ofBytes(this.digest.digest());
			if (this.expected != null) {
				if (this.length != this.expected.length() || !seen.equals(this.expected.digest())) throw new Changed(this.name);
			} else {
				byte[] bytes = this.retained == null ? null : this.retained.toByteArray();
				this.retained = null;
				if (bytes != null) VerifiedBundleSource.this.available -= bytes.length;
				VerifiedBundleSource.this.frames.put(this.name, new Frame(this.length, seen, bytes));
			}
			this.complete = true;
		}

		@Override
		public void close() throws IOException {
			this.input.close();
		}
	}
}
