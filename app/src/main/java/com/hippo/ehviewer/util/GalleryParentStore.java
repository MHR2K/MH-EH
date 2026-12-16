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

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.hippo.ehviewer.client.EhEngine;
import com.hippo.ehviewer.client.data.GalleryDetail;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 画廊父版本节点持久化存储（SharedPreferences，按 GID 为 key）。
 * 仅缓存单个画廊自身的 parent 链接及轻量元数据，便于多代画廊链式复用并避免重复全量抓取。
 */
public class GalleryParentStore {

    private static final String PREF_NAME = "gallery_parent_meta";

    public static final long DEFAULT_TTL_MS = 14L * 24 * 60 * 60 * 1000L;
    public static final long UNAVAILABLE_TTL_MS = 7L * 24 * 60 * 60 * 1000L;
    private static final int MAX_ENTRIES = 2000;
    private static final int TRIM_TARGET = 1600;

    private static final String KEY_PARENT_URL = "p";
    private static final String KEY_TITLE = "t";
    private static final String KEY_TITLE_JPN = "tj";
    private static final String KEY_POSTED = "d";
    private static final String KEY_PAGES = "pg";
    private static final String KEY_UNAVAILABLE = "u";
    private static final String KEY_UPDATED_AT = "ts";

    private static volatile SharedPreferences sPrefs;
    private static final Object WRITE_LOCK = new Object();

    public static class Entry {
        @NonNull
        public final String parentUrl;
        @Nullable
        public final String title;
        @Nullable
        public final String titleJpn;
        @Nullable
        public final String posted;
        public final int pages;
        public final boolean unavailable;
        public final long updatedAt;

        public Entry(@NonNull String parentUrl, @Nullable String title, @Nullable String titleJpn,
                     @Nullable String posted, int pages, boolean unavailable, long updatedAt) {
            this.parentUrl = parentUrl;
            this.title = title;
            this.titleJpn = titleJpn;
            this.posted = posted;
            this.pages = pages;
            this.unavailable = unavailable;
            this.updatedAt = updatedAt;
        }

        public boolean hasParent() {
            return !parentUrl.isEmpty() && !"None".equalsIgnoreCase(parentUrl);
        }
    }

