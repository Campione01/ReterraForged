package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.BufferedOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import raccoonman.reterraforged.world.worldgen.TestContexts;

/**
 * Manual: StoredWorldExpressionTest's generator, keeping its working directory (with the world store the import wrote) and writing
 * every hashed sample record (x, z, height bits, water bits, terrain, mark, landform, flags; 23 bytes each) to a file, so the
 * golden's values can be compared between two builds. Usage: StoredWorldExpressionSamples <fresh work dir> <fresh output dir> <samples file>
 */
public final class StoredWorldExpressionSamples {
	private StoredWorldExpressionSamples() {
	}

	public static void main(String[] args) throws Exception {
		if (args.length != 3) throw new IllegalArgumentException("Usage: StoredWorldExpressionSamples <fresh work dir> <fresh output dir> <samples file>");
		Path work = Files.createDirectory(Path.of(args[0]).toAbsolutePath().normalize()).toRealPath();
		TestContexts.bootstrapMinecraft();
		try (var out = new BufferedOutputStream(Files.newOutputStream(Path.of(args[2])))) {
			StoredWorldExpressionTest.samples = out;
			StoredWorldExpressionTest.regenerate(work, Path.of(args[1]).toAbsolutePath().normalize());
		} finally {
			StoredWorldExpressionTest.samples = null;
		}
	}
}
