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

package com.hippo.ehviewer.download;

import com.hippo.ehviewer.client.EhCacheKeyFactory;
import com.hippo.ehviewer.client.EhUrl;
import com.hippo.unifile.UniFile;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class DownloadGalleryMetaHelperTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void testBuildCandidateThumbUrls_exhentaiIncludesFixedEhgtUrl() {
        String url = "https://exhentai.org/t/31/7a/317a1a254cd9c3269e71b2aa2671fe8d28c91097-260198-640-480-png_250.jpg";
        String fixed = "https://ehgt.org/31/7a/317a1a254cd9c3269e71b2aa2671fe8d28c91097-260198-640-480-png_250.jpg";
        List<String> candidates = DownloadGalleryMetaHelper.buildCandidateThumbUrls(url, fixed);

        assertEquals(2, candidates.size());
        assertEquals(url, candidates.get(0));
        assertEquals(fixed, candidates.get(1));
    }

    @Test
    public void testBuildCandidateThumbUrls_ehgtNoDuplicate() {
        String url = "https://ehgt.org/31/7a/317a1a254cd9c3269e71b2aa2671fe8d28c91097-260198-640-480-png_250.jpg";
        List<String> candidates = DownloadGalleryMetaHelper.buildCandidateThumbUrls(url, url);

        assertEquals(1, candidates.size());
        assertEquals(url, candidates.get(0));
    }

    @Test
    public void testBuildCandidateThumbUrls_invalidUrlsEmpty() {
        assertTrue(DownloadGalleryMetaHelper.buildCandidateThumbUrls(null).isEmpty());
        assertTrue(DownloadGalleryMetaHelper.buildCandidateThumbUrls("").isEmpty());
        assertTrue(DownloadGalleryMetaHelper.buildCandidateThumbUrls("local").isEmpty());
        assertTrue(DownloadGalleryMetaHelper.buildCandidateThumbUrls(".thumb").isEmpty());
    }

    @Test
    public void testRefererForThumb() {
        assertEquals(EhUrl.HOST_EX, DownloadGalleryMetaHelper.refererForThumb("https://exhentai.org/t/aa/bb/aabb.jpg"));
        assertEquals(EhUrl.HOST_EX, DownloadGalleryMetaHelper.refererForThumb("https://s.exhentai.org/t/aa/bb/aabb.jpg"));
        assertEquals(EhUrl.HOST_E, DownloadGalleryMetaHelper.refererForThumb("https://e-hentai.org/t/aa/bb/aabb.jpg"));
    }

    @Test
    public void testIsValidImageBytes_signaturesAndInvalidPayloads() {
        byte[] jpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 16, 'J', 'F', 'I', 'F', 0, 1};
        byte[] png = new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13};
        byte[] gif = "GIF89a\u0001\u0000\u0001\u0000\u0000\u0000".getBytes(StandardCharsets.US_ASCII);
        byte[] webp = "RIFF\u0010\u0000\u0000\u0000WEBP".getBytes(StandardCharsets.US_ASCII);
        byte[] html = "<!DOCTYPE html><html>404</html>".getBytes(StandardCharsets.UTF_8);

        assertTrue(DownloadGalleryMetaHelper.isValidImageBytes(jpeg));
        assertTrue(DownloadGalleryMetaHelper.isValidImageBytes(png));
        assertTrue(DownloadGalleryMetaHelper.isValidImageBytes(gif));
        assertTrue(DownloadGalleryMetaHelper.isValidImageBytes(webp));

        assertFalse(DownloadGalleryMetaHelper.isValidImageBytes(null));
        assertFalse(DownloadGalleryMetaHelper.isValidImageBytes(new byte[0]));
        assertFalse(DownloadGalleryMetaHelper.isValidImageBytes(new byte[]{1, 2, 3}));
        assertFalse(DownloadGalleryMetaHelper.isValidImageBytes(html));
    }

    @Test
    public void testIsValidThumbFile() throws Exception {
        File valid = tempFolder.newFile("valid.thumb");
        try (FileOutputStream fos = new FileOutputStream(valid)) {
            fos.write(new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13});
        }
        assertTrue(DownloadGalleryMetaHelper.isValidThumbFile(UniFile.fromFile(valid)));

        File empty = tempFolder.newFile("empty.thumb");
        assertFalse(DownloadGalleryMetaHelper.isValidThumbFile(UniFile.fromFile(empty)));

        File html = tempFolder.newFile("html.thumb");
        try (FileOutputStream fos = new FileOutputStream(html)) {
            fos.write("<html><body>Error 503</body></html>".getBytes(StandardCharsets.UTF_8));
        }
        assertFalse(DownloadGalleryMetaHelper.isValidThumbFile(UniFile.fromFile(html)));
        assertFalse(DownloadGalleryMetaHelper.isValidThumbFile(null));
    }

    @Test
    public void testGetThumbWriteLock() {
        Object lock1a = DownloadGalleryMetaHelper.getThumbWriteLock(1001L);
        Object lock1b = DownloadGalleryMetaHelper.getThumbWriteLock(1001L);
        Object lock2 = DownloadGalleryMetaHelper.getThumbWriteLock(1002L);

        assertSame(lock1a, lock1b);
        assertNotSame(lock1a, lock2);
    }

    @Test
    public void testWriteThumbFile_replacesCorruptedLargerFileCleanly() throws Exception {
        File dirFile = tempFolder.newFolder("gallery");
        File corrupt = new File(dirFile, ".thumb");
        byte[] largeGarbage = "<html><body>503 Service Temporarily Unavailable - Long Error Page Payload</body></html>"
                .getBytes(StandardCharsets.UTF_8);
        try (FileOutputStream fos = new FileOutputStream(corrupt)) {
            fos.write(largeGarbage);
        }

        UniFile dir = UniFile.fromFile(dirFile);
        UniFile existing = DownloadGalleryMetaHelper.findThumbFile(dir);
        assertFalse(DownloadGalleryMetaHelper.isValidThumbFile(existing));

        byte[] validPng = new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13};
        assertTrue(DownloadGalleryMetaHelper.writeThumbFile(dir, existing, validPng, 12345L));

        UniFile updated = DownloadGalleryMetaHelper.findThumbFile(dir);
        assertTrue(DownloadGalleryMetaHelper.isValidThumbFile(updated));
        assertEquals(validPng.length, updated.length());
    }

    @Test
    public void testThumbCacheKeyIsolation() {
        String coverKey = EhCacheKeyFactory.getThumbKey(123456L);
        String legacyKey = EhCacheKeyFactory.getLegacyThumbKey(123456L);
        String largePreviewKey = EhCacheKeyFactory.getLargePreviewKey(123456L, 0);
        String normalPreviewKey = EhCacheKeyFactory.getNormalPreviewKey(123456L, 0);

        assertTrue(EhCacheKeyFactory.isThumbKey(coverKey));
        assertFalse(EhCacheKeyFactory.isThumbKey(legacyKey));
        assertFalse(EhCacheKeyFactory.isThumbKey(largePreviewKey));
        assertFalse(EhCacheKeyFactory.isThumbKey(normalPreviewKey));
        assertFalse(EhCacheKeyFactory.isThumbKey(null));
        assertEquals(legacyKey, largePreviewKey);
    }
}
