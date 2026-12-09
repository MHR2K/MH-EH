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

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StrictMode
import android.provider.DocumentsContract
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AlertDialog
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.data.GalleryInfo
import com.hippo.ehviewer.dao.DownloadInfo
import com.hippo.ehviewer.smb.SmbStorageTracker
import com.hippo.ehviewer.spider.SpiderDen
import com.hippo.unifile.UniFile
import com.hippo.util.ExceptionUtils
import com.hippo.util.IoThreadPoolExecutor
import java.io.File
import java.util.Locale

/**
 * 打开画廊本地下载目录的工具类，支持在多文件管理器之间选择（兼容小米/红米 MIUI 与 HyperOS）。
 */
object DirectoryOpener {

    private const val TAG = "DirectoryOpener"
    private const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"
    private const val MIME_RESOURCE_FOLDER = "resource/folder"
    private const val MIME_INODE_DIRECTORY = "inode/directory"
    private const val MIME_ANY = "*/*"
    private const val ACTION_OI_PICK_DIRECTORY = "org.openintents.action.PICK_DIRECTORY"

    // 常见文件管理器包名（覆盖未声明 resource/folder 或 vnd.android.document/directory 的应用）
    private val KNOWN_FILE_MANAGER_PACKAGES = listOf(
        "com.android.fileexplorer",
        "com.mi.android.globalFileexplorer",
        "com.android.documentsui",
        "com.google.android.documentsui",
        "com.google.android.apps.nbu.files",
        "bin.mt.plus",
        "bin.mt.plus.canary",
        "com.wn.app.np",
        "ru.zdevs.zarchiver",
        "ru.zdevs.zarchiver.pro",
        "com.estrongs.android.pop",
        "com.estrongs.android.pop.pro",
        "me.zhanghai.android.files",
        "pl.solidexplorer2",
        "com.mixplorer",
        "com.mixplorer.silver",
        "com.mixplorer.beta",
        "nextapp.fx",
        "com.cxinventor.file.explorer",
        "com.ghisler.android.TotalCommander",
        "com.speedsoftware.rootexplorer",
        "com.speedsoftware.explorer",
        "com.folderv.file",
        "com.lonelycatgames.Xplore",
        "com.amaze.filemanager",
        "com.alphainv.filemanager",
        "com.rs.explorer.filemanager",
        "com.mobisystems.fileman",
        "com.sec.android.app.myfiles",
        "com.coloros.filemanager",
        "com.oneplus.filemanager",
        "com.huawei.hidisk"
    )

    data class DirectoryTarget(
        val localDir: File?,
        val documentUri: Uri?,
        val displayPath: String
    )

    @VisibleForTesting
    internal data class CandidateSpec(
        val useDocumentUri: Boolean,
        val mimeType: String,
        val grantUriPermissions: Boolean
    )

    data class LaunchAttempt(
        val id: String,
        val intent: Intent,
        val copyPathAfterLaunch: Boolean = false
    )

    data class DirectoryAppEntry(
        val component: ComponentName,
        val label: String,
        val icon: Drawable,
        val attempts: MutableList<LaunchAttempt>,
        var isLastUsed: Boolean = false
    )

    /**
     * 异步定位画廊本地目录并弹出外部文件管理器选择列表。
     */
    @JvmStatic
    fun openGalleryDirectory(context: Context?, galleryInfo: GalleryInfo?) {
        if (context == null || galleryInfo == null) {
            return
        }
        val appContext = context.applicationContext
        IoThreadPoolExecutor.instance.execute {
            val dir = resolveGalleryUniFile(galleryInfo)
            val target = resolveDirectoryTarget(appContext, dir)
            val isSmbOnly = target == null && SmbStorageTracker.isOnSmb(galleryInfo.gid)
            Handler(Looper.getMainLooper()).post {
                if (isContextFinished(context)) {
                    return@post
                }
                if (target == null) {
                    val tipRes = if (isSmbOnly) {
                        R.string.open_directory_smb_only
                    } else {
                        R.string.open_directory_not_found
                    }
                    Toast.makeText(context, tipRes, Toast.LENGTH_SHORT).show()
                    return@post
                }
                showAppChooserOrOpen(context, target)
            }
        }
    }

