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
package android.app;

import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import de.robv.android.xposed.XSharedPreferences;

/**
 * Legacy Xposed API (82-93) application context helper backed by reflective access to
 * {@code android.app.ActivityThread} inside ModLab Sandbox guest processes.
 */
public final class AndroidAppHelper {
    private static volatile Class<?> sActivityThreadClass;

    private AndroidAppHelper() {}

    public static Application currentApplication() {
        Object result = invokeActivityThreadStatic("currentApplication");
        return result instanceof Application ? (Application) result : null;
    }

    public static ApplicationInfo currentApplicationInfo() {
        Object thread = invokeActivityThreadStatic("currentActivityThread");
        if (thread != null) {
            Object boundApp = readField(thread, "mBoundApplication");
            Object appInfo = readField(boundApp, "appInfo");
            if (appInfo instanceof ApplicationInfo) {
                return (ApplicationInfo) appInfo;
            }
        }
        Application app = currentApplication();
        return app != null ? app.getApplicationInfo() : null;
    }

    public static String currentPackageName() {
        ApplicationInfo ai = currentApplicationInfo();
        if (ai != null && ai.packageName != null && !ai.packageName.isEmpty()) {
            return ai.packageName;
        }
        Object pkg = invokeActivityThreadStatic("currentPackageName");
        if (pkg instanceof String && !((String) pkg).isEmpty()) {
            return (String) pkg;
        }
        return "android";
    }

    public static String currentProcessName() {
        Object proc = invokeActivityThreadStatic("currentProcessName");
        if (proc instanceof String && !((String) proc).isEmpty()) {
            return (String) proc;
        }
        ApplicationInfo ai = currentApplicationInfo();
        if (ai != null && ai.processName != null && !ai.processName.isEmpty()) {
            return ai.processName;
        }
        return "android";
    }

    @Deprecated
    public static SharedPreferences getSharedPreferencesForPackage(
            String packageName, String prefFileName, int mode) {
        return new XSharedPreferences(packageName, prefFileName);
    }

    @Deprecated
    public static SharedPreferences getDefaultSharedPreferencesForPackage(String packageName) {
        return new XSharedPreferences(packageName);
    }

    @Deprecated
    public static void reloadSharedPreferencesIfNeeded(SharedPreferences pref) {
        if (pref instanceof XSharedPreferences) {
            ((XSharedPreferences) pref).reload();
        }
    }

    private static Class<?> getActivityThreadClass() {
        Class<?> clazz = sActivityThreadClass;
        if (clazz == null) {
            try {
                clazz = Class.forName("android.app.ActivityThread");
                sActivityThreadClass = clazz;
            } catch (Throwable ignored) {
                return null;
            }
        }
        return clazz;
    }

    private static Object invokeActivityThreadStatic(String methodName) {
        Class<?> clazz = getActivityThreadClass();
        if (clazz == null) {
            return null;
        }
        try {
            Method method = clazz.getDeclaredMethod(methodName);
            method.setAccessible(true);
            return method.invoke(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object readField(Object target, String fieldName) {
        if (target == null) {
            return null;
        }
        Class<?> current = target.getClass();
        while (current != null) {
            try {
                Field field = current.getDeclaredField(fieldName);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException ignored) {
                current = current.getSuperclass();
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }
}
