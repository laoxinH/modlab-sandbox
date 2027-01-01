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

/**
 * Legacy Xposed resource-forwarding holder pairing a {@link Resources} instance with a resource ID.
 */
public class XResForwarder {
    private final Resources res;
    private final int id;

    public XResForwarder(Resources res, int id) {
        this.res = res;
        this.id = id;
    }

    public Resources getResources() {
        return res;
    }

    public int getId() {
        return id;
    }
}
