/*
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

/**
 * Internal accessor bridge allowing {@code LegacyXposedRuntime} to invoke protected
 * {@link XC_MethodHook} callbacks and update package-private {@link XC_MethodHook.MethodHookParam}
 * state without reflection overhead.
 */
public final class LegacyInvoker {
    private LegacyInvoker() {}

    public static void callBefore(XC_MethodHook cb, XC_MethodHook.MethodHookParam param)
            throws Throwable {
        cb.beforeHookedMethod(param);
    }

    public static void callAfter(XC_MethodHook cb, XC_MethodHook.MethodHookParam param)
            throws Throwable {
        cb.afterHookedMethod(param);
    }

    public static boolean isReturnEarly(XC_MethodHook.MethodHookParam param) {
        return param.returnEarly;
    }

    public static void clearReturnEarly(XC_MethodHook.MethodHookParam param) {
        param.returnEarly = false;
    }

    public static void resetAfterBeforeFailure(XC_MethodHook.MethodHookParam param) {
        param.modlabResetAfterBeforeFailure();
    }

    public static void setResultFromProceed(XC_MethodHook.MethodHookParam param, Object result) {
        param.modlabSetResultFromProceed(result);
    }

    public static void setThrowableFromProceed(
            XC_MethodHook.MethodHookParam param, Throwable throwable) {
        param.modlabSetThrowableFromProceed(throwable);
    }

    public static XC_MethodHook.MethodHookParam newParam() {
        return new XC_MethodHook.MethodHookParam();
    }
}
