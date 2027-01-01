/*
 * Copyright (C) 2013-2018 Xposed Framework Contributors (rovo89 et al.)
 * Copyright (C) 2026 ModLab Sandbox Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package de.robv.android.xposed;

import java.lang.reflect.Constructor;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import external.org.apache.commons.lang3.ClassUtils;
import external.org.apache.commons.lang3.reflect.MemberUtils;

/**
 * Thread-safe class and method lookup helpers backing {@link XposedHelpers}.
 */
final class XposedClassLookupHelper {
    private static final ConcurrentHashMap<String, Optional<Method>> METHOD_CACHE =
            new ConcurrentHashMap<>();

    private XposedClassLookupHelper() {}

    static Class<?> findClass(String className, ClassLoader classLoader) {
        ClassLoader resolved = classLoader != null ? classLoader : XposedBridge.BOOTCLASSLOADER;
        try {
            return ClassUtils.getClass(resolved, className, false);
        } catch (ClassNotFoundException e) {
            throw new XposedHelpers.ClassNotFoundError(e);
        }
    }

    static Class<?> findClassIfExists(String className, ClassLoader classLoader) {
        try {
            return findClass(className, classLoader);
        } catch (XposedHelpers.ClassNotFoundError e) {
            return null;
        }
    }

    static XC_MethodHook.Unhook findAndHookMethod(
            Class<?> clazz, String methodName, Object... parameterTypesAndCallback) {
        return findAndHookMethodInternal(clazz, clazz.getClassLoader(), methodName, parameterTypesAndCallback);
    }

    static XC_MethodHook.Unhook findAndHookMethod(
            String className, ClassLoader classLoader, String methodName,
            Object... parameterTypesAndCallback) {
        Class<?> clazz = findClass(className, classLoader);
        ClassLoader paramLoader = classLoader != null ? classLoader : clazz.getClassLoader();
        return findAndHookMethodInternal(clazz, paramLoader, methodName, parameterTypesAndCallback);
    }

    private static XC_MethodHook.Unhook findAndHookMethodInternal(
            Class<?> clazz, ClassLoader paramClassLoader, String methodName,
            Object... parameterTypesAndCallback) {
        if (parameterTypesAndCallback.length == 0
                || !(parameterTypesAndCallback[parameterTypesAndCallback.length - 1]
                        instanceof XC_MethodHook)) {
            throw new IllegalArgumentException("no callback defined");
        }
        XC_MethodHook callback =
                (XC_MethodHook) parameterTypesAndCallback[parameterTypesAndCallback.length - 1];
        Method m = findMethodExact(
                clazz, methodName, getParameterClasses(paramClassLoader, parameterTypesAndCallback));
        return XposedBridge.hookMethod(m, callback);
    }

    static Method findMethodExact(Class<?> clazz, String methodName, Object... parameterTypes) {
        return findMethodExact(clazz, methodName, getParameterClasses(clazz.getClassLoader(), parameterTypes));
    }

    static Method findMethodExactIfExists(Class<?> clazz, String methodName, Object... parameterTypes) {
        try {
            return findMethodExact(clazz, methodName, parameterTypes);
        } catch (XposedHelpers.ClassNotFoundError | NoSuchMethodError e) {
            return null;
        }
    }

    static Method findMethodExact(
            String className, ClassLoader classLoader, String methodName, Object... parameterTypes) {
        return findMethodExact(
                findClass(className, classLoader), methodName,
                getParameterClasses(classLoader, parameterTypes));
    }

    static Method findMethodExactIfExists(
            String className, ClassLoader classLoader, String methodName, Object... parameterTypes) {
        try {
            return findMethodExact(className, classLoader, methodName, parameterTypes);
        } catch (XposedHelpers.ClassNotFoundError | NoSuchMethodError e) {
            return null;
        }
    }

    static Method findMethodExact(Class<?> clazz, String methodName, Class<?>... parameterTypes) {
        String display = clazz.getName() + '#' + methodName + getParametersString(parameterTypes) + "#exact";
        String cacheKey =
                loaderKey(clazz) + ':' + clazz.getName() + '#' + methodName + getParameterCacheKey(parameterTypes) + "#exact";
        Optional<Method> cached = METHOD_CACHE.get(cacheKey);
        if (cached != null) {
            if (!cached.isPresent()) {
                throw new NoSuchMethodError(display);
            }
            return cached.get();
        }
        try {
            Method method = clazz.getDeclaredMethod(methodName, parameterTypes);
            method.setAccessible(true);
            METHOD_CACHE.put(cacheKey, Optional.of(method));
            return method;
        } catch (NoSuchMethodException e) {
            METHOD_CACHE.put(cacheKey, Optional.empty());
            throw new NoSuchMethodError(display);
        }
    }

