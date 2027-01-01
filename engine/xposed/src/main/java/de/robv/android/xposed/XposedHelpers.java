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

import android.content.res.Resources;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.util.Set;
import java.util.zip.ZipFile;

import dalvik.system.DexFile;

/**
 * Public facade preserving 100% of legacy Xposed API 82-93 {@code XposedHelpers} static signatures
 * while delegating internally to modular package-private helpers.
 */
public final class XposedHelpers {
    private XposedHelpers() {}

    public static final class ClassNotFoundError extends Error {
        private static final long serialVersionUID = -1070936889459514628L;

        public ClassNotFoundError(Throwable cause) {
            super(cause);
        }

        public ClassNotFoundError(String detailMessage, Throwable cause) {
            super(detailMessage, cause);
        }
    }

    public static final class InvocationTargetError extends Error {
        private static final long serialVersionUID = -1070936889459514628L;

        public InvocationTargetError(Throwable cause) {
            super(cause);
        }
    }

    public static Class<?> findClass(String className, ClassLoader classLoader) {
        return XposedClassLookupHelper.findClass(className, classLoader);
    }

    public static Class<?> findClassIfExists(String className, ClassLoader classLoader) {
        return XposedClassLookupHelper.findClassIfExists(className, classLoader);
    }

    public static Field findField(Class<?> clazz, String fieldName) {
        return XposedFieldAccessHelper.findField(clazz, fieldName);
    }

    public static Field findFieldIfExists(Class<?> clazz, String fieldName) {
        return XposedFieldAccessHelper.findFieldIfExists(clazz, fieldName);
    }

    public static Field findFirstFieldByExactType(Class<?> clazz, Class<?> type) {
        return XposedFieldAccessHelper.findFirstFieldByExactType(clazz, type);
    }

    public static XC_MethodHook.Unhook findAndHookMethod(
            Class<?> clazz, String methodName, Object... parameterTypesAndCallback) {
        return XposedClassLookupHelper.findAndHookMethod(clazz, methodName, parameterTypesAndCallback);
    }

    public static XC_MethodHook.Unhook findAndHookMethod(
            String className, ClassLoader classLoader, String methodName,
            Object... parameterTypesAndCallback) {
        return XposedClassLookupHelper.findAndHookMethod(
                className, classLoader, methodName, parameterTypesAndCallback);
    }

    public static Method findMethodExact(Class<?> clazz, String methodName, Object... parameterTypes) {
        return XposedClassLookupHelper.findMethodExact(clazz, methodName, parameterTypes);
    }

    public static Method findMethodExactIfExists(
            Class<?> clazz, String methodName, Object... parameterTypes) {
        return XposedClassLookupHelper.findMethodExactIfExists(clazz, methodName, parameterTypes);
    }

    public static Method findMethodExact(
            String className, ClassLoader classLoader, String methodName, Object... parameterTypes) {
        return XposedClassLookupHelper.findMethodExact(className, classLoader, methodName, parameterTypes);
    }

    public static Method findMethodExactIfExists(
            String className, ClassLoader classLoader, String methodName, Object... parameterTypes) {
        return XposedClassLookupHelper.findMethodExactIfExists(
                className, classLoader, methodName, parameterTypes);
    }

    public static Method findMethodExact(
            Class<?> clazz, String methodName, Class<?>... parameterTypes) {
        return XposedClassLookupHelper.findMethodExact(clazz, methodName, parameterTypes);
    }

    public static Method[] findMethodsByExactParameters(
            Class<?> clazz, Class<?> returnType, Class<?>... parameterTypes) {
        return XposedClassLookupHelper.findMethodsByExactParameters(clazz, returnType, parameterTypes);
    }

    public static Method findMethodBestMatch(
            Class<?> clazz, String methodName, Class<?>... parameterTypes) {
        return XposedClassLookupHelper.findMethodBestMatch(clazz, methodName, parameterTypes);
    }

    public static Method findMethodBestMatch(Class<?> clazz, String methodName, Object... args) {
        return XposedClassLookupHelper.findMethodBestMatch(clazz, methodName, args);
    }

    public static Method findMethodBestMatch(
            Class<?> clazz, String methodName, Class<?>[] parameterTypes, Object[] args) {
        return XposedClassLookupHelper.findMethodBestMatch(clazz, methodName, parameterTypes, args);
    }

