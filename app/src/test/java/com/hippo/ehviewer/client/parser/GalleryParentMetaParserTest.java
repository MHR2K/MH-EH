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

package com.hippo.ehviewer.client.parser;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.hippo.ehviewer.client.EhEngine;
import com.hippo.lib.yorozuya.IOUtils;

import org.junit.Test;

import java.io.InputStream;

public class GalleryParentMetaParserTest {

    @Test
    public void testParseWithParentLink() {
        String html = "<div id=\"gd2\">"
                + "<h1 id=\"gn\">[Author] Work &amp; Part 2\n  (Eng)</h1>"
                + "<h1 id=\"gj\">[作者] 作品 &quot;2&quot;</h1>"
                + "</div>"
                + "<div id=\"gdd\"><table>"
                + "<tr><td class=\"gdt1\">Posted:</td><td class=\"gdt2\">2025-02-01 12:34</td></tr>"
                + "<tr><td class=\"gdt1\">Parent:</td><td class=\"gdt2\"><a href=\"https://exhentai.org/g/12345/abcdef1234/\">12345</a></td></tr>"
                + "<tr><td class=\"gdt1\">Length:</td><td class=\"gdt2\">1,234 pages</td></tr>"
                + "</table></div>";

        EhEngine.GalleryParentMeta meta = EhEngine.parseGalleryParentMetaFromHtml(html);
        assertNotNull(meta);
        assertFalse(meta.unavailable);
        assertEquals("https://exhentai.org/g/12345/abcdef1234/", meta.parentUrl);
        assertEquals("[Author] Work & Part 2 (Eng)", meta.title);
        assertEquals("[作者] 作品 \"2\"", meta.titleJpn);
        assertEquals("2025-02-01 12:34", meta.posted);
        assertEquals(1234, meta.pages);
    }

    @Test
    public void testParseWithParentNone() {
        String html = "<div id=\"gd2\"><h1 id=\"gn\">Only Title</h1><h1 id=\"gj\"></h1></div>"
                + "<div id=\"gdd\"><table>"
                + "<tr><td class=\"gdt1\">Posted:</td><td class=\"gdt2\">2024-05-06 07:08</td></tr>"
                + "<tr><td class=\"gdt1\">Parent:</td><td class=\"gdt2\">None</td></tr>"
                + "<tr><td class=\"gdt1\">Length:</td><td class=\"gdt2\">1 page</td></tr>"
                + "</table></div>";

        EhEngine.GalleryParentMeta meta = EhEngine.parseGalleryParentMetaFromHtml(html);
        assertNotNull(meta);
        assertFalse(meta.unavailable);
        assertEquals("", meta.parentUrl);
        assertEquals("Only Title", meta.title);
        assertNull(meta.titleJpn);
        assertEquals("2024-05-06 07:08", meta.posted);
        assertEquals(1, meta.pages);
    }

    @Test
    public void testParseUnavailableAndInvalid() {
        EhEngine.GalleryParentMeta removed = EhEngine.parseGalleryParentMetaFromHtml(
                "<html><body><p>This gallery has been removed or is unavailable.</p></body></html>");
        assertNotNull(removed);
        assertTrue(removed.unavailable);
        assertEquals("", removed.parentUrl);

        EhEngine.GalleryParentMeta pining = EhEngine.parseGalleryParentMetaFromHtml(
                "<html><body><p>This gallery is pining for the fjords.</p></body></html>");
        assertNotNull(pining);
        assertTrue(pining.unavailable);

        assertNull(EhEngine.parseGalleryParentMetaFromHtml(null));
        assertNull(EhEngine.parseGalleryParentMetaFromHtml(""));
        assertNull(EhEngine.parseGalleryParentMetaFromHtml("<div class=\"d\"><p>Key mismatch or error</p></div>"));
        assertNull(EhEngine.parseGalleryParentMetaFromHtml("<html><body><div>Not a gallery page</div></body></html>"));
    }

    @Test
    public void testParseFromRealResources() throws Exception {
        try (InputStream is = getClass().getResourceAsStream("/com/hippo/ehviewer/client/parser/GalleryDetail.html")) {
            assertNotNull(is);
            String html = IOUtils.readString(is, "UTF-8");
            EhEngine.GalleryParentMeta meta = EhEngine.parseGalleryParentMetaFromHtml(html);
            assertNotNull(meta);
            assertEquals("https://exhentai.org/g/3084561/231f9a7b85/", meta.parentUrl);
            assertEquals("[DMM.com] Flower Knight Girl (event CG) 2022.11～", meta.title);
            assertEquals("[DMM.com] FLOWER KNIGHT GIRL ～X指定～ 2022.11～", meta.titleJpn);
            assertEquals("2024-10-25 08:20", meta.posted);
            assertEquals(838, meta.pages);
        }

        try (InputStream is = getClass().getResourceAsStream("/com/hippo/ehviewer/client/parser/GalleryDetailNew.html")) {
            assertNotNull(is);
            String html = IOUtils.readString(is, "UTF-8");
            EhEngine.GalleryParentMeta meta = EhEngine.parseGalleryParentMetaFromHtml(html);
            assertNotNull(meta);
            assertEquals("", meta.parentUrl);
            assertEquals("2026-12-09 10:12", meta.posted);
            assertEquals(31, meta.pages);
        }

        try (InputStream is = getClass().getResourceAsStream("/com/hippo/ehviewer/client/parser/newPage.html")) {
            assertNotNull(is);
            String html = IOUtils.readString(is, "UTF-8");
            EhEngine.GalleryParentMeta meta = EhEngine.parseGalleryParentMetaFromHtml(html);
            assertNotNull(meta);
            assertEquals("https://e-hentai.org/g/2212832/60fb4a81d0/", meta.parentUrl);
            assertEquals("2022-05-11 05:24", meta.posted);
            assertEquals(394, meta.pages);
        }
    }
}
