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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import com.hippo.ehviewer.gallery.GalleryProvider2;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

public class SpiderDenCbzMappingTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void findCbzEntry_supportsMappedFallbackAndRejectsMissing() throws IOException {
        File cbzFile = tempFolder.newFile("test.cbz");
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(cbzFile))) {
            writeEntry(zos, "00000001.jpg");
            writeEntry(zos, "00000002.jpg");
            writeEntry(zos, "00000005.jpg");
            writeEntry(zos, "00000010.png");
        }

        String[] exts = GalleryProvider2.SUPPORT_IMAGE_EXTENSIONS;
        try (ZipFile zf = new ZipFile(cbzFile)) {
            // 虚拟索引 0 -> 物理索引 4 -> 00000005.jpg
            ZipEntry mapped0 = SpiderDen.findCbzEntry(zf, 0, 4, exts);
            assertNotNull(mapped0);
            assertEquals("00000005.jpg", mapped0.getName());

            // 虚拟索引 1 -> 物理索引 9 -> 00000010.png
            ZipEntry mapped1 = SpiderDen.findCbzEntry(zf, 1, 9, exts);
            assertNotNull(mapped1);
            assertEquals("00000010.png", mapped1.getName());

            // 目标物理编号不存在时，回退查找虚拟索引 1 对应的 00000002.jpg
            ZipEntry fallback = SpiderDen.findCbzEntry(zf, 1, 99, exts);
            assertNotNull(fallback);
            assertEquals("00000002.jpg", fallback.getName());

            // 虚拟索引和目标索引都不存在时，不能误返回第 1 张图
            ZipEntry missing = SpiderDen.findCbzEntry(zf, 3, 99, exts);
            assertNull(missing);
        }
    }

    private static void writeEntry(ZipOutputStream zos, String name) throws IOException {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(new byte[]{1, 2, 3});
        zos.closeEntry();
    }
}
