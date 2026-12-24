package raccoonman.reterraforged.compat.hooks;

import java.io.IOException;

import org.jetbrains.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;

/** The classes of the game and of other mods as their jars have them. Neither loads nor transforms a class, on any side and thread. */
public final class ClassFiles {

	private ClassFiles() {
	}

	/**
	 * @param name with slashes
	 * @return null if there is no such file
	 */
	public static @Nullable ClassNode read(String name) throws IOException {
		// ModLauncher's Mixin service rejects requests for untransformed classes. It finds files through the context loader, which not every thread has.
		try (var file = ClassFiles.class.getClassLoader().getResourceAsStream(name + ".class")) {
			if (file == null) {
				return null;
			}
			var node = new ClassNode();
			new ClassReader(file).accept(node, 0);
			return node;
		}
	}
}