    static Method[] findMethodsByExactParameters(
            Class<?> clazz, Class<?> returnType, Class<?>... parameterTypes) {
        List<Method> result = new LinkedList<>();
        for (Method method : clazz.getDeclaredMethods()) {
            if (returnType != null && returnType != method.getReturnType()) {
                continue;
            }
            Class<?>[] methodParameterTypes = method.getParameterTypes();
            if (parameterTypes.length != methodParameterTypes.length) {
                continue;
            }
            boolean match = true;
            for (int i = 0; i < parameterTypes.length; i++) {
                if (parameterTypes[i] != methodParameterTypes[i]) {
                    match = false;
                    break;
                }
            }
            if (!match) {
                continue;
            }
            method.setAccessible(true);
            result.add(method);
        }
        return result.toArray(new Method[0]);
    }

    static Method findMethodBestMatch(Class<?> clazz, String methodName, Class<?>... parameterTypes) {
        String display = clazz.getName() + '#' + methodName + getParametersString(parameterTypes) + "#bestmatch";
        String cacheKey =
                loaderKey(clazz) + ':' + clazz.getName() + '#' + methodName + getParameterCacheKey(parameterTypes) + "#bestmatch";
        Optional<Method> cached = METHOD_CACHE.get(cacheKey);
        if (cached != null) {
            if (!cached.isPresent()) {
                throw new NoSuchMethodError(display);
            }
            return cached.get();
        }
        try {
            Method exact = findMethodExact(clazz, methodName, parameterTypes);
            METHOD_CACHE.put(cacheKey, Optional.of(exact));
            return exact;
        } catch (NoSuchMethodError ignored) {
            // Fall through to best-match hierarchy search.
        }
        Method bestMatch = searchBestMethod(clazz, methodName, parameterTypes);
        if (bestMatch != null) {
            bestMatch.setAccessible(true);
            METHOD_CACHE.put(cacheKey, Optional.of(bestMatch));
            return bestMatch;
        }
        METHOD_CACHE.put(cacheKey, Optional.empty());
        throw new NoSuchMethodError(display);
    }

    private static Method searchBestMethod(Class<?> clazz, String methodName, Class<?>[] parameterTypes) {
        Method bestMatch = null;
        Class<?> clz = clazz;
        boolean considerPrivate = true;
        do {
            for (Method method : clz.getDeclaredMethods()) {
                if (!considerPrivate && Modifier.isPrivate(method.getModifiers())) {
                    continue;
                }
                if (method.getName().equals(methodName)
                        && ClassUtils.isAssignable(parameterTypes, method.getParameterTypes(), true)) {
                    if (bestMatch == null || MemberUtils.compareParameterTypes(
                            method.getParameterTypes(), bestMatch.getParameterTypes(), parameterTypes) < 0) {
                        bestMatch = method;
                    }
                }
            }
            considerPrivate = false;
        } while ((clz = clz.getSuperclass()) != null);
        return bestMatch;
    }

    static Method findMethodBestMatch(Class<?> clazz, String methodName, Object... args) {
        return findMethodBestMatch(clazz, methodName, getParameterTypes(args));
    }

    static Method findMethodBestMatch(
            Class<?> clazz, String methodName, Class<?>[] parameterTypes, Object[] args) {
        return findMethodBestMatch(clazz, methodName, fillMissingParameterTypes(parameterTypes, args));
    }

    static Class<?>[] getParameterTypes(Object... args) {
        Class<?>[] clazzes = new Class<?>[args.length];
        for (int i = 0; i < args.length; i++) {
            clazzes[i] = (args[i] != null) ? args[i].getClass() : null;
        }
        return clazzes;
    }

    static Class<?>[] getClassesAsArray(Class<?>... clazzes) {
        return clazzes;
    }

    static int getFirstParameterIndexByType(Member method, Class<?> type) {
        Class<?>[] classes = (method instanceof Method)
                ? ((Method) method).getParameterTypes()
                : ((Constructor<?>) method).getParameterTypes();
        for (int i = 0; i < classes.length; i++) {
            if (classes[i] == type) {
                return i;
            }
        }
        throw new NoSuchFieldError("No parameter of type " + type + " found in " + method);
    }

