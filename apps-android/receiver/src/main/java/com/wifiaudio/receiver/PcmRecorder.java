package com.wifiaudio.receiver;

import android.content.ContentValues;
import android.content.Context;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.system.Os;
import android.system.OsConstants;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * PCM 录制器：把网络收到的原始 PCM 数据写成 WAV 文件。
 *
 * 文件保存到公共目录 Music/WiFiAudio（Android 10+ 通过 MediaStore，无需权限；Android 8/9 需要写外部存储权限）。
 * 录制线程只负责把收到的数据放进有界队列，磁盘写入由独立的 writer 线程完成，队列满时丢弃并计数，不阻塞网络线程。
 * 分段按「从开始录制起每 N 分钟」切：当前文件达到分段时长（或接近 4GB 的 WAV 上限）后封口并开始下一个文件。
 */
public final class PcmRecorder {

    private static final String TAG = "PcmRecorder";
    private static final String SUB_DIR = "WiFiAudio";
    private static final int QUEUE_CAPACITY = 256;

    private final Context appCtx;

    private final ArrayBlockingQueue<Msg> queue = new ArrayBlockingQueue<Msg>(QUEUE_CAPACITY);
    /** 复用写缓冲，避免音频线程每包 new byte[]。 */
    private final ArrayBlockingQueue<byte[]> writePool = new ArrayBlockingQueue<byte[]>(QUEUE_CAPACITY);
    private static final int POOL_BUF_SIZE = 8192;
    private final Object workerLock = new Object();
    private Thread workerThread;

    private volatile int intervalMinutes = 5;
    private volatile boolean sessionActive = false;
    private volatile boolean sessionFailed = false;
    private volatile long droppedBytes = 0;
    private long lastLoggedDropped = 0;

    private String lastStamp = "";
    private int sameStampCount = 0;

    public PcmRecorder(Context context) {
        this.appCtx = context.getApplicationContext();
    }

    /** 分段时长，单位分钟，范围 1–360。已经打开的当前文件在封口时按新值计算下一段。 */
    public void setIntervalMinutes(int minutes) {
        int m = Math.max(1, Math.min(360, minutes));
        this.intervalMinutes = m;
        PlayerService.logStatic("录制分段时长: " + m + " 分钟");
    }

    public int getIntervalMinutes() {
        return intervalMinutes;
    }

    public boolean isSessionActive() {
        return sessionActive && !sessionFailed;
    }

    public long getDroppedBytes() {
        return droppedBytes;
    }

    /** 开始一次录制（一次连接对应一个会话，会话内按分段时长生成多个文件） */
    public void startSession(int sampleRate, int channels) {
        if (sampleRate <= 0 || channels <= 0) return;
        ensureWorker();
        sessionFailed = false;
        sessionActive = true;
        queue.offer(Msg.open(sampleRate, channels));
        PlayerService.logStatic("录制已开启: " + sampleRate + "Hz/" + channels + "ch，每 "
                + intervalMinutes + " 分钟保存一个文件，位置 Music/" + SUB_DIR);
    }

    /** 写入网络收到的 PCM 数据（拷贝进复用缓冲，调用方可以复用 data） */
    public void write(byte[] data, int offset, int length) {
        if (!sessionActive || sessionFailed || length <= 0) return;
        byte[] buf = null;
        if (length <= POOL_BUF_SIZE) {
            buf = writePool.poll();
            if (buf == null) buf = new byte[POOL_BUF_SIZE];
        } else {
            buf = new byte[length];
        }
        System.arraycopy(data, offset, buf, 0, length);
        if (!queue.offer(Msg.data(buf, length))) {
            recycle(buf);
            droppedBytes += length;
            long mb = droppedBytes / (1024 * 1024);
            if (lastLoggedDropped == 0 || mb > lastLoggedDropped / (1024 * 1024)) {
                lastLoggedDropped = droppedBytes;
                PlayerService.logStatic("录制队列已满，已丢弃 " + (droppedBytes / 1024) + " KB 数据");
            }
        }
    }

    private void recycle(byte[] buf) {
        if (buf != null && buf.length == POOL_BUF_SIZE) {
            writePool.offer(buf);
        }
    }

    /**
     * 结束当前录制会话：发一个封口信号给写线程，立即返回（不阻塞调用线程，主线程可以安全调用）。
     * 写线程会在几毫秒内把当前文件封口并发布。
     */
    public void endSession() {
        if (!sessionActive && !sessionFailed) return;
        sessionActive = false;
        boolean failed = sessionFailed;
        sessionFailed = false;
        if (failed) return;
        queue.offer(Msg.close(null));
    }

