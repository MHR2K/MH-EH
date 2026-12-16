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

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.hippo.unifile.UniFile;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;

public class GalleryUpdaterCleanupTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void testCleanupOldDirArtifacts_RemovesResidualFilesAndKeepsPages() throws IOException {
        File dirFile = tempFolder.newFolder("1000-old-gallery");
        File page1 = new File(dirFile, "00000001.jpg");
        File nomedia = new File(dirFile, ".nomedia");
        File ehviewer = new File(dirFile, ".ehviewer");
        File thumb = new File(dirFile, ".thumb");
        File comicInfo = new File(dirFile, "ComicInfo.xml");
        File oldCbz = new File(dirFile, "1000.cbz");
        File tmpCbz = new File(dirFile, "1000.cbz.tmp");
        File incTmp = new File(dirFile, "__inc_tmp_00000002.jpg");

        Files.write(page1.toPath(), new byte[]{1});
        Files.write(nomedia.toPath(), new byte[0]);
        Files.write(ehviewer.toPath(), "old".getBytes(StandardCharsets.UTF_8));
        Files.write(thumb.toPath(), new byte[]{2});
        Files.write(comicInfo.toPath(), "<ComicInfo/>".getBytes(StandardCharsets.UTF_8));
        Files.write(oldCbz.toPath(), new byte[]{3});
        Files.write(tmpCbz.toPath(), new byte[]{4});
        Files.write(incTmp.toPath(), new byte[]{5});

        GalleryUpdater updater = new GalleryUpdater(null, null);
        updater.cleanupOldDirArtifacts(UniFile.fromFile(dirFile));

        assertTrue(page1.exists());
        assertTrue(nomedia.exists());
        assertFalse(ehviewer.exists());
        assertFalse(thumb.exists());
        assertFalse(comicInfo.exists());
        assertFalse(oldCbz.exists());
        assertFalse(tmpCbz.exists());
        assertFalse(incTmp.exists());
    }

    @Test
    public void testHandleUpdateBack_DeletesPagesBeyondNewPagesEvenIfOldPagesUnderestimated() throws IOException {
        File dirFile = tempFolder.newFolder("gallery_back");
        for (int i = 1; i <= 5; i++) {
            Files.write(new File(dirFile, String.format("%08d.jpg", i)).toPath(), new byte[]{(byte) i});
        }

        GalleryUpdater updater = new GalleryUpdater(null, null);
        UniFile uniDir = UniFile.fromFile(dirFile);
        Map<Integer, UniFile> pageIndex = updater.buildPageFileIndex(uniDir);

        // Even if oldPages was underestimated as 3, pages 4 and 5 (> newPages=3) must still be removed
        assertTrue(updater.handleUpdateBack(pageIndex, 3, 3));

        assertTrue(new File(dirFile, "00000001.jpg").exists());
        assertTrue(new File(dirFile, "00000002.jpg").exists());
        assertTrue(new File(dirFile, "00000003.jpg").exists());
        assertFalse(new File(dirFile, "00000004.jpg").exists());
        assertFalse(new File(dirFile, "00000005.jpg").exists());
    }

    @Test
    public void testHandleUpdateFront_CleansExcessPagesWhenShrinkingAndStrayPagesWhenExpanding() throws IOException {
        File shrinkDir = tempFolder.newFolder("gallery_front_shrink");
        for (int i = 1; i <= 4; i++) {
            Files.write(new File(shrinkDir, String.format("%08d.jpg", i)).toPath(), new byte[]{(byte) i});
        }
        GalleryUpdater updater = new GalleryUpdater(null, null);
        Map<Integer, UniFile> shrinkIndex = updater.buildPageFileIndex(UniFile.fromFile(shrinkDir));
        assertTrue(updater.handleUpdateFront(shrinkIndex, 4, 2));
        assertTrue(new File(shrinkDir, "00000001.jpg").exists());
        assertTrue(new File(shrinkDir, "00000002.jpg").exists());
        assertFalse(new File(shrinkDir, "00000003.jpg").exists());
        assertFalse(new File(shrinkDir, "00000004.jpg").exists());

        File expandDir = tempFolder.newFolder("gallery_front_expand");
        for (int i = 1; i <= 4; i++) {
            Files.write(new File(expandDir, String.format("%08d.jpg", i)).toPath(), new byte[]{(byte) i});
        }
        Map<Integer, UniFile> expandIndex = updater.buildPageFileIndex(UniFile.fromFile(expandDir));
        // oldPages=2, newPages=3 (added=1): page 1->2, page 2->3; stray pages 3 and 4 (> oldPages=2) cleaned first
        assertTrue(updater.handleUpdateFront(expandIndex, 2, 3));
        assertFalse(new File(expandDir, "00000001.jpg").exists());
        assertTrue(new File(expandDir, "00000002.jpg").exists());
        assertTrue(new File(expandDir, "00000003.jpg").exists());
        assertFalse(new File(expandDir, "00000004.jpg").exists());
    }
}
