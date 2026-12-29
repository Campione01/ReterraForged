package raccoonman.reterraforged.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.launch.MixinBootstrap;
import org.spongepowered.asm.launch.platform.container.ContainerHandleVirtual;
import org.spongepowered.asm.launch.platform.container.IContainerHandle;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.Mixins;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.mixin.transformer.IMixinTransformerFactory;
import org.spongepowered.asm.service.IClassBytecodeProvider;
import org.spongepowered.asm.service.IClassProvider;
import org.spongepowered.asm.service.IClassTracker;
import org.spongepowered.asm.service.IGlobalPropertyService;
import org.spongepowered.asm.service.IMixinAuditTrail;
import org.spongepowered.asm.service.IMixinService;
import org.spongepowered.asm.service.IPropertyKey;
import org.spongepowered.asm.service.ITransformerProvider;
import org.spongepowered.asm.service.MixinService;
import org.spongepowered.asm.service.MixinServiceAbstract;

import com.llamalad7.mixinextras.MixinExtrasBootstrap;

import raccoonman.reterraforged.platform.ModLoaderUtil;

/** Runs a test program in a JVM of its own, where Mixin changes the game as it does in a mod loader. In the JVM of JUnit it does not. */
public final class WovenGame {
	/** There is one of each of these. All other classes, the program's too, belong to the loader that applies the mixins. */
	private static final List<String> SHARED = List.of("java.", "javax.", "jdk.", "sun.", "com.sun.", "org.objectweb.asm.", "org.spongepowered.",
		"com.llamalad7.mixinextras.", "org.slf4j.", "org.apache.logging.", WovenGame.class.getName());

	private WovenGame() {}

	/** Where the class file goes that a transformer of another mod has made before any mixin. The file of the game stays what it is. */
	public static Path transformed(Path folder, String name) {
		return folder.resolve("transformed").resolve(name.replace('.', '/') + ".class");
	}

	private static InputStream beforeMixins(ClassLoader files, String name) throws IOException {
		Path transformed = transformed(Path.of(""), name);
		return Files.exists(transformed) ? Files.newInputStream(transformed) : files.getResourceAsStream(name.replace('.', '/') + ".class");
	}

	/** Runs the program without another mod. */
	public static void run(Path folder, Class<?> program, String... configurations) throws Exception {
		run(folder, program, List.of(), configurations);
	}

	/**
	 * Waits for the program and fails with its output unless it returns normally.
	 *
	 * @param folder an empty one, in which the program runs
	 * @param program a public class whose {@code main} gets no arguments
	 * @param otherMods the mods that {@link ModLoaderUtil#isLoaded} knows
	 * @param configurations of the mixins, for a dedicated server
	 */
	public static void run(Path folder, Class<?> program, List<String> otherMods, String... configurations) throws Exception {
		// Among the test resources these files would take the place of Fabric's in every test.
		Path services = Files.createDirectories(folder.resolve("services/META-INF/services"));
		Files.writeString(services.resolve(IMixinService.class.getName()), Service.class.getName());
		Files.writeString(services.resolve(IGlobalPropertyService.class.getName()), Properties.class.getName());
		// The class path goes through an argument file: it is longer than a Windows command line allows.
		Path arguments = folder.resolve("class-path.args");
		String classPath = folder.resolve("services") + File.pathSeparator + System.getProperty("java.class.path");
		Files.writeString(arguments, "-cp\n\"" + classPath.replace("\\", "\\\\") + "\"\n");
		// MixinExtras defines classes through a private method of the lookup.
		List<String> command = TestJvm.command("woven-game", 1536, "--add-opens=java.base/java.lang.invoke=ALL-UNNAMED", "@" + arguments,
			"-D" + ModLoaderUtil.OTHER_MODS + "=" + String.join(",", otherMods), WovenGame.class.getName(), program.getName());
		command.addAll(List.of(configurations));
		Path output = folder.resolve("output.txt");
		Process process = new ProcessBuilder(command).directory(folder.toFile()).redirectErrorStream(true).redirectOutput(output.toFile()).start();
		boolean ended;
		try {
			ended = TestDeadlines.await(process, 5, TimeUnit.MINUTES);
		} finally {
			process.destroyForcibly().waitFor();
		}
		String log = Files.readString(output);
		assertTrue(ended, () -> program.getSimpleName() + " did not end\n" + log);
		assertEquals(0, process.exitValue(), () -> program.getSimpleName() + " failed\n" + log);
	}

	/** In the JVM of its own: the name of the program, and the configurations. */
	public static void main(String[] args) {
		// The game redirects the standard streams into its log.
		PrintStream console = System.err;
		int status = 1;
		try {
			MixinBootstrap.init();
			IMixinTransformer transformer = ((Service) MixinService.getService()).newTransformer();
			MixinExtrasBootstrap.init();
			MixinEnvironment.getDefaultEnvironment().setSide(MixinEnvironment.Side.SERVER);
			for (int i = 1; i < args.length; i++) Mixins.addConfiguration(args[i]);
			var game = new Loader(transformer);
			Thread.currentThread().setContextClassLoader(game);
			game.loadClass(args[0]).getMethod("main", String[].class).invoke(null, (Object) new String[0]);
			status = 0;
		} catch (Throwable failure) {
			failure.printStackTrace(console);
		}
		// The threads of the game would keep the JVM alive.
		System.exit(status);
	}

