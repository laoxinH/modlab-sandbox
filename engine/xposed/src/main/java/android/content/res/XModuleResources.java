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

import java.lang.reflect.Constructor;

import de.robv.android.xposed.XposedHelpers;

/**
 * Provides access to a legacy Xposed module's own APK resources (strings, assets, drawables)
 * via a standalone {@link AssetManager} instance.
 */
@SuppressWarnings("deprecation")
public class XModuleResources extends Resources {
    private XModuleResources(AssetManager assets, DisplayMetrics metrics, Configuration config) {
        super(assets, metrics, config);
    }

    public static XModuleResources createInstance(String path, XResources origRes) {
        if (path == null) {
            throw new IllegalArgumentException("path must not be null");
        }
        AssetManager assets = createAssetManager(path);
        Resources systemRes = Resources.getSystem();
        DisplayMetrics metrics = systemRes != null ? systemRes.getDisplayMetrics() : null;
        Configuration config = systemRes != null ? systemRes.getConfiguration() : null;
        return new XModuleResources(assets, metrics, config);
    }

    public XResForwarder fwd(int id) {
        return new XResForwarder(this, id);
    }

    private static AssetManager createAssetManager(String apkPath) {
        try {
            Constructor<AssetManager> ctor = AssetManager.class.getDeclaredConstructor();
            ctor.setAccessible(true);
            AssetManager assets = ctor.newInstance();
            XposedHelpers.callMethod(assets, "addAssetPath", apkPath);
            return assets;
        } catch (Throwable t) {
            throw new IllegalStateException("Failed to initialize XModuleResources for " + apkPath, t);
        }
    }
}
