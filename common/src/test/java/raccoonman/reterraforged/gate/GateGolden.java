package raccoonman.reterraforged.gate;

import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Golden files of the REALISTIC-off gates. A golden is a list of "key value" lines below a header that records the commit
 * and the JDK it was made with. With -Drtf.gate.update=true (or RTF_GATE_UPDATE=true) a gate writes its golden instead of
 * comparing.
 */
public final class GateGolden {
	public static final String UPDATE_PROPERTY = "rtf.gate.update";
	public static final String DIR_PROPERTY = "rtf.gate.dir";
	private static final int MAX_LISTED = 40;

	private GateGolden() {}

	public static boolean updating() {
		String value = System.getProperty(UPDATE_PROPERTY);
		if (value == null) {
			value = System.getenv("RTF_GATE_UPDATE");
		}
		return "true".equalsIgnoreCase(value);
	}

	public static Path directory() {
		String dir = System.getProperty(DIR_PROPERTY);
		return dir != null ? Path.of(dir) : Path.of("src", "test", "resources", "gates");
	}

	public static String jdk() {
		return System.getProperty("java.version") + " " + System.getProperty("java.vendor") + " (" + System.getProperty("java.vm.name") + " " + System.getProperty("java.vm.version") + ")";
	}

	/** Writes the golden in update mode, otherwise compares and fails with the keys that differ. */
	public static void check(String name, Map<String, String> actual) throws IOException {
		check(name, actual, false);
	}

	/** Like {@link #check} but entries that are not in the golden are allowed (the golden must be a subset). */
	public static void checkSubset(String name, Map<String, String> actual) throws IOException {
		check(name, actual, true);
	}

	private static void check(String name, Map<String, String> actual, boolean additionsAllowed) throws IOException {
		Path file = directory().resolve(name + ".txt");
		if (updating()) {
			write(file, name, actual);
			System.out.println("[gate] wrote " + file.toAbsolutePath() + " (" + actual.size() + " entries)");
			return;
		}
		if (!Files.isRegularFile(file)) {
			fail("Golden " + file.toAbsolutePath() + " is missing; create it with -D" + UPDATE_PROPERTY + "=true");
		}
		Golden golden = read(file);
		List<String> problems = new ArrayList<>();
		for (Map.Entry<String, String> entry : golden.entries.entrySet()) {
			String now = actual.get(entry.getKey());
			if (now == null) {
				problems.add("missing  " + entry.getKey());
				continue;
			}
			String difference = compare(entry.getValue(), now);
			if (difference != null) {
				problems.add("changed  " + entry.getKey() + ": " + difference);
			}
		}
		for (String key : actual.keySet()) {
			if (!additionsAllowed && !golden.entries.containsKey(key)) {
				problems.add("new      " + key + " " + actual.get(key));
			}
		}
		if (problems.isEmpty()) {
			return;
		}
		StringBuilder message = new StringBuilder();
		message.append("Gate ").append(name).append(": ").append(problems.size()).append(" of ").append(golden.entries.size()).append(" golden entries differ.\n");
		message.append("Golden made on commit ").append(golden.commit).append(" with JDK ").append(golden.jdk).append('\n');
		message.append("This run: commit ").append(commit()).append(" with JDK ").append(jdk()).append('\n');
		if (!golden.jdk.equals(jdk())) {
			message.append("THE JDK DIFFERS from the one the golden was made with. Math intrinsics may differ between JDK builds: "
				+ "regenerate the golden on this JDK from the reference commit before reading this as a terrain change.\n");
		}
		for (int i = 0; i < problems.size() && i < MAX_LISTED; i++) {
			message.append(problems.get(i)).append('\n');
		}
		if (problems.size() > MAX_LISTED) {
			message.append("... ").append(problems.size() - MAX_LISTED).append(" more\n");
		}
		fail(message.toString());
	}

