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

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PageRangeParserTest {

    @Test
    public void testEmptyAndInvalid() {
        assertArrayEquals(new int[0], PageRangeParser.parse(null, 100));
        assertArrayEquals(new int[0], PageRangeParser.parse("", 100));
        assertArrayEquals(new int[0], PageRangeParser.parse("   ", 100));
        assertArrayEquals(new int[0], PageRangeParser.parse("abc", 100));
        assertArrayEquals(new int[0], PageRangeParser.parse("1-5", 0));
        assertArrayEquals(new int[0], PageRangeParser.parse("1-5", -1));
    }

    @Test
    public void testSinglePage() {
        assertArrayEquals(new int[]{4}, PageRangeParser.parse("5", 100));
        assertArrayEquals(new int[]{0}, PageRangeParser.parse("1", 100));
        assertArrayEquals(new int[]{99}, PageRangeParser.parse("100", 100));
        assertArrayEquals(new int[0], PageRangeParser.parse("101", 100));
        assertArrayEquals(new int[0], PageRangeParser.parse("0", 100));
    }

    @Test
    public void testRange() {
        assertArrayEquals(new int[]{0, 1, 2, 3, 4}, PageRangeParser.parse("1-5", 100));
        assertArrayEquals(new int[]{0, 1, 2, 3, 4}, PageRangeParser.parse("1~5", 100));
        // Reverse order range
        assertArrayEquals(new int[]{0, 1, 2, 3, 4}, PageRangeParser.parse("5-1", 100));
        // Clamp to maxPages
        assertArrayEquals(new int[]{98, 99}, PageRangeParser.parse("99-150", 100));
        // Clamp to min 1
        assertArrayEquals(new int[]{0, 1, 2}, PageRangeParser.parse("0-3", 100));
    }

    @Test
    public void testMixedExpression() {
        // "1-3, 5, 8-10"
        assertArrayEquals(new int[]{0, 1, 2, 4, 7, 8, 9}, PageRangeParser.parse("1-3, 5, 8-10", 100));
        // Chinese commas and semicolons
        assertArrayEquals(new int[]{0, 1, 2, 4, 7, 8, 9}, PageRangeParser.parse("1-3，5；8-10", 100));
        // Overlapping ranges and deduplication
        assertArrayEquals(new int[]{0, 1, 2, 3, 4}, PageRangeParser.parse("1-4, 3-5, 2", 100));
        // Spacing tolerance
        assertArrayEquals(new int[]{0, 1, 2, 4}, PageRangeParser.parse("  1 - 3 ,   5  ", 100));
    }

    @Test
    public void testParseWithDetails() {
        PageRangeParser.ParseResult clean = PageRangeParser.parseWithDetails("1-3, 5", 10);
        assertArrayEquals(new int[]{0, 1, 2, 4}, clean.pages);
        assertFalse(clean.hasInvalidTokens);

        PageRangeParser.ParseResult withBadToken = PageRangeParser.parseWithDetails("1-3, abc, 5", 10);
        assertArrayEquals(new int[]{0, 1, 2, 4}, withBadToken.pages);
        assertTrue(withBadToken.hasInvalidTokens);

        PageRangeParser.ParseResult withOutOfRange = PageRangeParser.parseWithDetails("2, 8-15", 10);
        assertArrayEquals(new int[]{1, 7, 8, 9}, withOutOfRange.pages);
        assertTrue(withOutOfRange.hasInvalidTokens);

        PageRangeParser.ParseResult onlyInvalid = PageRangeParser.parseWithDetails("abc, 99", 10);
        assertArrayEquals(new int[0], onlyInvalid.pages);
        assertTrue(onlyInvalid.hasInvalidTokens);
    }
}

