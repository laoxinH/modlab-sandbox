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

import external.org.apache.commons.lang3.ClassUtils;

/**
 * Minimal subset of Apache Commons Lang {@code MemberUtils} required by legacy
 * {@code de.robv.android.xposed.XposedHelpers}.
 */
public final class MemberUtils {
    private static final Class<?>[] ORDERED_PRIMITIVE_TYPES = {
        Byte.TYPE,
        Short.TYPE,
        Character.TYPE,
        Integer.TYPE,
        Long.TYPE,
        Float.TYPE,
        Double.TYPE,
    };

    private MemberUtils() {}

    public static int compareParameterTypes(Class<?>[] left, Class<?>[] right, Class<?>[] actual) {
        float leftCost = getTotalTransformationCost(actual, left);
        float rightCost = getTotalTransformationCost(actual, right);
        return Float.compare(leftCost, rightCost);
    }

    private static float getTotalTransformationCost(Class<?>[] srcArgs, Class<?>[] destArgs) {
        float total = 0.0f;
        for (int i = 0; i < srcArgs.length; i++) {
            total += getObjectTransformationCost(srcArgs[i], destArgs[i]);
        }
        return total;
    }

    private static float getObjectTransformationCost(Class<?> srcClass, Class<?> destClass) {
        if (destClass.isPrimitive()) {
            return getPrimitivePromotionCost(srcClass, destClass);
        }
        float cost = 0.0f;
        Class<?> curr = srcClass;
        if (curr != null && curr.isPrimitive()) {
            curr = ClassUtils.primitiveToWrapper(curr);
            cost += 0.5f;
        }
        while (curr != null && !destClass.equals(curr)) {
            if (destClass.isInterface() && ClassUtils.isAssignable(curr, destClass, true)) {
                cost += 0.25f;
                break;
            }
            cost += 1.0f;
            curr = curr.getSuperclass();
        }
        if (curr == null) {
            cost += 1.5f;
        }
        return cost;
    }

    private static float getPrimitivePromotionCost(Class<?> srcClass, Class<?> destClass) {
        if (srcClass == null) {
            return 1.5f;
        }
        float cost = 0.0f;
        Class<?> cls = srcClass;
        if (!cls.isPrimitive()) {
            cost += 0.1f;
            cls = ClassUtils.wrapperToPrimitive(cls);
        }
        for (int i = 0; cls != destClass && i < ORDERED_PRIMITIVE_TYPES.length; i++) {
            if (cls == ORDERED_PRIMITIVE_TYPES[i]) {
                cost += 0.1f;
                if (i < ORDERED_PRIMITIVE_TYPES.length - 1) {
                    cls = ORDERED_PRIMITIVE_TYPES[i + 1];
                }
            }
        }
        return cost;
    }
}
