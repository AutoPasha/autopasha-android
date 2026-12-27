package ru.autopasha.app;

import android.annotation.SuppressLint;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.MediaRecorder;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Запись с доступом к самим отсчётам: AudioRecord отдаёт PCM в {@link LiveText},
 * а тот же звук кодируется в такой же AAC/MP4, что пишет MediaRecorder.
 */
final class PcmRecorder {
    private static final int CHUNK = 1280; // 80 мс при 16 кГц

    private final AudioRecord record;
    private final MediaCodec codec;
    private final MediaMuxer muxer;
    private final LiveText live;
    private final int rate;
    private final long maxSamples;
    private final Thread thread;
    private volatile boolean stopping;
    private volatile int peak;
    private volatile Throwable failure;
    private int track = -1;
    private long samples;

    /** Разрешение на микрофон проверено до вызова (LauncherActivity). */
    @SuppressLint("MissingPermission")
    PcmRecorder(File out, int rate, int bitRate, int maxMs, LiveText live) throws IOException {
        this.rate = rate;
        this.maxSamples = (long) rate * maxMs / 1000;
        this.live = live;
        int min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord r = null;
        MediaCodec c = null;
        MediaMuxer m = null;
        try {
            // Запас в две секунды: занятый распознаванием телефон не теряет звук.
            r = new AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, Math.max(min, rate * 4));
            MediaFormat f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1);
            f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            f.setInteger(MediaFormat.KEY_BIT_RATE, bitRate);
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, CHUNK * 2);
            c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            m = new MediaMuxer(out.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            c.start();
            r.startRecording();
            if (r.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                throw new IOException("mic_busy");
            }
        } catch (Throwable t) {
            release(r, c, m);
            throw t instanceof IOException ? (IOException) t : new IOException(t);
        }
        record = r;
        codec = c;
        muxer = m;
        thread = new Thread(this::run, "ap-pcm");
        thread.start();
    }

    /** Пик громкости с прошлого вопроса, 0..32767 — как MediaRecorder.getMaxAmplitude. */
    int takePeak() {
        int p = peak;
        peak = 0;
        return p;
    }

    /** Дописывает файл. Бросает, если запись сломалась по дороге. */
    void stop() {
        stopping = true;
        try {
            thread.join(5000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (thread.isAlive()) throw new IllegalStateException("stop_timeout");
        if (failure != null) throw new IllegalStateException(String.valueOf(failure));
    }

    private void run() {
        short[] pcm = new short[CHUNK];
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        try {
            while (!stopping && samples < maxSamples) {
                int n = record.read(pcm, 0, CHUNK);
                if (n < 0) throw new IOException("read " + n);
                for (int i = 0; i < n; i++) peak = Math.max(peak, Math.abs(pcm[i]));
                if (live != null) live.feed(pcm, n);
                encode(pcm, n, false, info);
            }
            encode(pcm, 0, true, info);
            if (track >= 0) muxer.stop();
        } catch (Throwable t) {
            failure = t;
        } finally {
            if (live != null) live.close();
            release(record, codec, muxer);
        }
    }

    private void encode(short[] pcm, int n, boolean end, MediaCodec.BufferInfo info) {
        int sent = 0;
        boolean queued = false;
        long deadline = System.nanoTime() + 3_000_000_000L;
        while (!queued) {
            int in = codec.dequeueInputBuffer(10_000);
            if (in >= 0) {
                ByteBuffer b = codec.getInputBuffer(in);
                b.clear();
                b.order(ByteOrder.nativeOrder());
                int part = Math.min(n - sent, b.remaining() / 2);
                b.asShortBuffer().put(pcm, sent, part);
                long us = samples * 1_000_000L / rate;
                sent += part;
                samples += part;
                queued = sent >= n;
                codec.queueInputBuffer(in, 0, part * 2, us,
                        end && queued ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
            }
            drain(info, false);
            if (System.nanoTime() > deadline) throw new IllegalStateException("encoder_stuck");
        }
        if (end) drain(info, true);
    }

    private void drain(MediaCodec.BufferInfo info, boolean toEnd) {
        long deadline = System.nanoTime() + 3_000_000_000L;
        while (true) {
            int out = codec.dequeueOutputBuffer(info, toEnd ? 10_000 : 0);
            if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = muxer.addTrack(codec.getOutputFormat());
                muxer.start();
            } else if (out >= 0) {
                ByteBuffer b = codec.getOutputBuffer(out);
                if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && info.size > 0 && track >= 0) {
                    muxer.writeSampleData(track, b, info);
                }
                codec.releaseOutputBuffer(out, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return;
            } else if (!toEnd) {
                return;
            }
            if (toEnd && System.nanoTime() > deadline) throw new IllegalStateException("encoder_eos");
        }
    }

    private static void release(AudioRecord r, MediaCodec c, MediaMuxer m) {
        try {
            if (r != null) r.release();
        } catch (Throwable ignored) {
        }
        try {
            if (c != null) c.release();
        } catch (Throwable ignored) {
        }
        try {
            if (m != null) m.release();
        } catch (Throwable ignored) {
        }
    }
}
