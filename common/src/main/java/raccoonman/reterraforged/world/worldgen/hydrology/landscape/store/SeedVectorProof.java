package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.DigestInputStream;
import java.util.HashMap;
import java.util.Map;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;

/** One preflight and its integrated server. Never retains the decoded vectors or a reference to the world. */
public final class SeedVectorProof {
	private record Stamp(Path path, @Nullable Object key, long size, FileTime created, FileTime modified) {
		static @Nullable Stamp read(Path path) throws IOException {
			var attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
			return attrs.isRegularFile() ? new Stamp(path, attrs.fileKey(), attrs.size(), attrs.creationTime(), attrs.lastModifiedTime()) : null;
		}
	}

	private record Checked(Stamp stamp, ArtifactFingerprint digest) {
		boolean matches(@Nullable Stamp current) throws IOException {
			if (!this.stamp.equals(current)) return false;
			var sha = ArtifactFingerprint.sha256();
			try (var input = new DigestInputStream(Files.newInputStream(this.stamp.path()), sha)) {
				if (input.transferTo(OutputStream.nullOutputStream()) != this.stamp.size()) return false;
			}
			return this.digest.equals(ArtifactFingerprint.ofBytes(sha.digest()));
		}
	}

	private final Map<ArtifactFingerprint, Checked> checked = new HashMap<>();
	private int reused;

	public int reused() {
		return this.reused;
	}

	// Called only after checking the world, entry, raster (including its lead hash), and rills again.
	void verify(StoredFormReader reader, HydrologyArtifactStore artifacts, Path raster, RasterContainer.VerifiedIndex index,
		LandmassEntry entry) throws StoredLandmassException {
		var path = artifacts.directory().resolve(entry.storedForm().vectors().fileName());
		var stamp = StoredFormReaders.readPart(entry, StoredLandmassException.Part.VECTORS, () -> Stamp.read(path));
		var previous = this.checked.get(entry.hash());
		if (previous != null) {
			if (StoredFormReaders.readPart(entry, StoredLandmassException.Part.VECTORS, () -> previous.matches(stamp))) {
				this.reused++;
			} else {
				reader.open(artifacts, raster, index, entry, 1, HydrologyParallelism.direct());
			}
			return;
		}
		var sha = ArtifactFingerprint.sha256();
		var input = StoredFormReaders.readPart(entry, StoredLandmassException.Part.VECTORS, () -> artifacts.digestingRequiredRead(sha));
		reader.open(input, raster, index, entry, 1, HydrologyParallelism.direct());
		if (stamp != null) this.checked.put(entry.hash(), new Checked(stamp, ArtifactFingerprint.ofBytes(sha.digest())));
	}
}