    public static Class<?>[] getParameterTypes(Object... args) {
        return XposedClassLookupHelper.getParameterTypes(args);
    }

    public static Class<?>[] getClassesAsArray(Class<?>... clazzes) {
        return XposedClassLookupHelper.getClassesAsArray(clazzes);
    }

    public static Constructor<?> findConstructorExact(Class<?> clazz, Object... parameterTypes) {
        return XposedConstructorLookupHelper.findConstructorExact(clazz, parameterTypes);
    }

    public static Constructor<?> findConstructorExactIfExists(
            Class<?> clazz, Object... parameterTypes) {
        return XposedConstructorLookupHelper.findConstructorExactIfExists(clazz, parameterTypes);
    }

    public static Constructor<?> findConstructorExact(
            String className, ClassLoader classLoader, Object... parameterTypes) {
        return XposedConstructorLookupHelper.findConstructorExact(className, classLoader, parameterTypes);
    }

    public static Constructor<?> findConstructorExactIfExists(
            String className, ClassLoader classLoader, Object... parameterTypes) {
        return XposedConstructorLookupHelper.findConstructorExactIfExists(
                className, classLoader, parameterTypes);
    }

    public static Constructor<?> findConstructorExact(Class<?> clazz, Class<?>... parameterTypes) {
        return XposedConstructorLookupHelper.findConstructorExact(clazz, parameterTypes);
    }

    public static XC_MethodHook.Unhook findAndHookConstructor(
            Class<?> clazz, Object... parameterTypesAndCallback) {
        return XposedConstructorLookupHelper.findAndHookConstructor(clazz, parameterTypesAndCallback);
    }

    public static XC_MethodHook.Unhook findAndHookConstructor(
            String className, ClassLoader classLoader, Object... parameterTypesAndCallback) {
        return XposedConstructorLookupHelper.findAndHookConstructor(
                className, classLoader, parameterTypesAndCallback);
    }

    public static Constructor<?> findConstructorBestMatch(
            Class<?> clazz, Class<?>... parameterTypes) {
        return XposedConstructorLookupHelper.findConstructorBestMatch(clazz, parameterTypes);
    }

    public static Constructor<?> findConstructorBestMatch(Class<?> clazz, Object... args) {
        return XposedConstructorLookupHelper.findConstructorBestMatch(clazz, args);
    }

    public static Constructor<?> findConstructorBestMatch(
            Class<?> clazz, Class<?>[] parameterTypes, Object[] args) {
        return XposedConstructorLookupHelper.findConstructorBestMatch(clazz, parameterTypes, args);
    }

    public static int getFirstParameterIndexByType(Member method, Class<?> type) {
        return XposedClassLookupHelper.getFirstParameterIndexByType(method, type);
    }

    public static int getParameterIndexByType(Member method, Class<?> type) {
        return XposedClassLookupHelper.getParameterIndexByType(method, type);
    }

    public static void setObjectField(Object obj, String fieldName, Object value) {
        XposedFieldAccessHelper.setObjectField(obj, fieldName, value);
    }
    public static void setBooleanField(Object obj, String fieldName, boolean value) {
        XposedFieldAccessHelper.setBooleanField(obj, fieldName, value);
    }
    public static void setByteField(Object obj, String fieldName, byte value) {
        XposedFieldAccessHelper.setByteField(obj, fieldName, value);
    }
    public static void setCharField(Object obj, String fieldName, char value) {
        XposedFieldAccessHelper.setCharField(obj, fieldName, value);
    }
    public static void setDoubleField(Object obj, String fieldName, double value) {
        XposedFieldAccessHelper.setDoubleField(obj, fieldName, value);
    }
    public static void setFloatField(Object obj, String fieldName, float value) {
        XposedFieldAccessHelper.setFloatField(obj, fieldName, value);
    }
    public static void setIntField(Object obj, String fieldName, int value) {
        XposedFieldAccessHelper.setIntField(obj, fieldName, value);
    }
    public static void setLongField(Object obj, String fieldName, long value) {
        XposedFieldAccessHelper.setLongField(obj, fieldName, value);
    }
    public static void setShortField(Object obj, String fieldName, short value) {
        XposedFieldAccessHelper.setShortField(obj, fieldName, value);
    }

