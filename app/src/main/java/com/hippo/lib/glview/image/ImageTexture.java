/*
 * Copyright (C) 2015 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.hippo.lib.glview.image;

import android.graphics.RectF;
import android.graphics.drawable.Animatable;
import android.os.Process;
import android.os.SystemClock;

import androidx.annotation.IntDef;
import androidx.annotation.NonNull;

import com.hippo.lib.glview.annotation.RenderThread;
import com.hippo.lib.glview.glrenderer.GLCanvas;
import com.hippo.lib.glview.glrenderer.NativeTexture;
import com.hippo.lib.glview.glrenderer.Texture;
import com.hippo.lib.glview.view.GLRoot;
import com.hippo.lib.yorozuya.thread.InfiniteThreadExecutor;
import com.hippo.lib.yorozuya.thread.PVLock;
import com.hippo.lib.yorozuya.thread.PriorityThreadFactory;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedList;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

//public class ImageTexture implements Texture, Animatable {
//
//    private static final int TILE_SMALL = 0;
//    private static final int TILE_LARGE = 1;
//    private static final int SMALL_CONTENT_SIZE = 254;
//    private static final int SMALL_BORDER_SIZE = 1;
//    private static final int SMALL_TILE_SIZE = SMALL_CONTENT_SIZE + 2 * SMALL_BORDER_SIZE;
//    private static final int LARGE_CONTENT_SIZE = SMALL_CONTENT_SIZE * 2;
//    private static final int LARGE_BORDER_SIZE = SMALL_BORDER_SIZE * 2;
//    private static final int LARGE_TILE_SIZE = LARGE_CONTENT_SIZE + 2 * LARGE_BORDER_SIZE;
//    private static final int INIT_CAPACITY = 8;
//    // We are targeting at 60fps, so we have 16ms for each frame.
//    // In this 16ms, we use about 4~8 ms to upload tiles.
//    private static final long UPLOAD_TILE_LIMIT = 4; // ms
//    private static final Executor sThreadExecutor;
//    private static final PVLock sPVLock;
//    private static final Object sFreeTileLock = new Object();
//    private static Tile sSmallFreeTileHead = null;
//    private static Tile sLargeFreeTileHead = null;
//
//    static {
//        sThreadExecutor = new InfiniteThreadExecutor(10 * 1000, new LinkedList<Runnable>(),
//                new PriorityThreadFactory("ImageTexture$AnimateTask", Process.THREAD_PRIORITY_BACKGROUND));
//        sPVLock = new PVLock(3);
//    }
//
//    private final ImageWrapper mImage;
//    private final Tile[] mTiles;  // Can be modified in different threads.
//    private final int mWidth;
//    // Should be protected by "synchronized."
//    private final int mHeight;
//    private final boolean mOpaque;
//    private final RectF mSrcRect = new RectF();
//    private final RectF mDestRect = new RectF();
//    private final AtomicBoolean mRunning = new AtomicBoolean();
//    private final AtomicBoolean mRequestAnimation = new AtomicBoolean();
//    private final AtomicBoolean mFrameDirty = new AtomicBoolean();
//    private final AtomicBoolean mNeedRelease = new AtomicBoolean();
//    private final AtomicBoolean mReleased = new AtomicBoolean();
//    private int mUploadIndex = 0;
//    private boolean mImageBusy = false;
//    private Runnable mAnimateRunnable = null;
//
//    private WeakReference<Callback> mCallback;
//
//    /**
//     * Call {@link ImageWrapper#obtain()} first
//     */
//    public ImageTexture(@NonNull ImageWrapper image) {
//        mImage = image;
//        int width = mWidth = image.getWidth();
//        int height = mHeight = image.getHeight();
//        boolean opaque = mOpaque = image.isOpaque();
//        ArrayList<Tile> list = new ArrayList<>();
//
//        for (int x = 0; x < width; x += LARGE_CONTENT_SIZE) {
//            for (int y = 0; y < height; y += LARGE_CONTENT_SIZE) {
//                int w = Math.min(LARGE_CONTENT_SIZE, width - x);
//                int h = Math.min(LARGE_CONTENT_SIZE, height - y);
//
//                if (w <= SMALL_CONTENT_SIZE) {
//                    Tile tile = obtainSmallTile();
//                    tile.offsetX = x;
//                    tile.offsetY = y;
//                    tile.image = image;
//                    tile.setSize(TILE_SMALL, w, Math.min(SMALL_CONTENT_SIZE, h));
//                    tile.setOpaque(opaque);
//                    list.add(tile);
//
//                    int nextHeight = h - SMALL_CONTENT_SIZE;
//                    if (nextHeight > 0) {
//                        Tile nextTile = obtainSmallTile();
//                        nextTile.offsetX = x;
//                        nextTile.offsetY = y + SMALL_CONTENT_SIZE;
//                        nextTile.image = image;
//                        nextTile.setSize(TILE_SMALL, w, nextHeight);
//                        nextTile.setOpaque(opaque);
//                        list.add(nextTile);
//                    }
//                } else if (h <= SMALL_CONTENT_SIZE) {
//                    Tile tile = obtainSmallTile();
//                    tile.offsetX = x;
//                    tile.offsetY = y;
//                    tile.image = image;
//                    tile.setSize(TILE_SMALL, Math.min(SMALL_CONTENT_SIZE, w), h);
//                    tile.setOpaque(opaque);
//                    list.add(tile);
//
//                    int nextWidth = w - SMALL_CONTENT_SIZE;
//                    if (nextWidth > 0) {
//                        Tile nextTile = obtainSmallTile();
//                        nextTile.offsetX = x + SMALL_CONTENT_SIZE;
//                        nextTile.offsetY = y;
//                        nextTile.image = image;
//                        nextTile.setSize(TILE_SMALL, nextWidth, h);
//                        nextTile.setOpaque(opaque);
//                        list.add(nextTile);
//                    }
//                } else {
//                    Tile tile = obtainLargeTile();
//                    tile.offsetX = x;
//                    tile.offsetY = y;
//                    tile.image = image;
//                    tile.setSize(TILE_LARGE, w, h);
//                    tile.setOpaque(opaque);
//                    list.add(tile);
//                }
//            }
//        }
//
//        mTiles = list.toArray(new Tile[list.size()]);
//    }
//
//    private static Tile obtainSmallTile() {
//        synchronized (sFreeTileLock) {
//            Tile result = sSmallFreeTileHead;
//            if (result == null) {
//                return new Tile();
//            } else {
//                sSmallFreeTileHead = result.nextFreeTile;
//                result.nextFreeTile = null;
//            }
//            return result;
//        }
//    }
//
//    private static Tile obtainLargeTile() {
//        synchronized (sFreeTileLock) {
//            Tile result = sLargeFreeTileHead;
//            if (result == null) {
//                return new Tile();
//            } else {
//                sLargeFreeTileHead = result.nextFreeTile;
//                result.nextFreeTile = null;
//            }
//            return result;
//        }
//    }
//
//    // We want to draw the "source" on the "target".
//    // This method is to find the "output" rectangle which is
//    // the corresponding area of the "src".
//    //                                   (x,y)  target
//    // (x0,y0)  source                     +---------------+
//    //    +----------+                     |               |
//    //    | src      |                     | output        |
//    //    | +--+     |    linear map       | +----+        |
//    //    | +--+     |    ---------->      | |    |        |
//    //    |          | by (scaleX, scaleY) | +----+        |
//    //    +----------+                     |               |
//    //      Texture                        +---------------+
//    //                                          Canvas
//    private static void mapRect(RectF output,
//                                RectF src, float x0, float y0, float x, float y, float scaleX,
//                                float scaleY) {
//        output.set(x + (src.left - x0) * scaleX,
//                y + (src.top - y0) * scaleY,
//                x + (src.right - x0) * scaleX,
//                y + (src.bottom - y0) * scaleY);
//    }
//
//    public Callback getCallback() {
//        if (mCallback != null) {
//            return mCallback.get();
//        }
//        return null;
//    }
//
//    public final void setCallback(Callback cb) {
//        mCallback = new WeakReference<>(cb);
//    }
//
//    public void invalidateSelf() {
//        final Callback callback = getCallback();
//        if (callback != null) {
//            callback.invalidateImageTexture(this);
//        }
//    }
//
//    @Override
//    public void start() {
//        synchronized (mImage) {
//            if (!mImageBusy) {
//                mImageBusy = true;
//            } else {
//                mRequestAnimation.lazySet(true);
//                return;
//            }
//        }
//
////        boolean end = mReleased.get() || mImage.isImageRecycled() || mNeedRelease.get() ||
////                (!mImage.getAnimated()) || mRunning.get();
//        boolean end = mReleased.get() || mNeedRelease.get() ||
//                (mImage.isCompleted() && mImage.getFrameCount() <= 1) || mRunning.get();
//
//        synchronized (mImage) {
//            mImageBusy = false;
//        }
//
//        if (end) {
//            return;
//        }
//
//        mRunning.lazySet(true);
//
//        synchronized (mImage) {
//            if (mAnimateRunnable == null) {
//                Runnable runnable = new AnimateRunnable();
//                mAnimateRunnable = runnable;
//                sThreadExecutor.execute(runnable);
//            }
//        }
//    }
//
//    @Override
//    public void stop() {
//        mRunning.lazySet(false);
//        mRequestAnimation.lazySet(false);
//    }
//
//    @Override
//    public boolean isRunning() {
//        return mRunning.get();
//    }
//
//    private boolean uploadNextTile(GLCanvas canvas) {
//        if (mUploadIndex == mTiles.length) return true;
//
//        synchronized (mTiles) {
//            Tile next = mTiles[mUploadIndex++];
//
//            // Make sure tile has not already been recycled by the time
//            // this is called (race condition in onGLIdle)
//            if (next.image != null) {
//                boolean hasBeenLoad = next.isLoaded();
//                next.updateContent(canvas);
//
//                // It will take some time for a texture to be drawn for the first
//                // time. When scrolling, we need to draw several tiles on the screen
//                // at the same time. It may cause a UI jank even these textures has
//                // been uploaded.
//                if (!hasBeenLoad) next.draw(canvas, 0, 0);
//            }
//        }
//        return mUploadIndex == mTiles.length;
//    }
//
//    @Override
//    public int getWidth() {
//        return mWidth;
//    }
//
//    @Override
//    public int getHeight() {
//        return mHeight;
//    }
//
//    @RenderThread
//    private void syncFrame() {
//        if (mFrameDirty.getAndSet(false)) {
//            // invalid tiles
//            for (Tile tile : mTiles) {
//                tile.invalidateContent();
//            }
//        }
//    }
//
//    @Override
//    public void draw(GLCanvas canvas, int x, int y) {
//        draw(canvas, x, y, mWidth, mHeight);
//    }
//
//    // Draws the texture on to the specified rectangle.
//    @Override
//    public void draw(GLCanvas canvas, int x, int y, int w, int h) {
//        RectF src = mSrcRect;
//        RectF dest = mDestRect;
//        float scaleX = (float) w / mWidth;
//        float scaleY = (float) h / mHeight;
//
//        syncFrame();
//        for (Tile t : mTiles) {
//            src.set(0, 0, t.contentWidth, t.contentHeight);
//            src.offset(t.offsetX, t.offsetY);
//            mapRect(dest, src, 0, 0, x, y, scaleX, scaleY);
//            src.offset(t.borderSize - t.offsetX, t.borderSize - t.offsetY);
//            canvas.drawTexture(t, src, dest);
//        }
//    }
//
//    // Draws a sub region of this texture on to the specified rectangle.
//    @Override
//    public void draw(GLCanvas canvas, RectF source, RectF target) {
//        RectF src = mSrcRect;
//        RectF dest = mDestRect;
//        float x0 = source.left;
//        float y0 = source.top;
//        float x = target.left;
//        float y = target.top;
//        float scaleX = target.width() / source.width();
//        float scaleY = target.height() / source.height();
//
//        syncFrame();
//        for (Tile t : mTiles) {
//            src.set(0, 0, t.contentWidth, t.contentHeight);
//            src.offset(t.offsetX, t.offsetY);
//            if (!src.intersect(source)) {
//                continue;
//            }
//            mapRect(dest, src, x0, y0, x, y, scaleX, scaleY);
//            src.offset(t.borderSize - t.offsetX, t.borderSize - t.offsetY);
//            canvas.drawTexture(t, src, dest);
//        }
//    }
//
//    // Draws a mixed color of this texture and a specified color onto the
//    // a rectangle. The used color is: from * (1 - ratio) + to * ratio.
//    public void drawMixed(GLCanvas canvas, int color, float ratio,
//                          int x, int y, int width, int height) {
//        RectF src = mSrcRect;
//        RectF dest = mDestRect;
//        float scaleX = (float) width / mWidth;
//        float scaleY = (float) height / mHeight;
//
//        syncFrame();
//        for (Tile t : mTiles) {
//            src.set(0, 0, t.contentWidth, t.contentHeight);
//            src.offset(t.offsetX, t.offsetY);
//            mapRect(dest, src, 0, 0, x, y, scaleX, scaleY);
//            src.offset(t.borderSize - t.offsetX, t.borderSize - t.offsetY);
//            canvas.drawMixed(t, color, ratio, src, dest);
//        }
//    }
//
//    public void drawMixed(GLCanvas canvas, int color, float ratio,
//                          RectF source, RectF target) {
//        RectF src = mSrcRect;
//        RectF dest = mDestRect;
//        float x0 = source.left;
//        float y0 = source.top;
//        float x = target.left;
//        float y = target.top;
//        float scaleX = target.width() / source.width();
//        float scaleY = target.height() / source.height();
//
//        syncFrame();
//        for (Tile t : mTiles) {
//            src.set(0, 0, t.contentWidth, t.contentHeight);
//            src.offset(t.offsetX, t.offsetY);
//            if (!src.intersect(source)) {
//                continue;
//            }
//            mapRect(dest, src, x0, y0, x, y, scaleX, scaleY);
//            src.offset(t.borderSize - t.offsetX, t.borderSize - t.offsetY);
//            canvas.drawMixed(t, color, ratio, src, dest);
//        }
//    }
//
//    @Override
//    public boolean isOpaque() {
//        return mOpaque;
//    }
//
//    public boolean isReady() {
//        return mUploadIndex == mTiles.length;
//    }
//
//    public void recycle() {
//        mRunning.lazySet(false);
//
//        for (Tile mTile : mTiles) {
//            mTile.free();
//        }
//
//        boolean releaseNow;
//
//        synchronized (mImage) {
//            if (!mImageBusy) {
//                releaseNow = true;
//                mImageBusy = true;
//            } else {
//                releaseNow = false;
//                mNeedRelease.lazySet(true);
//            }
//        }
//
//        if (releaseNow) {
//            if (!mReleased.get()) {
//                mImage.release();
//                mReleased.lazySet(true);
//            }
//            synchronized (mImage) {
//                mImageBusy = false;
//            }
//        }
//    }
//
//    @IntDef({TILE_SMALL, TILE_LARGE})
//    @Retention(RetentionPolicy.SOURCE)
//    private @interface TileType {
//    }
//
//    public interface Callback {
//        void invalidateImageTexture(ImageTexture who);
//    }
//
//    public static class Uploader implements GLRoot.OnGLIdleListener {
//        private final ArrayDeque<ImageTexture> mTextures =
//                new ArrayDeque<>(INIT_CAPACITY);
//
//        private final GLRoot mGlRoot;
//        private boolean mIsQueued = false;
//
//        public Uploader(GLRoot glRoot) {
//            mGlRoot = glRoot;
//        }
//
//        public synchronized void clear() {
//            mTextures.clear();
//        }
//
//        public synchronized void addTexture(ImageTexture t) {
//            if (t.isReady()) return;
//            mTextures.addLast(t);
//
//            if (mIsQueued) return;
//            mIsQueued = true;
//            mGlRoot.addOnGLIdleListener(this);
//        }
//
//        @Override
//        public boolean onGLIdle(GLCanvas canvas, boolean renderRequested) {
//            ArrayDeque<ImageTexture> deque = mTextures;
//            synchronized (this) {
//                long now = SystemClock.uptimeMillis();
//                long dueTime = now + UPLOAD_TILE_LIMIT;
//                while (now < dueTime && !deque.isEmpty()) {
//                    ImageTexture t = deque.peekFirst();
//                    if (t.uploadNextTile(canvas)) {
//                        deque.removeFirst();
//                        mGlRoot.requestRender();
//                    }
//                    now = SystemClock.uptimeMillis();
//                }
//                mIsQueued = !mTextures.isEmpty();
//
//                // return true to keep this listener in the queue
//                return mIsQueued;
//            }
//        }
//    }
//
//    private static class Tile extends NativeTexture {
//
//        public int offsetX;
//        public int offsetY;
//        public ImageWrapper image;
//        public Tile nextFreeTile;
//        public int contentWidth;
//        public int contentHeight;
//        public int borderSize;
//        @TileType
//        private int mTileType;
//
//        private static void freeSmallTile(Tile tile) {
//            tile.invalidate();
//            synchronized (sFreeTileLock) {
//                tile.nextFreeTile = sSmallFreeTileHead;
//                sSmallFreeTileHead = tile;
//            }
//        }
//
//        private static void freeLargeTile(Tile tile) {
//            tile.invalidate();
//            synchronized (sFreeTileLock) {
//                tile.nextFreeTile = sLargeFreeTileHead;
//                sLargeFreeTileHead = tile;
//            }
//        }
//
//        public void setSize(@TileType int tileType, int width, int height) {
//            mTileType = tileType;
//            int tileSize;
//            if (tileType == TILE_SMALL) {
//                borderSize = SMALL_BORDER_SIZE;
//                tileSize = SMALL_TILE_SIZE;
//            } else if (tileType == TILE_LARGE) {
//                borderSize = LARGE_BORDER_SIZE;
//                tileSize = LARGE_TILE_SIZE;
//            } else {
//                throw new IllegalStateException("Not support tile type: " + tileType);
//            }
//            contentWidth = width;
//            contentHeight = height;
//
//            mWidth = width + 2 * borderSize;
//            mHeight = height + 2 * borderSize;
//            mTextureWidth = tileSize;
//            mTextureHeight = tileSize;
//        }
//
//        @Override
//        protected void texImage(boolean init) {
//            if (image != null && !image.isRecycled()) {
//                int w, h;
//                if (init) {
//                    w = mTextureWidth;
//                    h = mTextureHeight;
//                } else {
//                    w = mWidth;
//                    h = mHeight;
//                }
//                image.texImage(init, offsetX - borderSize, offsetY - borderSize, w, h);
//            }
//        }
//
//        private void invalidate() {
//            invalidateContent();
//            image = null;
//        }
//
//        public void free() {
//            switch (mTileType) {
//                case TILE_SMALL:
//                    freeSmallTile(this);
//                    break;
//                case TILE_LARGE:
//                    freeLargeTile(this);
//                    break;
//                default:
//                    throw new IllegalStateException("Not support tile type: " + mTileType);
//            }
//        }
//    }
//
//    private class AnimateRunnable implements Runnable {
//
//        public void doRun() {
//            long lastTime = System.nanoTime();
//            long lastDelay = -1L;
//
//            synchronized (mImage) {
//                // Check released, image busy, Need release
//                if (mReleased.get() || mImage.isImageRecycled() || mImageBusy || mNeedRelease.get()) {
//                    mAnimateRunnable = null;
//                    return;
//                }
//                // Obtain image
//                mImageBusy = true;
//            }
//            if (!mImage.isCompleted()) {
//                try {
//                    sPVLock.p();
//                } catch (InterruptedException e) {
//                    // Ignore
//                }
//                if (!mNeedRelease.get()) {
//                    mImage.complete();
//                }
//                sPVLock.v();
//            }
//
//            int frameCount = mImage.getFrameCount();
//            synchronized (mImage) {
//                // Release image
//                mImageBusy = false;
//                // Check need release, frameCount <= 1
////                if (mNeedRelease.get() || !mImage.getAnimated()) {
//                // Check need release, frameCount <= 1
//                if (mNeedRelease.get() || frameCount <= 1) {
//                    mAnimateRunnable = null;
//                    return;
//                }
//            }
//
//            if (mRequestAnimation.get()) {
//                mRunning.lazySet(true);
//            }
//
//            for (; ; ) {
//                // Obtain
//                synchronized (mImage) {
//                    // Check released, image busy, Need release, not running
//                    if (mReleased.get() || mImage.isImageRecycled() || mImageBusy || mNeedRelease.get() || !mRunning.get()) {
//                        mAnimateRunnable = null;
//                        return;
//                    }
//                    // Obtain image
//                    mImageBusy = true;
//                }
//
////                mImage.start();
//                mImage.advance();
//                long delay = mImage.getDelay();
//                long time = System.nanoTime();
//                if (-1L != lastDelay) {
//                    delay -= (time - lastTime) / 1000000 - lastDelay;
//                }
//                lastTime = time;
//                lastDelay = delay;
//                mFrameDirty.lazySet(true);
//                invalidateSelf();
//
//                synchronized (mImage) {
//                    // Release image
//                    mImageBusy = false;
//                }
//
//                if (delay > 0) {
//                    try {
//                        Thread.sleep(delay);
//                    } catch (InterruptedException e) {
//                        // Ignore
//                    }
//                }
//            }
//        }
//
//        @Override
//        public void run() {
//            doRun();
//
//            while (mNeedRelease.get()) {
//                // Obtain
//                synchronized (mImage) {
//                    // Check released
//                    if (mReleased.get() || mImage.isImageRecycled()) {
//                        break;
//                    }
//                    // Check image busy
//                    if (mImageBusy) {
//                        // Image is busy, means it is recycling
//                        break;
//                    }
//                    // Obtain image
//                    mImageBusy = true;
//                }
//
//                if (!mReleased.get()) {
//                    mImage.release();
//                    mReleased.lazySet(true);
//                }
//
//                synchronized (mImage) {
//                    // Release image
//                    mImageBusy = false;
//                }
//            }
//        }
//    }
//}

