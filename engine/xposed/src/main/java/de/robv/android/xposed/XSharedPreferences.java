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

import android.content.SharedPreferences;

import com.modlab.sandbox.engine.xposed.LegacyXposedRuntime;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Read-only {@link SharedPreferences} implementation for legacy Xposed API 82-93 modules.
 *
 * <p>Resolves readable preference XML files from either the sandbox same-UID data directory
 * (when the module runs under {@code SANDBOX_SAME_UID}) or a directly accessible filesystem path,
 * parsing standard SharedPreferences XML tags via {@link XSharedPreferencesXmlParser}. Falls back
 * safely to caller-supplied default values whenever the file is missing, unreadable, or corrupt.
 */
public class XSharedPreferences implements SharedPreferences {
    private final String mPackageName;
    private final String mPrefFileName;
    private final File mExplicitFile;

    private File mFile;
    private Map<String, Object> mMap = new HashMap<>();
    private long mLastModified = -1L;
    private long mFileSize = -1L;
    private boolean mFileLoaded = false;

    public XSharedPreferences(File prefFile) {
        mExplicitFile = prefFile;
        mPackageName = null;
        mPrefFileName = null;
        mFile = prefFile;
        loadFromDiskLocked();
    }

    public XSharedPreferences(String packageName) {
        this(packageName, packageName + "_preferences");
    }

    public XSharedPreferences(String packageName, String prefFileName) {
        mExplicitFile = null;
        mPackageName = packageName;
        mPrefFileName = prefFileName;
        mFile = resolveCurrentFile();
        loadFromDiskLocked();
    }

    public synchronized File getFile() {
        return mFile;
    }

    public synchronized boolean makeWorldReadable() {
        File target = resolveCurrentFile();
        if (target == null || !target.isFile()) {
            return false;
        }
        if (target.canRead()) {
            return true;
        }
        try {
            return target.setReadable(true, false) && target.canRead();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public synchronized boolean hasFileChanged() {
        File resolved = resolveCurrentFile();
        if (resolved == null || !resolved.isFile() || !resolved.canRead()) {
            return mFileLoaded;
        }
        if (!mFileLoaded || mFile == null || !resolved.equals(mFile)) {
            return true;
        }
        return resolved.lastModified() != mLastModified || resolved.length() != mFileSize;
    }

    public synchronized void reload() {
        if (hasFileChanged()) {
            loadFromDiskLocked();
        }
    }

    public synchronized void reload(boolean force) {
        if (force || hasFileChanged()) {
            loadFromDiskLocked();
        }
    }

    private File resolveCurrentFile() {
        if (mExplicitFile != null) {
            return LegacyXposedRuntime.INSTANCE.resolveExplicitSharedPrefsFile(mExplicitFile);
        }
        return LegacyXposedRuntime.INSTANCE.resolveSharedPrefsFile(mPackageName, mPrefFileName);
    }

    private void loadFromDiskLocked() {
        File target = resolveCurrentFile();
        mFile = target;
        if (target == null || !target.isFile() || !target.canRead()) {
            mMap = new HashMap<>();
            mLastModified = -1L;
            mFileSize = -1L;
            mFileLoaded = false;
            return;
        }
        long modified = target.lastModified();
        long size = target.length();
        try (InputStream in = new BufferedInputStream(new FileInputStream(target))) {
            Map<String, Object> parsed = XSharedPreferencesXmlParser.parse(in);
            mMap = parsed;
            mLastModified = modified;
            mFileSize = size;
            mFileLoaded = true;
        } catch (Throwable ignored) {
            mMap = new HashMap<>();
            mLastModified = -1L;
            mFileSize = -1L;
            mFileLoaded = false;
        }
    }

    @Override
    public synchronized Map<String, ?> getAll() {
        return new HashMap<>(mMap);
    }

    @Override
    public synchronized String getString(String key, String defValue) {
        Object v = mMap.get(key);
        return v instanceof String ? (String) v : defValue;
    }

    @Override
    @SuppressWarnings("unchecked")
    public synchronized Set<String> getStringSet(String key, Set<String> defValues) {
        Object v = mMap.get(key);
        if (v instanceof Set<?>) {
            return new HashSet<>((Set<String>) v);
        }
        return defValues;
    }

    @Override
    public synchronized int getInt(String key, int defValue) {
        Object v = mMap.get(key);
        return v instanceof Integer ? (Integer) v : defValue;
    }

    @Override
    public synchronized long getLong(String key, long defValue) {
        Object v = mMap.get(key);
        return v instanceof Long ? (Long) v : defValue;
    }

    @Override
    public synchronized float getFloat(String key, float defValue) {
        Object v = mMap.get(key);
        return v instanceof Float ? (Float) v : defValue;
    }

    @Override
    public synchronized boolean getBoolean(String key, boolean defValue) {
        Object v = mMap.get(key);
        return v instanceof Boolean ? (Boolean) v : defValue;
    }

    @Override
    public synchronized boolean contains(String key) {
        return mMap.containsKey(key);
    }

    @Override
    public Editor edit() {
        throw new UnsupportedOperationException("read-only implementation");
    }

    @Override
    public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {
        throw new UnsupportedOperationException("listeners are not supported in this implementation");
    }

    @Override
    public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {
        throw new UnsupportedOperationException("listeners are not supported in this implementation");
    }
}
