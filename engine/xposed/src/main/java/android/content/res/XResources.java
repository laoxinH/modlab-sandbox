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
package android.content.res;

import android.util.DisplayMetrics;

import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XposedBridge;

/**
 * Lightweight stub of the legacy Xposed {@code XResources} API extending {@link Resources}.
 *
 * <p>ModLab Sandbox intentionally limits legacy API 82-93 compatibility to ART method and
 * constructor hooks ({@code XposedBridge.disableResources == true}). Extending {@link Resources}
 * preserves bytecode type compatibility with modules compiled against {@code api-82.jar}, while
 * global and per-package resource replacement APIs remain safe no-op stubs so modules referencing
 * {@code XResources} load cleanly without {@link ClassNotFoundException}, {@link VerifyError}, or
 * {@link NoSuchMethodError}.
 */
@SuppressWarnings("deprecation")
public class XResources extends Resources {
    private static final AtomicBoolean LOGGED_UNSUPPORTED = new AtomicBoolean(false);
    private final String mPackageName;

    public XResources() {
        this(null);
    }

    public XResources(String packageName) {
        super(resolveSystemAssets(), resolveSystemMetrics(), resolveSystemConfiguration());
        this.mPackageName = packageName;
    }

    public String getPackageName() {
        return mPackageName;
    }

    private static AssetManager resolveSystemAssets() {
        try {
            Resources system = Resources.getSystem();
            return system != null ? system.getAssets() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static DisplayMetrics resolveSystemMetrics() {
        try {
            Resources system = Resources.getSystem();
            return system != null ? system.getDisplayMetrics() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Configuration resolveSystemConfiguration() {
        try {
            Resources system = Resources.getSystem();
            return system != null ? system.getConfiguration() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static class ResourceNames {
        public final int id;
        public final String fullName;
        public final String pkg;
        public final String type;
        public final String name;

        public ResourceNames(int id, String pkg, String name, String type) {
            this.id = id;
            this.pkg = pkg;
            this.name = name;
            this.type = type;
            this.fullName = pkg + ":" + type + "/" + name;
        }

        public boolean equals(String pkg, String name, String type, int id) {
            return (pkg != null && pkg.equals(this.pkg))
                    && (name != null && name.equals(this.name))
                    && (type != null && type.equals(this.type))
                    && (id == 0 || id == this.id);
        }
    }

    public static void setSystemWideReplacement(int id, Object replacement) {
        logUnsupportedOnce("setSystemWideReplacement");
    }

    public static void setSystemWideReplacement(String fullName, Object replacement) {
        logUnsupportedOnce("setSystemWideReplacement");
    }

    public static void setSystemWideReplacement(String pkg, String type, String name, Object replacement) {
        logUnsupportedOnce("setSystemWideReplacement");
    }

    public void setReplacement(int id, Object replacement) {
        logUnsupportedOnce("setReplacement");
    }

    public void setReplacement(String fullName, Object replacement) {
        logUnsupportedOnce("setReplacement");
    }

    public void setReplacement(String pkg, String type, String name, Object replacement) {
        logUnsupportedOnce("setReplacement");
    }

    private static void logUnsupportedOnce(String apiName) {
        if (LOGGED_UNSUPPORTED.compareAndSet(false, true)) {
            XposedBridge.log("XResources." + apiName
                    + " is not supported in ModLab Sandbox (resource hooks are disabled).");
        }
    }
}