	/**
	 * Compares two values token by token ("name=value", or positional tokens). A token written as "~name=value" is optional:
	 * a golden without it accepts it. Returns null when equal.
	 */
	static String compare(String golden, String now) {
		Map<String, String> before = tokens(golden);
		Map<String, String> after = tokens(now);
		StringBuilder difference = new StringBuilder();
		for (Map.Entry<String, String> token : before.entrySet()) {
			String value = after.get(token.getKey());
			if (value == null) {
				difference.append(" [").append(token.getKey()).append(" missing]");
			} else if (!value.equals(token.getValue())) {
				difference.append(" [").append(token.getKey()).append(' ').append(token.getValue()).append(" -> ").append(value).append(']');
			}
		}
		String[] parts = now.split(" ");
		for (int i = 0; i < parts.length; i++) {
			if (!parts[i].startsWith("~") && !before.containsKey(tokenName(parts[i], i))) {
				difference.append(" [new ").append(parts[i]).append(']');
			}
		}
		return difference.length() == 0 ? null : difference.toString().strip();
	}

	private static Map<String, String> tokens(String value) {
		Map<String, String> tokens = new LinkedHashMap<>();
		String[] parts = value.split(" ");
		for (int i = 0; i < parts.length; i++) {
			String raw = parts[i];
			int equals = raw.indexOf('=');
			tokens.put(tokenName(raw, i), equals < 0 ? raw : raw.substring(equals + 1));
		}
		return tokens;
	}

	private static String tokenName(String raw, int position) {
		String token = raw.startsWith("~") ? raw.substring(1) : raw;
		int equals = token.indexOf('=');
		return equals < 0 ? "#" + position : token.substring(0, equals);
	}

	private static void write(Path file, String name, Map<String, String> entries) throws IOException {
		StringBuilder text = new StringBuilder();
		text.append("# rtf gate ").append(name).append('\n');
		text.append("# commit ").append(commit()).append('\n');
		text.append("# jdk ").append(jdk()).append('\n');
		for (Map.Entry<String, String> entry : entries.entrySet()) {
			text.append(entry.getKey()).append(' ').append(entry.getValue()).append('\n');
		}
		Files.createDirectories(file.getParent());
		Files.writeString(file, text, StandardCharsets.UTF_8);
	}

	private static Golden read(Path file) throws IOException {
		Golden golden = new Golden();
		for (String raw : Files.readAllLines(file, StandardCharsets.UTF_8)) {
			String line = raw.strip();
			if (line.isEmpty()) {
				continue;
			}
			if (line.startsWith("# commit ")) {
				golden.commit = line.substring(9);
			} else if (line.startsWith("# jdk ")) {
				golden.jdk = line.substring(6);
			} else if (!line.startsWith("#")) {
				int space = line.indexOf(' ');
				golden.entries.put(line.substring(0, space), line.substring(space + 1));
			}
		}
		return golden;
	}

	/** HEAD of the repository the tests run in; "+local" when files other than gate files are uncommitted. */
	public static String commit() {
		String head = git("rev-parse", "--short=12", "HEAD");
		if (head == null || head.isBlank()) {
			return "unknown";
		}
		String status = git("status", "--porcelain");
		boolean local = false;
		if (status != null) {
			for (String line : status.split("\\R")) {
				if (!line.isBlank() && !line.contains("/gate/") && !line.contains("resources/gates/") && !line.endsWith("/gate") && !line.endsWith("resources/gates/")) {
					local = true;
				}
			}
		}
		return head.strip() + (local ? "+local" : "");
	}

	private static String git(String... args) {
		List<String> command = new ArrayList<>();
		command.add("git");
		command.addAll(List.of(args));
		try {
			Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
			byte[] out = process.getInputStream().readAllBytes();
			if (!process.waitFor(30, TimeUnit.SECONDS) || process.exitValue() != 0) {
				return null;
			}
			return new String(out, StandardCharsets.UTF_8);
		} catch (IOException e) {
			return null;
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return null;
		}
	}

	private static final class Golden {
		String commit = "unknown";
		String jdk = "unknown";
		final Map<String, String> entries = new LinkedHashMap<>();
	}
}
