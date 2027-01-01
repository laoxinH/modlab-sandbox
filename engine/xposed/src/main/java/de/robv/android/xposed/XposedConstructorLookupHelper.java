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
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import external.org.apache.commons.lang3.ClassUtils;
import external.org.apache.commons.lang3.reflect.MemberUtils;

/**
 * Thread-safe constructor lookup and hook helpers backing {@link XposedHelpers}.
 */
final class XposedConstructorLookupHelper {
    private static final ConcurrentHashMap<String, Optional<Constructor<?>>> CONSTRUCTOR_CACHE =
            new ConcurrentHashMap<>();

    private XposedConstructorLookupHelper() {}

    static Constructor<?> findConstructorExact(Class<?> clazz, Object... parameterTypes) {
        return findConstructorExact(
                clazz, XposedClassLookupHelper.getParameterClasses(clazz.getClassLoader(), parameterTypes));
    }

    static Constructor<?> findConstructorExactIfExists(Class<?> clazz, Object... parameterTypes) {
        try {
            return findConstructorExact(clazz, parameterTypes);
        } catch (XposedHelpers.ClassNotFoundError | NoSuchMethodError e) {
            return null;
        }
    }

    static Constructor<?> findConstructorExact(
            String className, ClassLoader classLoader, Object... parameterTypes) {
        return findConstructorExact(
                XposedClassLookupHelper.findClass(className, classLoader),
                XposedClassLookupHelper.getParameterClasses(classLoader, parameterTypes));
    }

    static Constructor<?> findConstructorExactIfExists(
            String className, ClassLoader classLoader, Object... parameterTypes) {
        try {
            return findConstructorExact(className, classLoader, parameterTypes);
        } catch (XposedHelpers.ClassNotFoundError | NoSuchMethodError e) {
            return null;
        }
    }

    static Constructor<?> findConstructorExact(Class<?> clazz, Class<?>... parameterTypes) {
        String display =
                clazz.getName() + XposedClassLookupHelper.getParametersString(parameterTypes) + "#exact";
        String cacheKey = XposedClassLookupHelper.loaderKey(clazz)
                + ':' + clazz.getName()
                + XposedClassLookupHelper.getParameterCacheKey(parameterTypes)
                + "#exact";
        Optional<Constructor<?>> cached = CONSTRUCTOR_CACHE.get(cacheKey);
        if (cached != null) {
            if (!cached.isPresent()) {
                throw new NoSuchMethodError(display);
            }
            return cached.get();
        }
        try {
            Constructor<?> constructor = clazz.getDeclaredConstructor(parameterTypes);
            constructor.setAccessible(true);
            CONSTRUCTOR_CACHE.put(cacheKey, Optional.of(constructor));
            return constructor;
        } catch (NoSuchMethodException e) {
            CONSTRUCTOR_CACHE.put(cacheKey, Optional.empty());
            throw new NoSuchMethodError(display);
        }
    }

    static XC_MethodHook.Unhook findAndHookConstructor(
            Class<?> clazz, Object... parameterTypesAndCallback) {
        return findAndHookConstructorInternal(clazz, clazz.getClassLoader(), parameterTypesAndCallback);
    }

    static XC_MethodHook.Unhook findAndHookConstructor(
            String className, ClassLoader classLoader, Object... parameterTypesAndCallback) {
        Class<?> clazz = XposedClassLookupHelper.findClass(className, classLoader);
        ClassLoader paramLoader = classLoader != null ? classLoader : clazz.getClassLoader();
        return findAndHookConstructorInternal(clazz, paramLoader, parameterTypesAndCallback);
    }

    private static XC_MethodHook.Unhook findAndHookConstructorInternal(
            Class<?> clazz, ClassLoader paramClassLoader, Object... parameterTypesAndCallback) {
        if (parameterTypesAndCallback.length == 0
                || !(parameterTypesAndCallback[parameterTypesAndCallback.length - 1]
                        instanceof XC_MethodHook)) {
            throw new IllegalArgumentException("no callback defined");
        }
        XC_MethodHook callback =
                (XC_MethodHook) parameterTypesAndCallback[parameterTypesAndCallback.length - 1];
        Constructor<?> ctor = findConstructorExact(
                clazz,
                XposedClassLookupHelper.getParameterClasses(paramClassLoader, parameterTypesAndCallback));
        return XposedBridge.hookMethod(ctor, callback);
    }

    static Constructor<?> findConstructorBestMatch(Class<?> clazz, Class<?>... parameterTypes) {
        String display =
                clazz.getName() + XposedClassLookupHelper.getParametersString(parameterTypes) + "#bestmatch";
        String cacheKey = XposedClassLookupHelper.loaderKey(clazz)
                + ':' + clazz.getName()
                + XposedClassLookupHelper.getParameterCacheKey(parameterTypes)
                + "#bestmatch";
        Optional<Constructor<?>> cached = CONSTRUCTOR_CACHE.get(cacheKey);
        if (cached != null) {
            if (!cached.isPresent()) {
                throw new NoSuchMethodError(display);
            }
            return cached.get();
        }
        try {
            Constructor<?> exact = findConstructorExact(clazz, parameterTypes);
            CONSTRUCTOR_CACHE.put(cacheKey, Optional.of(exact));
            return exact;
        } catch (NoSuchMethodError ignored) {
            // Fall through to best-match constructor scan.
        }
        Constructor<?> bestMatch = null;
        for (Constructor<?> constructor : clazz.getDeclaredConstructors()) {
            if (ClassUtils.isAssignable(parameterTypes, constructor.getParameterTypes(), true)) {
                if (bestMatch == null || MemberUtils.compareParameterTypes(
                        constructor.getParameterTypes(), bestMatch.getParameterTypes(), parameterTypes) < 0) {
                    bestMatch = constructor;
                }
            }
        }
        if (bestMatch != null) {
            bestMatch.setAccessible(true);
            CONSTRUCTOR_CACHE.put(cacheKey, Optional.of(bestMatch));
            return bestMatch;
        }
        CONSTRUCTOR_CACHE.put(cacheKey, Optional.empty());
        throw new NoSuchMethodError(display);
    }

    static Constructor<?> findConstructorBestMatch(Class<?> clazz, Object... args) {
        return findConstructorBestMatch(clazz, XposedClassLookupHelper.getParameterTypes(args));
    }

    static Constructor<?> findConstructorBestMatch(
            Class<?> clazz, Class<?>[] parameterTypes, Object[] args) {
        return findConstructorBestMatch(
                clazz, XposedClassLookupHelper.fillMissingParameterTypes(parameterTypes, args));
    }
}
