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

import android.os.Build;

import com.modlab.sandbox.engine.xposed.LegacyXposedRuntime;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

import de.robv.android.xposed.callbacks.XC_InitPackageResources;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Legacy Xposed API (82-93) bridge backed by ModLab Sandbox's LSPlant + {@code XposedChainDispatcher}
 * runtime (see {@link LegacyXposedRuntime}).
 */
public final class XposedBridge {
    public static final ClassLoader BOOTCLASSLOADER = ClassLoader.getSystemClassLoader();
    public static final String TAG = "Xposed";
    @Deprecated
    public static int XPOSED_BRIDGE_VERSION = 93;
    /** Resource replacement is intentionally disabled in ModLab Sandbox. */
    public static boolean disableResources = true;

    private static final Object[] EMPTY_ARRAY = new Object[0];
    private static final String[] FORBIDDEN_CLASS_PREFIXES = {
        "de.robv.android.xposed.",
        "io.github.libxposed.",
        "external.org.apache.commons.lang3.",
        "android.content.res.XResources",
        "android.content.res.XModuleResources",
        "android.content.res.XResForwarder",
        "android.app.AndroidAppHelper",
    };
    private static final String[] FORBIDDEN_ENGINE_CLASSES = {
        "com.modlab.sandbox.engine.xposed.XposedRuntimeEngine",
        "com.modlab.sandbox.engine.xposed.XposedChainDispatcher",
        "com.modlab.sandbox.engine.xposed.XposedNativeBridge",
        "com.modlab.sandbox.engine.xposed.XposedInternalBypass",
        "com.modlab.sandbox.engine.xposed.LegacyXposedRuntime",
        "com.modlab.sandbox.engine.xposed.LegacyXposedModuleLoader",
        "com.modlab.sandbox.engine.xposed.ModLabXposedInterface",
    };

    /* package */ static final CopyOnWriteSortedSet<XC_LoadPackage> sLoadedPackageCallbacks =
            new CopyOnWriteSortedSet<>();
    /* package */ static final CopyOnWriteSortedSet<XC_InitPackageResources> sInitPackageResourcesCallbacks =
            new CopyOnWriteSortedSet<>();

    private XposedBridge() {}

    public static int getXposedVersion() {
        return XPOSED_BRIDGE_VERSION;
    }

    public static int getSdkVersion() {
        return Build.VERSION.SDK_INT;
    }

    public static void log(String text) {
        LegacyXposedRuntime.INSTANCE.log(text);
    }

    public static void log(Throwable t) {
        LegacyXposedRuntime.INSTANCE.logThrowable(t);
    }

    public static XC_MethodHook.Unhook hookMethod(Member hookMethod, XC_MethodHook callback) {
        if (hookMethod == null) {
            throw new NullPointerException("member must not be null");
        }
        if (callback == null) {
            throw new NullPointerException("callback must not be null");
        }
        if (!(hookMethod instanceof Method) && !(hookMethod instanceof Constructor<?>)) {
            log(new IllegalArgumentException("Only methods and constructors can be hooked: " + hookMethod));
            return null;
        }
        if (Modifier.isAbstract(hookMethod.getModifiers())) {
            log(new IllegalArgumentException("Cannot hook abstract methods: " + hookMethod));
            return null;
        }
        if (isForbiddenInnerTarget(hookMethod.getDeclaringClass())) {
            throw new IllegalArgumentException("Do not allow hooking inner methods");
        }
        if (hookMethod.getDeclaringClass() == Method.class && "invoke".equals(hookMethod.getName())) {
            throw new IllegalArgumentException("Cannot hook Method.invoke");
        }
        boolean registered = LegacyXposedRuntime.INSTANCE.hookMethod(hookMethod, callback);
        return registered ? callback.new Unhook(hookMethod) : null;
    }

    @Deprecated
    public static void unhookMethod(Member hookMethod, XC_MethodHook callback) {
        if (hookMethod == null || callback == null) {
            return;
        }
        LegacyXposedRuntime.INSTANCE.unhookMethod(hookMethod, callback);
    }

    public static Set<XC_MethodHook.Unhook> hookAllMethods(
            Class<?> hookClass, String methodName, XC_MethodHook callback) {
        Set<XC_MethodHook.Unhook> unhooks = new HashSet<>();
        if (hookClass == null || methodName == null) {
            return unhooks;
        }
        for (Member method : hookClass.getDeclaredMethods()) {
            if (method.getName().equals(methodName)) {
                XC_MethodHook.Unhook unhook = hookMethod(method, callback);
                if (unhook != null) {
                    unhooks.add(unhook);
                }
            }
        }
        return unhooks;
    }

    public static Set<XC_MethodHook.Unhook> hookAllConstructors(
            Class<?> hookClass, XC_MethodHook callback) {
        Set<XC_MethodHook.Unhook> unhooks = new HashSet<>();
        if (hookClass == null) {
            return unhooks;
        }
        for (Member constructor : hookClass.getDeclaredConstructors()) {
            XC_MethodHook.Unhook unhook = hookMethod(constructor, callback);
            if (unhook != null) {
                unhooks.add(unhook);
            }
        }
        return unhooks;
    }

