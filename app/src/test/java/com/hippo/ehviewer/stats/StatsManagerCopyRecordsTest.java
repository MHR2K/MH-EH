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

package com.hippo.ehviewer.stats;

import static org.junit.Assert.assertEquals;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class StatsManagerCopyRecordsTest {

    private static final class InMemoryReadingRecordStore implements StatsManager.ReadingRecordStore {
        private final Map<Long, List<ReadingRecord>> table = new HashMap<>();
        private long nextId = 1L;

        void addRaw(ReadingRecord record) {
            ReadingRecord copy = new ReadingRecord(
                    record.gid, record.title, record.startTime, record.endTime,
                    record.durationSeconds, record.pageStart, record.pageEnd,
                    record.totalPages, record.completed
            );
            copy.id = nextId++;
            table.computeIfAbsent(record.gid, k -> new ArrayList<>()).add(copy);
        }

        List<ReadingRecord> getAll(long gid) {
            return table.getOrDefault(gid, new ArrayList<>());
        }

        @Override
        public List<ReadingRecord> getValidRecords(long gid) {
            List<ReadingRecord> result = new ArrayList<>();
            for (ReadingRecord r : getAll(gid)) {
                if (r.durationSeconds <= 1 && r.pageStart == r.pageEnd) {
                    continue;
                }
                result.add(r);
            }
            return result;
        }

        @Override
        public List<Long> getStartTimes(long gid) {
            List<Long> times = new ArrayList<>();
            for (ReadingRecord r : getAll(gid)) {
                times.add(r.startTime);
            }
            return times;
        }

        @Override
        public int insertRecords(long toGid, List<ReadingRecord> records) {
            int count = 0;
            for (ReadingRecord r : records) {
                ReadingRecord copy = new ReadingRecord(
                        toGid, r.title, r.startTime, r.endTime,
                        r.durationSeconds, r.pageStart, r.pageEnd,
                        r.totalPages, r.completed
                );
                copy.id = nextId++;
                table.computeIfAbsent(toGid, k -> new ArrayList<>()).add(copy);
                count++;
            }
            return count;
        }
    }

    private InMemoryReadingRecordStore store;
    private StatsManager statsManager;

    @Before
    public void setUp() {
        store = new InMemoryReadingRecordStore();
        statsManager = new StatsManager(store);
    }

    @Test
    public void testCopyReadingRecordsSync_CopiesAndDeduplicates() {
        long t1 = 1_700_000_000_000L;
        long t2 = 1_700_000_600_000L;
        store.addRaw(new ReadingRecord(1001L, "Old Gallery v1", t1, t1 + 120_000, 120, 1, 10, 20, false));
        store.addRaw(new ReadingRecord(1001L, "Old Gallery v1", t2, t2 + 90_000, 90, 10, 20, 20, true));
        // 误触秒关的无效记录不应被复制
        store.addRaw(new ReadingRecord(1001L, "Old Gallery v1", t2 + 10_000, t2 + 10_500, 0, 20, 20, 20, false));

        // 新版本中已存在一条在 2 秒防重窗口内的记录（t1 + 500ms），以及一条新版自己的新记录 t3
        long t3 = 1_700_001_200_000L;
        store.addRaw(new ReadingRecord(1002L, "New Gallery v2", t1 + 500, t1 + 120_500, 120, 1, 10, 25, false));
        store.addRaw(new ReadingRecord(1002L, "New Gallery v2", t3, t3 + 60_000, 60, 20, 25, 25, true));

        int copied = statsManager.copyReadingRecordsSync(1001L, 1002L);
        assertEquals(1, copied);
        assertEquals(3, store.getAll(1002L).size());

        // 连锁更新 v2 -> v3，验证所有 3 条记录完整复制，且重复调用不会重复插入
        assertEquals(3, statsManager.copyReadingRecordsSync(1002L, 1003L));
        assertEquals(0, statsManager.copyReadingRecordsSync(1002L, 1003L));
        assertEquals(3, store.getAll(1003L).size());

        // 原版本记录保持不变（非破坏性）
        assertEquals(3, store.getAll(1001L).size());
        assertEquals(2, store.getValidRecords(1001L).size());
    }

    @Test
    public void testCopyReadingRecordsSync_InvalidOrEmpty() {
        assertEquals(0, statsManager.copyReadingRecordsSync(1001L, 1001L));
        assertEquals(0, statsManager.copyReadingRecordsSync(0L, 1002L));
        assertEquals(0, statsManager.copyReadingRecordsSync(1001L, 0L));
        assertEquals(0, statsManager.copyReadingRecordsSync(1001L, 1002L));
    }
}
