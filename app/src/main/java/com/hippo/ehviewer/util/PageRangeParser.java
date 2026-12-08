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

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.TreeSet;

public final class PageRangeParser {

    private PageRangeParser() {
    }

    /**
     * Parses a page expression string into an array of 0-based page indices.
     * Supports formats like:
     * - "5" (single page)
     * - "1-10" or "1~10" (range)
     * - "1-10, 15, 20-30" or "1-10，15；20-30" (mixed with commas/semicolons/spaces)
     *
     * @param input    the input expression from user (1-based)
     * @param maxPages total pages in gallery (1-based), pages &gt; maxPages or &lt; 1 are discarded
     * @return sorted unique 0-based page indices, or empty array if none valid
     */
    @NonNull
    public static int[] parse(@Nullable String input, int maxPages) {
        if (input == null || maxPages <= 0) {
            return new int[0];
        }

        String cleaned = input.trim();
        if (cleaned.isEmpty()) {
            return new int[0];
        }

        // Normalize spaces around range separators like "1 - 3" -> "1-3"
        cleaned = cleaned.replaceAll("\\s*([\\-~])\\s*", "$1");

        // Split by English/Chinese commas, semicolons, and spaces
        String[] tokens = cleaned.split("[,，;；\\s]+");
        TreeSet<Integer> indexSet = new TreeSet<>();

        for (String token : tokens) {
            if (token.isEmpty()) {
                continue;
            }

            // Check if it's a range like "1-10" or "1~10"
            int dashIndex = token.indexOf('-');
            if (dashIndex < 0) {
                dashIndex = token.indexOf('~');
            }

            if (dashIndex > 0 && dashIndex < token.length() - 1) {
                String startStr = token.substring(0, dashIndex).trim();
                String endStr = token.substring(dashIndex + 1).trim();
                try {
                    int p1 = Integer.parseInt(startStr);
                    int p2 = Integer.parseInt(endStr);
                    int start = Math.min(p1, p2);
                    int end = Math.max(p1, p2);

                    // Clamp to [1, maxPages]
                    start = Math.max(1, start);
                    end = Math.min(maxPages, end);

                    for (int p = start; p <= end; p++) {
                        indexSet.add(p - 1);
                    }
                } catch (NumberFormatException ignored) {
                    // Ignore malformed token
                }
            } else {
                try {
                    int page = Integer.parseInt(token.trim());
                    if (page >= 1 && page <= maxPages) {
                        indexSet.add(page - 1);
                    }
                } catch (NumberFormatException ignored) {
                    // Ignore malformed token
                }
            }
        }

        int[] result = new int[indexSet.size()];
        int i = 0;
        for (int idx : indexSet) {
            result[i++] = idx;
        }
        return result;
    }
}