	private static final class Loader extends ClassLoader {
		private final IMixinTransformer transformer;

		Loader(IMixinTransformer transformer) {
			super(WovenGame.class.getClassLoader());
			this.transformer = transformer;
		}

		@Override
		protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
			if (SHARED.stream().anyMatch(name::startsWith)) return super.loadClass(name, resolve);
			synchronized (this.getClassLoadingLock(name)) {
				Class<?> loaded = this.findLoadedClass(name);
				if (loaded == null) loaded = this.findClass(name);
				if (resolve) this.resolveClass(loaded);
				return loaded;
			}
		}

		@Override
		protected Class<?> findClass(String name) throws ClassNotFoundException {
			byte[] bytes;
			try (InputStream original = beforeMixins(this, name)) {
				// Mixin makes some classes that no file has.
				bytes = original == null ? this.transformer.generateClass(MixinEnvironment.getCurrentEnvironment(), name)
					: this.transformer.transformClassBytes(name, name, original.readAllBytes());
			} catch (IOException unreadable) {
				throw new ClassNotFoundException(name, unreadable);
			}
			if (bytes == null) throw new ClassNotFoundException(name);
			return this.defineClass(name, bytes, 0, bytes.length);
		}
	}

	/** What Mixin asks of a mod loader. */
	public static final class Service extends MixinServiceAbstract implements IClassProvider, IClassBytecodeProvider {
		private static final ClassLoader CLASSES = WovenGame.class.getClassLoader();

		IMixinTransformer newTransformer() {
			return this.getInternal(IMixinTransformerFactory.class).createTransformer();
		}

		@Override public String getName() { return "WovenGame"; }
		@Override public boolean isValid() { return true; }
		@Override public MixinEnvironment.Phase getInitialPhase() { return MixinEnvironment.Phase.DEFAULT; }
		@Override public IClassProvider getClassProvider() { return this; }
		@Override public IClassBytecodeProvider getBytecodeProvider() { return this; }
		@Override public ITransformerProvider getTransformerProvider() { return null; }
		@Override public IClassTracker getClassTracker() { return null; }
		@Override public IMixinAuditTrail getAuditTrail() { return null; }
		@Override public Collection<String> getPlatformAgents() { return List.of(); }
		@Override public IContainerHandle getPrimaryContainer() { return new ContainerHandleVirtual(this.getName()); }
		@Override public InputStream getResourceAsStream(String name) { return CLASSES.getResourceAsStream(name); }
		@Override public URL[] getClassPath() { return new URL[0]; }
		@Override public Class<?> findClass(String name) throws ClassNotFoundException { return this.findClass(name, true); }
		@Override public Class<?> findAgentClass(String name, boolean initialize) throws ClassNotFoundException { return this.findClass(name, initialize); }

		@Override
		public Class<?> findClass(String name, boolean initialize) throws ClassNotFoundException {
			return Class.forName(name, initialize, CLASSES);
		}

		@Override
		public ClassNode getClassNode(String name) throws ClassNotFoundException, IOException {
			return this.getClassNode(name, true, 0);
		}

		@Override
		public ClassNode getClassNode(String name, boolean runTransformers) throws ClassNotFoundException, IOException {
			return this.getClassNode(name, runTransformers, 0);
		}

		@Override
		public ClassNode getClassNode(String name, boolean runTransformers, int readerFlags) throws ClassNotFoundException, IOException {
			// Mixin's service for ModLauncher, and so for NeoForge, refuses this.
			if (!runTransformers) throw new IllegalArgumentException("No untransformed bytecode of " + name);
			try (InputStream bytes = beforeMixins(CLASSES, name)) {
				if (bytes == null) throw new ClassNotFoundException(name);
				var node = new ClassNode();
				new ClassReader(bytes).accept(node, readerFlags);
				return node;
			}
		}
	}

	/** Where Mixin keeps its state. */
	public static final class Properties implements IGlobalPropertyService {
		private record Key(String name) implements IPropertyKey { }

		private final Map<IPropertyKey, Object> values = new HashMap<>();

		@Override public IPropertyKey resolveKey(String name) { return new Key(name); }
		@Override public <T> T getProperty(IPropertyKey key) { return this.getProperty(key, null); }
		@Override public void setProperty(IPropertyKey key, Object value) { this.values.put(key, value); }

		@Override
		@SuppressWarnings("unchecked")
		public <T> T getProperty(IPropertyKey key, T missing) {
			return (T) this.values.getOrDefault(key, missing);
		}

		@Override
		public String getPropertyString(IPropertyKey key, String missing) {
			return this.values.getOrDefault(key, missing).toString();
		}
	}
}