public class ImageTexture implements Texture, Animatable {

    private static final int TILE_SMALL = 0;
    private static final int TILE_LARGE = 1;
    static final int SMALL_CONTENT_SIZE = 254;
    static final int SMALL_BORDER_SIZE = 1;
    static final int SMALL_TILE_SIZE = SMALL_CONTENT_SIZE + 2 * SMALL_BORDER_SIZE; // 256
    static final int LARGE_CONTENT_SIZE = SMALL_CONTENT_SIZE * 2; // 508
    static final int LARGE_BORDER_SIZE = SMALL_BORDER_SIZE * 2; // 2
    static final int LARGE_TILE_SIZE = LARGE_CONTENT_SIZE + 2 * LARGE_BORDER_SIZE; // 512
    private static final int INIT_CAPACITY = 8;
    // We are targeting at 60fps, so we have 16ms for each frame.
    // In this 16ms, we use about 6ms to upload visible + lookahead tiles.
    private static final long UPLOAD_TILE_LIMIT = 6; // ms
    private static final int UPLOAD_DONE = 0;
    private static final int UPLOAD_PROGRESS_VISIBLE = 1;
    private static final int UPLOAD_PROGRESS_PREFETCH = 2;
    private static final int UPLOAD_WAITING_DECODE = 3;
    private static final Executor sThreadExecutor;
    private static final PVLock sPVLock;
    private static final Object sFreeTileLock = new Object();
    private static Tile sSmallFreeTileHead = null;
    private static Tile sLargeFreeTileHead = null;

