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

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * 选定页码映射数组的序列化与反序列化工具，供 spider_info.db 存储使用。
 */
public final class PageMappingHelper {

    private PageMappingHelper() {
    }

    /**
     * 将 0-based 页码数组编码为逗号分隔字符串（如 "4,9,14"）。
     */
    @Nullable
    public static String encodePages(@Nullable int[] pages) {
        if (pages == null || pages.length == 0) {
            return null;
        }
        StringBuilder sb = new StringBuilder(pages.length * 4);
        for (int i = 0; i < pages.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(pages[i]);
        }
        return sb.toString();
    }

    /**
     * 将逗号分隔字符串解析为 0-based 页码数组；为空或无效时返回 null。
     */
    @Nullable
    public static int[] decodePages(@Nullable String encoded) {
        if (encoded == null || encoded.trim().isEmpty()) {
            return null;
        }
        String[] parts = encoded.split(",");
        List<Integer> list = new ArrayList<>(parts.length);
        for (String part : parts) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                int val = Integer.parseInt(trimmed);
                if (val >= 0) {
                    list.add(val);
                }
            } catch (NumberFormatException ignored) {
            }
        }
        if (list.isEmpty()) {
            return null;
        }
        int[] result = new int[list.size()];
        for (int i = 0; i < list.size(); i++) {
            result[i] = list.get(i);
        }
        return result;
    }
}
