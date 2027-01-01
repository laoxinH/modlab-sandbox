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

import java.lang.reflect.InvocationTargetException;

/**
 * Reflection method invocation and object instantiation helpers backing {@link XposedHelpers}.
 */
final class XposedMethodInvokeHelper {
    private XposedMethodInvokeHelper() {}

    static Object callMethod(Object obj, String methodName, Object... args) {
        try {
            return XposedClassLookupHelper.findMethodBestMatch(obj.getClass(), methodName, args)
                    .invoke(obj, args);
        } catch (IllegalAccessException e) {
            XposedBridge.log(e);
            throw new IllegalAccessError(e.getMessage());
        } catch (InvocationTargetException e) {
            throw new XposedHelpers.InvocationTargetError(e.getCause());
        }
    }

    static Object callMethod(
            Object obj, String methodName, Class<?>[] parameterTypes, Object... args) {
        try {
            return XposedClassLookupHelper
                    .findMethodBestMatch(obj.getClass(), methodName, parameterTypes, args)
                    .invoke(obj, args);
        } catch (IllegalAccessException e) {
            XposedBridge.log(e);
            throw new IllegalAccessError(e.getMessage());
        } catch (InvocationTargetException e) {
            throw new XposedHelpers.InvocationTargetError(e.getCause());
        }
    }

    static Object callStaticMethod(Class<?> clazz, String methodName, Object... args) {
        try {
            return XposedClassLookupHelper.findMethodBestMatch(clazz, methodName, args)
                    .invoke(null, args);
        } catch (IllegalAccessException e) {
            XposedBridge.log(e);
            throw new IllegalAccessError(e.getMessage());
        } catch (InvocationTargetException e) {
            throw new XposedHelpers.InvocationTargetError(e.getCause());
        }
    }

    static Object callStaticMethod(
            Class<?> clazz, String methodName, Class<?>[] parameterTypes, Object... args) {
        try {
            return XposedClassLookupHelper
                    .findMethodBestMatch(clazz, methodName, parameterTypes, args)
                    .invoke(null, args);
        } catch (IllegalAccessException e) {
            XposedBridge.log(e);
            throw new IllegalAccessError(e.getMessage());
        } catch (InvocationTargetException e) {
            throw new XposedHelpers.InvocationTargetError(e.getCause());
        }
    }

    static Object newInstance(Class<?> clazz, Object... args) {
        try {
            return XposedConstructorLookupHelper.findConstructorBestMatch(clazz, args).newInstance(args);
        } catch (IllegalAccessException e) {
            XposedBridge.log(e);
            throw new IllegalAccessError(e.getMessage());
        } catch (InvocationTargetException e) {
            throw new XposedHelpers.InvocationTargetError(e.getCause());
        } catch (InstantiationException e) {
            throw new InstantiationError(e.getMessage());
        }
    }

    static Object newInstance(Class<?> clazz, Class<?>[] parameterTypes, Object... args) {
        try {
            return XposedConstructorLookupHelper
                    .findConstructorBestMatch(clazz, parameterTypes, args)
                    .newInstance(args);
        } catch (IllegalAccessException e) {
            XposedBridge.log(e);
            throw new IllegalAccessError(e.getMessage());
        } catch (InvocationTargetException e) {
            throw new XposedHelpers.InvocationTargetError(e.getCause());
        } catch (InstantiationException e) {
            throw new InstantiationError(e.getMessage());
        }
    }
}
