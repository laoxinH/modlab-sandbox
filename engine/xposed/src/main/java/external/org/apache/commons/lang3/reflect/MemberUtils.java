/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements. See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License. You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package external.org.apache.commons.lang3.reflect;

import java.util.HashMap;
import java.util.Map;

/**
 * Minimal subset of Apache Commons Lang {@code MemberUtils} required by legacy
 * {@code de.robv.android.xposed.XposedHelpers}.
 */
public final class MemberUtils {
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

    private MemberUtils() {}

    public static int compareParameterTypes(Class<?>[] left, Class<?>[] right, Class<?>[] actual) {
        float leftCost = getTotalTransformationCost(actual, left);
        float rightCost = getTotalTransformationCost(actual, right);
        return Float.compare(leftCost, rightCost);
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
            if (srcClass == destClass) {
                return 0f;
            }
            Integer destRank = PRIMITIVE_DISTANCE.get(destClass);
            if (destRank != null && srcClass != null && srcClass.isPrimitive()) {
                Integer srcRank = PRIMITIVE_DISTANCE.get(srcClass);
                if (srcRank != null) {
                    return Math.max(0, destRank - srcRank) * 0.1f;
                }
            }
            return 1f;
        }
        if (srcClass == null) {
            return 1f;
        }
        if (destClass.isAssignableFrom(srcClass)) {
            if (destClass == srcClass) {
                return 0f;
            }
            if (destClass == Object.class) {
                return 0.5f;
            }
            float steps = 0f;
            Class<?> curr = srcClass;
            while (curr != null && destClass != curr) {
                steps += 0.1f;
                curr = curr.getSuperclass();
                if (curr == null) {
                    steps += 0.1f;
                    break;
                }
            }
            return steps;
        }
        return 2f;
    }
}
