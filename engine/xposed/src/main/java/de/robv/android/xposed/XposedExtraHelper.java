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

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipFile;

import dalvik.system.DexFile;

/**
 * Additional instance/static field attachments, asset/stream I/O, hashing, and method-depth
 * helpers backing {@link XposedHelpers}.
 */
final class XposedExtraHelper {
    private static final WeakHashMap<Object, HashMap<String, Object>> ADDITIONAL_FIELDS =
            new WeakHashMap<>();
    private static final HashMap<String, ThreadLocal<AtomicInteger>> METHOD_DEPTH =
            new HashMap<>();

    private XposedExtraHelper() {}

    static Object setAdditionalInstanceField(Object obj, String key, Object value) {
        if (obj == null) {
            throw new NullPointerException("object must not be null");
        }
        if (key == null) {
            throw new NullPointerException("key must not be null");
        }
        HashMap<String, Object> objectFields;
        synchronized (ADDITIONAL_FIELDS) {
            objectFields = ADDITIONAL_FIELDS.get(obj);
            if (objectFields == null) {
                objectFields = new HashMap<>();
                ADDITIONAL_FIELDS.put(obj, objectFields);
            }
        }
        synchronized (objectFields) {
            return objectFields.put(key, value);
        }
    }

    static Object getAdditionalInstanceField(Object obj, String key) {
        if (obj == null) {
            throw new NullPointerException("object must not be null");
        }
        if (key == null) {
            throw new NullPointerException("key must not be null");
        }
        HashMap<String, Object> objectFields;
        synchronized (ADDITIONAL_FIELDS) {
            objectFields = ADDITIONAL_FIELDS.get(obj);
            if (objectFields == null) {
                return null;
            }
        }
        synchronized (objectFields) {
            return objectFields.get(key);
        }
    }

    static Object removeAdditionalInstanceField(Object obj, String key) {
        if (obj == null) {
            throw new NullPointerException("object must not be null");
        }
        if (key == null) {
            throw new NullPointerException("key must not be null");
        }
        HashMap<String, Object> objectFields;
        synchronized (ADDITIONAL_FIELDS) {
            objectFields = ADDITIONAL_FIELDS.get(obj);
            if (objectFields == null) {
                return null;
            }
        }
        synchronized (objectFields) {
            return objectFields.remove(key);
        }
    }

    static byte[] assetAsByteArray(Resources res, String path) throws IOException {
        return inputStreamToByteArray(res.getAssets().open(path));
    }

    static byte[] inputStreamToByteArray(InputStream is) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        byte[] temp = new byte[1024];
        try {
            int read;
            while ((read = is.read(temp)) > 0) {
                buf.write(temp, 0, read);
            }
            return buf.toByteArray();
        } finally {
            is.close();
        }
    }

    static void closeSilently(Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (IOException ignored) {
                // Intentionally ignored.
            }
        }
    }

    @SuppressWarnings("deprecation")
    static void closeSilently(DexFile dexFile) {
        if (dexFile != null) {
            try {
                dexFile.close();
            } catch (IOException ignored) {
                // Intentionally ignored.
            }
        }
    }

    static void closeSilently(ZipFile zipFile) {
        if (zipFile != null) {
            try {
                zipFile.close();
            } catch (IOException ignored) {
                // Intentionally ignored.
            }
        }
    }

    static String getMD5Sum(String file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            try (InputStream is = new FileInputStream(file)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = is.read(buffer)) > 0) {
                    digest.update(buffer, 0, read);
                }
            }
            byte[] md5sum = digest.digest();
            return new BigInteger(1, md5sum).toString(16);
        } catch (NoSuchAlgorithmException e) {
            return "";
        }
    }

    static int incrementMethodDepth(String method) {
        return getMethodDepthCounter(method).get().incrementAndGet();
    }

    static int decrementMethodDepth(String method) {
        return getMethodDepthCounter(method).get().decrementAndGet();
    }

    static int getMethodDepth(String method) {
        return getMethodDepthCounter(method).get().get();
    }

    private static ThreadLocal<AtomicInteger> getMethodDepthCounter(String method) {
        synchronized (METHOD_DEPTH) {
            ThreadLocal<AtomicInteger> counter = METHOD_DEPTH.get(method);
            if (counter == null) {
                counter = ThreadLocal.withInitial(AtomicInteger::new);
                METHOD_DEPTH.put(method, counter);
            }
            return counter;
        }
    }

    static boolean fileContains(File file, String str) throws IOException {
        try (BufferedReader in = new BufferedReader(new FileReader(file))) {
            String line;
            while ((line = in.readLine()) != null) {
                if (line.contains(str)) {
                    return true;
                }
            }
            return false;
        }
    }
}
