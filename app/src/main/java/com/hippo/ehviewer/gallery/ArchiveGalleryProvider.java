/*
 * Copyright 2019 Hippo Seven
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

package com.hippo.ehviewer.gallery;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.Process;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.hippo.ehviewer.GetText;
import com.hippo.ehviewer.R;
import com.hippo.ehviewer.jni.ArchiveKt;
import com.hippo.lib.glgallery.GalleryPageView;
import com.hippo.lib.image.Image;
import com.hippo.lib.yorozuya.thread.PriorityThread;
import com.hippo.unifile.UniFile;
import com.hippo.unifile.UniRandomAccessFile;

import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.Stack;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public class ArchiveGalleryProvider extends GalleryProvider2 {

    private static final AtomicInteger sIdGenerator = new AtomicInteger();

    private final Context appContext;
    private final Uri uri;
    private final UniFile file;

    private Thread archiveThread;
    private ExecutorService decodeExecutor;

    private volatile int size = STATE_WAIT;
    private String error;

    private final Stack<Integer> requests = new Stack<>();
    private final AtomicInteger extractingIndex = new AtomicInteger(GalleryPageView.INVALID_INDEX);
    private final Deque<Integer> extractedOrder = new ArrayDeque<>();
    private final Map<Integer, ByteBuffer> extractedBuffers = new HashMap<>();
    // 使用ConcurrentHashMap来跟踪正在解码的索引，避免AtomicInteger的竞争问题
    private final ConcurrentHashMap<Integer, Boolean> decodingIndices = new ConcurrentHashMap<>();

    static {
        // Load the native library
        System.loadLibrary("ehviewer");
    }

    public ArchiveGalleryProvider(Context context, Uri uri) {
        this.appContext = context.getApplicationContext();
        this.uri = uri;
        this.file = UniFile.fromUri(context, uri);
    }

    @Override
    public void start() {
        super.start();

        int id = sIdGenerator.incrementAndGet();

        archiveThread = new PriorityThread(
                new ArchiveTask(), "ArchiveTask" + '-' + id, Process.THREAD_PRIORITY_BACKGROUND);
        archiveThread.start();

        // 使用线程池创建 3 个解码线程
        decodeExecutor = Executors.newFixedThreadPool(3);
        for (int i = 0; i < 3; i++) {
            decodeExecutor.execute(new DecodeTask("DecodeTask" + '-' + id + '-' + i));
        }
    }

    @Override
    public void stop() {
        super.stop();

        if (archiveThread != null) {
            archiveThread.interrupt();
            archiveThread = null;
        }
        if (decodeExecutor != null) {
            decodeExecutor.shutdownNow();
            decodeExecutor = null;
        }

        // 释放队列中尚未解码的原生 ByteBuffer，避免泄露
        synchronized (extractedBuffers) {
            for (ByteBuffer buf : extractedBuffers.values()) {
                try {
                    ArchiveKt.releaseByteBuffer(buf);
                } catch (Throwable ignored) {
                }
            }
            extractedBuffers.clear();
            extractedOrder.clear();
        }

        // Close the native archive
        try {
            ArchiveKt.closeArchive();
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    @Override
    public int size() {
        return size;
    }

    @Override
    protected void onRequest(int index) {
        boolean inDecodeTask;
        synchronized (extractedBuffers) {
            inDecodeTask = extractedBuffers.containsKey(index) || decodingIndices.containsKey(index);
        }

        synchronized (requests) {
            boolean inArchiveTask = requests.contains(index) || index == extractingIndex.get();
            if (!inArchiveTask && !inDecodeTask) {
                requests.add(index);
                requests.notify();
            } else if (requests.remove(Integer.valueOf(index))) {
                // LIFO：把已排队请求移到栈顶，优先抽取当前可见页
                requests.push(index);
            }
        }
        notifyPageWait(index);
    }

    @Override
    protected void onForceRequest(int index) {
        onRequest(index);
    }

    @Override
    protected void onCancelRequest(int index) {
        synchronized (requests) {
            requests.remove(Integer.valueOf(index));
        }
    }

    @Override
    public String getError() {
        return error;
    }

    @NonNull
    @Override
    public String getImageFilename(int index) {
        try {
            String ext = ArchiveKt.getExtension(index);
            return index + (ext != null ? "." + ext : "");
        } catch (Throwable e) {
            return Integer.toString(index);
        }
    }

    @Override
    public boolean save(int index, @NonNull UniFile file) {
        // TODO
        return false;
    }

    @Nullable
    @Override
    public UniFile save(int index, @NonNull UniFile dir, @NonNull String filename) {
        // TODO
        return null;
    }

    private class ArchiveTask implements Runnable {
        @Override
        public void run() {
            UniRandomAccessFile uraf = null;
            ParcelFileDescriptor pfd = null;
            FileDescriptor fd = null;
            long fileSize = -1L;

            if (file != null) {
                try {
                    uraf = file.createRandomAccessFile("r");
                    if (uraf instanceof java.io.RandomAccessFile) {
                        fd = ((java.io.RandomAccessFile) uraf).getFD();
                        fileSize = uraf.length();
                    }
                } catch (IOException e) {
                    e.printStackTrace();
                }
            }

            if (fd == null && uri != null && "content".equals(uri.getScheme())) {
                try {
                    pfd = appContext.getContentResolver().openFileDescriptor(uri, "r");
                    if (pfd != null) {
                        fd = pfd.getFileDescriptor();
                        fileSize = pfd.getStatSize();
                    }
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }

            if (fd == null) {
                closeResources(uraf, pfd);
                size = STATE_ERROR;
                error = GetText.getString(R.string.error_reading_failed);
                notifyDataChanged();
                return;
            }

            try {
                int fdInt = -1;
                if (pfd != null) {
                    fdInt = pfd.getFd();
                } else {
                    try {
                        java.lang.reflect.Field fdField = FileDescriptor.class.getDeclaredField("fd");
                        fdField.setAccessible(true);
                        fdInt = fdField.getInt(fd);
                    } catch (Exception e) {
                        e.printStackTrace();
                    }
                }

                if (fdInt < 0 || fileSize <= 0) {
                    size = STATE_ERROR;
                    error = "Cannot get valid file descriptor";
                    notifyDataChanged();
                    return;
                }

                // Open archive using native library
                int count = ArchiveKt.openArchive(fdInt, fileSize, true);
                if (count <= 0) {
                    size = STATE_ERROR;
                    error = GetText.getString(R.string.error_invalid_archive);
                    notifyDataChanged();
                    return;
                }

                // Update size and notify changed
                size = count;
                notifyDataChanged();

                while (!Thread.currentThread().isInterrupted()) {
                    int index;
                    synchronized (requests) {
                        if (requests.isEmpty()) {
                            try {
                                requests.wait();
                            } catch (InterruptedException e) {
                                break;
                            }
                            continue;
                        }
                        index = requests.pop();
                        extractingIndex.lazySet(index);
                    }

                    // Check index valid
                    if (index < 0 || index >= size) {
                        extractingIndex.lazySet(GalleryPageView.INVALID_INDEX);
                        notifyPageFailed(index, GetText.getString(R.string.error_out_of_range));
                        continue;
                    }

                    try {
                        // Extract to ByteBuffer using native method
                        ByteBuffer buffer = ArchiveKt.extractToByteBuffer(index);
                        if (buffer != null) {
                            synchronized (extractedBuffers) {
                                if (extractedBuffers.containsKey(index)) {
                                    ArchiveKt.releaseByteBuffer(buffer);
                                    continue;
                                }
                                extractedBuffers.put(index, buffer);
                                extractedOrder.addLast(index);
                                extractedBuffers.notify();
                            }
                        } else {
                            extractingIndex.lazySet(GalleryPageView.INVALID_INDEX);
                            notifyPageFailed(index, GetText.getString(R.string.error_decoding_failed));
                        }
                    } catch (Throwable e) {
                        e.printStackTrace();
                        extractingIndex.lazySet(GalleryPageView.INVALID_INDEX);
                        notifyPageFailed(index, GetText.getString(R.string.error_decoding_failed));
                    } finally {
                        extractingIndex.lazySet(GalleryPageView.INVALID_INDEX);
                    }
                }
            } catch (Throwable e) {
                e.printStackTrace();
                size = STATE_ERROR;
                error = e.getMessage();
                notifyDataChanged();
            } finally {
                closeResources(uraf, pfd);
            }
        }

        private void closeResources(@Nullable UniRandomAccessFile uraf, @Nullable ParcelFileDescriptor pfd) {
            if (uraf != null) {
                try {
                    uraf.close();
                } catch (Throwable ignored) {
                }
            }
            if (pfd != null) {
                try {
                    pfd.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private class DecodeTask implements Runnable {
        private final String name;

        DecodeTask(String name) {
            this.name = name;
        }

        @Override
        public void run() {
            while (!Thread.currentThread().isInterrupted()) {
                int index;
                ByteBuffer buffer;
                synchronized (extractedBuffers) {
                    if (extractedOrder.isEmpty()) {
                        try {
                            extractedBuffers.wait();
                        } catch (InterruptedException e) {
                            break;
                        }
                        continue;
                    }

                    // LIFO：优先解码最新抽取到的页面
                    index = extractedOrder.removeLast();
                    buffer = extractedBuffers.remove(index);
                    if (buffer == null) {
                        continue;
                    }
                    decodingIndices.put(index, Boolean.TRUE);
                }

                try {
                    // 直接从原生 ByteBuffer 解码，避免 ByteBufferInputStream 二次拷贝
                    Image image = Image.decode(buffer, false);
                    if (image != null) {
                        notifyPageSucceed(index, image);
                    } else {
                        notifyPageFailed(index, GetText.getString(R.string.error_decoding_failed));
                    }
                } catch (Throwable e) {
                    e.printStackTrace();
                    notifyPageFailed(index, GetText.getString(R.string.error_decoding_failed));
                } finally {
                    decodingIndices.remove(index);
                    try {
                        ArchiveKt.releaseByteBuffer(buffer);
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    }
}