    /** 结束当前录制会话并等待写线程封口完成（只在后台线程或测试里使用）。 */
    public void endSessionBlocking(long timeoutMs) {
        if (!sessionActive && !sessionFailed) return;
        sessionActive = false;
        boolean failed = sessionFailed;
        sessionFailed = false;
        if (failed) return;
        CountDownLatch latch = new CountDownLatch(1);
        try {
            if (!queue.offer(Msg.close(latch), Math.max(1, timeoutMs), TimeUnit.MILLISECONDS)) {
                return;
            }
            latch.await(Math.max(1, timeoutMs), TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private void ensureWorker() {
        synchronized (workerLock) {
            if (workerThread != null && workerThread.isAlive()) return;
            workerThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    workerLoop();
                }
            }, "pcm-recorder");
            workerThread.setDaemon(true);
            workerThread.start();
        }
    }

    // ================= writer 线程 =================

    private void workerLoop() {
        FileSink sink = null;
        int rate = 0;
        int channels = 0;
        long dataBytes = 0;
        long lastHeaderAt = 0;
        boolean sessionOpen = false;
        while (true) {
            Msg msg;
            try {
                msg = queue.take();
            } catch (InterruptedException e) {
                continue;
            }
            if (msg.type == Msg.TYPE_OPEN) {
                sink = finalizeSink(sink, rate, channels, dataBytes);
                dataBytes = 0;
                rate = msg.rate;
                channels = msg.channels;
                sessionOpen = true;
                lastHeaderAt = 0;
            } else if (msg.type == Msg.TYPE_CLOSE) {
                sink = finalizeSink(sink, rate, channels, dataBytes);
                dataBytes = 0;
                sessionOpen = false;
                if (msg.latch != null) msg.latch.countDown();
            } else {
                if (!sessionOpen || sessionFailed) {
                    recycle(msg.data);
                    continue;
                }
                byte[] data = msg.data;
                int dataLen = msg.len;
                long allowed = WavUtil.segmentBytes(rate, channels, intervalMinutes);
                if (sink == null) {
                    sink = openSink(rate, channels);
                    if (sink == null) {
                        sessionFailed = true;
                        recycle(data);
                        continue;
                    }
                    dataBytes = 0;
                    lastHeaderAt = 0;
                }
                if (sink != null && dataBytes >= allowed) {
                    sink = finalizeSink(sink, rate, channels, dataBytes);
                    dataBytes = 0;
                    sink = openSink(rate, channels);
                    if (sink == null) {
                        sessionFailed = true;
                        recycle(data);
                        continue;
                    }
                    lastHeaderAt = 0;
                }
                try {
                    sink.out.write(data, 0, dataLen);
                    dataBytes += dataLen;
                } catch (Throwable t) {
                    PlayerService.logStatic("录制写入失败: " + t);
                    sink = finalizeSink(sink, rate, channels, dataBytes);
                    dataBytes = 0;
                    sessionFailed = true;
                    recycle(data);
                    continue;
                }
                recycle(data);
                long now = SystemClock.elapsedRealtime();
                if (now - lastHeaderAt >= 1000L) {
                    try {
                        sink.writeHeader(rate, channels, dataBytes);
                    } catch (Throwable ignored) {
                    }
                    lastHeaderAt = now;
                }
                if (dataBytes >= allowed) {
                    sink = finalizeSink(sink, rate, channels, dataBytes);
                    dataBytes = 0;
                }
            }
        }
    }

    // ================= 文件读写 =================

