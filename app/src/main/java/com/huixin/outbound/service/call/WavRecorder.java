package com.huixin.outbound.service.call;

import com.huixin.outbound.util.Logger;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;

/**
 * 流式双声道 16-bit WAV 写入器：左声道 = 客户，右声道 = AI。
 *
 * <p>左右声道各自独立到达（客户声音来自 SCO 下行，AI 声音来自 TTS 上行），
 * 本类在内部按采样点交织：一侧领先而另一侧迟迟不到时，用静音补齐落后的一侧，
 * 保证两个声道始终采样对齐；补齐阈值约 80ms，因此单侧积压内存有界。
 *
 * <p>数据边写边落盘（{@link BufferedOutputStream}），绝不把整段录音缓存在内存里；
 * {@link #stop()} 时回写 44 字节 WAV 头中的真实数据长度。
 *
 * <p>{@link #writeLeft(byte[])} / {@link #writeRight(byte[])} 可从两个不同线程并发调用。
 */
public class WavRecorder {

    private static final String TAG = "WavRecorder";

    private static final int HEADER_BYTES = 44;
    private static final int CHANNELS = 2;
    private static final int BYTES_PER_SAMPLE = 2;
    private static final int SCRATCH_BYTES = 4096;
    private static final int PAD_AFTER_MS = 80;

    private final File file;
    private final int sampleRate;
    private final int padThresholdBytes;
    private final Object lock = new Object();
    private final PendingPcm left = new PendingPcm();
    private final PendingPcm right = new PendingPcm();
    private final byte[] scratch = new byte[SCRATCH_BYTES];

    private OutputStream out;
    private boolean recording;
    private boolean broken;
    private boolean canceled;
    private long dataBytes;
    private Thread writerThread;

    public WavRecorder(File file, int sampleRate) {
        this.file = file;
        this.sampleRate = sampleRate > 0 ? sampleRate : 8000;
        int bytesPerMs = (this.sampleRate * CHANNELS * BYTES_PER_SAMPLE) / 1000;
        this.padThresholdBytes = Math.max(2, bytesPerMs * PAD_AFTER_MS);
    }

