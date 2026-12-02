package raccoonman.reterraforged.test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Lets a local build runner admit a large test subprocess immediately before it starts. */
public final class HeavyJvmTestGuard {
	private HeavyJvmTestGuard() {
	}

	public static void await(String name) throws IOException, InterruptedException {
		String guard = System.getenv("RTF_FLUVIAL_TEST_JVM_GUARD");
		if (guard == null) return;
		var process = new ProcessBuilder("pwsh", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden",
			"-File", guard, "-Name", name).redirectErrorStream(true).start();
		String receipt = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
		if (process.waitFor() != 0) throw new IOException("Test JVM admission failed for " + name + ":\n" + receipt);
	}
}