    private fun resolveGalleryUniFile(galleryInfo: GalleryInfo): UniFile? {
        val dir = SpiderDen.getExistingGalleryDownloadDir(galleryInfo)
        if (dir != null && dir.isDirectory) {
            return dir
        }
        if (galleryInfo is DownloadInfo && !galleryInfo.archiveUri.isNullOrEmpty()) {
            val archiveUri = Uri.parse(galleryInfo.archiveUri)
            if ("file" == archiveUri.scheme) {
                val path = archiveUri.path
                if (!path.isNullOrEmpty()) {
                    val parent = File(path).parentFile
                    if (parent != null && parent.isDirectory) {
                        return UniFile.fromFile(parent)
                    }
                }
            }
        }
        return null
    }

    /**
     * 将 UniFile 目录解析为本地 File 与 DocumentsContract Uri。
     */
    @VisibleForTesting
    internal fun resolveDirectoryTarget(context: Context, dir: UniFile?): DirectoryTarget? {
        if (dir == null || !dir.isDirectory) {
            return null
        }
        val uri = dir.uri
        @Suppress("DEPRECATION")
        val extRootPath = Environment.getExternalStorageDirectory()?.absolutePath ?: "/storage/emulated/0"

        return when (uri.scheme) {
            "file" -> {
                val path = uri.path ?: return null
                val localDir = File(path)
                if (!localDir.isDirectory) {
                    return null
                }
                val docId = toExternalStorageDocumentId(localDir.absolutePath, extRootPath)
                val docUri = docId?.let { DocumentsContract.buildDocumentUri(EXTERNAL_STORAGE_AUTHORITY, it) }
                DirectoryTarget(localDir = localDir, documentUri = docUri, displayPath = localDir.absolutePath)
            }
            "content" -> {
                val authority = uri.authority
                val docId = extractDocumentId(context, uri)
                val docUri = if (authority != null && docId != null) {
                    DocumentsContract.buildDocumentUri(authority, docId)
                } else {
                    uri
                }
                var localDir: File? = null
                if (EXTERNAL_STORAGE_AUTHORITY == authority && docId != null) {
                    val candidatePath = fromExternalStorageDocumentId(docId, extRootPath)
                    if (candidatePath != null) {
                        val candidate = File(candidatePath)
                        if (candidate.isDirectory) {
                            localDir = candidate
                        }
                    }
                }
                val displayPath = localDir?.absolutePath ?: docId ?: uri.toString()
                DirectoryTarget(localDir = localDir, documentUri = docUri, displayPath = displayPath)
            }
            else -> null
        }
    }

    private fun extractDocumentId(context: Context, uri: Uri): String? {
        return try {
            when {
                DocumentsContract.isDocumentUri(context, uri) -> DocumentsContract.getDocumentId(uri)
                UniFile.isTreeUri(uri) -> DocumentsContract.getTreeDocumentId(uri)
                else -> null
            }
        } catch (t: Throwable) {
            ExceptionUtils.throwIfFatal(t)
            null
        }
    }

    @VisibleForTesting
    internal fun toExternalStorageDocumentId(path: String, externalStorageRootPath: String): String? {
        val normalizedRoot = externalStorageRootPath.trimEnd('/')
        val normalizedPath = if (path == "/") "/" else path.trimEnd('/')
        if (normalizedRoot.isEmpty() || normalizedPath.isEmpty()) {
            return null
        }
        if (normalizedPath == normalizedRoot) {
            return "primary:"
        }
        if (normalizedPath.startsWith("$normalizedRoot/")) {
            return "primary:${normalizedPath.substring(normalizedRoot.length + 1)}"
        }
        val storagePrefix = "/storage/"
        if (normalizedPath.startsWith(storagePrefix)) {
            val rest = normalizedPath.substring(storagePrefix.length)
            val slashIdx = rest.indexOf('/')
            val volume = if (slashIdx >= 0) rest.substring(0, slashIdx) else rest
            if (volume.isNotEmpty() && volume != "emulated" && volume != "self") {
                val rel = if (slashIdx >= 0 && slashIdx + 1 < rest.length) {
                    rest.substring(slashIdx + 1)
                } else {
                    ""
                }
                return "$volume:$rel"
            }
        }
        return null
    }

    @VisibleForTesting
    internal fun fromExternalStorageDocumentId(documentId: String, externalStorageRootPath: String): String? {
        val colonIdx = documentId.indexOf(':')
        if (colonIdx <= 0) {
            return null
        }
        val volume = documentId.substring(0, colonIdx)
        val relPath = documentId.substring(colonIdx + 1).trimStart('/')
        val normalizedRoot = externalStorageRootPath.trimEnd('/')
        return when {
            volume == "primary" -> {
                if (relPath.isEmpty()) normalizedRoot else "$normalizedRoot/$relPath"
            }
            volume != "emulated" && volume != "self" -> {
                if (relPath.isEmpty()) "/storage/$volume" else "/storage/$volume/$relPath"
            }
            else -> null
        }
    }

