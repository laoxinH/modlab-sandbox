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
package external.org.apache.commons.lang3;

import java.lang.reflect.Array;
import java.util.HashMap;
import java.util.Map;

/**
 * Minimal subset of Apache Commons Lang {@code ClassUtils} required by legacy
 * {@code de.robv.android.xposed.XposedHelpers}.
 */
public final class ClassUtils {
    private static final Map<Class<?>, Class<?>> PRIMITIVE_WRAPPER_MAP = new HashMap<>();
    private static final Map<Class<?>, Class<?>> WRAPPER_PRIMITIVE_MAP = new HashMap<>();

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

        for (Map.Entry<Class<?>, Class<?>> entry : PRIMITIVE_WRAPPER_MAP.entrySet()) {
            Class<?> primitive = entry.getKey();
            Class<?> wrapper = entry.getValue();
            if (!primitive.equals(wrapper)) {
                WRAPPER_PRIMITIVE_MAP.put(wrapper, primitive);
            }
        }
    }

    private ClassUtils() {}

    public static Class<?> getClass(ClassLoader classLoader, String className, boolean initialize)
            throws ClassNotFoundException {
        if (className == null) {
            throw new ClassNotFoundException("className must not be null");
        }
        try {
            if (className.endsWith("[]")) {
                return resolveArrayClass(classLoader, className, initialize);
            }
            Class<?> prim = primitiveClass(className);
            return prim != null ? prim : Class.forName(className, initialize, classLoader);
        } catch (ClassNotFoundException e) {
            throw e;
        } catch (Throwable t) {
            throw new ClassNotFoundException(className, t);
        }
    }

    private static Class<?> resolveArrayClass(ClassLoader classLoader, String className, boolean initialize)
            throws ClassNotFoundException {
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
            component = Array.newInstance(component, 0).getClass();
        }
        return component;
    }

    public static boolean isAssignable(Class<?>[] classArray, Class<?>[] toClassArray, boolean autoboxing) {
        if (classArray == null || toClassArray == null || classArray.length != toClassArray.length) {
            return false;
        }
        for (int i = 0; i < classArray.length; i++) {
            if (!isAssignable(classArray[i], toClassArray[i], autoboxing)) {
                return false;
            }
        }
        return true;
    }

    public static boolean isAssignable(Class<?> cls, Class<?> toClass, boolean autoboxing) {
        if (toClass == null) {
            return false;
        }
        if (cls == null) {
            return !toClass.isPrimitive();
        }
        Class<?> resolved = cls;
        if (autoboxing) {
            if (resolved.isPrimitive() && !toClass.isPrimitive()) {
                resolved = PRIMITIVE_WRAPPER_MAP.get(resolved);
                if (resolved == null) {
                    return false;
                }
            }
            if (toClass.isPrimitive() && !resolved.isPrimitive()) {
                resolved = WRAPPER_PRIMITIVE_MAP.get(resolved);
                if (resolved == null) {
                    return false;
                }
            }
        }
        if (resolved.equals(toClass)) {
            return true;
        }
        if (resolved.isPrimitive()) {
            return isPrimitiveWideningAssignable(resolved, toClass);
        }
        return toClass.isAssignableFrom(resolved);
    }

    private static boolean isPrimitiveWideningAssignable(Class<?> from, Class<?> to) {
        if (!to.isPrimitive()) {
            return false;
        }
        if (Integer.TYPE.equals(from)) {
            return Long.TYPE.equals(to) || Float.TYPE.equals(to) || Double.TYPE.equals(to);
        }
        if (Long.TYPE.equals(from)) {
            return Float.TYPE.equals(to) || Double.TYPE.equals(to);
        }
        if (Float.TYPE.equals(from)) {
            return Double.TYPE.equals(to);
        }
        if (Short.TYPE.equals(from) || Character.TYPE.equals(from)) {
            return Integer.TYPE.equals(to) || Long.TYPE.equals(to)
                    || Float.TYPE.equals(to) || Double.TYPE.equals(to);
        }
        if (Byte.TYPE.equals(from)) {
            return Short.TYPE.equals(to) || Integer.TYPE.equals(to)
                    || Long.TYPE.equals(to) || Float.TYPE.equals(to) || Double.TYPE.equals(to);
        }
        return false;
    }

    private static Class<?> primitiveClass(String name) {
        switch (name) {
            case "boolean":
                return Boolean.TYPE;
            case "byte":
                return Byte.TYPE;
            case "char":
                return Character.TYPE;
            case "short":
                return Short.TYPE;
            case "int":
                return Integer.TYPE;
            case "long":
                return Long.TYPE;
            case "float":
                return Float.TYPE;
            case "double":
                return Double.TYPE;
            case "void":
                return Void.TYPE;
            default:
                return null;
        }
    }
}