    static {
        sThreadExecutor = new InfiniteThreadExecutor(10 * 1000, new LinkedList<Runnable>(),
                new PriorityThreadFactory("ImageTexture$AnimateTask", Process.THREAD_PRIORITY_BACKGROUND));
        sPVLock = new PVLock(3);
    }

    private final ImageWrapper mImage;
    private final Tile[] mTiles;  // Can be modified in different threads.
    private final boolean[] mTileUploaded;
    private final int mWidth;
    // Should be protected by "synchronized."
    private final int mHeight;
    private final boolean mOpaque;
    private final RectF mSrcRect = new RectF();
    private final RectF mDestRect = new RectF();
    private final AtomicBoolean mRunning = new AtomicBoolean();
    private final AtomicBoolean mRequestAnimation = new AtomicBoolean();
    private final AtomicBoolean mFrameDirty = new AtomicBoolean();
    private final AtomicBoolean mNeedRelease = new AtomicBoolean();
    private final AtomicBoolean mReleased = new AtomicBoolean();
    private int mUploadedCount = 0;
    private volatile float mVisibleTop = -1f;
    private volatile float mVisibleBottom = -1f;
    private volatile boolean mHasVisibleRect = false;
    private volatile WeakReference<Uploader> mUploaderRef = null;
    private boolean mImageBusy = false;
    private Runnable mAnimateRunnable = null;

