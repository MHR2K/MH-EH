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

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;

interface SpiderInfoStore {
    @Nullable
    SpiderInfo get(long gid);

    @NonNull
    List<Long> getAllGids();

    void upsert(@NonNull SpiderInfo info, @NonNull String source);

    void savePendingPages(long gid, @Nullable String token, int pages, @NonNull int[] pendingPages);

    void clearPendingPages(long gid);

    void saveCompletedPageMapping(@NonNull SpiderInfo info, @NonNull int[] originalPages);

    void clearPageMappings(long gid);

    void delete(long gid);
}
