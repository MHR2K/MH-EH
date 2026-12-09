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

    public static final class ParseResult {
        @NonNull
        public final int[] pages;
        public final boolean hasInvalidTokens;

        public ParseResult(@NonNull int[] pages, boolean hasInvalidTokens) {
            this.pages = pages;
            this.hasInvalidTokens = hasInvalidTokens;
        }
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
        return parseWithDetails(input, maxPages).pages;
    }

    /**
     * Parses a page expression string and reports whether any invalid or out-of-range tokens were ignored.
     */
    @NonNull
    public static ParseResult parseWithDetails(@Nullable String input, int maxPages) {
        if (input == null || maxPages <= 0) {
            return new ParseResult(new int[0], input != null && !input.trim().isEmpty());
        }

        String cleaned = input.trim();
        if (cleaned.isEmpty()) {
            return new ParseResult(new int[0], false);
        }

        // Normalize spaces around range separators like "1 - 3" -> "1-3"
        cleaned = cleaned.replaceAll("\\s*([\\-~])\\s*", "$1");

        // Split by English/Chinese commas, semicolons, and spaces
        String[] tokens = cleaned.split("[,，;；\\s]+");
        TreeSet<Integer> indexSet = new TreeSet<>();
        boolean hasInvalidTokens = false;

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
                    int rawStart = Math.min(p1, p2);
                    int rawEnd = Math.max(p1, p2);

                    if (rawStart < 1 || rawEnd > maxPages) {
                        hasInvalidTokens = true;
                    }

                    // Clamp to [1, maxPages]
                    int start = Math.max(1, rawStart);
                    int end = Math.min(maxPages, rawEnd);

                    for (int p = start; p <= end; p++) {
                        indexSet.add(p - 1);
                    }
                } catch (NumberFormatException ignored) {
                    hasInvalidTokens = true;
                }
            } else {
                try {
                    int page = Integer.parseInt(token.trim());
                    if (page >= 1 && page <= maxPages) {
                        indexSet.add(page - 1);
                    } else {
                        hasInvalidTokens = true;
                    }
                } catch (NumberFormatException ignored) {
                    hasInvalidTokens = true;
                }
            }
        }

        int[] result = new int[indexSet.size()];
        int i = 0;
        for (int idx : indexSet) {
            result[i++] = idx;
        }
        return new ParseResult(result, hasInvalidTokens);
    }
}
