package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.WorldRecord;

/** Independent evidence that a saved world has already accepted its hydrology snapshot. */
final class WorldInitializationReceipt {
	static final int VERSION = 1;
	private static final int MAGIC = 0x52544649;
	private static final int BODY_BYTES = Integer.BYTES * 2 + ArtifactFingerprint.BYTE_LENGTH * 2;
	private static final int FILE_BYTES = BODY_BYTES + ArtifactFingerprint.BYTE_LENGTH;

	private WorldInitializationReceipt() {}

	static Path path(Path storeRoot) {
		return storeRoot.resolveSibling(storeRoot.getFileName() + ".initialized");
	}

	static boolean exists(Path storeRoot) {
		return Files.exists(path(storeRoot), LinkOption.NOFOLLOW_LINKS);
	}

	static Path pendingPath(Path storeRoot) {
		return storeRoot.resolve(".initialization-pending");
	}

	static void require(Path storeRoot, WorldRecord world) throws IOException {
		require(storeRoot, world, false);
	}

	/** Returns true only for a verified receipt still awaiting publication after the directory move. */
	static boolean require(Path storeRoot, WorldRecord world, boolean allowPending) throws IOException {
		var path = path(storeRoot);
		boolean pending = !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS);
		if (pending) {
			if (!allowPending || !Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("The world initialization receipt is missing");
			path = pendingPath(storeRoot);
			if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("The world initialization receipt is missing");
		}
		byte[] found;
		try (var input = Files.newInputStream(path)) {
			found = input.readNBytes(FILE_BYTES + 1);
		}
		if (!Arrays.equals(encode(world), found)) {
			throw new IOException("The initialization receipt does not bind the committed world record and bundle");
		}
		return pending;
	}

	/** The private staging directory and its complete receipt become visible in the same atomic move. */
	static void stage(Path staging, WorldRecord world) throws IOException {
		var bytes = ByteBuffer.wrap(encode(world));
		try (var channel = FileChannel.open(pendingPath(staging), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
			while (bytes.hasRemaining()) channel.write(bytes);
			channel.force(true);
		}
	}

	static void publish(Path storeRoot) throws IOException {
		var target = path(storeRoot);
		if (!Files.notExists(target, LinkOption.NOFOLLOW_LINKS)) throw new IOException("The world already has an initialization receipt");
		Files.move(pendingPath(storeRoot), target, StandardCopyOption.ATOMIC_MOVE);
	}

	private static byte[] encode(WorldRecord world) throws IOException {
		var seal = world.seal();
		if (seal == null) throw new IOException("A world initialization receipt requires a sealed v4 world record");
		var output = ByteBuffer.allocate(FILE_BYTES);
		output.putInt(MAGIC).putInt(VERSION).put(world.identityKey().bytes()).put(seal.bindingDigest().bytes());
		output.put(ArtifactFingerprint.hash(Arrays.copyOf(output.array(), BODY_BYTES)).bytes());
		return output.array();
	}
}