    private WeakReference<Callback> mCallback;

    static final class TileSpec {
        @TileType
        final int tileType;
        final int offsetX;
        final int offsetY;
        final int width;
        final int height;
        final int borderSize;
        final int tileSize;

        TileSpec(@TileType int tileType, int offsetX, int offsetY, int width, int height) {
            this.tileType = tileType;
            this.offsetX = offsetX;
            this.offsetY = offsetY;
            this.width = width;
            this.height = height;
            if (tileType == TILE_SMALL) {
                this.borderSize = SMALL_BORDER_SIZE;
                this.tileSize = SMALL_TILE_SIZE;
            } else {
                this.borderSize = LARGE_BORDER_SIZE;
                this.tileSize = LARGE_TILE_SIZE;
            }
        }
    }

    static ArrayList<TileSpec> buildTileSpecs(int width, int height) {
        ArrayList<TileSpec> list = new ArrayList<>();
        for (int x = 0; x < width; x += LARGE_CONTENT_SIZE) {
            for (int y = 0; y < height; y += LARGE_CONTENT_SIZE) {
                int w = Math.min(LARGE_CONTENT_SIZE, width - x);
                int h = Math.min(LARGE_CONTENT_SIZE, height - y);

                if (w <= SMALL_CONTENT_SIZE) {
                    list.add(new TileSpec(TILE_SMALL, x, y, w, Math.min(SMALL_CONTENT_SIZE, h)));
                    int nextHeight = h - SMALL_CONTENT_SIZE;
                    if (nextHeight > 0) {
                        list.add(new TileSpec(TILE_SMALL, x, y + SMALL_CONTENT_SIZE, w, nextHeight));
                    }
                } else if (h <= SMALL_CONTENT_SIZE) {
                    list.add(new TileSpec(TILE_SMALL, x, y, Math.min(SMALL_CONTENT_SIZE, w), h));
                    int nextWidth = w - SMALL_CONTENT_SIZE;
                    if (nextWidth > 0) {
                        list.add(new TileSpec(TILE_SMALL, x + SMALL_CONTENT_SIZE, y, nextWidth, h));
                    }
                } else {
                    list.add(new TileSpec(TILE_LARGE, x, y, w, h));
                }
            }
        }
        return list;
    }

