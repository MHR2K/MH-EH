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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.hippo.ehviewer.gallery.GalleryProvider2;
import com.hippo.lib.image.Image;
import com.hippo.lib.image.SizedInputStream;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public class CbzRandomAccessTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void openFileAndOpenChannel_supportStoredAndDeflatedEntriesInO1() throws IOException {
        File cbzFile = tempFolder.newFile("mixed.cbz");
        byte[] page0 = "page-zero-stored-data".getBytes(StandardCharsets.UTF_8);
        byte[] page1 = "page-one-deflated-data-repeated-repeated-repeated".getBytes(StandardCharsets.UTF_8);
        byte[] page4 = "page-five-unpadded".getBytes(StandardCharsets.UTF_8);
        byte[] page9 = "page-ten-subdir".getBytes(StandardCharsets.UTF_8);

        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(cbzFile))) {
            writeStored(zos, "00000001.jpg", page0);
            writeDeflated(zos, "00000002.webp", page1);
            writeStored(zos, "5.png", page4);
            writeDeflated(zos, "chapter1/00000010.jpg", page9);
            writeDeflated(zos, "ComicInfo.xml", "<ComicInfo/>".getBytes(StandardCharsets.UTF_8));
        }

        String[] exts = GalleryProvider2.SUPPORT_IMAGE_EXTENSIONS;

        // 1. Test ZipFile backend
        try (CbzRandomAccess ra = CbzRandomAccess.openFile(cbzFile)) {
            verifyEntries(ra, exts, page0, page1, page4, page9);
        }

        // 2. Test FileChannel Central-Directory backend (used for SAF content://)
        FileInputStream fis = new FileInputStream(cbzFile);
        try (CbzRandomAccess ra = CbzRandomAccess.openChannel(fis.getChannel(), fis)) {
            verifyEntries(ra, exts, page0, page1, page4, page9);
        }
    }

    @Test
    public void stripIndexForTile_mapsVerticalOffsetsCleanly() {
        assertEquals(0, Image.stripIndexForTile(0, 508, 13000));
        assertEquals(0, Image.stripIndexForTile(1524, 508, 13000));
        assertEquals(1, Image.stripIndexForTile(2032, 508, 13000));
        assertEquals(6, Image.stripIndexForTile(12192, 508, 13000));
    }

    private static void verifyEntries(
            CbzRandomAccess ra,
            String[] exts,
            byte[] page0,
            byte[] page1,
            byte[] page4,
            byte[] page9
    ) throws IOException {
        CbzRandomAccess.EntryHandle h0 = ra.findEntry(0, 0, exts);
        assertNotNull(h0);
        assertArrayEquals(page0, readAndAssertSize(ra, h0, page0.length));

        CbzRandomAccess.EntryHandle h1 = ra.findEntry(1, 1, exts);
        assertNotNull(h1);
        assertArrayEquals(page1, readAndAssertSize(ra, h1, page1.length));

        // Unpadded "5.png" matches 0-based index 4
        CbzRandomAccess.EntryHandle h4 = ra.findEntry(4, 4, exts);
        assertNotNull(h4);
        assertArrayEquals(page4, readAndAssertSize(ra, h4, page4.length));

        // Mapped page 0 -> targetIndex 9 matches "chapter1/00000010.jpg"
        CbzRandomAccess.EntryHandle h9 = ra.findEntry(0, 9, exts);
        assertNotNull(h9);
        assertArrayEquals(page9, readAndAssertSize(ra, h9, page9.length));

        // Mapped fallback when targetIndex is missing -> falls back to index 1
        CbzRandomAccess.EntryHandle fallback = ra.findEntry(1, 99, exts);
        assertNotNull(fallback);
        assertArrayEquals(page1, readAndAssertSize(ra, fallback, page1.length));

        // Missing entry must return null instead of returning firstImage
        assertNull(ra.findEntry(2, 99, exts));
    }

    private static byte[] readAndAssertSize(CbzRandomAccess ra, CbzRandomAccess.EntryHandle handle, int expectedLen)
            throws IOException {
        try (InputStream is = ra.openInputStream(handle)) {
            assertTrue(is instanceof SizedInputStream);
            assertEquals(expectedLen, ((SizedInputStream) is).getKnownSize());
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int n;
            while ((n = is.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static void writeStored(ZipOutputStream zos, String name, byte[] data) throws IOException {
        CRC32 crc = new CRC32();
        crc.update(data);
        ZipEntry entry = new ZipEntry(name);
        entry.setMethod(ZipEntry.STORED);
        entry.setSize(data.length);
        entry.setCompressedSize(data.length);
        entry.setCrc(crc.getValue());
        zos.putNextEntry(entry);
        zos.write(data);
        zos.closeEntry();
    }

    private static void writeDeflated(ZipOutputStream zos, String name, byte[] data) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        entry.setMethod(ZipEntry.DEFLATED);
        zos.putNextEntry(entry);
        zos.write(data);
        zos.closeEntry();
    }
}
