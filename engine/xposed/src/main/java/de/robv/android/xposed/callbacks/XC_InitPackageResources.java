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
package de.robv.android.xposed.callbacks;

import android.content.res.XResources;

import de.robv.android.xposed.IXposedHookInitPackageResources;
import de.robv.android.xposed.XposedBridge.CopyOnWriteSortedSet;

/**
 * Callback wrapper and parameter holder for {@link IXposedHookInitPackageResources}.
 */
public abstract class XC_InitPackageResources extends XCallback implements IXposedHookInitPackageResources {
    @SuppressWarnings("deprecation")
    public XC_InitPackageResources() {
        super();
    }

    public XC_InitPackageResources(int priority) {
        super(priority);
    }

    public static final class InitPackageResourcesParam extends XCallback.Param {
        public InitPackageResourcesParam(CopyOnWriteSortedSet<XC_InitPackageResources> callbacks) {
            super(callbacks);
        }

        public String packageName;
        public XResources res;
    }

    @Override
    protected void call(Param param) throws Throwable {
        if (param instanceof InitPackageResourcesParam) {
            handleInitPackageResources((InitPackageResourcesParam) param);
        }
    }
}