    /**
     * Call {@link ImageWrapper#obtain()} first
     */
    public ImageTexture(@NonNull ImageWrapper image) {
        mImage = image;
        int width = mWidth = image.getWidth();
        int height = mHeight = image.getHeight();
        boolean opaque = mOpaque = image.isOpaque();
        ArrayList<TileSpec> specs = buildTileSpecs(width, height);
        Tile[] tiles = new Tile[specs.size()];

        for (int i = 0; i < specs.size(); i++) {
            TileSpec spec = specs.get(i);
            Tile tile = spec.tileType == TILE_SMALL ? obtainSmallTile() : obtainLargeTile();
            tile.offsetX = spec.offsetX;
            tile.offsetY = spec.offsetY;
            tile.image = image;
            tile.setSize(spec.tileType, spec.width, spec.height);
            tile.setOpaque(opaque);
            tiles[i] = tile;
        }

        mTiles = tiles;
        mTileUploaded = new boolean[mTiles.length];
    }

    public void setVisibleRange(float top, float bottom, boolean visible) {
        mVisibleTop = top;
        mVisibleBottom = bottom;
        mHasVisibleRect = visible;
        if (visible && !mReleased.get()) {
            mImage.prefetchVisibleRange((int) top, (int) bottom);
        }
    }

    public boolean isVisibleOnScreen() {
        return mHasVisibleRect;
    }

    private static Tile obtainSmallTile() {
        synchronized (sFreeTileLock) {
            Tile result = sSmallFreeTileHead;
            if (result == null) {
                return new Tile();
            } else {
                sSmallFreeTileHead = result.nextFreeTile;
                result.nextFreeTile = null;
            }
            return result;
        }
    }

    private static Tile obtainLargeTile() {
        synchronized (sFreeTileLock) {
            Tile result = sLargeFreeTileHead;
            if (result == null) {
                return new Tile();
            } else {
                sLargeFreeTileHead = result.nextFreeTile;
                result.nextFreeTile = null;
            }
            return result;
        }
    }

    // We want to draw the "source" on the "target".
    // This method is to find the "output" rectangle which is
    // the corresponding area of the "src".
    //                                   (x,y)  target
    // (x0,y0)  source                     +---------------+
    //    +----------+                     |               |
    //    | src      |                     | output        |
    //    | +--+     |    linear map       | +----+        |
    //    | +--+     |    ---------->      | |    |        |
    //    |          | by (scaleX, scaleY) | +----+        |
    //    +----------+                     |               |
    //      Texture                        +---------------+
    //                                          Canvas
    private static void mapRect(RectF output,
                                RectF src, float x0, float y0, float x, float y, float scaleX,
                                float scaleY) {
        output.set(x + (src.left - x0) * scaleX,
                y + (src.top - y0) * scaleY,
                x + (src.right - x0) * scaleX,
                y + (src.bottom - y0) * scaleY);
    }

