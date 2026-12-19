/*
 * Copyright 2016 Hippo Seven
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
package com.hippo.ehviewer.ui.scene.download.part

import android.content.Context
import android.util.Log
import com.hippo.conaco.DataContainer
import com.hippo.conaco.ProgressNotifier
import com.hippo.ehviewer.EhApplication
import com.hippo.ehviewer.dao.DownloadInfo
import com.hippo.ehviewer.smb.SmbFileHelper
import com.hippo.ehviewer.smb.SmbStorageTracker
import com.hippo.ehviewer.spider.SpiderDen
import com.hippo.ehviewer.spider.SpiderInfo
import com.hippo.io.UniFileInputStreamPipe
import com.hippo.lib.yorozuya.IOUtils
import com.hippo.streampipe.InputStreamPipe
import com.hippo.unifile.UniFile
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * 缩略图数据容器
 * 支持 SMB 和本地存储
 */
@Suppress("UNUSED_VARIABLE", "ConditionAlwaysTrue", "UNNECESSARY_SAFE_CALL")
class ThumbDataContainer(
    private val mContext: Context,
    private val mInfo: DownloadInfo,
    private val onSpiderInfoLoaded: OnSpiderInfoLoadedListener? = null
) : DataContainer {

    fun interface OnSpiderInfoLoadedListener {
        fun onSpiderInfoLoaded(spiderInfo: SpiderInfo)
    }

    private var mFile: UniFile? = null
    @Volatile private var mSmbPipe: InputStreamPipe? = null
    @Volatile private var mSavedData: ByteArray? = null
    @Volatile private var mSmbChecked = false
    private val mSmbCheckLock = Any()

    companion object {
        private const val TAG = "ThumbDataContainer"
        private const val RETRY_DELAY_MS = 100L
    }

    /**
     * 查找已存在的非空本地 .thumb 文件，绝不主动创建空文件
     */
    private fun findExistingLocalFile(): UniFile? {
        val cached = mFile
        if (cached != null && cached.isFile && cached.length() > 0L) {
            return cached
        }
        return try {
            val dir = SpiderDen.getGalleryDownloadDir(mInfo) ?: return null
            if (!dir.isDirectory) {
                return null
            }
            val thumbFile = dir.findFile(".thumb")
            if (thumbFile != null && thumbFile.isFile && thumbFile.length() > 0L) {
                mFile = thumbFile
                thumbFile
            } else {
                mFile = null
                null
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error in findExistingLocalFile() for gid: ${mInfo.gid}", e)
            null
        }
    }

    /**
     * 仅在写入时创建或获取本地 .thumb 文件
     */
    private fun ensureLocalFileForWrite(): Boolean {
        val existing = mFile
        if (existing != null && existing.isFile) {
            return true
        }
        return try {
            val dir = SpiderDen.getGalleryDownloadDir(mInfo)
            if (dir == null) {
                Log.w(TAG, "Failed to get download directory for gid: ${mInfo.gid}")
                return false
            }
            if (!dir.isDirectory) {
                Log.w(TAG, "Download directory is not a directory for gid: ${mInfo.gid}")
                return false
            }
            val file = dir.createFile(".thumb")
            if (file == null) {
                Log.w(TAG, "createFile() returned null for .thumb, gid: ${mInfo.gid}")
                return false
            }
            mFile = file
            true
        } catch (e: Exception) {
            Log.e(TAG, "Error in ensureLocalFileForWrite() for gid: ${mInfo.gid}", e)
            false
        }
    }

    private fun hasLocalDownloadDir(): Boolean {
        return try {
            val dir = SpiderDen.getGalleryDownloadDir(mInfo)
            dir != null && dir.isDirectory
        } catch (e: Exception) {
            false
        }
    }

    private fun checkSmbOnce() {
        if (mSmbChecked) {
            return
        }
        synchronized(mSmbCheckLock) {
            if (mSmbChecked) {
                return
            }
            try {
                if (SmbFileHelper.exists(mInfo.gid, ".thumb")) {
                    mSmbPipe = SmbFileHelper.getSmbFileInputStream(mInfo.gid, ".thumb")
                    Log.d(TAG, "Found .thumb on SMB for gid: ${mInfo.gid}")
                } else {
                    mSmbPipe = null
                    Log.d(TAG, ".thumb not found on SMB for gid: ${mInfo.gid}")
                }

                // 顺便加载 .ehviewer (SpiderInfo) 获取页数
                if (onSpiderInfoLoaded != null) {
                    val cached = EhApplication.getSpiderInfoRepository(mContext).getFromDbOnly(mInfo.gid)
                    if (cached != null) {
                        onSpiderInfoLoaded.onSpiderInfoLoaded(cached)
                        Log.d(TAG, "SpiderInfo cache hit for gid: ${mInfo.gid}, skip SMB")
                    } else if (SmbFileHelper.exists(mInfo.gid, ".ehviewer")) {
                        val ehviewerPipe = SmbFileHelper.getSmbFileInputStream(mInfo.gid, ".ehviewer")
                        if (ehviewerPipe != null) {
                            ehviewerPipe.obtain()
                            try {
                                val inputStream = ehviewerPipe.open()
                                val spiderInfo = SpiderInfo.read(inputStream)
                                if (spiderInfo != null && spiderInfo.gid == mInfo.gid) {
                                    onSpiderInfoLoaded.onSpiderInfoLoaded(spiderInfo)
                                    Log.d(TAG, "Successfully loaded SpiderInfo from SMB for gid: ${mInfo.gid}")
                                }
                            } finally {
                                ehviewerPipe.close()
                                ehviewerPipe.release()
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to check SMB files for gid: ${mInfo.gid}", e)
            } finally {
                mSmbChecked = true
            }
        }
    }

    override fun isEnabled(): Boolean {
        // 1. 本地已有非空 .thumb 文件，直接可用（不触发 SMB 检查）
        if (findExistingLocalFile() != null) {
            return true
        }

        // 2. 在后台线程中同步检查 SMB（ConacoTask 仅在 DiskLoadTask/NetworkLoadTask 后台线程调用 isEnabled）
        if (SmbStorageTracker.isOnSmb(mInfo.gid)) {
            checkSmbOnce()
            return true
        }

        // 3. 本地下载目录存在时允许启用，以便网络/磁盘缓存回写 .thumb
        return hasLocalDownloadDir()
    }

    override fun onUrlMoved(requestUrl: String?, responseUrl: String?) {
    }

    override fun save(`is`: InputStream?, length: Long, mediaType: String?, notify: ProgressNotifier?): Boolean {
        if (`is` == null) {
            Log.e(TAG, "InputStream is null for .thumb, gid: ${mInfo.gid}")
            return false
        }

        // Step 1: 读取数据到字节数组
        val baos = ByteArrayOutputStream()
        val data: ByteArray
        try {
            IOUtils.copy(`is`, baos)
            data = baos.toByteArray()
            Log.d(TAG, "Read ${data.size} bytes for .thumb file, gid: ${mInfo.gid}")
        } catch (e: IOException) {
            Log.e(TAG, "Failed to read input stream for .thumb, gid: ${mInfo.gid}", e)
            return false
        }

        // Step 2: 检测漫画存储位置，决定缩略图保存位置
        val storageLocation = StorageDetector.detect(mInfo)
        Log.d(TAG, "Detected storage location for gid ${mInfo.gid}: $storageLocation")

        // Step 3: 根据漫画位置保存缩略图
        var savedToFile = false
        when (storageLocation) {
            StorageDetector.StorageLocation.SMB -> {
                // 漫画在SMB，尝试保存到SMB
                try {
                    if (SmbFileHelper.writeSmbFile(mInfo.gid, ".thumb", data)) {
                        Log.d(TAG, "Successfully saved .thumb to SMB, gid: ${mInfo.gid}")
                        savedToFile = true
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to save .thumb to SMB, gid: ${mInfo.gid}", e)
                }
                // SMB保存失败，降级到本地
                if (!savedToFile) {
                    Log.w(TAG, "SMB save failed, falling back to local for gid: ${mInfo.gid}")
                    savedToFile = saveToLocalFile(data)
                }
            }
            StorageDetector.StorageLocation.BOTH -> {
                // 漫画同时存在，同时保存到SMB和本地
                val savedToSmb = SmbFileHelper.writeSmbFile(mInfo.gid, ".thumb", data)
                val savedToLocal = saveToLocalFile(data)
                Log.d(TAG, "BOTH: SMB=$savedToSmb, Local=$savedToLocal for gid: ${mInfo.gid}")
                savedToFile = savedToSmb || savedToLocal
            }
            StorageDetector.StorageLocation.LOCAL -> {
                // 漫画在本地，直接保存到本地
                Log.d(TAG, "Manga is local, saving .thumb to local file, gid: ${mInfo.gid}")
                savedToFile = saveToLocalFile(data)
            }
            StorageDetector.StorageLocation.UNKNOWN -> {
                // 未知位置，直接保存到本地
                Log.w(TAG, "Storage location unknown for gid: ${mInfo.gid}, saving to local")
                savedToFile = saveToLocalFile(data)
            }
        }

        if (savedToFile) {
            mSavedData = data
        }
        return savedToFile
    }

    /**
     * 保存数据到本地文件（带重试机制）
     */
    @Suppress("UNNECESSARY_SAFE_CALL")
    private fun saveToLocalFile(data: ByteArray): Boolean {
        var retryCount = 0
        while (retryCount < 2) {
            try {
                if (!ensureLocalFileForWrite()) {
                    if (retryCount == 0) {
                        Log.w(TAG, "ensureLocalFileForWrite() failed, attempting retry for gid: ${mInfo.gid}")
                        Thread.sleep(RETRY_DELAY_MS)
                        retryCount++
                        continue
                    } else {
                        Log.e(TAG, "Failed to create .thumb file after retry, gid: ${mInfo.gid}")
                        return false
                    }
                }

                // 尝试写入文件
                var os: OutputStream? = null
                try {
                    os = mFile!!.openOutputStream()
                    if (os == null) {
                        Log.e(TAG, "openOutputStream() returned null for .thumb, gid: ${mInfo.gid}")
                        if (retryCount == 0) {
                            mFile = null // 重置状态
                            Thread.sleep(RETRY_DELAY_MS)
                            retryCount++
                            continue
                        }
                        return false
                    }
                    os.write(data)
                    os.flush()
                    Log.d(TAG, "Successfully saved .thumb to local file, gid: ${mInfo.gid}")
                    return true
                } finally {
                    IOUtils.closeQuietly(os)
                }
            } catch (e: IOException) {
                Log.e(TAG, "IOException while saving .thumb (attempt ${retryCount + 1}/2), gid: ${mInfo.gid}", e)
                if (retryCount == 0) {
                    mFile = null // 重置状态
                    Thread.sleep(RETRY_DELAY_MS)
                    retryCount++
                } else {
                    return false
                }
            } catch (e: Exception) {
                Log.e(TAG, "Unexpected error while saving .thumb, gid: ${mInfo.gid}", e)
                return false
            }
        }
        return false
    }

    @Suppress("UNNECESSARY_SAFE_CALL")
    override fun get(): InputStreamPipe? {
        // 1. 若本次刚保存过，直接返回内存字节流管道，避免重复网络/SMB 读取
        mSavedData?.let { data ->
            return ByteArrayInputStreamPipe(data)
        }

        // 2. 优先使用本地已存在的非空文件
        findExistingLocalFile()?.let {
            Log.d(TAG, "Using local file for gid: ${mInfo.gid}")
            return UniFileInputStreamPipe(it)
        }

        // 3. 回退到 SMB pipe
        if (SmbStorageTracker.isOnSmb(mInfo.gid)) {
            checkSmbOnce()
            mSmbPipe?.let {
                Log.d(TAG, "Using SMB pipe for gid: ${mInfo.gid}")
                return it
            }
        }

        return null
    }

    override fun remove() {
        mSavedData = null
        mSmbPipe = null
        val file = mFile ?: findExistingLocalFile()
        if (file != null) {
            file.delete()
            mFile = null
        }
    }

    private class ByteArrayInputStreamPipe(private val data: ByteArray) : InputStreamPipe {
        private var currentStream: InputStream? = null

        override fun obtain() {
            // no-op
        }

        override fun release() {
            // no-op
        }

        override fun open(): InputStream {
            currentStream?.let { IOUtils.closeQuietly(it) }
            val stream = ByteArrayInputStream(data)
            currentStream = stream
            return stream
        }

        override fun close() {
            currentStream?.let { IOUtils.closeQuietly(it) }
            currentStream = null
        }
    }
}
