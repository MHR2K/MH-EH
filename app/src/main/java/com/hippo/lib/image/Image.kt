package com.hippo.lib.image

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.ImageDecoder.ALLOCATOR_DEFAULT
import android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
import android.graphics.ImageDecoder.DecodeException
import android.graphics.ImageDecoder.ImageInfo
import android.graphics.ImageDecoder.Source
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.AnimationDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.LruCache
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.toDrawable
import com.hippo.ehviewer.Analytics
import com.hippo.ehviewer.EhApplication
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

@Suppress("DEPRECATION")
class Image private constructor(
    source: InputStream?,
    drawable: Drawable? = null,
    bufferSource: ByteBuffer? = null,
    val hardware: Boolean = false,
    private val onRelease: () -> Unit = {},
) {
    private var mObtainedDrawable: Drawable? = null
    private var mBitmap: Bitmap? = null
    private var mReferences = 0

    // 长条图按区域分段解码支持（仅用于 glgallery 软件纹理上传路径）
    private var mRegionDecoder: BitmapRegionDecoder? = null
    private var mRegionSampleSize: Int = 1
    private var mOrigWidth: Int = 0
    private var mOrigHeight: Int = 0
    private var mRegionOpaque: Boolean = true
    // mCacheLock 仅保护 mStripCache 的微秒级读写，绝不在此锁内做 decodeRegion，避免阻塞 GL 渲染线程
    private val mCacheLock = Any()
    private val mDecodeLock = Any()
    private val mRecycleGuard = Any()
    private var mStripCache: LruCache<Int, Bitmap>? = null
    private val mInFlightStrips = HashMap<Int, MutableList<() -> Unit>>()
    @Volatile
    private var mLastPrefetchKey: Long = -1L
    @Volatile
    private var mRecycledFlag = false

    val width: Int
    val height: Int
    val animated: Boolean
    val cacheByteCount: Int

    val isRecycled: Boolean
        get() = mRecycledFlag || (mObtainedDrawable == null && mRegionDecoder == null)

    init {
        if (bufferSource != null) {
            decodeFromByteBuffer(bufferSource)
        } else if (source != null) {
            decodeFromInputStream(source)
        } else if (drawable != null) {
            mObtainedDrawable = drawable
        } else {
            throw IllegalArgumentException("数据解码出错")
        }

        if (mRegionDecoder != null) {
            animated = false
            width = computeSampledDimension(mOrigWidth, mRegionSampleSize)
            height = computeSampledDimension(mOrigHeight, mRegionSampleSize)
            // LruCache 要求 sizeOf 在条目生命周期内保持恒定；按最多常驻 2 段条带估算内存占用
            val fullBytes = width.toLong() * height.toLong() * 4L
            val stripBudgetBytes = width.toLong() * STRIP_HEIGHT.toLong() * 2L * 4L
            cacheByteCount = min(fullBytes, stripBudgetBytes)
                .coerceIn(1024L, Int.MAX_VALUE.toLong()).toInt()
        } else {
            val d = mObtainedDrawable ?: throw IllegalArgumentException("数据解码出错")
            animated = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                d is AnimatedImageDrawable
            } else {
                d is AnimationDrawable
            }
            width = (d as? BitmapDrawable)?.bitmap?.width ?: d.intrinsicWidth
            height = (d as? BitmapDrawable)?.bitmap?.height ?: d.intrinsicHeight
            cacheByteCount = (width.toLong() * height.toLong() * 4L)
                .coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
        }
    }

    private fun decodeFromByteBuffer(buffer: ByteBuffer) {
        val dup = buffer.duplicate()
        dup.rewind()
        val byteLen = dup.remaining()
        val bytes = ByteArray(byteLen)
        dup.get(bytes)

        val bounds = probeBounds(bytes)
        if (!hardware && tryInitRegionDecoder(bytes, bounds)) {
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val src = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
            try {
                mObtainedDrawable = decodeWithImageDecoder(src, byteLen, bounds)
                return
            } catch (e: DecodeException) {
                mObtainedDrawable = decodeFallbackBitmapFactory(ByteArrayInputStream(bytes), byteLen, bounds, e)
                return
            }
        } else {
            mObtainedDrawable = decodeLegacyStream(ByteArrayInputStream(bytes), byteLen, bounds)
        }
    }

    private fun decodeFromInputStream(source: InputStream) {
        val isFile = source is FileInputStream
        val streamBytes: ByteArray? = if (isFile) null else readAllBytes(source)

        val byteSize = if (isFile) {
            try { (source as FileInputStream).available() } catch (_: Exception) { 0 }
        } else {
            streamBytes!!.size
        }

        val bounds: BitmapFactory.Options? = if (!hardware || byteSize > 10485760) {
            if (isFile) {
                val fileSource = source as FileInputStream
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                val mark = fileSource.channel.position()
                BitmapFactory.decodeStream(fileSource, null, opts)
                fileSource.channel.position(mark)
                opts
            } else {
                probeBounds(streamBytes!!)
            }
        } else {
            null
        }

        if (!hardware && bounds != null && isTallStripCandidate(bounds)) {
            val bytesForRegion = streamBytes ?: run {
                val fileSource = source as FileInputStream
                val mark = fileSource.channel.position()
                val read = readAllBytes(fileSource)
                try { fileSource.channel.position(mark) } catch (_: Exception) {}
                read
            }
            if (tryInitRegionDecoder(bytesForRegion, bounds)) {
                return
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val src = if (isFile) {
                ImageDecoder.createSource(
                    (source as FileInputStream).channel.map(
                        FileChannel.MapMode.READ_ONLY, 0,
                        source.available().toLong()
                    )
                )
            } else {
                ImageDecoder.createSource(streamBytes!!)
            }
            try {
                mObtainedDrawable = decodeWithImageDecoder(src, byteSize, bounds)
            } catch (e: DecodeException) {
                val fallbackStream = if (source is FileInputStream) {
                    val available = try { source.available() } catch (ex: Exception) { -1 }
                    if (available > 0) {
                        try { source.channel.position(0) } catch (ex: Exception) {
                            Analytics.recordException(ex)
                        }
                    }
                    source as InputStream
                } else {
                    ByteArrayInputStream(streamBytes!!)
                }
                mObtainedDrawable = decodeFallbackBitmapFactory(fallbackStream, byteSize, bounds, e)
            }
        } else {
            val decodeStream = if (isFile) source else ByteArrayInputStream(streamBytes!!)
            mObtainedDrawable = decodeLegacyStream(decodeStream, byteSize, bounds)
        }
    }

    private fun probeBounds(bytes: ByteArray): BitmapFactory.Options {
        return BitmapFactory.Options().apply { inJustDecodeBounds = true }.also {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it)
        }
    }

    private fun isTallStripCandidate(bounds: BitmapFactory.Options): Boolean {
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= TALL_STRIP_MIN_HEIGHT || h < w * TALL_STRIP_MIN_RATIO) {
            return false
        }
        val mime = bounds.outMimeType
        return mime != "image/gif"
    }

    private fun isAnimatedWebp(bytes: ByteArray): Boolean {
        if (bytes.size < 21) return false
        // RIFF....WEBPVP8X -> flags byte at offset 20, bit 1 (0x02) = animation
        return bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte() &&
            bytes[12] == 'V'.code.toByte() && bytes[13] == 'P'.code.toByte() &&
            bytes[14] == '8'.code.toByte() && bytes[15] == 'X'.code.toByte() &&
            (bytes[20].toInt() and 0x02) != 0
    }

    private fun tryInitRegionDecoder(bytes: ByteArray, bounds: BitmapFactory.Options): Boolean {
        if (!isTallStripCandidate(bounds)) {
            return false
        }
        if (bounds.outMimeType == "image/webp" && isAnimatedWebp(bytes)) {
            return false
        }
        return try {
            val decoder = BitmapRegionDecoder.newInstance(bytes, 0, bytes.size, false) ?: return false
            mOrigWidth = bounds.outWidth
            mOrigHeight = bounds.outHeight
            val safeScreenWidth = screenWidth.coerceAtLeast(1)
            val widthRatio = mOrigWidth / safeScreenWidth
            val densityScale = (screenDensity / 160f).coerceAtLeast(1f)
            val rawSample = (widthRatio / densityScale).toInt().coerceAtLeast(1)
            mRegionSampleSize = if (rawSample >= 2) Integer.highestOneBit(rawSample) else 1
            mRegionOpaque = bounds.outMimeType == "image/jpeg"

            val cache = object : LruCache<Int, Bitmap>(MAX_CACHED_STRIPS) {
                override fun entryRemoved(evicted: Boolean, key: Int?, oldValue: Bitmap?, newValue: Bitmap?) {
                    // 注意：不在此处直接 recycle，由 GC 或 Image.recycle() 统一回收，避免正在 texImage 读取时被释放
                }
            }

            // 在后台解码线程中预解码第 0 段，确保首屏立即显示并确认透明通道属性
            mRegionDecoder = decoder
            mStripCache = cache
            val firstStrip = decodeStripLocked(decoder, 0)
            if (firstStrip == null) {
                mRegionDecoder = null
                mStripCache = null
                try { decoder.recycle() } catch (_: Throwable) {}
                return false
            }
            if (!mRegionOpaque) {
                mRegionOpaque = !firstStrip.hasAlpha()
            }
            cache.put(0, firstStrip)
            // 首屏第 0 段就绪后，立即后台预解第 1 段，避免刚向下滑动时命中同步解码
            if (mOrigHeight > STRIP_HEIGHT * mRegionSampleSize) {
                prepareRegionAsync(STRIP_HEIGHT, STRIP_HEIGHT) {}
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun decodeStripLocked(decoder: BitmapRegionDecoder, stripIndex: Int): Bitmap? {
        if (mRecycledFlag || decoder.isRecycled) return null
        val bounds = computeStripPixelRange(stripIndex, mOrigHeight, mRegionSampleSize) ?: return null
        val rect = Rect(0, bounds[0], mOrigWidth, bounds[1])
        val opts = BitmapFactory.Options().apply {
            inSampleSize = mRegionSampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return try {
            decoder.decodeRegion(rect, opts)
        } catch (_: Throwable) {
            null
        }
    }

    private fun getOrDecodeStrip(stripIndex: Int): Pair<Bitmap, Int>? {
        val actualStartY = max(0, stripIndex * STRIP_HEIGHT - STRIP_OVERLAP)
        synchronized(mCacheLock) {
            if (mRecycledFlag) return null
            val cached = mStripCache?.get(stripIndex)
            if (cached != null && !cached.isRecycled) {
                return Pair(cached, actualStartY)
            }
        }
        synchronized(mDecodeLock) {
            if (mRecycledFlag) return null
            synchronized(mCacheLock) {
                val cached = mStripCache?.get(stripIndex)
                if (cached != null && !cached.isRecycled) {
                    return Pair(cached, actualStartY)
                }
            }
            val decoder = mRegionDecoder ?: return null
            val bmp = decodeStripLocked(decoder, stripIndex) ?: return null
            synchronized(mCacheLock) {
                if (mRecycledFlag) {
                    bmp.recycle()
                    return null
                }
                mStripCache?.put(stripIndex, bmp)
            }
            return Pair(bmp, actualStartY)
        }
    }

    /**
     * 检查目标纵向区域对应的条带是否已在内存中就绪（微秒级非阻塞检查）。
     */
    fun isRegionReady(offsetY: Int, reqHeight: Int): Boolean {
        val decoder = mRegionDecoder ?: return true
        if (mRecycledFlag || decoder.isRecycled) return false
        val stripIdx = stripIndexForTile(offsetY, reqHeight, height)
        synchronized(mCacheLock) {
            val bmp = mStripCache?.get(stripIdx)
            return bmp != null && !bmp.isRecycled
        }
    }

    /**
     * 后台异步预解码指定区域的条带，避免在 GL 渲染线程阻塞解码。
     */
    fun prepareRegionAsync(offsetY: Int, reqHeight: Int, onReady: Runnable) {
        if (mRegionDecoder == null || mRecycledFlag) return
        val stripIdx = stripIndexForTile(offsetY, reqHeight, height)
        synchronized(mCacheLock) {
            val cached = mStripCache?.get(stripIdx)
            if (cached != null && !cached.isRecycled) {
                onReady.run()
                return
            }
        }
        var shouldSubmit = false
        val listeners: MutableList<() -> Unit>
        synchronized(mInFlightStrips) {
            val existing = mInFlightStrips[stripIdx]
            if (existing == null) {
                listeners = mutableListOf()
                mInFlightStrips[stripIdx] = listeners
                shouldSubmit = true
            } else {
                listeners = existing
            }
            listeners.add { onReady.run() }
        }
        if (shouldSubmit) {
            REGION_DECODE_EXECUTOR.execute {
                try {
                    getOrDecodeStrip(stripIdx)
                } finally {
                    val pending = synchronized(mInFlightStrips) {
                        mInFlightStrips.remove(stripIdx)
                    }
                    if (pending != null) {
                        for (cb in pending) {
                            cb()
                        }
                    }
                }
            }
        }
    }

    /**
     * 预先异步解码给定 Y 范围内的可见条带及前瞻缓冲条带（区间未变化时零锁直接返回）。
     */
    fun prefetchVisibleRange(topY: Int, bottomY: Int) {
        if (mRegionDecoder == null || mRecycledFlag) return
        val clampedTop = topY.coerceIn(0, max(0, height - 1))
        val clampedBottom = bottomY.coerceIn(clampedTop, height)
        val maxStrip = max(0, (height - 1) / STRIP_HEIGHT)
        val firstStrip = max(0, (clampedTop / STRIP_HEIGHT) - 1)
        val lastStrip = min(maxStrip, (clampedBottom / STRIP_HEIGHT) + 2)
        val key = (firstStrip.toLong() shl 32) or (lastStrip.toLong() and 0xFFFFFFFFL)
        if (key == mLastPrefetchKey) {
            return
        }
        mLastPrefetchKey = key
        for (s in firstStrip..lastStrip) {
            synchronized(mCacheLock) {
                val bmp = mStripCache?.get(s)
                if (bmp != null && !bmp.isRecycled) continue
            }
            prepareRegionAsync(s * STRIP_HEIGHT, STRIP_HEIGHT) {}
        }
    }

    private fun computeSimpleSize(byteSize: Int, bounds: BitmapFactory.Options?): Int? {
        if (byteSize <= 10485760) return null
        val safeScreenHeight = screenHeight.coerceAtLeast(1)
        return if (bounds != null && bounds.outHeight > safeScreenHeight) {
            byteSize / 10485760 + 1
        } else if (bounds == null) {
            byteSize / 10485760 + 1
        } else {
            null
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.P)
    private fun decodeWithImageDecoder(
        src: Source,
        byteSize: Int,
        bounds: BitmapFactory.Options? = null,
    ): Drawable {
        val simpleSize = computeSimpleSize(byteSize, bounds)
        return ImageDecoder.decodeDrawable(src) { decoder: ImageDecoder, info: ImageInfo, _: Source ->
            decoder.allocator = if (hardware) ALLOCATOR_DEFAULT else ALLOCATOR_SOFTWARE
            val safeScreenWidth = screenWidth.coerceAtLeast(1)
            val safeScreenHeight = screenHeight.coerceAtLeast(1)
            val aspectRatio = info.size.height.toFloat() / info.size.width
            val baseSampleSize = min(
                info.size.width / safeScreenWidth,
                info.size.height / safeScreenHeight
            ).coerceAtLeast(1)
            val densityScale = screenDensity / 160f
            val fileSample = if (info.size.height > safeScreenHeight) (simpleSize ?: 1) else 1
            val finalSampleSize = when {
                aspectRatio > 8 || aspectRatio < 0.25 -> {
                    val adjustedBase = (baseSampleSize / densityScale).coerceAtLeast(1f)
                    max(adjustedBase.toInt(), fileSample)
                }
                else -> max(baseSampleSize, fileSample)
            }
            decoder.setTargetSampleSize(finalSampleSize)
        }
    }

    private fun decodeFallbackBitmapFactory(
        fallbackStream: InputStream,
        byteSize: Int,
        bounds: BitmapFactory.Options?,
        cause: DecodeException,
    ): Drawable {
        val simpleSize = computeSimpleSize(byteSize, bounds)
        try {
            val result = if (simpleSize != null) {
                val option = BitmapFactory.Options().apply {
                    inSampleSize = simpleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val bitmap = BitmapFactory.decodeStream(fallbackStream, null, option)
                    ?: throw IllegalArgumentException("BitmapFactory.decodeStream 回退解码返回空")
                bitmap.toDrawable(EhApplication.getInstance().resources)
            } else {
                BitmapDrawable.createFromStream(fallbackStream, null)
                    ?: throw IllegalArgumentException("BitmapDrawable.createFromStream 回退解码返回空")
            }
            return result
        } catch (fallbackException: Exception) {
            fallbackException.initCause(cause)
            Analytics.recordException(fallbackException)
            throw fallbackException
        }
    }

    private fun decodeLegacyStream(
        decodeStream: InputStream,
        byteSize: Int,
        bounds: BitmapFactory.Options?,
    ): Drawable {
        val simpleSize = computeSimpleSize(byteSize, bounds)
        return if (simpleSize != null) {
            val option = BitmapFactory.Options().apply {
                inSampleSize = simpleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bitmap = BitmapFactory.decodeStream(decodeStream, null, option)
                ?: throw IllegalArgumentException("BitmapFactory.decodeStream 返回空")
            BitmapDrawable(EhApplication.getInstance().resources, bitmap)
        } else {
            BitmapDrawable.createFromStream(decodeStream, null)
                ?: throw IllegalArgumentException("BitmapDrawable.createFromStream 返回空")
        }
    }

    private var started = false

    @Synchronized
    fun recycle() {
        if (mRecycledFlag) return
        mRecycledFlag = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            if (mObtainedDrawable is AnimatedImageDrawable) {
                (mObtainedDrawable as AnimatedImageDrawable?)?.stop()
            }
        }
        if (mObtainedDrawable is BitmapDrawable) {
            (mObtainedDrawable as BitmapDrawable?)?.bitmap?.recycle()
        }
        mObtainedDrawable?.callback = null
        mObtainedDrawable = null
        mBitmap?.recycle()
        mBitmap = null

        synchronized(mDecodeLock) {
            synchronized(mInFlightStrips) {
                mInFlightStrips.clear()
            }
            synchronized(mRecycleGuard) {
                synchronized(mCacheLock) {
                    mStripCache?.let { cache ->
                        val snapshot = cache.snapshot()
                        cache.evictAll()
                        for (bmp in snapshot.values) {
                            if (!bmp.isRecycled) {
                                bmp.recycle()
                            }
                        }
                    }
                    mStripCache = null
                }
            }
            mRegionDecoder?.let { dec ->
                if (!dec.isRecycled) {
                    try { dec.recycle() } catch (_: Throwable) {}
                }
            }
            mRegionDecoder = null
        }

        onRelease()
    }

    private fun prepareBitmap() {
        if (mBitmap != null) return
        mBitmap = createBitmap(width, height)
    }

    private fun updateBitmap() {
        prepareBitmap()
        mObtainedDrawable!!.draw(Canvas(mBitmap!!))
    }

    @Synchronized
    fun obtain(): Boolean {
        return if (isRecycled) {
            false
        } else {
            ++mReferences
            true
        }
    }

    @Synchronized
    fun release() {
        --mReferences
        if (mReferences <= 0 && isRecycled) {
            recycle()
        }
    }

    fun getDrawable(): Drawable {
        check(obtain()) { "Recycled!" }
        return mObtainedDrawable as Drawable
    }

    @JvmOverloads
    fun texImage(
        init: Boolean,
        offsetX: Int,
        offsetY: Int,
        copyWidth: Int,
        copyHeight: Int,
        texWidth: Int = copyWidth,
        texHeight: Int = copyHeight,
    ): Boolean {
        check(!hardware) { "Hardware buffer cannot be used in glgallery" }
        try {
            if (mRegionDecoder != null) {
                val stripIdx = stripIndexForTile(offsetY, copyHeight, this.height)
                val pair = getOrDecodeStrip(stripIdx) ?: return false
                val stripBmp = pair.first
                val stripStartY = pair.second
                synchronized(mRecycleGuard) {
                    if (stripBmp.isRecycled || mRecycledFlag) {
                        return false
                    }
                    val uploadBmp = ensureArgb8888(stripBmp)
                    try {
                        nativeTexImage(
                            uploadBmp,
                            init,
                            offsetX,
                            offsetY - stripStartY,
                            copyWidth,
                            copyHeight,
                            texWidth,
                            texHeight,
                        )
                    } finally {
                        if (uploadBmp !== stripBmp) {
                            uploadBmp.recycle()
                        }
                    }
                    return true
                }
            }

            val bitmap: Bitmap = if (animated) {
                updateBitmap()
                mBitmap ?: return false
            } else {
                val drawable = mObtainedDrawable ?: return false
                if (drawable is BitmapDrawable) {
                    drawable.bitmap ?: return false
                } else {
                    val stickerBitmap = createBitmap(
                        drawable.intrinsicWidth,
                        drawable.intrinsicHeight
                    )
                    val canvas = Canvas(stickerBitmap)
                    drawable.setBounds(0, 0, stickerBitmap.width, stickerBitmap.height)
                    drawable.draw(canvas)
                    stickerBitmap
                }
            }
            if (bitmap.isRecycled) {
                return false
            }
            val uploadBmp = ensureArgb8888(bitmap)
            try {
                nativeTexImage(
                    uploadBmp,
                    init,
                    offsetX,
                    offsetY,
                    copyWidth,
                    copyHeight,
                    texWidth,
                    texHeight,
                )
            } finally {
                if (uploadBmp !== bitmap) {
                    uploadBmp.recycle()
                }
            }
            return true
        } catch (e: ClassCastException) {
            Analytics.recordException(e)
            return false
        }
    }

    private fun ensureArgb8888(bitmap: Bitmap): Bitmap {
        if (bitmap.config == Bitmap.Config.ARGB_8888) {
            return bitmap
        }
        return bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: bitmap
    }

    fun start() {
        if (!started) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                (mObtainedDrawable as AnimatedImageDrawable?)?.start()
            }
        }
    }

    val delay: Int
        get() {
            if (animated) return 10
            return 0
        }

    @get:SuppressWarnings("deprecation")
    val isOpaque: Boolean
        get() {
            if (mRegionDecoder != null) {
                return mRegionOpaque
            }
            return mObtainedDrawable?.opacity == PixelFormat.OPAQUE
        }

    companion object {
        // 每段条带高度对齐 4 * 508 = 2032，配合 STRIP_OVERLAP 像素重叠区，
        // 使高度 <= 508 的 Tile 含边界像素均落在单个条带内。
        internal const val STRIP_HEIGHT = 2032
        internal const val STRIP_OVERLAP = 8
        private const val MAX_CACHED_STRIPS = 5
        private const val TALL_STRIP_MIN_HEIGHT = 4096
        private const val TALL_STRIP_MIN_RATIO = 2

        private val REGION_DECODE_EXECUTOR = Executors.newFixedThreadPool(2) { r ->
            Thread(r, "ImageRegionDecoder").apply {
                isDaemon = true
                priority = Thread.NORM_PRIORITY
            }
        }

        var screenWidth: Int = 0
        var screenHeight: Int = 0
        var screenDensity: Int = 160

        @JvmStatic
        fun computeSampledDimension(origSize: Int, sampleSize: Int): Int {
            val safeSample = max(1, sampleSize)
            return max(1, origSize / safeSample)
        }

        @JvmStatic
        fun computeStripPixelRange(stripIndex: Int, origHeight: Int, sampleSize: Int): IntArray? {
            if (stripIndex < 0 || origHeight <= 0) return null
            val safeSample = max(1, sampleSize)
            val sampledH = computeSampledDimension(origHeight, safeSample)
            val sampledStartY = max(0, stripIndex * STRIP_HEIGHT - STRIP_OVERLAP)
            val sampledEndY = min(sampledH, (stripIndex + 1) * STRIP_HEIGHT + STRIP_OVERLAP)
            if (sampledStartY >= sampledEndY) return null
            val origTop = min(origHeight, sampledStartY * safeSample)
            val origBottom = min(origHeight, sampledEndY * safeSample)
            if (origTop >= origBottom) return null
            return intArrayOf(origTop, origBottom, sampledStartY, sampledEndY)
        }

        @JvmStatic
        fun stripIndexForTile(offsetY: Int, tileHeight: Int, imageHeight: Int): Int {
            val midY = (offsetY + tileHeight / 2).coerceIn(0, max(0, imageHeight - 1))
            return midY / STRIP_HEIGHT
        }

        private fun readAllBytes(source: InputStream): ByteArray {
            if (source is SizedInputStream) {
                val known = source.knownSize
                if (known in 1..Int.MAX_VALUE) {
                    val expected = known.toInt()
                    val buf = ByteArray(expected)
                    var offset = 0
                    while (offset < expected) {
                        val n = source.read(buf, offset, expected - offset)
                        if (n <= 0) break
                        offset += n
                    }
                    if (offset == expected) {
                        // 检查是否还有额外尾部字节（极少数 ZIP 条目 size 头不准的情况）
                        val extra = source.read()
                        if (extra == -1) {
                            return buf
                        }
                        val tail = ByteArrayOutputStream(expected + 8192)
                        tail.write(buf, 0, offset)
                        tail.write(extra)
                        val chunk = ByteArray(32768)
                        var len: Int
                        while (source.read(chunk).also { len = it } != -1) {
                            tail.write(chunk, 0, len)
                        }
                        return tail.toByteArray()
                    }
                    return buf.copyOf(offset)
                }
            }
            val buffer = ByteArrayOutputStream(32768)
            val chunk = ByteArray(32768)
            var len: Int
            while (source.read(chunk).also { len = it } != -1) {
                buffer.write(chunk, 0, len)
            }
            return buffer.toByteArray()
        }

        @JvmStatic
        fun initialize(ehApplication: EhApplication) {
            screenWidth = ehApplication.resources.displayMetrics.widthPixels
            screenHeight = ehApplication.resources.displayMetrics.heightPixels
            screenDensity = ehApplication.resources.displayMetrics.densityDpi
        }

        @JvmStatic
        fun decode(stream: FileInputStream, hardware: Boolean = true): Image? {
            try {
                return Image(stream, hardware = hardware)
            } catch (e: Exception) {
                e.printStackTrace()
                Analytics.recordException(e)
                return null
            }
        }

        @JvmStatic
        fun decode(inputStream: InputStream, hardware: Boolean = false): Image? {
            try {
                return Image(inputStream, hardware = hardware)
            } catch (e: Exception) {
                e.printStackTrace()
                Analytics.recordException(e)
                return null
            }
        }

        @JvmStatic
        @JvmOverloads
        fun decode(buffer: ByteBuffer, hardware: Boolean = false, onRelease: () -> Unit = {}): Image? {
            return try {
                Image(null, null, bufferSource = buffer, hardware = hardware, onRelease = onRelease)
            } catch (e: Exception) {
                e.printStackTrace()
                Analytics.recordException(e)
                null
            }
        }

        @JvmStatic
        fun decode(drawable: Drawable?, hardware: Boolean = true): Image? {
            try {
                return Image(null, drawable, hardware = hardware)
            } catch (e: Exception) {
                e.printStackTrace()
                Analytics.recordException(e)
                return null
            }
        }

        @JvmStatic
        fun create(bitmap: Bitmap): Image? {
            try {
                return Image(null, bitmap.toDrawable(Resources.getSystem()), hardware = false)
            } catch (e: Exception) {
                e.printStackTrace()
                return null
            }
        }

        @JvmStatic
        private external fun nativeRender(
            bitmap: Bitmap,
            srcX: Int, srcY: Int, dst: Bitmap, dstX: Int, dstY: Int,
            width: Int, height: Int,
        )

        @JvmStatic
        private external fun nativeTexImage(
            bitmap: Bitmap,
            init: Boolean,
            offsetX: Int,
            offsetY: Int,
            copyWidth: Int,
            copyHeight: Int,
            texWidth: Int,
            texHeight: Int,
        )
    }
}
