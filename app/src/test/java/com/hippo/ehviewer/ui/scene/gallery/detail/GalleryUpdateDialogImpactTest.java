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

package com.hippo.ehviewer.ui.scene.gallery.detail;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.hippo.ehviewer.client.data.NewVersion;
import com.hippo.ehviewer.ui.scene.gallery.detail.GalleryUpdateDialog.UpdateImpactSummary;
import com.hippo.ehviewer.ui.scene.gallery.detail.GalleryUpdateDialog.UpdateRequest;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

public class GalleryUpdateDialogImpactTest {

    private static UpdateRequest createRequest(int mode) {
        NewVersion nv = new NewVersion();
        nv.versionName = "v2";
        nv.versionUrl = "https://e-hentai.org/g/200/token/";
        return new UpdateRequest(mode, nv);
    }

    @Test
    public void testComputeImpact_UpdateBack() {
        UpdateRequest req = createRequest(GalleryUpdateDialog.MODE_UPDATE_BACK);

        UpdateImpactSummary expand = GalleryUpdateDialog.computeUpdateImpact(req, 20, 25);
        assertEquals(20, expand.reuseCount);
        assertEquals(5, expand.downloadCount);
        assertEquals(0, expand.deleteCount);
        assertFalse(expand.isDestructive);

        UpdateImpactSummary shrink = GalleryUpdateDialog.computeUpdateImpact(req, 20, 17);
        assertEquals(17, shrink.reuseCount);
        assertEquals(0, shrink.downloadCount);
        assertEquals(3, shrink.deleteCount);
        assertFalse(shrink.isDestructive);

        UpdateImpactSummary loading = GalleryUpdateDialog.computeUpdateImpact(req, 20, 0);
        assertEquals(-1, loading.reuseCount);
        assertEquals(-1, loading.downloadCount);
        assertEquals(-1, loading.deleteCount);
    }

    @Test
    public void testComputeImpact_UpdateFront() {
        UpdateRequest req = createRequest(GalleryUpdateDialog.MODE_UPDATE_FRONT);

        UpdateImpactSummary expand = GalleryUpdateDialog.computeUpdateImpact(req, 20, 24);
        assertEquals(20, expand.reuseCount);
        assertEquals(4, expand.downloadCount);
        assertEquals(0, expand.deleteCount);
        assertFalse(expand.isDestructive);

        UpdateImpactSummary shrink = GalleryUpdateDialog.computeUpdateImpact(req, 20, 18);
        assertEquals(18, shrink.reuseCount);
        assertEquals(0, shrink.downloadCount);
        assertEquals(2, shrink.deleteCount);
    }

    @Test
    public void testComputeImpact_CustomAndSmartAndFullReplace() {
        UpdateRequest custom = createRequest(GalleryUpdateDialog.MODE_CUSTOM);
        custom.customOldStart = 3;
        custom.customOldEnd = 12;
        custom.customNewStart = 5;
        custom.customNewEnd = 14;
        UpdateImpactSummary customImpact = GalleryUpdateDialog.computeUpdateImpact(custom, 20, 22);
        assertEquals(10, customImpact.reuseCount);
        assertEquals(12, customImpact.downloadCount);
        assertEquals(10, customImpact.deleteCount);
        assertFalse(customImpact.isDestructive);

        UpdateRequest smart = createRequest(GalleryUpdateDialog.MODE_SMART_INCREMENTAL);
        Map<Integer, Integer> mapping = new HashMap<>();
        mapping.put(1, 2);
        mapping.put(2, 3);
        smart.smartPageMapping = mapping;
        smart.smartNewTotalPages = 10;
        UpdateImpactSummary smartImpact = GalleryUpdateDialog.computeUpdateImpact(smart, 8, 10);
        assertEquals(2, smartImpact.reuseCount);
        assertEquals(8, smartImpact.downloadCount);
        assertEquals(6, smartImpact.deleteCount);

        UpdateRequest full = createRequest(GalleryUpdateDialog.MODE_FULL_REPLACE);
        UpdateImpactSummary fullImpact = GalleryUpdateDialog.computeUpdateImpact(full, 20, 25);
        assertEquals(0, fullImpact.reuseCount);
        assertEquals(25, fullImpact.downloadCount);
        assertEquals(20, fullImpact.deleteCount);
        assertTrue(fullImpact.isDestructive);
    }
}
