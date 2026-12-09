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

import com.hippo.ehviewer.client.data.NewVersion;
import com.hippo.ehviewer.ui.scene.gallery.detail.GalleryUpdateDialog;
import com.hippo.ehviewer.ui.scene.gallery.detail.GalleryUpdateDialog.UpdateRequest;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

public class GalleryUpdaterProgressSyncTest {

    private static UpdateRequest createRequest(int mode) {
        NewVersion nv = new NewVersion();
        nv.versionName = "v2";
        nv.versionUrl = "https://e-hentai.org/g/200/token/";
        return new UpdateRequest(mode, nv);
    }

    @Test
    public void testMapStartPage_UnreadAlwaysStaysZero() {
        UpdateRequest front = createRequest(GalleryUpdateDialog.MODE_UPDATE_FRONT);
        assertEquals(0, GalleryUpdater.mapStartPage(0, 10, 15, front));

        UpdateRequest custom = createRequest(GalleryUpdateDialog.MODE_CUSTOM);
        custom.customOldStart = 1;
        custom.customOldEnd = 10;
        custom.customNewStart = 4;
        custom.customNewEnd = 13;
        assertEquals(0, GalleryUpdater.mapStartPage(0, 10, 15, custom));

        UpdateRequest smart = createRequest(GalleryUpdateDialog.MODE_SMART_INCREMENTAL);
        Map<Integer, Integer> mapping = new HashMap<>();
        mapping.put(1, 5);
        smart.smartPageMapping = mapping;
        assertEquals(0, GalleryUpdater.mapStartPage(0, 10, 15, smart));
    }

    @Test
    public void testMapStartPage_UpdateBackAndFullReplace() {
        UpdateRequest back = createRequest(GalleryUpdateDialog.MODE_UPDATE_BACK);
        // 旧版 20 页已读完 (startPage=19)，新版扩充到 25 页 -> 停在第 20 页 (index=19)
        assertEquals(19, GalleryUpdater.mapStartPage(19, 20, 25, back));
        // 新版缩减到 15 页 -> 夹逼到末页 (index=14)
        assertEquals(14, GalleryUpdater.mapStartPage(19, 20, 15, back));

        UpdateRequest full = createRequest(GalleryUpdateDialog.MODE_FULL_REPLACE);
        assertEquals(8, GalleryUpdater.mapStartPage(8, 20, 25, full));
        assertEquals(11, GalleryUpdater.mapStartPage(18, 20, 12, full));
    }

    @Test
    public void testMapStartPage_UpdateFront() {
        UpdateRequest front = createRequest(GalleryUpdateDialog.MODE_UPDATE_FRONT);
        // 新版前面增加 5 页：旧版第 10 页 (index=9) -> 新版第 15 页 (index=14)
        assertEquals(14, GalleryUpdater.mapStartPage(9, 20, 25, front));
        // 新版页数未增加时不发生负偏移
        assertEquals(9, GalleryUpdater.mapStartPage(9, 20, 18, front));
    }

    @Test
    public void testMapStartPage_Custom() {
        UpdateRequest custom = createRequest(GalleryUpdateDialog.MODE_CUSTOM);
        custom.customOldStart = 3;
        custom.customOldEnd = 12;
        custom.customNewStart = 6;
        custom.customNewEnd = 15;

        // 区间内命中：旧第 5 页 (index=4) -> 新第 8 页 (index=7)
        assertEquals(7, GalleryUpdater.mapStartPage(4, 20, 22, custom));
        // 落在旧区间之前：旧第 2 页 (index=1) -> 落到新区间起点第 6 页 (index=5)
        assertEquals(5, GalleryUpdater.mapStartPage(1, 20, 22, custom));
        // 落在旧区间之后：旧第 18 页 (index=17) -> 落到新区间末尾后一页第 16 页 (index=15)
        assertEquals(15, GalleryUpdater.mapStartPage(17, 20, 22, custom));
        // 若新版总页数就是 15 页，越界夹逼到末页 (index=14)
        assertEquals(14, GalleryUpdater.mapStartPage(17, 20, 15, custom));
    }

    @Test
    public void testMapStartPage_SmartIncremental() {
        UpdateRequest smart = createRequest(GalleryUpdateDialog.MODE_SMART_INCREMENTAL);
        Map<Integer, Integer> mapping = new HashMap<>();
        mapping.put(3, 1);
        mapping.put(4, 2);
        // 旧第 5 页未保留（微改/删除）
        mapping.put(6, 4);
        mapping.put(7, 5);
        smart.smartPageMapping = mapping;

        // 直接命中映射：旧第 4 页 (index=3) -> 新第 2 页 (index=1)
        assertEquals(1, GalleryUpdater.mapStartPage(3, 10, 8, smart));

        // 未命中映射（旧第 5 页, index=4）：等距优先取前序映射页 4->2，推算新版第 3 页 (index=2)
        assertEquals(2, GalleryUpdater.mapStartPage(4, 10, 8, smart));

        // 落在保留区间前的旧第 2 页 (index=1)：最近页 3->1，推算 1+(2-3)=0 -> 夹逼到 index=0
        assertEquals(0, GalleryUpdater.mapStartPage(1, 10, 8, smart));

        // 落在保留区间后的旧第 10 页 (index=9)：最近页 7->5，推算 5+(10-7)=8 -> index=7
        assertEquals(7, GalleryUpdater.mapStartPage(9, 10, 8, smart));
    }
}
