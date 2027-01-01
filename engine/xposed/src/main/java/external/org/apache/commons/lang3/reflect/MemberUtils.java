package external.org.apache.commons.lang3.reflect;

import java.util.HashMap;
import java.util.Map;

/** Minimal subset of commons-lang3 MemberUtils needed by the legacy XposedHelpers port. */
public final class MemberUtils {
	private MemberUtils() {}

	private static final Map<Class<?>, Integer> PRIMITIVE_DISTANCE = new HashMap<>();
	static {
		PRIMITIVE_DISTANCE.put(Byte.TYPE, 1);
		PRIMITIVE_DISTANCE.put(Short.TYPE, 2);
		PRIMITIVE_DISTANCE.put(Character.TYPE, 2);
		PRIMITIVE_DISTANCE.put(Integer.TYPE, 3);
		PRIMITIVE_DISTANCE.put(Long.TYPE, 4);
		PRIMITIVE_DISTANCE.put(Float.TYPE, 5);
		PRIMITIVE_DISTANCE.put(Double.TYPE, 6);
	}

	public static int compareParameterTypes(Class<?>[] left, Class<?>[] right, Class<?>[] actual) {
		float leftCost = getTotalTransformationCost(actual, left);
		float rightCost = getTotalTransformationCost(actual, right);
		return leftCost < rightCost ? -1 : (rightCost < leftCost ? 1 : 0);
	}

	private static float getTotalTransformationCost(Class<?>[] srcArgs, Class<?>[] destArgs) {
		float total = 0f;
		for (int i = 0; i < srcArgs.length; i++) {
			total += getObjectTransformationCost(srcArgs[i], destArgs[i]);
		}
		return total;
	}

	private static float getObjectTransformationCost(Class<?> srcClass, Class<?> destClass) {
		if (destClass.isPrimitive()) {
			if (srcClass == destClass) return 0f;
			Integer d = PRIMITIVE_DISTANCE.get(destClass);
			if (d != null && srcClass.isPrimitive()) {
				Integer s = PRIMITIVE_DISTANCE.get(srcClass);
				if (s != null) return Math.max(0, d - s) * 0.1f;
			}
			return 1f;
		}
		if (srcClass == null) return 1f;
		if (destClass.isAssignableFrom(srcClass)) {
			if (destClass == Object.class) return 0.5f;
			if (destClass == srcClass) return 0f;
			float steps = 0f;
			Class<?> curr = srcClass;
			while (curr != null && destClass != curr) {
				steps += 0.1f;
				curr = curr.getSuperclass();
				if (curr == null) {
					// interface hierarchy
					steps += 0.1f;
					break;
				}
			}
			return steps;
		}
		return 2f;
	}
}
