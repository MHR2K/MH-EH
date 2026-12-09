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

package com.hippo.ehviewer.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectoryOpenerTest {

    private data class FakeApp(
        val component: String,
        val pkg: String,
        val label: String
    )

    @Test
    fun testToExternalStorageDocumentId() {
        val root = "/storage/emulated/0"
        assertEquals("primary:", DirectoryOpener.toExternalStorageDocumentId(root, root))
        assertEquals("primary:", DirectoryOpener.toExternalStorageDocumentId("$root/", "$root/"))
        assertEquals(
            "primary:EhViewer/download/12345-Comic",
            DirectoryOpener.toExternalStorageDocumentId("$root/EhViewer/download/12345-Comic", root)
        )
        assertEquals(
            "1A2B-3C4D:Comics/12345",
            DirectoryOpener.toExternalStorageDocumentId("/storage/1A2B-3C4D/Comics/12345", root)
        )
        assertEquals(
            "1A2B-3C4D:",
            DirectoryOpener.toExternalStorageDocumentId("/storage/1A2B-3C4D", root)
        )
        assertNull(DirectoryOpener.toExternalStorageDocumentId("/data/data/com.xjs.eh/files", root))
        assertNull(DirectoryOpener.toExternalStorageDocumentId("/storage/self/primary", root))
    }

    @Test
    fun testFromExternalStorageDocumentId() {
        val root = "/storage/emulated/0"
        assertEquals(root, DirectoryOpener.fromExternalStorageDocumentId("primary:", root))
        assertEquals(
            "$root/EhViewer/download/12345-Comic",
            DirectoryOpener.fromExternalStorageDocumentId("primary:EhViewer/download/12345-Comic", root)
        )
        assertEquals(
            "/storage/1A2B-3C4D/Comics",
            DirectoryOpener.fromExternalStorageDocumentId("1A2B-3C4D:Comics", root)
        )
        assertEquals(
            "/storage/1A2B-3C4D",
            DirectoryOpener.fromExternalStorageDocumentId("1A2B-3C4D:", root)
        )
        assertNull(DirectoryOpener.fromExternalStorageDocumentId("invalid_without_colon", root))
        assertNull(DirectoryOpener.fromExternalStorageDocumentId(":missing_volume", root))
    }

    @Test
    fun testBuildCandidateSpecsAllTargets() {
        val specs = DirectoryOpener.buildCandidateSpecs(hasLocalDir = true, hasDocumentUri = true)
        assertEquals(4, specs.size)

        assertFalse(specs[0].useDocumentUri)
        assertEquals("resource/folder", specs[0].mimeType)
        assertFalse(specs[0].grantUriPermissions)

        assertTrue(specs[1].useDocumentUri)
        assertEquals("vnd.android.document/directory", specs[1].mimeType)
        assertTrue(specs[1].grantUriPermissions)

        assertFalse(specs[2].useDocumentUri)
        assertEquals("inode/directory", specs[2].mimeType)
        assertFalse(specs[2].grantUriPermissions)

        assertTrue(specs[3].useDocumentUri)
        assertEquals("resource/folder", specs[3].mimeType)
        assertTrue(specs[3].grantUriPermissions)
    }

    @Test
    fun testBuildCandidateSpecsPartialTargets() {
        val localOnly = DirectoryOpener.buildCandidateSpecs(hasLocalDir = true, hasDocumentUri = false)
        assertEquals(2, localOnly.size)
        assertEquals("resource/folder", localOnly[0].mimeType)
        assertEquals("inode/directory", localOnly[1].mimeType)

        val docOnly = DirectoryOpener.buildCandidateSpecs(hasLocalDir = false, hasDocumentUri = true)
        assertEquals(2, docOnly.size)
        assertEquals("vnd.android.document/directory", docOnly[0].mimeType)
        assertEquals("resource/folder", docOnly[1].mimeType)

        val empty = DirectoryOpener.buildCandidateSpecs(hasLocalDir = false, hasDocumentUri = false)
        assertTrue(empty.isEmpty())
    }

    @Test
    fun testOrderEntriesByLastUsed() {
        val apps = listOf(
            FakeApp("ru.zdevs.zarchiver/.ZArchiver", "ru.zdevs.zarchiver", "ZArchiver"),
            FakeApp("com.android.fileexplorer/.FileExplorerTabActivity", "com.android.fileexplorer", "文件管理"),
            FakeApp("bin.mt.plus/bin.mt.plus.Main", "bin.mt.plus", "MT管理器")
        )

        // No preference saved -> alphabetical by label
        val defaultOrdered = DirectoryOpener.orderEntriesByLastUsed(
            apps,
            null,
            { it.component },
            { it.pkg },
            { it.label }
        )
        assertEquals(listOf("MT管理器", "ZArchiver", "文件管理"), defaultOrdered.map { it.label })

        // Exact component match pinned to top
        val pinnedExact = DirectoryOpener.orderEntriesByLastUsed(
            apps,
            "com.android.fileexplorer/.FileExplorerTabActivity",
            { it.component },
            { it.pkg },
            { it.label }
        )
        assertEquals(listOf("文件管理", "MT管理器", "ZArchiver"), pinnedExact.map { it.label })

        // Package fallback match pinned to top if activity name changed
        val pinnedByPackage = DirectoryOpener.orderEntriesByLastUsed(
            apps,
            "ru.zdevs.zarchiver/.OldActivity",
            { it.component },
            { it.pkg },
            { it.label }
        )
        assertEquals(listOf("ZArchiver", "MT管理器", "文件管理"), pinnedByPackage.map { it.label })

        assertTrue(DirectoryOpener.isLastUsedMatch("bin.mt.plus/bin.mt.plus.Main", "bin.mt.plus", "bin.mt.plus/bin.mt.plus.Main"))
        assertTrue(DirectoryOpener.isLastUsedMatch("bin.mt.plus/bin.mt.plus.Main", "bin.mt.plus", "bin.mt.plus/.Other"))
        assertFalse(DirectoryOpener.isLastUsedMatch("bin.mt.plus/bin.mt.plus.Main", "bin.mt.plus", "com.android.fileexplorer/.Main"))
        assertFalse(DirectoryOpener.isLastUsedMatch("bin.mt.plus/bin.mt.plus.Main", "bin.mt.plus", null))
    }

    @Test
    fun testBuildFallbackAttemptIds() {
        assertEquals(
            listOf("view_file_main", "main_extras", "view_wildcard", "view_doc_main", "launcher_copy"),
            DirectoryOpener.buildFallbackAttemptIds(hasLocalDir = true, hasDocUri = true, hasWildcardActivity = true)
        )
        assertEquals(
            listOf("view_file_main", "main_extras", "launcher_copy"),
            DirectoryOpener.buildFallbackAttemptIds(hasLocalDir = true, hasDocUri = false, hasWildcardActivity = false)
        )
        assertEquals(
            listOf("view_doc_main", "launcher_copy"),
            DirectoryOpener.buildFallbackAttemptIds(hasLocalDir = false, hasDocUri = true, hasWildcardActivity = true)
        )
    }
}
