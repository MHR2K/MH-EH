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

package com.hippo.ehviewer.spider;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.hippo.beerbelly.SimpleDiskCache;
import com.hippo.ehviewer.client.data.GalleryInfo;
import com.hippo.streampipe.OutputStreamPipe;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class SpiderInfoRepositoryMappingTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private static final class InMemorySpiderInfoStore implements SpiderInfoStore {
        private final Map<Long, SpiderInfo> rows = new HashMap<>();

        private static SpiderInfo copyOf(SpiderInfo src) {
            SpiderInfo c = new SpiderInfo();
            c.gid = src.gid;
            c.token = src.token;
            c.startPage = src.startPage;
            c.pages = src.pages;
            c.originalPages = src.originalPages != null ? src.originalPages.clone() : null;
            c.pendingPages = src.pendingPages != null ? src.pendingPages.clone() : null;
            return c;
        }

        @Nullable
        @Override
        public SpiderInfo get(long gid) {
            SpiderInfo row = rows.get(gid);
            return row != null ? copyOf(row) : null;
        }

        @Override
        public void upsert(@NonNull SpiderInfo info, @NonNull String source) {
            SpiderInfo existing = rows.get(info.gid);
            SpiderInfo next = copyOf(info);
            if (existing != null) {
                if (next.originalPages == null) {
                    next.originalPages = existing.originalPages;
                }
                if (next.pendingPages == null) {
                    next.pendingPages = existing.pendingPages;
                }
            }
            rows.put(info.gid, next);
        }

        @Override
        public void savePendingPages(long gid, @Nullable String token, int pages, @NonNull int[] pendingPages) {
            SpiderInfo row = rows.get(gid);
            if (row == null) {
                row = new SpiderInfo();
                row.gid = gid;
                row.token = token;
                row.startPage = 0;
                row.pages = -1;
                rows.put(gid, row);
            }
            row.pendingPages = pendingPages.clone();
        }

        @Override
        public void clearPendingPages(long gid) {
            SpiderInfo row = rows.get(gid);
            if (row != null) {
                row.pendingPages = null;
            }
        }

        @Override
        public void saveCompletedPageMapping(@NonNull SpiderInfo info, @NonNull int[] originalPages) {
            SpiderInfo next = copyOf(info);
            next.originalPages = originalPages.clone();
            next.pendingPages = null;
            rows.put(info.gid, next);
        }

        @Override
        public void clearPageMappings(long gid) {
            SpiderInfo row = rows.get(gid);
            if (row != null) {
                row.originalPages = null;
                row.pendingPages = null;
            }
        }

        @NonNull
        @Override
        public List<Long> getAllGids() {
            return new ArrayList<>(rows.keySet());
        }

        @Override
        public void delete(long gid) {
            rows.remove(gid);
        }
    }

    @Test
    public void pendingPlaceholderDoesNotPoisonRepositoryGet() {
        SpiderInfoRepository repo = new SpiderInfoRepository(new InMemorySpiderInfoStore());
        long gid = 900001L;

        repo.savePendingPages(gid, "tok1", 50, new int[]{4, 9, 14});

        int[] pending = repo.getPendingPages(gid);
        assertArrayEquals(new int[]{4, 9, 14}, pending);

        GalleryInfo gi = new GalleryInfo();
        gi.gid = gid;
        gi.token = "tok1";
        // pages = -1 的占位行不能当成完整 SpiderInfo 从内存缓存返回
        assertNull(repo.get(gi, false));
    }

    @Test
    public void savePendingPagesPreservesPreviousOriginalPagesUntilCompletion() {
        SpiderInfoRepository repo = new SpiderInfoRepository(new InMemorySpiderInfoStore());
        long gid = 900002L;

        SpiderInfo completed = new SpiderInfo();
        completed.gid = gid;
        completed.token = "tok2";
        completed.pages = 2;
        completed.startPage = 0;
        repo.saveCompletedPageMapping(completed, new int[]{4, 9});

        // 发起新一轮选页下载时，pendingPages 不应提前抹掉旧的 originalPages
        repo.savePendingPages(gid, "tok2", 50, new int[]{0, 1});
        assertArrayEquals(new int[]{4, 9}, repo.getOriginalPages(gid));
        assertArrayEquals(new int[]{0, 1}, repo.getPendingPages(gid));

        // 清除 pendingPages 后恢复为无待下载状态
        repo.clearPendingPages(gid);
        assertNull(repo.getPendingPages(gid));
        assertArrayEquals(new int[]{4, 9}, repo.getOriginalPages(gid));

        // 全部清除后均为空
        repo.clearPageMappings(gid);
        assertNull(repo.getOriginalPages(gid));
        assertNull(repo.getPendingPages(gid));
    }

    @Test
    public void saveCompletedPageMappingInMemoryUpdatesCacheAndDbOnPersist() {
        SpiderInfoRepository repo = new SpiderInfoRepository(new InMemorySpiderInfoStore());
        long gid = 900003L;

        SpiderInfo info = new SpiderInfo();
        info.gid = gid;
        info.token = "tok3";
        info.pages = 3;
        info.startPage = 1;

        repo.saveCompletedPageMappingInMemoryOnly(info, new int[]{2, 5, 8});
        assertArrayEquals(new int[]{2, 5, 8}, repo.getOriginalPages(gid));

        repo.saveCompletedPageMapping(info, new int[]{2, 5, 8});
        SpiderInfo refreshed = repo.refreshFromDb(gid);
        assertNotNull(refreshed);
        assertEquals(3, refreshed.pages);
        assertArrayEquals(new int[]{2, 5, 8}, refreshed.originalPages);
        assertNull(refreshed.pendingPages);
    }

    @Test
    public void removeRecordDeletesMemoryDbAndDiskCacheWithoutTouchingOtherGids() throws IOException {
        InMemorySpiderInfoStore store = new InMemorySpiderInfoStore();
        SpiderInfoRepository repo = new SpiderInfoRepository(store);
        SimpleDiskCache diskCache = new SimpleDiskCache(tempFolder.newFolder("spider_info_cache"), 1024 * 1024);

        long oldGid = 900010L;
        SpiderInfo oldInfo = new SpiderInfo();
        oldInfo.gid = oldGid;
        oldInfo.token = "old_tok";
        oldInfo.pages = 10;
        oldInfo.startPage = 5;
        oldInfo.pTokenMap = new android.util.SparseArray<>();
        repo.save(oldInfo, "LOCAL");
        OutputStreamPipe oldPipe = diskCache.getOutputStreamPipe(Long.toString(oldGid));
        oldPipe.obtain();
        try {
            oldInfo.write(oldPipe.open());
        } finally {
            oldPipe.close();
            oldPipe.release();
        }
        assertTrue(diskCache.contain(Long.toString(oldGid)));

        long newGid = 900011L;
        SpiderInfo newInfo = new SpiderInfo();
        newInfo.gid = newGid;
        newInfo.token = "new_tok";
        newInfo.pages = 12;
        newInfo.startPage = 5;
        repo.save(newInfo, "LOCAL");

        repo.removeRecord(oldGid, diskCache);

        assertNull(repo.getFromDbOnly(oldGid));
        assertNull(store.get(oldGid));
        assertFalse(diskCache.contain(Long.toString(oldGid)));
        assertNotNull(repo.getFromDbOnly(newGid));
        assertEquals(5, repo.getFromDbOnly(newGid).startPage);
    }
}