    public static Object getObjectField(Object obj, String fieldName) {
        return XposedFieldAccessHelper.getObjectField(obj, fieldName);
    }
    public static Object getSurroundingThis(Object obj) {
        return XposedFieldAccessHelper.getSurroundingThis(obj);
    }
    public static boolean getBooleanField(Object obj, String fieldName) {
        return XposedFieldAccessHelper.getBooleanField(obj, fieldName);
    }
    public static byte getByteField(Object obj, String fieldName) {
        return XposedFieldAccessHelper.getByteField(obj, fieldName);
    }
    public static char getCharField(Object obj, String fieldName) {
        return XposedFieldAccessHelper.getCharField(obj, fieldName);
    }
    public static double getDoubleField(Object obj, String fieldName) {
        return XposedFieldAccessHelper.getDoubleField(obj, fieldName);
    }
    public static float getFloatField(Object obj, String fieldName) {
        return XposedFieldAccessHelper.getFloatField(obj, fieldName);
    }
    public static int getIntField(Object obj, String fieldName) {
        return XposedFieldAccessHelper.getIntField(obj, fieldName);
    }
    public static long getLongField(Object obj, String fieldName) {
        return XposedFieldAccessHelper.getLongField(obj, fieldName);
    }
    public static short getShortField(Object obj, String fieldName) {
        return XposedFieldAccessHelper.getShortField(obj, fieldName);
    }

    public static void setStaticObjectField(Class<?> clazz, String fieldName, Object value) {
        XposedFieldAccessHelper.setStaticObjectField(clazz, fieldName, value);
    }
    public static void setStaticBooleanField(Class<?> clazz, String fieldName, boolean value) {
        XposedFieldAccessHelper.setStaticBooleanField(clazz, fieldName, value);
    }
    public static void setStaticByteField(Class<?> clazz, String fieldName, byte value) {
        XposedFieldAccessHelper.setStaticByteField(clazz, fieldName, value);
    }
    public static void setStaticCharField(Class<?> clazz, String fieldName, char value) {
        XposedFieldAccessHelper.setStaticCharField(clazz, fieldName, value);
    }
    public static void setStaticDoubleField(Class<?> clazz, String fieldName, double value) {
        XposedFieldAccessHelper.setStaticDoubleField(clazz, fieldName, value);
    }
    public static void setStaticFloatField(Class<?> clazz, String fieldName, float value) {
        XposedFieldAccessHelper.setStaticFloatField(clazz, fieldName, value);
    }
    public static void setStaticIntField(Class<?> clazz, String fieldName, int value) {
        XposedFieldAccessHelper.setStaticIntField(clazz, fieldName, value);
    }
    public static void setStaticLongField(Class<?> clazz, String fieldName, long value) {
        XposedFieldAccessHelper.setStaticLongField(clazz, fieldName, value);
    }
    public static void setStaticShortField(Class<?> clazz, String fieldName, short value) {
        XposedFieldAccessHelper.setStaticShortField(clazz, fieldName, value);
    }

    public static Object getStaticObjectField(Class<?> clazz, String fieldName) {
        return XposedFieldAccessHelper.getStaticObjectField(clazz, fieldName);
    }
    public static boolean getStaticBooleanField(Class<?> clazz, String fieldName) {
        return XposedFieldAccessHelper.getStaticBooleanField(clazz, fieldName);
    }
    public static byte getStaticByteField(Class<?> clazz, String fieldName) {
        return XposedFieldAccessHelper.getStaticByteField(clazz, fieldName);
    }
    public static char getStaticCharField(Class<?> clazz, String fieldName) {
        return XposedFieldAccessHelper.getStaticCharField(clazz, fieldName);
    }
    public static double getStaticDoubleField(Class<?> clazz, String fieldName) {
        return XposedFieldAccessHelper.getStaticDoubleField(clazz, fieldName);
    }
    public static float getStaticFloatField(Class<?> clazz, String fieldName) {
        return XposedFieldAccessHelper.getStaticFloatField(clazz, fieldName);
    }
    public static int getStaticIntField(Class<?> clazz, String fieldName) {
        return XposedFieldAccessHelper.getStaticIntField(clazz, fieldName);
    }
    public static long getStaticLongField(Class<?> clazz, String fieldName) {
        return XposedFieldAccessHelper.getStaticLongField(clazz, fieldName);
    }
    public static short getStaticShortField(Class<?> clazz, String fieldName) {
        return XposedFieldAccessHelper.getStaticShortField(clazz, fieldName);
    }

