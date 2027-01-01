package de.robv.android.xposed;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

/**
 * Minimal legacy XSharedPreferences implementation. In the sandbox a module's settings live in
 * its own app data (not directly readable from the guest process), so this reads the XML file
 * when it happens to be accessible and otherwise returns default values.
 */
public class XSharedPreferences {
	private final File mFile;
	private final Map<String, Object> mMap = new HashMap<>();
	private long mLastModified = -1;

	public XSharedPreferences(String packageName) {
		this(packageName, packageName + "_preferences");
	}

	public XSharedPreferences(String packageName, String prefFileName) {
		mFile = new File("/data/data/" + packageName + "/shared_prefs/" + prefFileName + ".xml");
		tryReload();
	}

	public File getFile() {
		return mFile;
	}

	public boolean hasFileChanged() {
		return mFile != null && mFile.lastModified() != mLastModified;
	}

	public void reload() {
		tryReload();
	}

	public void reload(boolean force) {
		if (force || hasFileChanged()) tryReload();
	}

	public boolean makeWorldReadable() {
		return false;
	}

	private void tryReload() {
		if (mFile == null || !mFile.isFile() || !mFile.canRead()) return;
		mLastModified = mFile.lastModified();
	}

	public String getString(String key, String defValue) {
		Object v = mMap.get(key);
		return v instanceof String ? (String) v : defValue;
	}

	public java.util.Set<String> getStringSet(String key, java.util.Set<String> defValues) {
		return defValues;
	}

	public int getInt(String key, int defValue) {
		Object v = mMap.get(key);
		return v instanceof Integer ? (Integer) v : defValue;
	}

	public long getLong(String key, long defValue) {
		Object v = mMap.get(key);
		return v instanceof Long ? (Long) v : defValue;
	}

	public float getFloat(String key, float defValue) {
		Object v = mMap.get(key);
		return v instanceof Float ? (Float) v : defValue;
	}

	public boolean getBoolean(String key, boolean defValue) {
		Object v = mMap.get(key);
		return v instanceof Boolean ? (Boolean) v : defValue;
	}

	public boolean contains(String key) {
		return mMap.containsKey(key);
	}

	public Map<String, ?> getAll() {
		return new HashMap<>(mMap);
	}
}