    public Callback getCallback() {
        if (mCallback != null) {
            return mCallback.get();
        }
        return null;
    }

    public final void setCallback(Callback cb) {
        mCallback = new WeakReference<>(cb);
    }

    public void invalidateSelf() {
        final Callback callback = getCallback();
        if (callback != null) {
            callback.invalidateImageTexture(this);
        }
    }

    @Override
    public void start() {
        synchronized (mImage) {
            if (!mImageBusy) {
                mImageBusy = true;
            } else {
                mRequestAnimation.lazySet(true);
                return;
            }
        }

        boolean end = mReleased.get() || mImage.isImageRecycled() || mNeedRelease.get() ||
                (!mImage.getAnimated()) || mRunning.get();

        synchronized (mImage) {
            mImageBusy = false;
        }

        if (end) {
            return;
        }

        mRunning.lazySet(true);

        synchronized (mImage) {
            if (mAnimateRunnable == null) {
                Runnable runnable = new AnimateRunnable();
                mAnimateRunnable = runnable;
                sThreadExecutor.execute(runnable);
            }
        }
    }

    @Override
    public void stop() {
        mRunning.lazySet(false);
        mRequestAnimation.lazySet(false);
    }

    @Override
    public boolean isRunning() {
        return mRunning.get();
    }

    private int pickNextTileIndex(final Uploader uploader) {
        if (mUploadedCount >= mTiles.length) {
            return -2;
        }
        final boolean hasVis = mHasVisibleRect;
        final float visTop = mVisibleTop;
        final float visBot = mVisibleBottom;
        final float visCenter = (visTop + visBot) * 0.5f;

        int bestVisReady = -1;
        int bestAnyReady = -1;
        float bestAnyDist = Float.MAX_VALUE;
        int firstUnreadyVis = -1;
        int bestUnreadyAny = -1;
        float bestUnreadyDist = Float.MAX_VALUE;

        for (int i = 0; i < mTiles.length; i++) {
            if (mTileUploaded[i]) continue;
            Tile t = mTiles[i];
            if (t.image == null) {
                mTileUploaded[i] = true;
                mUploadedCount++;
                continue;
            }
            boolean intersectsVis = hasVis && (t.offsetY + t.contentHeight > visTop) && (t.offsetY < visBot);
            boolean ready = t.image.isRegionReady(t.offsetY, t.contentHeight);
            if (ready) {
                if (intersectsVis) {
                    bestVisReady = i;
                    break;
                }
                if (!hasVis) {
                    bestAnyReady = i;
                    break;
                }
                float tileCenter = t.offsetY + t.contentHeight * 0.5f;
                float dist = Math.abs(tileCenter - visCenter);
                if (dist < bestAnyDist) {
                    bestAnyDist = dist;
                    bestAnyReady = i;
                }
            } else {
                if (intersectsVis && firstUnreadyVis < 0) {
                    firstUnreadyVis = i;
                }
                if (!hasVis) {
                    if (bestUnreadyAny < 0) {
                        bestUnreadyAny = i;
                    }
                } else {
                    float tileCenter = t.offsetY + t.contentHeight * 0.5f;
                    float dist = Math.abs(tileCenter - visCenter);
                    if (dist < bestUnreadyDist) {
                        bestUnreadyDist = dist;
                        bestUnreadyAny = i;
                    }
                }
            }
        }

        int unreadyToWarm = firstUnreadyVis >= 0 ? firstUnreadyVis : bestUnreadyAny;
        if (unreadyToWarm >= 0) {
            Tile warmTile = mTiles[unreadyToWarm];
            if (warmTile.image != null && uploader != null) {
                warmTile.image.prepareRegionAsync(warmTile.offsetY, warmTile.contentHeight,
                        () -> uploader.notifyRegionReady(ImageTexture.this));
            }
        }

        if (bestVisReady >= 0) return bestVisReady;
        if (bestAnyReady >= 0) return bestAnyReady;
        return mUploadedCount >= mTiles.length ? -2 : -1;
    }

    private int uploadNextTile(GLCanvas canvas, Uploader uploader) {
        if (mUploadedCount >= mTiles.length) return UPLOAD_DONE;

        boolean uploadedVisible = false;
        synchronized (mTiles) {
            int idx = pickNextTileIndex(uploader);
            if (idx == -2) {
                return UPLOAD_DONE;
            }
            if (idx == -1) {
                return UPLOAD_WAITING_DECODE;
            }
            Tile next = mTiles[idx];
            if (mHasVisibleRect && (next.offsetY + next.contentHeight > mVisibleTop) && (next.offsetY < mVisibleBottom)) {
                uploadedVisible = true;
            }

            // Make sure tile has not already been recycled by the time
            // this is called (race condition in onGLIdle)
            if (next.image != null) {
                boolean hasBeenLoad = next.isLoaded();
                next.updateContent(canvas);
                if (!next.isContentValid()) {
                    if (uploader != null && !mReleased.get()) {
                        next.image.prepareRegionAsync(next.offsetY, next.contentHeight,
                                () -> uploader.notifyRegionReady(ImageTexture.this));
                    }
                    return UPLOAD_WAITING_DECODE;
                }

                // 用 1x1 绘制触发 GPU 驱动提前完成纹理上传与采样器绑定，同时避免整块大纹理填充开销
                if (!hasBeenLoad) next.draw(canvas, 0, 0, 1, 1);
            }
            mTileUploaded[idx] = true;
            mUploadedCount++;
        }
        if (mUploadedCount >= mTiles.length) {
            return UPLOAD_DONE;
        }
        return uploadedVisible ? UPLOAD_PROGRESS_VISIBLE : UPLOAD_PROGRESS_PREFETCH;
    }

    @Override
    public int getWidth() {
        return mWidth;
    }

    @Override
    public int getHeight() {
        return mHeight;
    }

    @RenderThread
    private void syncFrame() {
        if (mFrameDirty.getAndSet(false)) {
            // invalid tiles
            synchronized (mTiles) {
                for (int i = 0; i < mTiles.length; i++) {
                    mTiles[i].invalidateContent();
                    mTileUploaded[i] = false;
                }
                mUploadedCount = 0;
            }
        }
    }

