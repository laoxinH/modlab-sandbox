package external.org.apache.commons.lang3;

import java.util.HashMap;
import java.util.Map;

/** Minimal subset of commons-lang3 ClassUtils needed by the legacy XposedHelpers port. */
public final class ClassUtils {
	private ClassUtils() {}

	private static final Map<Class<?>, Class<?>> PRIMITIVE_WRAPPER_MAP = new HashMap<>();
	static {
		PRIMITIVE_WRAPPER_MAP.put(Boolean.TYPE, Boolean.class);
		PRIMITIVE_WRAPPER_MAP.put(Byte.TYPE, Byte.class);
		PRIMITIVE_WRAPPER_MAP.put(Character.TYPE, Character.class);
		PRIMITIVE_WRAPPER_MAP.put(Short.TYPE, Short.class);
		PRIMITIVE_WRAPPER_MAP.put(Integer.TYPE, Integer.class);
		PRIMITIVE_WRAPPER_MAP.put(Long.TYPE, Long.class);
		PRIMITIVE_WRAPPER_MAP.put(Double.TYPE, Double.class);
		PRIMITIVE_WRAPPER_MAP.put(Float.TYPE, Float.class);
		PRIMITIVE_WRAPPER_MAP.put(Void.TYPE, Void.TYPE);
	}

	public static Class<?> getClass(ClassLoader classLoader, String className, boolean initialize)
			throws ClassNotFoundException {
		try {
			Class<?> clazz;
			if (className.endsWith("[]")) {
				int dims = 0;
				String base = className;
				while (base.endsWith("[]")) {
					dims++;
					base = base.substring(0, base.length() - 2);
				}
				Class<?> component = primitiveClass(base);
				if (component == null) {
					component = Class.forName(base, initialize, classLoader);
				}
				for (int i = 0; i < dims; i++) {
					component = java.lang.reflect.Array.newInstance(component, 0).getClass();
				}
				clazz = component;
			} else {
				Class<?> prim = primitiveClass(className);
				clazz = prim != null ? prim : Class.forName(className, initialize, classLoader);
			}
			return clazz;
		} catch (ClassNotFoundException e) {
			throw e;
		} catch (Throwable t) {
			throw new ClassNotFoundException(className, t);
		}
	}

	private static Class<?> primitiveClass(String name) {
		switch (name) {
			case "boolean": return Boolean.TYPE;
			case "byte": return Byte.TYPE;
			case "char": return Character.TYPE;
			case "short": return Short.TYPE;
			case "int": return Integer.TYPE;
			case "long": return Long.TYPE;
			case "float": return Float.TYPE;
			case "double": return Double.TYPE;
			case "void": return Void.TYPE;
			default: return null;
		}
	}

	public static boolean isAssignable(Class<?>[] classArray, Class<?>[] toClassArray, boolean autoboxing) {
		if (classArray == null || toClassArray == null) return false;
		if (classArray.length != toClassArray.length) return false;
		for (int i = 0; i < classArray.length; i++) {
			Class<?> cls = classArray[i];
			Class<?> to = toClassArray[i];
			if (cls == null) {
				if (to.isPrimitive()) return false;
				continue;
			}
			if (to == null) return false;
			if (to.isAssignableFrom(cls)) continue;
			if (autoboxing) {
				Class<?> wrapped = PRIMITIVE_WRAPPER_MAP.get(cls);
				if (wrapped != null && to.isAssignableFrom(wrapped)) continue;
				Class<?> unboxed = primitiveOfWrapper(cls);
				if (unboxed != null && to.isAssignableFrom(unboxed)) continue;
			}
			return false;
		}
		return true;
	}

	private static Class<?> primitiveOfWrapper(Class<?> cls) {
		for (Map.Entry<Class<?>, Class<?>> e : PRIMITIVE_WRAPPER_MAP.entrySet()) {
			if (e.getValue() == cls) return e.getKey();
		}
		return null;
	}
}