    static int getParameterIndexByType(Member method, Class<?> type) {
        Class<?>[] classes = (method instanceof Method)
                ? ((Method) method).getParameterTypes()
                : ((Constructor<?>) method).getParameterTypes();
        int idx = -1;
        for (int i = 0; i < classes.length; i++) {
            if (classes[i] == type) {
                if (idx == -1) {
                    idx = i;
                } else {
                    throw new NoSuchFieldError(
                            "More than one parameter of type " + type + " found in " + method);
                }
            }
        }
        if (idx != -1) {
            return idx;
        }
        throw new NoSuchFieldError("No parameter of type " + type + " found in " + method);
    }

    static Method getOverriddenMethod(Method method) {
        int modifiers = method.getModifiers();
        if (Modifier.isStatic(modifiers) || Modifier.isPrivate(modifiers)) {
            return null;
        }
        String name = method.getName();
        Class<?>[] parameters = method.getParameterTypes();
        Class<?> clazz = method.getDeclaringClass().getSuperclass();
        while (clazz != null) {
            try {
                Method superMethod = clazz.getDeclaredMethod(name, parameters);
                int superMods = superMethod.getModifiers();
                return (!Modifier.isPrivate(superMods) && !Modifier.isAbstract(superMods))
                        ? superMethod : null;
            } catch (NoSuchMethodException ignored) {
                clazz = clazz.getSuperclass();
            }
        }
        return null;
    }

    static Set<Method> getOverriddenMethods(Class<?> clazz) {
        Set<Method> methods = new HashSet<>();
        for (Method method : clazz.getDeclaredMethods()) {
            Method overridden = getOverriddenMethod(method);
            if (overridden != null) {
                methods.add(overridden);
            }
        }
        return methods;
    }

    static Class<?>[] fillMissingParameterTypes(Class<?>[] parameterTypes, Object[] args) {
        Class<?>[] resolved = parameterTypes.clone();
        Class<?>[] argsClasses = null;
        for (int i = 0; i < resolved.length; i++) {
            if (resolved[i] != null) {
                continue;
            }
            if (argsClasses == null) {
                argsClasses = getParameterTypes(args);
            }
            resolved[i] = argsClasses[i];
        }
        return resolved;
    }

    static Class<?>[] getParameterClasses(
            ClassLoader classLoader, Object[] parameterTypesAndCallback) {
        Class<?>[] parameterClasses = null;
        for (int i = parameterTypesAndCallback.length - 1; i >= 0; i--) {
            Object type = parameterTypesAndCallback[i];
            if (type == null) {
                throw new XposedHelpers.ClassNotFoundError("parameter type must not be null", null);
            }
            if (type instanceof XC_MethodHook) {
                continue;
            }
            if (parameterClasses == null) {
                parameterClasses = new Class<?>[i + 1];
            }
            if (type instanceof Class<?>) {
                parameterClasses[i] = (Class<?>) type;
            } else if (type instanceof String) {
                parameterClasses[i] = findClass((String) type, classLoader);
            } else {
                throw new XposedHelpers.ClassNotFoundError(
                        "parameter type must either be specified as Class or String", null);
            }
        }
        return parameterClasses != null ? parameterClasses : new Class<?>[0];
    }

    static String getParametersString(Class<?>... clazzes) {
        StringBuilder sb = new StringBuilder("(");
        for (int i = 0; i < clazzes.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            if (clazzes[i] == null) {
                sb.append("null");
            } else {
                String canonical = clazzes[i].getCanonicalName();
                sb.append(canonical != null ? canonical : clazzes[i].getName());
            }
        }
        sb.append(')');
        return sb.toString();
    }

    static String getParameterCacheKey(Class<?>... clazzes) {
        StringBuilder sb = new StringBuilder("(");
        for (int i = 0; i < clazzes.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            if (clazzes[i] == null) {
                sb.append("<null>");
            } else {
                sb.append(loaderKey(clazzes[i])).append(':').append(clazzes[i].getName());
            }
        }
        sb.append(')');
        return sb.toString();
    }

    static int loaderKey(Class<?> clazz) {
        return System.identityHashCode(clazz.getClassLoader());
    }
}
