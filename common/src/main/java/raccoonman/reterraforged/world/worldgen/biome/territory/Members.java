package raccoonman.reterraforged.world.worldgen.biome.territory;

/** Reads members of mods that RTF does not depend on, after a contract of {@code OptionalHooks} has found them. */
final class Members {
	private Members() {
	}

	static Class<?> type(String name) throws ClassNotFoundException {
		return Class.forName(name, true, Members.class.getClassLoader());
	}

	/** A public static field. */
	static Object constant(Class<?> owner, String name) throws ReflectiveOperationException {
		return owner.getField(name).get(null);
	}

	/** A public method without arguments. */
	static Object call(Class<?> owner, Object target, String name) throws ReflectiveOperationException {
		return owner.getMethod(name).invoke(target);
	}

	/** A field that is not public. */
	static Object field(Class<?> owner, Object target, String name) throws ReflectiveOperationException {
		var field = owner.getDeclaredField(name);
		field.setAccessible(true);
		return field.get(target);
	}
}
