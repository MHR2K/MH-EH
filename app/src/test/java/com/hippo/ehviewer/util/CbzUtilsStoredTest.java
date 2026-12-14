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

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.hippo.ehviewer.client.data.GalleryInfo;
import com.hippo.ehviewer.gallery.GalleryProvider2;
import com.hippo.ehviewer.spider.CbzRandomAccess;
import com.hippo.unifile.UniFile;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public class CbzUtilsStoredTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void createCbzWithComicInfo_writesStoredImagesAndReadableViaRandomAccess() throws IOException {
        File dir = tempFolder.newFolder("gallery");
        byte[] img1 = new byte[4096];
        byte[] img2 = new byte[8192];
        for (int i = 0; i < img1.length; i++) img1[i] = (byte) (i * 31);
        for (int i = 0; i < img2.length; i++) img2[i] = (byte) (i * 17);

        try (FileOutputStream fos = new FileOutputStream(new File(dir, "00000001.jpg"))) {
            fos.write(img1);
        }
        try (FileOutputStream fos = new FileOutputStream(new File(dir, "00000002.webp"))) {
            fos.write(img2);
        }

        GalleryInfo gi = new GalleryInfo();
        gi.gid = 123456L;
        gi.token = "abcdef";
        gi.title = "Test Long Strip Webtoon";

        boolean ok = CbzUtils.createCbzWithComicInfo(UniFile.fromFile(dir), gi, 2, new String[]{"korean"}, false);
        assertTrue(ok);

        File cbz = new File(dir, "123456.cbz");
        assertTrue(cbz.exists());

        try (ZipFile zf = new ZipFile(cbz)) {
            ZipEntry e1 = zf.getEntry("00000001.jpg");
            ZipEntry e2 = zf.getEntry("00000002.webp");
            ZipEntry info = zf.getEntry("ComicInfo.xml");
            assertNotNull(e1);
            assertNotNull(e2);
            assertNotNull(info);
            assertEquals(ZipEntry.STORED, e1.getMethod());
            assertEquals(ZipEntry.STORED, e2.getMethod());
            assertEquals(img1.length, e1.getSize());
            assertEquals(img2.length, e2.getSize());
        }

        try (ZipFile zf = new ZipFile(cbz)) {
            assertArrayEquals(img1, readAll(zf.getInputStream(zf.getEntry("00000001.jpg"))));
            assertArrayEquals(img2, readAll(zf.getInputStream(zf.getEntry("00000002.webp"))));
        }
    }

    private static byte[] readAll(InputStream is) throws IOException {
        try (InputStream in = is) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }
}