    public static void init(@Nullable Context context) {
        if (context == null) return;
        init(context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE));
    }

    public static void init(@Nullable SharedPreferences prefs) {
        sPrefs = prefs;
    }

    @Nullable
    public static Entry get(long gid) {
        return get(gid, System.currentTimeMillis());
    }

    @Nullable
    public static Entry get(long gid, long nowMs) {
        SharedPreferences prefs = sPrefs;
        if (prefs == null || gid <= 0) {
            return null;
        }
        String raw = prefs.getString(String.valueOf(gid), null);
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        Entry entry = fromJson(raw);
        if (entry == null) {
            prefs.edit().remove(String.valueOf(gid)).apply();
            return null;
        }
        long ttl = entry.unavailable ? UNAVAILABLE_TTL_MS : DEFAULT_TTL_MS;
        if (entry.updatedAt <= 0 || nowMs - entry.updatedAt > ttl) {
            prefs.edit().remove(String.valueOf(gid)).apply();
            return null;
        }
        return entry;
    }

    public static void put(long gid, @NonNull EhEngine.GalleryParentMeta meta) {
        put(gid, meta, System.currentTimeMillis());
    }

    public static void put(long gid, @NonNull EhEngine.GalleryParentMeta meta, long nowMs) {
        SharedPreferences prefs = sPrefs;
        if (prefs == null || gid <= 0) {
            return;
        }
        String json = toJson(meta, nowMs);
        if (json == null) {
            return;
        }
        String key = String.valueOf(gid);
        synchronized (WRITE_LOCK) {
            SharedPreferences.Editor editor = prefs.edit().putString(key, json);
            trimIfNeeded(prefs, editor, key);
            editor.apply();
        }
    }

    public static void putFromDetail(@Nullable GalleryDetail detail) {
        putFromDetail(detail, System.currentTimeMillis());
    }

    public static void putFromDetail(@Nullable GalleryDetail detail, long nowMs) {
        if (detail == null || detail.gid <= 0) {
            return;
        }
        EhEngine.GalleryParentMeta meta = new EhEngine.GalleryParentMeta();
        if (detail.parent != null && !"None".equalsIgnoreCase(detail.parent)) {
            meta.parentUrl = detail.parent.trim();
        } else {
            meta.parentUrl = "";
        }
        meta.title = detail.title;
        meta.titleJpn = detail.titleJpn;
        meta.posted = detail.posted;
        meta.pages = detail.pages;
        meta.unavailable = false;
        put(detail.gid, meta, nowMs);
    }

    public static void remove(long gid) {
        SharedPreferences prefs = sPrefs;
        if (prefs == null || gid <= 0) {
            return;
        }
        prefs.edit().remove(String.valueOf(gid)).apply();
    }

    public static void removeAll(@Nullable Collection<Long> gids) {
        SharedPreferences prefs = sPrefs;
        if (prefs == null || gids == null || gids.isEmpty()) {
            return;
        }
        SharedPreferences.Editor editor = prefs.edit();
        for (Long gid : gids) {
            if (gid != null && gid > 0) {
                editor.remove(String.valueOf(gid));
            }
        }
        editor.apply();
    }

    public static void clear() {
        SharedPreferences prefs = sPrefs;
        if (prefs == null) {
            return;
        }
        prefs.edit().clear().apply();
    }

    @Nullable
    private static String toJson(@NonNull EhEngine.GalleryParentMeta meta, long nowMs) {
        try {
            JSONObject obj = new JSONObject();
            String parentUrl = "None".equalsIgnoreCase(meta.parentUrl) ? "" : meta.parentUrl;
            obj.put(KEY_PARENT_URL, parentUrl);
            if (meta.title != null && !meta.title.isEmpty()) {
                obj.put(KEY_TITLE, meta.title);
            }
            if (meta.titleJpn != null && !meta.titleJpn.isEmpty()) {
                obj.put(KEY_TITLE_JPN, meta.titleJpn);
            }
            if (meta.posted != null && !meta.posted.isEmpty()) {
                obj.put(KEY_POSTED, meta.posted);
            }
            if (meta.pages > 0) {
                obj.put(KEY_PAGES, meta.pages);
            }
            if (meta.unavailable) {
                obj.put(KEY_UNAVAILABLE, true);
            }
            obj.put(KEY_UPDATED_AT, nowMs);
            return obj.toJSONString();
        } catch (Throwable t) {
            return null;
        }
    }

    @Nullable
    private static Entry fromJson(@NonNull String raw) {
        try {
            JSONObject obj = JSON.parseObject(raw);
            if (obj == null) {
                return null;
            }
            String parentUrl = obj.getString(KEY_PARENT_URL);
            if (parentUrl == null) {
                parentUrl = "";
            }
            String title = obj.getString(KEY_TITLE);
            String titleJpn = obj.getString(KEY_TITLE_JPN);
            String posted = obj.getString(KEY_POSTED);
            Integer pagesObj = obj.getInteger(KEY_PAGES);
            int pages = pagesObj != null ? pagesObj : 0;
            Boolean unavailObj = obj.getBoolean(KEY_UNAVAILABLE);
            boolean unavailable = unavailObj != null && unavailObj;
            Long tsObj = obj.getLong(KEY_UPDATED_AT);
            long updatedAt = tsObj != null ? tsObj : 0L;
            return new Entry(parentUrl, title, titleJpn, posted, pages, unavailable, updatedAt);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void trimIfNeeded(@NonNull SharedPreferences prefs,
                                     @NonNull SharedPreferences.Editor editor,
                                     @NonNull String protectedKey) {
        Map<String, ?> all = prefs.getAll();
        if (all == null || all.size() < MAX_ENTRIES) {
            return;
        }
        List<KeyTimestamp> items = new ArrayList<>(all.size());
        for (Map.Entry<String, ?> item : all.entrySet()) {
            String key = item.getKey();
            if (protectedKey.equals(key)) {
                continue;
            }
            long ts = 0L;
            Object val = item.getValue();
            if (val instanceof String) {
                Entry parsed = fromJson((String) val);
                if (parsed != null) {
                    ts = parsed.updatedAt;
                }
            }
            items.add(new KeyTimestamp(key, ts));
        }
        Collections.sort(items, new Comparator<KeyTimestamp>() {
            @Override
            public int compare(KeyTimestamp a, KeyTimestamp b) {
                return Long.compare(a.timestamp, b.timestamp);
            }
        });
        int removeCount = items.size() - (TRIM_TARGET - 1);
        for (int i = 0; i < removeCount && i < items.size(); i++) {
            editor.remove(items.get(i).key);
        }
    }

    private static final class KeyTimestamp {
        final String key;
        final long timestamp;

        KeyTimestamp(String key, long timestamp) {
            this.key = key;
            this.timestamp = timestamp;
        }
    }
}