    @Override
    public void draw(GLCanvas canvas, int x, int y) {
        draw(canvas, x, y, mWidth, mHeight);
    }

    // Draws the texture on to the specified rectangle.
    @Override
    public void draw(GLCanvas canvas, int x, int y, int w, int h) {
        RectF src = mSrcRect;
        RectF dest = mDestRect;
        float scaleX = (float) w / mWidth;
        float scaleY = (float) h / mHeight;

        syncFrame();
        for (Tile t : mTiles) {
            src.set(0, 0, t.contentWidth, t.contentHeight);
            src.offset(t.offsetX, t.offsetY);
            mapRect(dest, src, 0, 0, x, y, scaleX, scaleY);
            src.offset(t.borderSize - t.offsetX, t.borderSize - t.offsetY);
            canvas.drawTexture(t, src, dest);
        }
    }

    // Draws a sub region of this texture on to the specified rectangle.
    @Override
    public void draw(GLCanvas canvas, RectF source, RectF target) {
        RectF src = mSrcRect;
        RectF dest = mDestRect;
        float x0 = source.left;
        float y0 = source.top;
        float x = target.left;
        float y = target.top;
        float scaleX = target.width() / source.width();
        float scaleY = target.height() / source.height();

        syncFrame();
        for (Tile t : mTiles) {
            src.set(0, 0, t.contentWidth, t.contentHeight);
            src.offset(t.offsetX, t.offsetY);
            if (!src.intersect(source)) {
                continue;
            }
            mapRect(dest, src, x0, y0, x, y, scaleX, scaleY);
            src.offset(t.borderSize - t.offsetX, t.borderSize - t.offsetY);
            canvas.drawTexture(t, src, dest);
        }
    }

    // Draws a mixed color of this texture and a specified color onto the
    // a rectangle. The used color is: from * (1 - ratio) + to * ratio.
    public void drawMixed(GLCanvas canvas, int color, float ratio,
                          int x, int y, int width, int height) {
        RectF src = mSrcRect;
        RectF dest = mDestRect;
        float scaleX = (float) width / mWidth;
        float scaleY = (float) height / mHeight;

        syncFrame();
        for (Tile t : mTiles) {
            src.set(0, 0, t.contentWidth, t.contentHeight);
            src.offset(t.offsetX, t.offsetY);
            mapRect(dest, src, 0, 0, x, y, scaleX, scaleY);
            src.offset(t.borderSize - t.offsetX, t.borderSize - t.offsetY);
            canvas.drawMixed(t, color, ratio, src, dest);
        }
    }

    public void drawMixed(GLCanvas canvas, int color, float ratio,
                          RectF source, RectF target) {
        RectF src = mSrcRect;
        RectF dest = mDestRect;
        float x0 = source.left;
        float y0 = source.top;
        float x = target.left;
        float y = target.top;
        float scaleX = target.width() / source.width();
        float scaleY = target.height() / source.height();

        syncFrame();
        for (Tile t : mTiles) {
            src.set(0, 0, t.contentWidth, t.contentHeight);
            src.offset(t.offsetX, t.offsetY);
            if (!src.intersect(source)) {
                continue;
            }
            mapRect(dest, src, x0, y0, x, y, scaleX, scaleY);
            src.offset(t.borderSize - t.offsetX, t.borderSize - t.offsetY);
            canvas.drawMixed(t, color, ratio, src, dest);
        }
    }

    @Override
    public boolean isOpaque() {
        return mOpaque;
    }

    public boolean isReady() {
        return mUploadedCount >= mTiles.length;
    }

    public void recycle() {
        mRunning.lazySet(false);

        for (Tile mTile : mTiles) {
            mTile.free();
        }

        boolean releaseNow;

        synchronized (mImage) {
            if (!mImageBusy) {
                releaseNow = true;
                mImageBusy = true;
            } else {
                releaseNow = false;
                mNeedRelease.lazySet(true);
            }
        }

        if (releaseNow) {
            if (!mReleased.get()) {
                mImage.release();
                mReleased.lazySet(true);
            }
            synchronized (mImage) {
                mImageBusy = false;
            }
        }
    }

    public interface Callback {
        void invalidateImageTexture(ImageTexture who);
    }

    public static class Uploader implements GLRoot.OnGLIdleListener {
        private final ArrayList<ImageTexture> mTextures =
                new ArrayList<>(INIT_CAPACITY);

        private final GLRoot mGlRoot;
        private boolean mIsQueued = false;

        public Uploader(GLRoot glRoot) {
            mGlRoot = glRoot;
        }

        public synchronized void clear() {
            mTextures.clear();
        }

        public synchronized void addTexture(ImageTexture t) {
            if (t.isReady() || t.mReleased.get()) return;
            t.mUploaderRef = new WeakReference<>(this);
            if (!mTextures.contains(t)) {
                mTextures.add(t);
            }

            if (mIsQueued) return;
            mIsQueued = true;
            mGlRoot.addOnGLIdleListener(this);
        }

        public synchronized void notifyRegionReady(ImageTexture t) {
            if (t == null || t.isReady() || t.mReleased.get()) return;
            if (!mTextures.contains(t)) {
                mTextures.add(t);
            }
            if (!mIsQueued) {
                mIsQueued = true;
                mGlRoot.addOnGLIdleListener(this);
            }
            mGlRoot.requestRender();
        }