    public static Object invokeOriginalMethod(Member method, Object thisObject, Object[] args)
            throws NullPointerException, IllegalAccessException, IllegalArgumentException,
            InvocationTargetException {
        if (method == null) {
            throw new NullPointerException("method must not be null");
        }
        if (args == null) {
            args = EMPTY_ARRAY;
        }
        if (!(method instanceof Method) && !(method instanceof Constructor<?>)) {
            throw new IllegalArgumentException("method must be of type Method or Constructor");
        }
        if (method instanceof Constructor<?> && thisObject == null) {
            throw new IllegalArgumentException("thisObject must not be null for constructors");
        }
        return LegacyXposedRuntime.INSTANCE.invokeOriginalMethod(method, thisObject, args);
    }

    public static void hookLoadPackage(XC_LoadPackage callback) {
        if (callback == null) {
            return;
        }
        synchronized (sLoadedPackageCallbacks) {
            sLoadedPackageCallbacks.add(callback);
        }
        LegacyXposedRuntime.INSTANCE.updateLoadPackageCallback(callback, true);
    }

    public static void unhookLoadPackage(XC_LoadPackage callback) {
        if (callback == null) {
            return;
        }
        synchronized (sLoadedPackageCallbacks) {
            sLoadedPackageCallbacks.remove(callback);
        }
        LegacyXposedRuntime.INSTANCE.updateLoadPackageCallback(callback, false);
    }

    public static void hookInitPackageResources(XC_InitPackageResources callback) {
        if (callback == null) {
            return;
        }
        synchronized (sInitPackageResourcesCallbacks) {
            sInitPackageResourcesCallbacks.add(callback);
        }
        LegacyXposedRuntime.INSTANCE.updateInitPackageResourcesCallback(callback, true);
    }

    public static void unhookInitPackageResources(XC_InitPackageResources callback) {
        if (callback == null) {
            return;
        }
        synchronized (sInitPackageResourcesCallbacks) {
            sInitPackageResourcesCallbacks.remove(callback);
        }
        LegacyXposedRuntime.INSTANCE.updateInitPackageResourcesCallback(callback, false);
    }

    /** Internal cleanup hook invoked when a legacy module is detached. */
    public static void removeCallbacksForDetach(
            Collection<XC_LoadPackage> loadPackageCallbacks,
            Collection<XC_InitPackageResources> resourceCallbacks) {
        if (loadPackageCallbacks != null && !loadPackageCallbacks.isEmpty()) {
            synchronized (sLoadedPackageCallbacks) {
                for (XC_LoadPackage callback : loadPackageCallbacks) {
                    sLoadedPackageCallbacks.remove(callback);
                }
            }
        }
        if (resourceCallbacks != null && !resourceCallbacks.isEmpty()) {
            synchronized (sInitPackageResourcesCallbacks) {
                for (XC_InitPackageResources callback : resourceCallbacks) {
                    sInitPackageResourcesCallbacks.remove(callback);
                }
            }
        }
    }

    private static boolean isForbiddenInnerTarget(Class<?> declaringClass) {
        if (declaringClass == null) {
            return true;
        }
        ClassLoader bridgeLoader = XposedBridge.class.getClassLoader();
        if (bridgeLoader != null
                && declaringClass.getClassLoader() == bridgeLoader
                && isDalvikDexClassLoader(bridgeLoader)) {
            return true;
        }
        String name = declaringClass.getName();
        for (String prefix : FORBIDDEN_CLASS_PREFIXES) {
            if (name.startsWith(prefix)) {
                return true;
            }
        }
        for (String engineClass : FORBIDDEN_ENGINE_CLASSES) {
            if (name.equals(engineClass) || name.startsWith(engineClass + "$")) {
                return true;
            }
        }
        return false;
    }

    private static boolean isDalvikDexClassLoader(ClassLoader loader) {
        for (Class<?> curr = loader.getClass(); curr != null; curr = curr.getSuperclass()) {
            if ("dalvik.system.BaseDexClassLoader".equals(curr.getName())) {
                return true;
            }
        }
        return false;
    }

    /** @hide */
    public static final class CopyOnWriteSortedSet<E> {
        private transient volatile Object[] elements = EMPTY_ARRAY;

        public synchronized boolean add(E e) {
            if (e == null || indexOf(e) >= 0) {
                return false;
            }
            Object[] newElements = new Object[elements.length + 1];
            System.arraycopy(elements, 0, newElements, 0, elements.length);
            newElements[elements.length] = e;
            Arrays.sort(newElements);
            elements = newElements;
            return true;
        }

        public synchronized boolean remove(E e) {
            int index = indexOf(e);
            if (index == -1) {
                return false;
            }
            Object[] newElements = new Object[elements.length - 1];
            System.arraycopy(elements, 0, newElements, 0, index);
            System.arraycopy(elements, index + 1, newElements, index, elements.length - index - 1);
            elements = newElements;
            return true;
        }

        private int indexOf(Object o) {
            for (int i = 0; i < elements.length; i++) {
                if (o != null && o.equals(elements[i])) {
                    return i;
                }
            }
            return -1;
        }

        public Object[] getSnapshot() {
            return elements;
        }
    }
}