    public static Object callMethod(Object obj, String methodName, Object... args) {
        return XposedMethodInvokeHelper.callMethod(obj, methodName, args);
    }
    public static Object callMethod(
            Object obj, String methodName, Class<?>[] parameterTypes, Object... args) {
        return XposedMethodInvokeHelper.callMethod(obj, methodName, parameterTypes, args);
    }
    public static Object callStaticMethod(Class<?> clazz, String methodName, Object... args) {
        return XposedMethodInvokeHelper.callStaticMethod(clazz, methodName, args);
    }
    public static Object callStaticMethod(
            Class<?> clazz, String methodName, Class<?>[] parameterTypes, Object... args) {
        return XposedMethodInvokeHelper.callStaticMethod(clazz, methodName, parameterTypes, args);
    }
    public static Object newInstance(Class<?> clazz, Object... args) {
        return XposedMethodInvokeHelper.newInstance(clazz, args);
    }
    public static Object newInstance(Class<?> clazz, Class<?>[] parameterTypes, Object... args) {
        return XposedMethodInvokeHelper.newInstance(clazz, parameterTypes, args);
    }

    public static Object setAdditionalInstanceField(Object obj, String key, Object value) {
        return XposedExtraHelper.setAdditionalInstanceField(obj, key, value);
    }
    public static Object getAdditionalInstanceField(Object obj, String key) {
        return XposedExtraHelper.getAdditionalInstanceField(obj, key);
    }
    public static Object removeAdditionalInstanceField(Object obj, String key) {
        return XposedExtraHelper.removeAdditionalInstanceField(obj, key);
    }
    public static Object setAdditionalStaticField(Object obj, String key, Object value) {
        return XposedExtraHelper.setAdditionalInstanceField(obj.getClass(), key, value);
    }
    public static Object getAdditionalStaticField(Object obj, String key) {
        return XposedExtraHelper.getAdditionalInstanceField(obj.getClass(), key);
    }
    public static Object removeAdditionalStaticField(Object obj, String key) {
        return XposedExtraHelper.removeAdditionalInstanceField(obj.getClass(), key);
    }
    public static Object setAdditionalStaticField(Class<?> clazz, String key, Object value) {
        return XposedExtraHelper.setAdditionalInstanceField(clazz, key, value);
    }
    public static Object getAdditionalStaticField(Class<?> clazz, String key) {
        return XposedExtraHelper.getAdditionalInstanceField(clazz, key);
    }
    public static Object removeAdditionalStaticField(Class<?> clazz, String key) {
        return XposedExtraHelper.removeAdditionalInstanceField(clazz, key);
    }

    public static byte[] assetAsByteArray(Resources res, String path) throws IOException {
        return XposedExtraHelper.assetAsByteArray(res, path);
    }
    /* package */ static byte[] inputStreamToByteArray(InputStream is) throws IOException {
        return XposedExtraHelper.inputStreamToByteArray(is);
    }
    /* package */ static void closeSilently(Closeable c) {
        XposedExtraHelper.closeSilently(c);
    }
    @SuppressWarnings("deprecation")
    /* package */ static void closeSilently(DexFile dexFile) {
        XposedExtraHelper.closeSilently(dexFile);
    }
    /* package */ static void closeSilently(ZipFile zipFile) {
        XposedExtraHelper.closeSilently(zipFile);
    }
    public static String getMD5Sum(String file) throws IOException {
        return XposedExtraHelper.getMD5Sum(file);
    }
    public static int incrementMethodDepth(String method) {
        return XposedExtraHelper.incrementMethodDepth(method);
    }
    public static int decrementMethodDepth(String method) {
        return XposedExtraHelper.decrementMethodDepth(method);
    }
    public static int getMethodDepth(String method) {
        return XposedExtraHelper.getMethodDepth(method);
    }
    /* package */ static boolean fileContains(File file, String str) throws IOException {
        return XposedExtraHelper.fileContains(file, str);
    }
    /* package */ static Method getOverriddenMethod(Method method) {
        return XposedClassLookupHelper.getOverriddenMethod(method);
    }
    /* package */ static Set<Method> getOverriddenMethods(Class<?> clazz) {
        return XposedClassLookupHelper.getOverriddenMethods(clazz);
    }
}