        @Override
        public boolean onGLIdle(GLCanvas canvas, boolean renderRequested) {
            ArrayList<ImageTexture> list = mTextures;
            boolean anyVisibleUploaded = false;
            synchronized (this) {
                long now = SystemClock.uptimeMillis();
                long dueTime = now + UPLOAD_TILE_LIMIT;
                while (now < dueTime && !list.isEmpty()) {
                    // 优先上传当前屏幕可见的 ImageTexture，避免被离屏预绑定长图阻塞
                    int targetPos = 0;
                    for (int i = 0; i < list.size(); i++) {
                        if (list.get(i).isVisibleOnScreen()) {
                            targetPos = i;
                            break;
                        }
                    }
                    ImageTexture t = list.get(targetPos);
                    if (t.mReleased.get()) {
                        list.remove(targetPos);
                        continue;
                    }
                    int res = t.uploadNextTile(canvas, this);
                    if (res == UPLOAD_DONE || res == UPLOAD_WAITING_DECODE) {
                        list.remove(targetPos);
                    }
                    if (res == UPLOAD_PROGRESS_VISIBLE || (res == UPLOAD_DONE && t.isVisibleOnScreen())) {
                        anyVisibleUploaded = true;
                    }
                    now = SystemClock.uptimeMillis();
                }
                mIsQueued = !mTextures.isEmpty();
                // 仅当可见区域有新纹理就绪时才请求重绘，避免离屏预上传打断 IdleRunner
                if (anyVisibleUploaded) {
                    mGlRoot.requestRender();
                }

                // return true to keep this listener in the queue
                return mIsQueued;
            }
        }
    }

    @IntDef({TILE_SMALL, TILE_LARGE})
    @Retention(RetentionPolicy.SOURCE)
    private @interface TileType {}

    private static class Tile extends NativeTexture {

        public int offsetX;
        public int offsetY;
        public ImageWrapper image;
        public Tile nextFreeTile;
        public int contentWidth;
        public int contentHeight;
        public int borderSize;
        @TileType
        private int mTileType;
        private boolean mLastUploadSucceeded = true;

        private static void freeSmallTile(Tile tile) {
            tile.invalidate();
            synchronized (sFreeTileLock) {
                tile.nextFreeTile = sSmallFreeTileHead;
                sSmallFreeTileHead = tile;
            }
        }

        private static void freeLargeTile(Tile tile) {
            tile.invalidate();
            synchronized (sFreeTileLock) {
                tile.nextFreeTile = sLargeFreeTileHead;
                sLargeFreeTileHead = tile;
            }
        }

        public void setSize(@TileType int tileType, int width, int height) {
            mTileType = tileType;
            int tileSize;
            if (tileType == TILE_SMALL) {
                borderSize = SMALL_BORDER_SIZE;
                tileSize = SMALL_TILE_SIZE;
            } else if (tileType == TILE_LARGE) {
                borderSize = LARGE_BORDER_SIZE;
                tileSize = LARGE_TILE_SIZE;
            } else {
                throw new IllegalStateException("Not support tile type: " + tileType);
            }

            contentWidth = width;
            contentHeight = height;

            mWidth = width + 2 * borderSize;
            mHeight = height + 2 * borderSize;
            mTextureWidth = tileSize;
            mTextureHeight = tileSize;
        }

        @Override
        public void updateContent(GLCanvas canvas) {
            boolean wasLoaded = isLoaded();
            mLastUploadSucceeded = true;
            super.updateContent(canvas);
            if (!mLastUploadSucceeded) {
                invalidateContent();
                // 首次上传失败时尚未分配 GL 纹理存储，释放句柄以保持 STATE_UNLOADED
                if (!wasLoaded && isLoaded()) {
                    recycle();
                }
            }
        }

        @Override
        protected void texImage(boolean init) {
            if (image != null && !image.isRecycled()) {
                int w = init ? mTextureWidth : mWidth;
                int h = init ? mTextureHeight : mHeight;
                mLastUploadSucceeded = image.texImage(init, offsetX - borderSize, offsetY - borderSize,
                        w, h, mTextureWidth, mTextureHeight);
            } else {
                mLastUploadSucceeded = false;
            }
        }

        private void invalidate() {
            invalidateContent();
            image = null;
        }

        public void free() {
            switch (mTileType) {
                case TILE_SMALL:
                    freeSmallTile(this);
                    break;
                case TILE_LARGE:
                    freeLargeTile(this);
                    break;
                default:
                    throw new IllegalStateException("Not support tile type: " + mTileType);
            }
        }
    }

    private class AnimateRunnable implements Runnable {

        public void doRun() {
            long lastTime = System.nanoTime();
            long lastDelay = -1L;

            synchronized (mImage) {
                // Check released, image busy, Need release
                if (mReleased.get() || mImage.isImageRecycled() || mImageBusy || mNeedRelease.get()) {
                    mAnimateRunnable = null;
                    return;
                }
                // Obtain image
                mImageBusy = true;
            }

            synchronized (mImage) {
                // Release image
                mImageBusy = false;
                // Check need release, frameCount <= 1
                if (mNeedRelease.get() || !mImage.getAnimated()) {
                    mAnimateRunnable = null;
                    return;
                }
            }

            if (mRequestAnimation.get()) {
                mRunning.lazySet(true);
            }

            for (; ; ) {
                // Obtain
                synchronized (mImage) {
                    // Check released, image busy, Need release, not running
                    if (mReleased.get() || mImage.isImageRecycled() || mImageBusy || mNeedRelease.get() || !mRunning.get()) {
                        mAnimateRunnable = null;
                        return;
                    }
                    // Obtain image
                    mImageBusy = true;
                }

                mImage.start();
                long delay = mImage.getDelay();
                long time = System.nanoTime();
                if (-1L != lastDelay) {
                    delay -= (time - lastTime) / 1000000 - lastDelay;
                }
                lastTime = time;
                lastDelay = delay;
                mFrameDirty.lazySet(true);
                invalidateSelf();

                synchronized (mImage) {
                    // Release image
                    mImageBusy = false;
                }

                if (delay > 0) {
                    try {
                        Thread.sleep(delay);
                    } catch (InterruptedException e) {
                        // Ignore
                    }
                }
            }
        }

        @Override
        public void run() {
            doRun();

            while (mNeedRelease.get()) {
                // Obtain
                synchronized (mImage) {
                    // Check released
                    if (mReleased.get() || mImage.isImageRecycled()) {
                        break;
                    }
                    // Check image busy
                    if (mImageBusy) {
                        // Image is busy, means it is recycling
                        break;
                    }
                    // Obtain image
                    mImageBusy = true;
                }

                if (!mReleased.get()) {
                    mImage.release();
                    mReleased.lazySet(true);
                }

                synchronized (mImage) {
                    // Release image
                    mImageBusy = false;
                }
            }
        }
    }
}