    private fun showAppChooserOrOpen(context: Context, target: DirectoryTarget) {
        val apps = queryCandidateApps(context, target, Settings.getLastDirectoryOpener())
        if (apps.isEmpty()) {
            if (trySystemChooserFallback(context, target)) {
                return
            }
            AlertDialog.Builder(context)
                .setTitle(R.string.open_comic_directory)
                .setMessage(context.getString(R.string.open_directory_no_app, target.displayPath))
                .setNeutralButton(R.string.open_directory_copy_path) { _, _ ->
                    copyPathToClipboard(context, target.displayPath)
                }
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }

        val adapter = object : ArrayAdapter<DirectoryAppEntry>(context, R.layout.item_app_chooser, apps) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = convertView ?: LayoutInflater.from(context)
                    .inflate(R.layout.item_app_chooser, parent, false)
                val entry = getItem(position)
                val iconView = view.findViewById<ImageView>(R.id.app_icon)
                val nameView = view.findViewById<TextView>(R.id.app_name)
                val badgeView = view.findViewById<TextView>(R.id.app_badge)
                if (entry != null) {
                    iconView.setImageDrawable(entry.icon)
                    nameView.text = entry.label
                    badgeView.visibility = if (entry.isLastUsed) View.VISIBLE else View.GONE
                }
                return view
            }
        }

        AlertDialog.Builder(context)
            .setTitle(R.string.open_directory_choose_app)
            .setAdapter(adapter) { _, which ->
                val chosen = apps[which]
                Settings.putLastDirectoryOpener(chosen.component.flattenToString())
                launchDirectoryApp(context, chosen, target.displayPath)
            }
            .setNeutralButton(R.string.open_directory_copy_path) { _, _ ->
                copyPathToClipboard(context, target.displayPath)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun queryCandidateApps(
        context: Context,
        target: DirectoryTarget,
        lastUsedFlattened: String?
    ): List<DirectoryAppEntry> {
        val pm = context.packageManager
        val selfPackage = context.packageName
        val entriesByKey = LinkedHashMap<String, DirectoryAppEntry>()
        val matchedPackages = HashSet<String>()

        for (intent in buildCandidateIntents(target)) {
            collectMatches(pm, selfPackage, intent, entriesByKey, matchedPackages)
        }

        // 从 PICK_DIRECTORY 补充发现其他第三方文件管理器包名
        val extraPackages = LinkedHashSet<String>(KNOWN_FILE_MANAGER_PACKAGES)
        for (ri in queryActivitiesCompat(pm, Intent(ACTION_OI_PICK_DIRECTORY))) {
            val pkg = ri.activityInfo?.packageName
            if (!pkg.isNullOrEmpty() && pkg != selfPackage) {
                extraPackages.add(pkg)
            }
        }

        // 针对未在 Manifest 声明标准目录 MIME 的文件管理器（如 MT 管理器、小米文件管理），
        // 直接向其已导出的主入口发送 ACTION_VIEW(file://) 或带路径参数的 MAIN Intent 实现跳转。
        for (pkg in extraPackages) {
            if (pkg in matchedPackages) {
                continue
            }
            probeFallbackPackage(pm, selfPackage, pkg, target, entriesByKey, matchedPackages)
        }

        val ordered = orderEntriesByLastUsed(
            items = entriesByKey.values.toList(),
            lastUsedFlattened = lastUsedFlattened,
            flattenedSelector = { it.component.flattenToString() },
            packageSelector = { it.component.packageName },
            labelSelector = { it.label }
        )
        if (ordered.isNotEmpty() && isLastUsedMatch(
                ordered[0].component.flattenToString(),
                ordered[0].component.packageName,
                lastUsedFlattened
            )
        ) {
            ordered[0].isLastUsed = true
        }
        return ordered
    }

    private fun probeFallbackPackage(
        pm: PackageManager,
        selfPackage: String,
        pkg: String,
        target: DirectoryTarget,
        entriesByKey: MutableMap<String, DirectoryAppEntry>,
        matchedPackages: MutableSet<String>
    ) {
        val localDir = target.localDir
        if (localDir != null) {
            val fileUri = Uri.fromFile(localDir)
            val viewFileIntent = Intent(Intent.ACTION_VIEW, fileUri)
                .setPackage(pkg)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            collectMatches(pm, selfPackage, viewFileIntent, entriesByKey, matchedPackages)
            if (pkg in matchedPackages) {
                return
            }
        }

        val launchIntent = try {
            pm.getLaunchIntentForPackage(pkg)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } catch (t: Throwable) {
            ExceptionUtils.throwIfFatal(t)
            null
        } ?: return

        val launchComponent = launchIntent.component ?: return
        val resolveInfo = resolveActivityCompat(pm, launchIntent)
        val label = resolveInfo?.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() }
            ?: loadAppLabel(pm, pkg)
            ?: pkg
        val icon = resolveInfo?.loadIcon(pm) ?: loadAppIcon(pm, pkg) ?: return

        val attempts = buildFallbackAttempts(pm, selfPackage, pkg, launchComponent, launchIntent, target)
        val key = "$pkg|$label"
        matchedPackages.add(pkg)
        entriesByKey[key] = DirectoryAppEntry(
            component = launchComponent,
            label = label,
            icon = icon,
            attempts = attempts
        )
    }

    private fun buildFallbackAttempts(
        pm: PackageManager,
        selfPackage: String,
        pkg: String,
        launchComponent: ComponentName,
        launchIntent: Intent,
        target: DirectoryTarget
    ): MutableList<LaunchAttempt> {
        val attempts = ArrayList<LaunchAttempt>()
        val localDir = target.localDir
        val docUri = target.documentUri

        if (localDir != null) {
            // 1. 优先：ACTION_VIEW + file:// 直连主入口（已在真机验证 MT 管理器与小米文件管理均可直达目录）
            attempts.add(
                LaunchAttempt(
                    id = "view_file_main",
                    intent = Intent(Intent.ACTION_VIEW, Uri.fromFile(localDir))
                        .setComponent(launchComponent)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    copyPathAfterLaunch = false
                )
            )

            // 2. 备选：MAIN + 常用目录参数（LEFT_PATH / path / current_directory）
            val path = localDir.absolutePath
            attempts.add(
                LaunchAttempt(
                    id = "main_extras",
                    intent = Intent(launchIntent)
                        .putExtra("LEFT_PATH", path)
                        .putExtra("path", path)
                        .putExtra("current_directory", path)
                        .putExtra("org.openintents.extra.ABSOLUTE_PATH", path),
                    copyPathAfterLaunch = false
                )
            )

            // 3. 备选：包内支持 ACTION_VIEW + */* 的导出 Activity
            val wildcardQuery = Intent(Intent.ACTION_VIEW)
                .setDataAndType(Uri.fromFile(localDir), MIME_ANY)
                .setPackage(pkg)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            for (ri in queryActivitiesCompat(pm, wildcardQuery)) {
                val ai = ri.activityInfo ?: continue
                if (!ai.exported || ai.packageName == selfPackage) {
                    continue
                }
                val comp = ComponentName(ai.packageName, ai.name)
                attempts.add(
                    LaunchAttempt(
                        id = "view_wildcard:${ai.name}",
                        intent = Intent(wildcardQuery).setComponent(comp),
                        copyPathAfterLaunch = false
                    )
                )
                break
            }
        }

        // 4. SAF-only 备选：ACTION_VIEW + content:// 目录 URI
        if (docUri != null) {
            attempts.add(
                LaunchAttempt(
                    id = "view_doc_main",
                    intent = Intent(Intent.ACTION_VIEW)
                        .setDataAndType(docUri, DocumentsContract.Document.MIME_TYPE_DIR)
                        .setComponent(launchComponent)
                        .addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        ),
                    copyPathAfterLaunch = false
                )
            )
        }

        // 5. 最终兜底：启动主界面并自动复制路径
        attempts.add(
            LaunchAttempt(
                id = "launcher_copy",
                intent = launchIntent,
                copyPathAfterLaunch = true
            )
        )
        return attempts
    }

    @VisibleForTesting
    internal fun buildFallbackAttemptIds(
        hasLocalDir: Boolean,
        hasDocUri: Boolean,
        hasWildcardActivity: Boolean
    ): List<String> {
        val ids = ArrayList<String>(5)
        if (hasLocalDir) {
            ids.add("view_file_main")
            ids.add("main_extras")
            if (hasWildcardActivity) {
                ids.add("view_wildcard")
            }
        }
        if (hasDocUri) {
            ids.add("view_doc_main")
        }
        ids.add("launcher_copy")
        return ids
    }

    @VisibleForTesting
    internal fun <T> orderEntriesByLastUsed(
        items: List<T>,
        lastUsedFlattened: String?,
        flattenedSelector: (T) -> String,
        packageSelector: (T) -> String,
        labelSelector: (T) -> String
    ): List<T> {
        if (items.isEmpty()) {
            return emptyList()
        }
        val sortedByLabel = items.sortedBy { labelSelector(it).lowercase(Locale.getDefault()) }
        if (lastUsedFlattened.isNullOrBlank()) {
            return sortedByLabel
        }
        var pinnedIndex = sortedByLabel.indexOfFirst { flattenedSelector(it) == lastUsedFlattened }
        if (pinnedIndex < 0) {
            val lastPkg = parsePackageFromFlattened(lastUsedFlattened)
            if (!lastPkg.isNullOrEmpty()) {
                pinnedIndex = sortedByLabel.indexOfFirst { packageSelector(it) == lastPkg }
            }
        }
        if (pinnedIndex <= 0) {
            return sortedByLabel
        }
        val result = ArrayList<T>(sortedByLabel.size)
        result.add(sortedByLabel[pinnedIndex])
        for (i in sortedByLabel.indices) {
            if (i != pinnedIndex) {
                result.add(sortedByLabel[i])
            }
        }
        return result
    }

    @VisibleForTesting
    internal fun isLastUsedMatch(
        flattened: String,
        packageName: String,
        lastUsedFlattened: String?
    ): Boolean {
        if (lastUsedFlattened.isNullOrBlank()) {
            return false
        }
        if (flattened == lastUsedFlattened) {
            return true
        }
        val lastPkg = parsePackageFromFlattened(lastUsedFlattened)
        return !lastPkg.isNullOrEmpty() && packageName == lastPkg
    }

    private fun parsePackageFromFlattened(flattened: String): String? {
        val slash = flattened.indexOf('/')
        return if (slash > 0) flattened.substring(0, slash) else null
    }

    @VisibleForTesting
    internal fun buildCandidateSpecs(hasLocalDir: Boolean, hasDocumentUri: Boolean): List<CandidateSpec> {
        val specs = ArrayList<CandidateSpec>(4)
        if (hasLocalDir) {
            specs.add(CandidateSpec(useDocumentUri = false, mimeType = MIME_RESOURCE_FOLDER, grantUriPermissions = false))
        }
        if (hasDocumentUri) {
            specs.add(CandidateSpec(useDocumentUri = true, mimeType = DocumentsContract.Document.MIME_TYPE_DIR, grantUriPermissions = true))
        }
        if (hasLocalDir) {
            specs.add(CandidateSpec(useDocumentUri = false, mimeType = MIME_INODE_DIRECTORY, grantUriPermissions = false))
        }
        if (hasDocumentUri) {
            specs.add(CandidateSpec(useDocumentUri = true, mimeType = MIME_RESOURCE_FOLDER, grantUriPermissions = true))
        }
        return specs
    }

    @VisibleForTesting
    internal fun buildCandidateIntents(target: DirectoryTarget): List<Intent> {
        val intents = ArrayList<Intent>()
        val fileUri = target.localDir?.let { Uri.fromFile(it) }
        val docUri = target.documentUri

        for (spec in buildCandidateSpecs(fileUri != null, docUri != null)) {
            val uri = if (spec.useDocumentUri) docUri else fileUri
            if (uri != null) {
                var flags = Intent.FLAG_ACTIVITY_NEW_TASK
                if (spec.grantUriPermissions) {
                    flags = flags or Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                }
                intents.add(
                    Intent(Intent.ACTION_VIEW)
                        .setDataAndType(uri, spec.mimeType)
                        .addFlags(flags)
                )
            }
        }
        return intents
    }

    private fun collectMatches(
        pm: PackageManager,
        selfPackage: String,
        baseIntent: Intent,
        entriesByKey: MutableMap<String, DirectoryAppEntry>,
        matchedPackages: MutableSet<String>
    ) {
        val resolves = queryActivitiesCompat(pm, baseIntent)
        for (ri in resolves) {
            val ai = ri.activityInfo ?: continue
            if (!ai.exported || ai.packageName == selfPackage) {
                continue
            }
            val label = ri.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() } ?: ai.packageName
            val key = "${ai.packageName}|$label"
            val component = ComponentName(ai.packageName, ai.name)
            val specificIntent = Intent(baseIntent).setComponent(component)
            matchedPackages.add(ai.packageName)

            val attempt = LaunchAttempt(
                id = "standard:${baseIntent.type ?: "view"}",
                intent = specificIntent,
                copyPathAfterLaunch = false
            )
            val existing = entriesByKey[key]
            if (existing == null) {
                entriesByKey[key] = DirectoryAppEntry(
                    component = component,
                    label = label,
                    icon = ri.loadIcon(pm),
                    attempts = mutableListOf(attempt)
                )
            } else {
                existing.attempts.add(attempt)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun queryActivitiesCompat(pm: PackageManager, intent: Intent): List<ResolveInfo> {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(
                    intent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
                )
            } else {
                pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            }
        } catch (t: Throwable) {
            ExceptionUtils.throwIfFatal(t)
            Log.w(TAG, "Failed to query activities for $intent", t)
            emptyList()
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveActivityCompat(pm: PackageManager, intent: Intent): ResolveInfo? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.resolveActivity(
                    intent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
                )
            } else {
                pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
            }
        } catch (t: Throwable) {
            ExceptionUtils.throwIfFatal(t)
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun loadAppLabel(pm: PackageManager, pkg: String): String? {
        return try {
            val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                pm.getApplicationInfo(pkg, 0)
            }
            pm.getApplicationLabel(appInfo).toString()
        } catch (t: Throwable) {
            ExceptionUtils.throwIfFatal(t)
            null
        }
    }

    private fun loadAppIcon(pm: PackageManager, pkg: String): Drawable? {
        return try {
            pm.getApplicationIcon(pkg)
        } catch (t: Throwable) {
            ExceptionUtils.throwIfFatal(t)
            null
        }
    }

    private fun launchDirectoryApp(context: Context, entry: DirectoryAppEntry, displayPath: String) {
        for (attempt in entry.attempts) {
            if (tryLaunchAttempt(context, entry, attempt, displayPath)) {
                return
            }
        }
        Toast.makeText(
            context,
            context.getString(R.string.open_directory_failed, entry.label),
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun tryLaunchAttempt(
        context: Context,
        entry: DirectoryAppEntry,
        attempt: LaunchAttempt,
        displayPath: String
    ): Boolean {
        return try {
            startActivityWithUriCompat(context, attempt.intent)
            if (attempt.copyPathAfterLaunch) {
                ClipboardUtil.copyText(displayPath)
                Toast.makeText(
                    context,
                    context.getString(R.string.open_directory_opened_with_copied, entry.label, displayPath),
                    Toast.LENGTH_SHORT
                ).show()
            }
            true
        } catch (t: Throwable) {
            ExceptionUtils.throwIfFatal(t)
            Log.w(TAG, "Failed to launch ${entry.component} with ${attempt.id}: ${attempt.intent}", t)
            false
        }
    }

    private fun trySystemChooserFallback(context: Context, target: DirectoryTarget): Boolean {
        val docUri = target.documentUri ?: return false
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(docUri, DocumentsContract.Document.MIME_TYPE_DIR)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        return try {
            val chooser = Intent.createChooser(intent, context.getString(R.string.open_directory_choose_app))
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(chooser)
            true
        } catch (t: Throwable) {
            ExceptionUtils.throwIfFatal(t)
            false
        }
    }

    private fun startActivityWithUriCompat(context: Context, intent: Intent) {
        if ("file" == intent.data?.scheme) {
            // 部分第三方文件管理器（如 MT 管理器、小米文件管理、ZArchiver 等）直接接受 file:// 目录 URI，
            // 临时放宽 StrictMode VmPolicy 以避免 targetSdk>=24 触发 FileUriExposedException。
            val oldPolicy = StrictMode.getVmPolicy()
            try {
                StrictMode.setVmPolicy(StrictMode.VmPolicy.Builder().build())
                context.startActivity(intent)
            } finally {
                StrictMode.setVmPolicy(oldPolicy)
            }
        } else {
            context.startActivity(intent)
        }
    }

    private fun copyPathToClipboard(context: Context, path: String) {
        ClipboardUtil.copyText(path)
        Toast.makeText(
            context,
            context.getString(R.string.open_directory_path_copied, path),
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun isContextFinished(context: Context): Boolean {
        var current: Context? = context
        while (current is ContextWrapper) {
            if (current is Activity) {
                return current.isFinishing || current.isDestroyed
            }
            current = current.baseContext
        }
        return false
    }
}
