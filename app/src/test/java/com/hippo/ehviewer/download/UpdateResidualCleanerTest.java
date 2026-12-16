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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.hippo.ehviewer.dao.DownloadInfo;
import com.hippo.lib.yorozuya.collect.LongList;
import com.hippo.unifile.UniFile;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class UpdateResidualCleanerTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private static File writeDummyFile(File dir, String name, int size) throws Exception {
        File file = new File(dir, name);
        try (FileOutputStream fos = new FileOutputStream(file)) {
            fos.write(new byte[size]);
        }
        return file;
    }

    @Test
    public void testScanIncAndCbzTempFilesOnly() throws Exception {
        File root = tempFolder.newFolder("downloads");
        File galleryDir = new File(root, "200-TestGallery");
        assertTrue(galleryDir.mkdirs());
        writeDummyFile(galleryDir, "__inc_tmp_00000001.jpg", 128);
        writeDummyFile(galleryDir, "200.cbz.tmp", 256);
        writeDummyFile(galleryDir, "00000001.jpg", 512);
        writeDummyFile(galleryDir, ".ehviewer", 64);
        writeDummyFile(galleryDir, "ComicInfo.xml", 64);

        List<UpdateResidualCleaner.ResidualFile> out = new ArrayList<>();
        List<int[]> progressSteps = new ArrayList<>();
        UpdateResidualCleaner.scanDownloadDirectory(
                UniFile.fromFile(root), Collections.emptyMap(), null, out,
                (current, total, detail) -> progressSteps.add(new int[]{current, total}));

        assertEquals(2, out.size());
        assertEquals(2, progressSteps.size());
        assertEquals(0, progressSteps.get(0)[0]);
        assertEquals(1, progressSteps.get(0)[1]);
        assertEquals(1, progressSteps.get(1)[0]);
        assertEquals(1, progressSteps.get(1)[1]);
        Set<String> names = new HashSet<>();
        for (UpdateResidualCleaner.ResidualFile rf : out) {
            names.add(rf.fileName);
        }
        assertTrue(names.contains("__inc_tmp_00000001.jpg"));
        assertTrue(names.contains("200.cbz.tmp"));
    }

    @Test
    public void testPureCbzDirectoryNeverTouched() throws Exception {
        File root = tempFolder.newFolder("downloads_cbz");
        File galleryDir = new File(root, "100-PureCbz");
        assertTrue(galleryDir.mkdirs());
        writeDummyFile(galleryDir, "100.cbz", 1024);
        writeDummyFile(galleryDir, ".ehviewer", 64);

        List<UpdateResidualCleaner.ResidualFile> out = new ArrayList<>();
        UpdateResidualCleaner.scanDownloadDirectory(UniFile.fromFile(root), Collections.emptyMap(), null, out);

        assertTrue(out.isEmpty());
    }

    @Test
    public void testMixedDirWithOldGidCbzFlagged() throws Exception {
        File root = tempFolder.newFolder("downloads_old_cbz");
        File galleryDir = new File(root, "200-NewVersion");
        assertTrue(galleryDir.mkdirs());
        writeDummyFile(galleryDir, "100.cbz", 1024);
        writeDummyFile(galleryDir, "00000001.jpg", 512);

        List<UpdateResidualCleaner.ResidualFile> out = new ArrayList<>();
        UpdateResidualCleaner.scanDownloadDirectory(UniFile.fromFile(root), Collections.emptyMap(), null, out);

        assertEquals(1, out.size());
        assertEquals("100.cbz", out.get(0).fileName);
        assertEquals(UpdateResidualCleaner.FileKind.STALE_CBZ, out.get(0).kind);
    }

    @Test
    public void testMixedDirFinishedLooseCoversFullPagesFlagged() throws Exception {
        File root = tempFolder.newFolder("downloads_full_loose");
        File galleryDir = new File(root, "200-FullLoose");
        assertTrue(galleryDir.mkdirs());
        writeDummyFile(galleryDir, "200.cbz", 2048);
        writeDummyFile(galleryDir, "00000001.jpg", 512);
        writeDummyFile(galleryDir, "00000002.jpg", 512);

        DownloadInfo info = new DownloadInfo(200L);
        info.state = DownloadInfo.STATE_FINISH;
        info.pages = 2;
        Map<Long, DownloadInfo> map = new HashMap<>();
        map.put(200L, info);

        List<UpdateResidualCleaner.ResidualFile> out = new ArrayList<>();
        UpdateResidualCleaner.scanDownloadDirectory(UniFile.fromFile(root), map, null, out);

        assertEquals(1, out.size());
        assertEquals("200.cbz", out.get(0).fileName);
        assertEquals(UpdateResidualCleaner.FileKind.STALE_CBZ, out.get(0).kind);
    }

    @Test
    public void testMixedDirPartialOrImportedArchiveProtected() throws Exception {
        File root = tempFolder.newFolder("downloads_protected");
        File partialDir = new File(root, "200-Partial");
        assertTrue(partialDir.mkdirs());
        writeDummyFile(partialDir, "200.cbz", 2048);
        writeDummyFile(partialDir, "00000001.jpg", 512);

        File importedDir = new File(root, "300-Imported");
        assertTrue(importedDir.mkdirs());
        writeDummyFile(importedDir, "300.cbz", 2048);
        writeDummyFile(importedDir, "00000001.jpg", 512);

        DownloadInfo partialInfo = new DownloadInfo(200L);
        partialInfo.state = DownloadInfo.STATE_DOWNLOAD;
        partialInfo.pages = 10;

        DownloadInfo importedInfo = new DownloadInfo(300L);
        importedInfo.state = DownloadInfo.STATE_FINISH;
        importedInfo.pages = 1;
        importedInfo.archiveUri = "content://com.android.externalstorage.documents/tree/primary/document/300.cbz";

        Map<Long, DownloadInfo> map = new HashMap<>();
        map.put(200L, partialInfo);
        map.put(300L, importedInfo);

        List<UpdateResidualCleaner.ResidualFile> out = new ArrayList<>();
        UpdateResidualCleaner.scanDownloadDirectory(UniFile.fromFile(root), map, null, out);

        assertTrue(out.isEmpty());
    }

    @Test
    public void testNonGidDirMultipleCbzAndZeroByteImagesProtected() throws Exception {
        File root = tempFolder.newFolder("downloads_edge_protected");
        File customDir = new File(root, "CustomAlbum");
        assertTrue(customDir.mkdirs());
        writeDummyFile(customDir, "vol1.cbz", 1024);
        writeDummyFile(customDir, "vol2.cbz", 1024);
        writeDummyFile(customDir, "00000001.jpg", 512);

        File zeroByteDir = new File(root, "400-ZeroByte");
        assertTrue(zeroByteDir.mkdirs());
        writeDummyFile(zeroByteDir, "400.cbz", 2048);
        writeDummyFile(zeroByteDir, "00000001.jpg", 0);

        DownloadInfo zeroInfo = new DownloadInfo(400L);
        zeroInfo.state = DownloadInfo.STATE_FINISH;
        zeroInfo.pages = 1;
        Map<Long, DownloadInfo> map = new HashMap<>();
        map.put(400L, zeroInfo);

        List<UpdateResidualCleaner.ResidualFile> out = new ArrayList<>();
        UpdateResidualCleaner.scanDownloadDirectory(UniFile.fromFile(root), map, null, out);

        assertTrue(out.isEmpty());
    }

    @Test
    public void testFilterOrphanLongList() {
        LongList candidates = new LongList();
        candidates.add(100L);
        candidates.add(200L);
        candidates.add(300L);

        Set<Long> protectedGids = new HashSet<>();
        protectedGids.add(200L);

        LongList orphans = new LongList();
        UpdateResidualCleaner.filterOrphanLongList(candidates, protectedGids, orphans);

        assertEquals(2, orphans.size());
        assertEquals(100L, orphans.get(0));
        assertEquals(300L, orphans.get(1));
    }

    @Test
    public void testFormatReportIncludesFilesAndMetadata() throws Exception {
        File root = tempFolder.newFolder("downloads_report");
        File f = writeDummyFile(root, "100.cbz", 1024);

        UpdateResidualCleaner.ScanResult result = new UpdateResidualCleaner.ScanResult();
        result.residualFiles.add(new UpdateResidualCleaner.ResidualFile(
                UniFile.fromFile(f), "200-New", "100.cbz", 1024L, UpdateResidualCleaner.FileKind.STALE_CBZ));
        result.orphanSpiderInfoGids.add(111L);
        result.orphanNewVersionGids.add(222L);
        result.orphanFavCountGids.add(333L);

        String report = UpdateResidualCleaner.formatReport(result, 1_700_000_000_000L);
        assertTrue(report.contains("[STALE_CBZ] 200-New/100.cbz (1024 bytes)"));
        assertTrue(report.contains("111"));
        assertTrue(report.contains("222"));
        assertTrue(report.contains("333"));
    }
}