    private FileSink openSink(int rate, int channels) {
        String name = nextFileName();
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Audio.Media.DISPLAY_NAME, name);
                cv.put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav");
                cv.put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/" + SUB_DIR);
                cv.put(MediaStore.Audio.Media.IS_PENDING, 1);
                Uri uri = appCtx.getContentResolver().insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) {
                    PlayerService.logStatic("录制文件创建失败: MediaStore 返回空");
                    return null;
                }
                ParcelFileDescriptor pfd = appCtx.getContentResolver().openFileDescriptor(uri, "rw");
                if (pfd == null) {
                    PlayerService.logStatic("录制文件打开失败: 无法打开 MediaStore 文件");
                    try { appCtx.getContentResolver().delete(uri, null, null); } catch (Throwable ignored) {}
                    return null;
                }
                FileSink sink = new FileSink();
                sink.uri = uri;
                sink.pfd = pfd;
                sink.out = new FileOutputStream(pfd.getFileDescriptor());
                sink.fd = pfd.getFileDescriptor();
                sink.name = name;
                sink.writeHeader(rate, channels, 0);
                PlayerService.logStatic("录制文件: Music/" + SUB_DIR + "/" + name);
                return sink;
            } else {
                File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), SUB_DIR);
                if (!dir.exists() && !dir.mkdirs()) {
                    PlayerService.logStatic("录制目录创建失败: " + dir);
                    return null;
                }
                File file = new File(dir, name);
                FileOutputStream fos = new FileOutputStream(file);
                FileSink sink = new FileSink();
                sink.file = file;
                sink.out = fos;
                sink.fd = fos.getFD();
                sink.name = name;
                sink.writeHeader(rate, channels, 0);
                PlayerService.logStatic("录制文件: " + file.getAbsolutePath());
                return sink;
            }
        } catch (Throwable t) {
            PlayerService.logStatic("录制文件打开失败: " + t);
            return null;
        }
    }

    /** 封口：回写 WAV 头长度、关闭文件、发布 MediaStore 条目 */
    private FileSink finalizeSink(FileSink sink, int rate, int channels, long dataBytes) {
        if (sink == null) return null;
        long total = WavUtil.HEADER_BYTES + dataBytes;
        try {
            if (rate > 0 && channels > 0) sink.writeHeader(rate, channels, dataBytes);
        } catch (Throwable ignored) {
        }
        Uri uri = sink.uri;
        File file = sink.file;
        String name = sink.name;
        try {
            if (sink.out != null) sink.out.flush();
        } catch (Throwable ignored) {
        }
        try {
            if (sink.out != null) sink.out.close();
        } catch (Throwable ignored) {
        }
        try {
            if (sink.pfd != null) sink.pfd.close();
        } catch (Throwable ignored) {
        }
        if (uri != null) {
            try {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Audio.Media.IS_PENDING, 0);
                cv.put(MediaStore.Audio.Media.SIZE, total);
                if (rate > 0 && channels > 0) {
                    long durMs = dataBytes * 1000L / ((long) rate * channels * 2L);
                    cv.put(MediaStore.Audio.Media.DURATION, durMs);
                }
                appCtx.getContentResolver().update(uri, cv, null, null);
            } catch (Throwable t) {
                PlayerService.logStatic("录制文件发布失败: " + t);
            }
            PlayerService.logStatic("录制已保存: Music/" + SUB_DIR + "/" + name + " (" + (dataBytes / 1024) + " KB)");
        } else if (file != null) {
            try {
                MediaScannerConnection.scanFile(appCtx, new String[]{file.getAbsolutePath()}, new String[]{"audio/wav"}, null);
            } catch (Throwable ignored) {
            }
            PlayerService.logStatic("录制已保存: " + file.getAbsolutePath() + " (" + (dataBytes / 1024) + " KB)");
        }
        return null;
    }

    private String nextFileName() {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US);
        String stamp = sdf.format(new Date());
        synchronized (this) {
            if (stamp.equals(lastStamp)) {
                sameStampCount++;
            } else {
                lastStamp = stamp;
                sameStampCount = 1;
            }
            return WavUtil.fileName(stamp, sameStampCount);
        }
    }

    private static final class FileSink {
        OutputStream out;
        FileDescriptor fd;
        Uri uri;
        File file;
        ParcelFileDescriptor pfd;
        String name;

        void writeHeader(int rate, int channels, long dataBytes) throws Exception {
            byte[] header = WavUtil.wavHeader(rate, channels, dataBytes);
            Os.lseek(fd, 0, OsConstants.SEEK_SET);
            out.write(header);
            out.flush();
            Os.lseek(fd, WavUtil.HEADER_BYTES + dataBytes, OsConstants.SEEK_SET);
        }
    }

    private static final class Msg {
        static final int TYPE_DATA = 0;
        static final int TYPE_OPEN = 1;
        static final int TYPE_CLOSE = 2;

        final int type;
        final byte[] data;
        final int len;
        final int rate;
        final int channels;
        final CountDownLatch latch;

        private Msg(int type, byte[] data, int len, int rate, int channels, CountDownLatch latch) {
            this.type = type;
            this.data = data;
            this.len = len;
            this.rate = rate;
            this.channels = channels;
            this.latch = latch;
        }

        static Msg data(byte[] bytes, int len) {
            return new Msg(TYPE_DATA, bytes, len, 0, 0, null);
        }

        static Msg open(int rate, int channels) {
            return new Msg(TYPE_OPEN, null, 0, rate, channels, null);
        }

        static Msg close(CountDownLatch latch) {
            return new Msg(TYPE_CLOSE, null, 0, 0, 0, latch);
        }
    }
}
