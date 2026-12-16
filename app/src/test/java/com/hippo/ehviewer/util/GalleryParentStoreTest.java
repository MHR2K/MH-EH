/*
 * Copyright 2026 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.hippo.ehviewer.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.SharedPreferences;

import androidx.annotation.Nullable;

import com.hippo.ehviewer.client.EhEngine;
import com.hippo.ehviewer.client.data.GalleryDetail;

import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

public class GalleryParentStoreTest {

    private InMemoryPreferences mPrefs;

    @Before
    public void setUp() {
        mPrefs = new InMemoryPreferences();
        GalleryParentStore.init(mPrefs);
    }

    @Test
    public void testPutGetAndTtlExpiration() {
        long t0 = 1_700_000_000_000L;
        EhEngine.GalleryParentMeta meta = new EhEngine.GalleryParentMeta();
        meta.parentUrl = "https://e-hentai.org/g/100/abcdef1234/";
        meta.title = "Parent Title";
        meta.titleJpn = "親タイトル";
        meta.posted = "2024-01-01 00:00";
        meta.pages = 42;

        GalleryParentStore.put(200L, meta, t0);

        GalleryParentStore.Entry hit = GalleryParentStore.get(200L, t0 + GalleryParentStore.DEFAULT_TTL_MS - 1);
        assertNotNull(hit);
        assertTrue(hit.hasParent());
        assertEquals("https://e-hentai.org/g/100/abcdef1234/", hit.parentUrl);
        assertEquals("Parent Title", hit.title);
        assertEquals("親タイトル", hit.titleJpn);
        assertEquals("2024-01-01 00:00", hit.posted);
        assertEquals(42, hit.pages);
        assertFalse(hit.unavailable);

        assertNull(GalleryParentStore.get(200L, t0 + GalleryParentStore.DEFAULT_TTL_MS + 1));
        assertFalse(mPrefs.contains("200"));
    }

    @Test
    public void testUnavailableShorterTtl() {
        long t0 = 1_700_000_000_000L;
        EhEngine.GalleryParentMeta meta = new EhEngine.GalleryParentMeta();
        meta.unavailable = true;
        meta.parentUrl = "";

        GalleryParentStore.put(300L, meta, t0);

        GalleryParentStore.Entry hit = GalleryParentStore.get(300L, t0 + GalleryParentStore.UNAVAILABLE_TTL_MS - 1);
        assertNotNull(hit);
        assertTrue(hit.unavailable);
        assertFalse(hit.hasParent());

        assertNull(GalleryParentStore.get(300L, t0 + GalleryParentStore.UNAVAILABLE_TTL_MS + 1));
    }

    @Test
    public void testPutFromDetailAndRemoveAll() {
        long t0 = 1_700_000_000_000L;
        GalleryDetail d1 = new GalleryDetail();
        d1.gid = 1001L;
        d1.parent = "None";
        d1.title = "Root Gallery";
        d1.posted = "2023-03-04 05:06";
        d1.pages = 15;

        GalleryDetail d2 = new GalleryDetail();
        d2.gid = 1002L;
        d2.parent = "https://exhentai.org/g/1001/0123456789/";
        d2.title = "Child Gallery";
        d2.posted = "2023-04-05 06:07";
        d2.pages = 20;

        GalleryParentStore.putFromDetail(d1, t0);
        GalleryParentStore.putFromDetail(d2, t0);

        GalleryParentStore.Entry e1 = GalleryParentStore.get(1001L, t0);
        assertNotNull(e1);
        assertFalse(e1.hasParent());
        assertEquals("", e1.parentUrl);

        GalleryParentStore.Entry e2 = GalleryParentStore.get(1002L, t0);
        assertNotNull(e2);
        assertTrue(e2.hasParent());
        assertEquals("https://exhentai.org/g/1001/0123456789/", e2.parentUrl);

        GalleryParentStore.removeAll(Arrays.asList(1001L, 1002L));
        assertNull(GalleryParentStore.get(1001L, t0));
        assertNull(GalleryParentStore.get(1002L, t0));
    }

    @Test
    public void testCapacityTrimming() {
        long baseTime = 1_700_000_000_000L;
        for (int i = 1; i <= 2005; i++) {
            EhEngine.GalleryParentMeta meta = new EhEngine.GalleryParentMeta();
            meta.parentUrl = "";
            GalleryParentStore.put(i, meta, baseTime + i);
        }

        // Oldest entries should have been trimmed while latest entries stay intact
        assertNull(GalleryParentStore.get(1L, baseTime + 2005));
        assertNotNull(GalleryParentStore.get(2005L, baseTime + 2005));
        assertTrue(mPrefs.getAll().size() <= 2000);
    }

    private static class InMemoryPreferences implements SharedPreferences {
        private final Map<String, Object> mMap = new HashMap<>();

        @Override
        public Map<String, ?> getAll() {
            return new HashMap<>(mMap);
        }

        @Nullable
        @Override
        public String getString(String key, @Nullable String defValue) {
            Object val = mMap.get(key);
            return val instanceof String ? (String) val : defValue;
        }

        @Nullable
        @Override
        public Set<String> getStringSet(String key, @Nullable Set<String> defValues) {
            return defValues;
        }

        @Override
        public int getInt(String key, int defValue) {
            Object val = mMap.get(key);
            return val instanceof Integer ? (Integer) val : defValue;
        }

        @Override
        public long getLong(String key, long defValue) {
            Object val = mMap.get(key);
            return val instanceof Long ? (Long) val : defValue;
        }

        @Override
        public float getFloat(String key, float defValue) {
            Object val = mMap.get(key);
            return val instanceof Float ? (Float) val : defValue;
        }

        @Override
        public boolean getBoolean(String key, boolean defValue) {
            Object val = mMap.get(key);
            return val instanceof Boolean ? (Boolean) val : defValue;
        }

        @Override
        public boolean contains(String key) {
            return mMap.containsKey(key);
        }

        @Override
        public Editor edit() {
            return new EditorImpl();
        }

        @Override
        public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {}

        @Override
        public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {}

        private class EditorImpl implements Editor {
            private final Map<String, Object> mModified = new HashMap<>();
            private boolean mClear = false;

            @Override
            public Editor putString(String key, @Nullable String value) {
                mModified.put(key, value);
                return this;
            }

            @Override
            public Editor putStringSet(String key, @Nullable Set<String> values) {
                mModified.put(key, values);
                return this;
            }

            @Override
            public Editor putInt(String key, int value) {
                mModified.put(key, value);
                return this;
            }

            @Override
            public Editor putLong(String key, long value) {
                mModified.put(key, value);
                return this;
            }

            @Override
            public Editor putFloat(String key, float value) {
                mModified.put(key, value);
                return this;
            }

            @Override
            public Editor putBoolean(String key, boolean value) {
                mModified.put(key, value);
                return this;
            }

            @Override
            public Editor remove(String key) {
                mModified.put(key, this);
                return this;
            }

            @Override
            public Editor clear() {
                mClear = true;
                return this;
            }

            @Override
            public boolean commit() {
                apply();
                return true;
            }

            @Override
            public void apply() {
                if (mClear) {
                    mMap.clear();
                }
                for (Map.Entry<String, Object> entry : mModified.entrySet()) {
                    if (entry.getValue() == this) {
                        mMap.remove(entry.getKey());
                    } else {
                        mMap.put(entry.getKey(), entry.getValue());
                    }
                }
            }
        }
    }
}
