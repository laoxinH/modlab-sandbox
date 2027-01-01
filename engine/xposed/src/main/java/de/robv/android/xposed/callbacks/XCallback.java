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

import android.os.Bundle;

import java.io.Serializable;
import java.util.HashMap;
import java.util.Map;

import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedBridge.CopyOnWriteSortedSet;

/**
 * Base class for legacy Xposed callbacks carrying descending priority ordering.
 */
public abstract class XCallback implements Comparable<XCallback> {
    public static final int PRIORITY_DEFAULT = 50;
    public static final int PRIORITY_LOWEST = -10000;
    public static final int PRIORITY_HIGHEST = 10000;

    public final int priority;

    @Deprecated
    public XCallback() {
        this.priority = PRIORITY_DEFAULT;
    }

    public XCallback(int priority) {
        this.priority = priority;
    }

    public abstract static class Param {
        public final Object[] callbacks;
        private Bundle extra;
        private Map<String, Object> objectExtras;

        @Deprecated
        protected Param() {
            this.callbacks = null;
        }

        protected Param(CopyOnWriteSortedSet<? extends XCallback> callbacks) {
            this.callbacks = callbacks != null ? callbacks.getSnapshot() : null;
        }

        public synchronized Bundle getExtra() {
            if (extra == null) {
                extra = new Bundle();
            }
            return extra;
        }

        @SuppressWarnings("deprecation")
        public synchronized Object getObjectExtra(String key) {
            if (objectExtras != null && objectExtras.containsKey(key)) {
                return objectExtras.get(key);
            }
            Serializable o = getExtra().getSerializable(key);
            if (o instanceof SerializeWrapper) {
                return ((SerializeWrapper) o).object;
            }
            return null;
        }

        public synchronized void setObjectExtra(String key, Object o) {
            if (objectExtras == null) {
                objectExtras = new HashMap<>();
            }
            objectExtras.put(key, o);
            try {
                getExtra().putSerializable(key, new SerializeWrapper(o));
            } catch (Throwable ignored) {
                // Unit test environments with stubbed Bundle still serve values from objectExtras.
            }
        }

        private static final class SerializeWrapper implements Serializable {
            private static final long serialVersionUID = 1L;
            private final Object object;

            SerializeWrapper(Object o) {
                this.object = o;
            }
        }
    }

    public static void callAll(Param param) {
        if (param.callbacks == null) {
            throw new IllegalStateException("This object was not created for use with callAll");
        }
        for (int i = 0; i < param.callbacks.length; i++) {
            try {
                ((XCallback) param.callbacks[i]).call(param);
            } catch (Throwable t) {
                XposedBridge.log(t);
            }
        }
    }

    protected void call(Param param) throws Throwable {}

    @Override
    public int compareTo(XCallback other) {
        if (this == other) {
            return 0;
        }
        if (other.priority != this.priority) {
            return Integer.compare(other.priority, this.priority);
        }
        return Integer.compare(System.identityHashCode(this), System.identityHashCode(other));
    }
}
