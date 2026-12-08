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

import static org.junit.Assert.*;

import com.hippo.ehviewer.spider.SpiderDen;
import com.hippo.unifile.UniFile;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;

public class PageMappingHelperTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void testEncodeAndDecodePages() {
        int[] pages = new int[]{0, 4, 9, 14};
        String encoded = PageMappingHelper.encodePages(pages);
        assertEquals("0,4,9,14", encoded);

        int[] decoded = PageMappingHelper.decodePages(encoded);
        assertNotNull(decoded);
        assertArrayEquals(pages, decoded);
    }

    @Test
    public void testEncodeAndDecodeEmptyOrInvalid() {
        assertNull(PageMappingHelper.encodePages(null));
        assertNull(PageMappingHelper.encodePages(new int[0]));

        assertNull(PageMappingHelper.decodePages(null));
        assertNull(PageMappingHelper.decodePages(""));
        assertNull(PageMappingHelper.decodePages("   "));
        assertNull(PageMappingHelper.decodePages("abc,-1"));

        // 过滤无效项但保留有效页码
        int[] partial = PageMappingHelper.decodePages(" 2 , bad , -5 , 7 ");
        assertNotNull(partial);
        assertArrayEquals(new int[]{2, 7}, partial);
    }

    @Test
    public void testFindImageFileWithTarget() throws IOException {
        File dir = tempFolder.newFolder("virtual_index_db_test");
        assertTrue(new File(dir, "00000005.jpg").createNewFile());
        assertTrue(new File(dir, "00000010.jpg").createNewFile());
        assertTrue(new File(dir, "00000002.jpg").createNewFile());

        UniFile uniDir = UniFile.fromFile(dir);

        // 虚拟索引 0 -> 映射原物理索引 4 -> 00000005.jpg
        UniFile mapped0 = SpiderDen.findImageFileWithTarget(uniDir, 0, 4);
        assertNotNull(mapped0);
        assertEquals("00000005.jpg", mapped0.getName());

        // 虚拟索引 1 -> 映射原物理索引 9 -> 00000010.jpg
        UniFile mapped1 = SpiderDen.findImageFileWithTarget(uniDir, 1, 9);
        assertNotNull(mapped1);
        assertEquals("00000010.jpg", mapped1.getName());

        // 下载模式未开启映射时（targetIndex == index），严格查找物理文件 00000002.jpg
        UniFile physical1 = SpiderDen.findImageFileWithTarget(uniDir, 1, 1);
        assertNotNull(physical1);
        assertEquals("00000002.jpg", physical1.getName());

        // 兼容旧画廊回退：目标物理编号不存在时回退查找虚拟索引对应文件 00000002.jpg
        UniFile fallback = SpiderDen.findImageFileWithTarget(uniDir, 1, 99);
        assertNotNull(fallback);
        assertEquals("00000002.jpg", fallback.getName());
    }
}