    /** 创建文件、写入占位 WAV 头并启动独立异步写盘线程，避免音频采集/播报线程被磁盘 flush 阻塞。 */
    public void start() throws IOException {
        synchronized (lock) {
            if (recording) {
                return;
            }
            File parent = file.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                throw new IOException("无法创建录音目录: " + parent.getAbsolutePath());
            }
            out = new BufferedOutputStream(new FileOutputStream(file, false), 64 * 1024);
            out.write(buildWavHeader(0L));
            dataBytes = 0L;
            broken = false;
            canceled = false;
            left.clear();
            right.clear();
            recording = true;
            Thread writer = new Thread(this::runWriterLoop, "hx-wav-writer");
            writer.setDaemon(true);
            writerThread = writer;
            writer.start();
            Logger.i(TAG, "start recording " + file.getName() + " sampleRate=" + sampleRate);
        }
    }

    /** 客户声道（8kHz/16kHz 16-bit 单声道 PCM），仅入内存缓冲并唤醒写盘线程。 */
    public void writeLeft(byte[] pcm16Mono) {
        if (pcm16Mono == null || pcm16Mono.length == 0) {
            return;
        }
        synchronized (lock) {
            if (!recording || broken) {
                return;
            }
            left.append(pcm16Mono, 0, pcm16Mono.length);
            lock.notifyAll();
        }
    }

    /** AI 声道（8kHz/16kHz 16-bit 单声道 PCM），仅入内存缓冲并唤醒写盘线程。 */
    public void writeRight(byte[] pcm16Mono) {
        if (pcm16Mono == null || pcm16Mono.length == 0) {
            return;
        }
        synchronized (lock) {
            if (!recording || broken) {
                return;
            }
            right.append(pcm16Mono, 0, pcm16Mono.length);
            lock.notifyAll();
        }
    }

    /** 结束录音：停止异步写盘线程，把两侧残余全部落盘并回写真实 WAV 数据长度。 */
    public void stop() {
        Thread writer;
        synchronized (lock) {
            if (!recording && out == null) {
                return;
            }
            recording = false;
            writer = writerThread;
            writerThread = null;
            lock.notifyAll();
        }
        joinWriterQuietly(writer);
        synchronized (lock) {
            if (!canceled && out != null) {
                drainLocked(true);
                closeStreamLocked();
                rewriteHeaderLocked();
                Logger.i(TAG, "stop recording bytes=" + dataBytes + " durationMs=" + getDurationMs());
            }
        }
    }

    /** 关闭并删除文件（用于录音失败或通话被丢弃）。 */
    public void cancel() {
        Thread writer;
        synchronized (lock) {
            recording = false;
            canceled = true;
            writer = writerThread;
            writerThread = null;
            lock.notifyAll();
        }
        joinWriterQuietly(writer);
        synchronized (lock) {
            closeStreamLocked();
            if (file.exists() && !file.delete()) {
                Logger.w(TAG, "delete recording failed: " + file.getName());
            }
            left.clear();
            right.clear();
        }
    }

    private void runWriterLoop() {
        while (true) {
            synchronized (lock) {
                while (recording && !canceled && !broken && !hasDrainableDataLocked()) {
                    try {
                        lock.wait(100L);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                if (canceled || broken) {
                    return;
                }
                drainLocked(false);
                if (!recording) {
                    return;
                }
            }
        }
    }

    private boolean hasDrainableDataLocked() {
        int leftBytes = left.size();
        int rightBytes = right.size();
        int paired = Math.min(leftBytes, rightBytes) & ~1;
        if (paired > 0) {
            return true;
        }
        int ahead = Math.max(leftBytes, rightBytes) & ~1;
        return ahead >= padThresholdBytes;
    }

    private static void joinWriterQuietly(Thread writer) {
        if (writer == null || writer == Thread.currentThread()) {
            return;
        }
        try {
            writer.join(1500L);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    public boolean isRecording() {
        synchronized (lock) {
            return recording;
        }
    }

    public File getFile() {
        return file;
    }

    /** 已落盘音频时长（毫秒）。 */
    public long getDurationMs() {
        synchronized (lock) {
            long bytesPerSecond = (long) sampleRate * CHANNELS * BYTES_PER_SAMPLE;
            if (bytesPerSecond <= 0L) {
                return 0L;
            }
            return dataBytes * 1000L / bytesPerSecond;
        }
    }

    // ---------------- 内部实现 ----------------

    /**
     * 交织排空：两侧都有数据时按采样点成对写出；一侧为空且另一侧已领先超过阈值（或强制收尾）时补静音。
     */
    private void drainLocked(boolean flushAll) {
        while (true) {
            int leftBytes = left.size();
            int rightBytes = right.size();
            int paired = Math.min(leftBytes, rightBytes) & ~1;
            if (paired > 0) {
                writeInterleavedLocked(paired);
                continue;
            }
            int ahead = Math.max(leftBytes, rightBytes) & ~1;
            if (ahead <= 0) {
                return;
            }
            if (!flushAll && ahead < padThresholdBytes) {
                return;
            }
            writePaddedLocked(leftBytes >= rightBytes, ahead);
        }
    }

    private void writeInterleavedLocked(int bytes) {
        int remaining = bytes;
        while (remaining > 0) {
            int chunk = Math.min(remaining, SCRATCH_BYTES / 2) & ~1;
            if (chunk <= 0) {
                return;
            }
            for (int i = 0; i < chunk; i += 2) {
                int outPos = i * 2;
                scratch[outPos] = left.byteAt(i);
                scratch[outPos + 1] = left.byteAt(i + 1);
                scratch[outPos + 2] = right.byteAt(i);
                scratch[outPos + 3] = right.byteAt(i + 1);
            }
            if (!writeLocked(scratch, chunk * 2)) {
                return;
            }
            left.consume(chunk);
            right.consume(chunk);
            remaining -= chunk;
        }
    }

    private void writePaddedLocked(boolean leftAhead, int bytes) {
        PendingPcm ahead = leftAhead ? left : right;
        int remaining = bytes;
        while (remaining > 0) {
            int chunk = Math.min(remaining, SCRATCH_BYTES / 2) & ~1;
            if (chunk <= 0) {
                return;
            }
            for (int i = 0; i < chunk; i += 2) {
                int outPos = i * 2;
                byte low = ahead.byteAt(i);
                byte high = ahead.byteAt(i + 1);
                if (leftAhead) {
                    scratch[outPos] = low;
                    scratch[outPos + 1] = high;
                    scratch[outPos + 2] = 0;
                    scratch[outPos + 3] = 0;
                } else {
                    scratch[outPos] = 0;
                    scratch[outPos + 1] = 0;
                    scratch[outPos + 2] = low;
                    scratch[outPos + 3] = high;
                }
            }
            if (!writeLocked(scratch, chunk * 2)) {
                return;
            }
            ahead.consume(chunk);
            remaining -= chunk;
        }
    }

    private boolean writeLocked(byte[] buffer, int length) {
        OutputStream stream = out;
        if (stream == null) {
            return false;
        }
        try {
            stream.write(buffer, 0, length);
            dataBytes += length;
            return true;
        } catch (IOException error) {
            Logger.e(TAG, "write recording failed", error);
            broken = true;
            return false;
        }
    }

    private void closeStreamLocked() {
        OutputStream stream = out;
        out = null;
        if (stream == null) {
            return;
        }
        try {
            stream.flush();
            stream.close();
        } catch (IOException error) {
            Logger.e(TAG, "close recording failed", error);
        }
    }

    private void rewriteHeaderLocked() {
        if (!file.exists()) {
            return;
        }
        try (RandomAccessFile raf = new RandomAccessFile(file, "rw")) {
            raf.seek(0L);
            raf.write(buildWavHeader(dataBytes));
        } catch (IOException error) {
            Logger.e(TAG, "rewrite wav header failed", error);
        }
    }

    private byte[] buildWavHeader(long pcmBytes) {
        int dataLength = (int) Math.max(0L, Math.min(pcmBytes, Integer.MAX_VALUE));
        int byteRate = sampleRate * CHANNELS * BYTES_PER_SAMPLE;
        int blockAlign = CHANNELS * BYTES_PER_SAMPLE;

        byte[] header = new byte[HEADER_BYTES];
        header[0] = 'R';
        header[1] = 'I';
        header[2] = 'F';
        header[3] = 'F';
        writeIntLe(header, 4, 36 + dataLength);
        header[8] = 'W';
        header[9] = 'A';
        header[10] = 'V';
        header[11] = 'E';
        header[12] = 'f';
        header[13] = 'm';
        header[14] = 't';
        header[15] = ' ';
        writeIntLe(header, 16, 16);
        writeShortLe(header, 20, 1);
        writeShortLe(header, 22, CHANNELS);
        writeIntLe(header, 24, sampleRate);
        writeIntLe(header, 28, byteRate);
        writeShortLe(header, 32, blockAlign);
        writeShortLe(header, 34, 16);
        header[36] = 'd';
        header[37] = 'a';
        header[38] = 't';
        header[39] = 'a';
        writeIntLe(header, 40, dataLength);
        return header;
    }

    private static void writeIntLe(byte[] buffer, int offset, int value) {
        buffer[offset] = (byte) (value & 0xFF);
        buffer[offset + 1] = (byte) ((value >> 8) & 0xFF);
        buffer[offset + 2] = (byte) ((value >> 16) & 0xFF);
        buffer[offset + 3] = (byte) ((value >> 24) & 0xFF);
    }

    private static void writeShortLe(byte[] buffer, int offset, int value) {
        buffer[offset] = (byte) (value & 0xFF);
        buffer[offset + 1] = (byte) ((value >> 8) & 0xFF);
    }

    /** 单侧待写 PCM 缓冲：追加 + 按偏移读取 + 消费，容量按需增长，读取窗口滑动时不重复拷贝。 */
    private static final class PendingPcm {

        private byte[] buffer = new byte[1024];
        private int head;
        private int tail;

        int size() {
            return tail - head;
        }

        void append(byte[] source, int offset, int length) {
            if (length <= 0) {
                return;
            }
            ensureCapacity(length);
            System.arraycopy(source, offset, buffer, tail, length);
            tail += length;
        }

        byte byteAt(int index) {
            return buffer[head + index];
        }

        void consume(int count) {
            head += count;
            if (head >= tail) {
                head = 0;
                tail = 0;
            }
        }

        void clear() {
            head = 0;
            tail = 0;
        }

        private void ensureCapacity(int extra) {
            int used = tail - head;
            if (tail + extra <= buffer.length) {
                return;
            }
            if (used + extra <= buffer.length) {
                System.arraycopy(buffer, head, buffer, 0, used);
                head = 0;
                tail = used;
                return;
            }
            int capacity = buffer.length;
            while (capacity < used + extra) {
                capacity <<= 1;
            }
            byte[] grown = new byte[capacity];
            System.arraycopy(buffer, head, grown, 0, used);
            buffer = grown;
            head = 0;
            tail = used;
        }
    }
}
