package raccoonman.reterraforged.test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Takes the local runner's one-shot memory reading just before a test JVM starts. */
public final class HeavyJvmTestGuard {
	private HeavyJvmTestGuard() {}

	public static int heap(String name, int requestedMiB) throws IOException, InterruptedException {
		String guard = System.getenv("RTF_FLUVIAL_TEST_JVM_GUARD");
		if (guard == null) return requestedMiB;
		var process = new ProcessBuilder("pwsh", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden",
			"-File", guard, "-Name", name, "-HeapMiB", Integer.toString(requestedMiB)).redirectErrorStream(true).start();
		String receipt = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
		if (process.waitFor() != 0) throw new IOException("Test JVM resource reading failed for " + name + ":\n" + receipt);
		return Integer.parseInt(receipt);
	}
}
