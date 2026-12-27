package com.huixin.outbound.hardware.hfp;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.os.Handler;
import android.os.Looper;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.NoiseSuppressor;
import android.os.Build;

import com.huixin.outbound.App;
import com.huixin.outbound.util.AppExecutors;
import com.huixin.outbound.util.Logger;

import java.util.Arrays;

/**
 * 人工接管本地音频子系统：接管期间接管音频焦点，驱动有线耳机/听筒回放（AudioTrack）
 * 与本机麦克风采集（AudioRecord + AEC + NS）。
 */
final class ScoTakeoverAudio {

    interface MicFrameSink {
        void onMicFrame(byte[] frame, int sampleRate);
    }

    private static final String TAG = "ScoTakeoverAudio";
    private static final float SPEAKERPHONE_PLAYBACK_GAIN = 0.5f;
    private static final long GAIN_CHECK_INTERVAL_MS = 1000L;

    private final MicFrameSink micFrameSink;
    private final Object audioLock = new Object();

    private volatile AudioTrack localTrack;
    private volatile AudioRecord localRecord;
    private volatile boolean captureRunning;
    private volatile int sampleRate = 8000;
    private volatile int frameBytes = 320;
    private volatile boolean focusHeld;
    private volatile boolean trackPrefilled;
    private volatile Thread captureThread;

    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private AcousticEchoCanceler echoCanceler;
    private NoiseSuppressor noiseSuppressor;
    private long lastGainCheckAtMs;
    private boolean deviceCallbackRegistered;

    private final AudioDeviceCallback deviceCallback = new AudioDeviceCallback() {
        @Override
        public void onAudioDevicesAdded(AudioDeviceInfo[] addedDevices) {
            refreshRouteAndGain();
        }

        @Override
        public void onAudioDevicesRemoved(AudioDeviceInfo[] removedDevices) {
            refreshRouteAndGain();
        }
    };

    private final AudioManager.OnAudioFocusChangeListener focusChangeListener = focusChange -> {
        if (focusChange == AudioManager.AUDIOFOCUS_LOSS
                || focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            Logger.w(TAG, "audio focus lost=" + focusChange + ", pause local playback");
            synchronized (audioLock) {
                focusHeld = false;
                pauseLocalTrackLocked();
            }
        } else if (focusChange == AudioManager.AUDIOFOCUS_GAIN) {
            synchronized (audioLock) {
                focusHeld = true;
            }
        }
    };

    ScoTakeoverAudio(MicFrameSink micFrameSink) {
        this.micFrameSink = micFrameSink;
    }

    void configure(int sampleRate, int frameBytes) {
        synchronized (audioLock) {
            this.sampleRate = sampleRate;
            this.frameBytes = frameBytes;
        }
    }

    void applyTakeoverAudio(boolean active) {
        synchronized (audioLock) {
            AudioManager manager = resolveAudioManagerLocked();
            if (manager == null) {
                Logger.w(TAG, "AudioManager unavailable, skip takeover audio setup");
                return;
            }
            if (active) {
                boolean granted = requestAudioFocusLocked(manager);
                if (!granted) {
                    Logger.w(TAG, "audio focus denied, skip takeover playback");
                }
                manager.setMode(AudioManager.MODE_IN_COMMUNICATION);
                manager.setSpeakerphoneOn(false);
                ensureLocalTrackLocked();
                registerDeviceCallbackLocked(manager);
                applyPlaybackRouteLocked(manager);
                lastGainCheckAtMs = 0L;
                applyPlaybackGainIfDueLocked();
                startLocalCaptureLocked();
                Logger.i(TAG, "takeover audio enabled focusGranted=" + granted);
            } else {
                unregisterDeviceCallbackLocked(manager);
                stopLocalCaptureLocked();
                pauseLocalTrackLocked();
                releaseAudioFocusLocked();
                restoreAudioRouteLocked();
                Logger.i(TAG, "takeover audio disabled");
            }
        }
    }

    void playLocally(byte[] frame) {
        if (frame == null || frame.length == 0 || !focusHeld) {
            return;
        }
        AudioTrack track = localTrack;
        if (track == null) {
            return;
        }
        try {
            if (track.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) {
                if (!trackPrefilled) {
                    int silenceBytes = Math.max(frameBytes, frame.length);
                    byte[] silence = new byte[silenceBytes];
                    track.write(silence, 0, silence.length);
                    trackPrefilled = true;
                }
                track.write(frame, 0, frame.length);
                track.play();
                applyPlaybackGainIfDue();
                return;
            }
            applyPlaybackGainIfDue();
            track.write(frame, 0, frame.length);
        } catch (Throwable error) {
            Logger.w(TAG, "local playback failed", error);
        }
    }

    void flushPlayback() {
        synchronized (audioLock) {
            trackPrefilled = false;
            AudioTrack track = localTrack;
            if (track != null) {
                try {
                    track.pause();
                    track.flush();
                } catch (Throwable error) {
                    Logger.w(TAG, "flush local track failed", error);
                }
            }
        }
    }

    void stopAll(boolean wasTakeover) {
        synchronized (audioLock) {
            unregisterDeviceCallbackLocked(audioManager);
            stopLocalCaptureLocked();
            releaseAudioFocusLocked();
            pauseLocalTrackLocked();
            releaseLocalTrackLocked();
            if (wasTakeover) {
                restoreAudioRouteLocked();
            }
        }
    }

    private void registerDeviceCallbackLocked(AudioManager manager) {
        if (manager == null || deviceCallbackRegistered) {
            return;
        }
        try {
            manager.registerAudioDeviceCallback(deviceCallback, new Handler(Looper.getMainLooper()));
            deviceCallbackRegistered = true;
        } catch (Throwable error) {
            Logger.w(TAG, "registerAudioDeviceCallback failed", error);
        }
    }

    private void unregisterDeviceCallbackLocked(AudioManager manager) {
        if (manager == null || !deviceCallbackRegistered) {
            deviceCallbackRegistered = false;
            return;
        }
        deviceCallbackRegistered = false;
        try {
            manager.unregisterAudioDeviceCallback(deviceCallback);
        } catch (Throwable error) {
            Logger.w(TAG, "unregisterAudioDeviceCallback failed", error);
        }
    }

    private void refreshRouteAndGain() {
        synchronized (audioLock) {
            AudioManager manager = audioManager;
            if (manager == null) {
                return;
            }
            applyPlaybackRouteLocked(manager);
            lastGainCheckAtMs = 0L;
            applyPlaybackGainIfDueLocked();
        }
    }

    private AudioManager resolveAudioManagerLocked() {
        if (audioManager != null) {
            return audioManager;
        }
        App app = App.get();
        if (app == null) {
            return null;
        }
        audioManager = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        return audioManager;
    }

    private void restoreAudioRouteLocked() {
        AudioManager manager = audioManager;
        if (manager == null) {
            return;
        }
        manager.setSpeakerphoneOn(false);
        manager.setMode(AudioManager.MODE_NORMAL);
    }

    private boolean requestAudioFocusLocked(AudioManager manager) {
        if (focusHeld) {
            return true;
        }
        int result;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            AudioFocusRequest request = new AudioFocusRequest.Builder(
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build())
                    .setOnAudioFocusChangeListener(focusChangeListener)
                    .build();
            focusRequest = request;
            result = manager.requestAudioFocus(request);
        } else {
            result = manager.requestAudioFocus(focusChangeListener, AudioManager.STREAM_VOICE_CALL,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE);
        }
        focusHeld = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        Logger.i(TAG, "request audio focus granted=" + focusHeld);
        return focusHeld;
    }

    private void releaseAudioFocusLocked() {
        AudioManager manager = audioManager;
        if (!focusHeld || manager == null) {
            focusHeld = false;
            return;
        }
        focusHeld = false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focusRequest != null) {
            manager.abandonAudioFocusRequest(focusRequest);
            focusRequest = null;
        } else {
            manager.abandonAudioFocus(focusChangeListener);
        }
    }

    private void ensureLocalTrackLocked() {
        if (localTrack != null) {
            return;
        }
        int minBuffer = AudioTrack.getMinBufferSize(sampleRate,
                AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        int bufferSize = Math.max(minBuffer > 0 ? minBuffer : frameBytes * 4, frameBytes * 4);
        AudioTrack track;
        try {
            track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build())
                    .setBufferSizeInBytes(bufferSize)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build();
        } catch (Throwable error) {
            Logger.e(TAG, "create local AudioTrack failed", error);
            return;
        }
        if (track.getState() != AudioTrack.STATE_INITIALIZED) {
            Logger.w(TAG, "local AudioTrack not initialized");
            track.release();
            return;
        }
        trackPrefilled = false;
        localTrack = track;
        Logger.i(TAG, "local AudioTrack ready bufferSize=" + bufferSize);
    }

    /** 默认走有线耳机或 USB 耳机，其次听筒。 */
    private void applyPlaybackRouteLocked(AudioManager manager) {
        AudioTrack track = localTrack;
        if (track == null) {
            return;
        }
        AudioDeviceInfo target = null;
        for (AudioDeviceInfo device : manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            int type = device.getType();
            if (type == AudioDeviceInfo.TYPE_WIRED_HEADSET
                    || type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                    || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    && type == AudioDeviceInfo.TYPE_USB_HEADSET)) {
                target = device;
                break;
            }
            if (type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE && target == null) {
                target = device;
            }
        }
        if (target != null) {
            track.setPreferredDevice(target);
            Logger.i(TAG, "route local playback to device type=" + target.getType());
        }
    }

    private void applyPlaybackGainIfDue() {
        synchronized (audioLock) {
            applyPlaybackGainIfDueLocked();
        }
    }

    private void applyPlaybackGainIfDueLocked() {
        long now = System.currentTimeMillis();
        if (now - lastGainCheckAtMs < GAIN_CHECK_INTERVAL_MS) {
            return;
        }
        lastGainCheckAtMs = now;
        AudioManager manager = audioManager;
        AudioTrack track = localTrack;
        if (manager == null || track == null) {
            return;
        }
        boolean speakerphone = manager.isSpeakerphoneOn();
        track.setVolume(speakerphone ? SPEAKERPHONE_PLAYBACK_GAIN : 1.0f);
    }

    private void pauseLocalTrackLocked() {
        trackPrefilled = false;
        AudioTrack track = localTrack;
        if (track == null) {
            return;
        }
        try {
            if (track.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) {
                track.pause();
            }
            track.flush();
        } catch (Throwable error) {
            Logger.w(TAG, "pause local track failed", error);
        }
    }

    private void releaseLocalTrackLocked() {
        trackPrefilled = false;
        AudioTrack track = localTrack;
        localTrack = null;
        if (track == null) {
            return;
        }
        try {
            track.release();
        } catch (Throwable error) {
            Logger.w(TAG, "release local track failed", error);
        }
    }

    private void startLocalCaptureLocked() {
        if (captureRunning) {
            return;
        }
        App app = App.get();
        if (app == null) {
            Logger.w(TAG, "no application context, skip local capture");
            return;
        }
        if (app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Logger.w(TAG, "RECORD_AUDIO not granted, skip local capture");
            return;
        }
        int minBuffer = AudioRecord.getMinBufferSize(sampleRate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minBuffer <= 0) {
            Logger.w(TAG, "AudioRecord min buffer invalid: " + minBuffer);
            return;
        }
        int bufferSize = Math.max(minBuffer, frameBytes * 4);
        AudioRecord record;
        try {
            record = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, sampleRate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferSize);
        } catch (Throwable error) {
            Logger.e(TAG, "create AudioRecord failed", error);
            return;
        }
        if (record.getState() != AudioRecord.STATE_INITIALIZED) {
            Logger.w(TAG, "AudioRecord not initialized");
            record.release();
            return;
        }

        int sessionId = record.getAudioSessionId();
        echoCanceler = createEchoCanceler(sessionId);
        noiseSuppressor = createNoiseSuppressor(sessionId);

        try {
            record.startRecording();
        } catch (Throwable error) {
            Logger.e(TAG, "start local capture failed", error);
            releaseCaptureEffectsLocked();
            record.release();
            return;
        }
        localRecord = record;
        captureRunning = true;
        Thread thread = new Thread(this::runCaptureLoop, "hx-takeover-cap");
        thread.setPriority(Thread.MAX_PRIORITY);
        captureThread = thread;
        thread.start();
        Logger.i(TAG, "local capture started session=" + sessionId
                + " aec=" + (echoCanceler != null) + " ns=" + (noiseSuppressor != null));
    }

    private void runCaptureLoop() {
        AppExecutors.boostThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO, Thread.MAX_PRIORITY);
        AudioRecord record = localRecord;
        if (record == null) {
            captureRunning = false;
            return;
        }
        byte[] buffer = new byte[frameBytes];
        while (captureRunning) {
            int read;
            try {
                read = record.read(buffer, 0, buffer.length);
            } catch (Throwable error) {
                Logger.w(TAG, "local capture read failed", error);
                break;
            }
            if (read == 0) {
                try {
                    Thread.sleep(5L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
                continue;
            }
            if (read < 0) {
                Logger.w(TAG, "local capture read error=" + read);
                break;
            }
            int length = read & ~1;
            if (length <= 0) {
                continue;
            }
            byte[] frame = length == buffer.length ? buffer.clone() : Arrays.copyOf(buffer, length);
            micFrameSink.onMicFrame(frame, sampleRate);
        }
        captureRunning = false;
        Logger.i(TAG, "local capture loop exit");
    }

    private void stopLocalCaptureLocked() {
        captureRunning = false;
        AudioRecord record = localRecord;
        localRecord = null;
        if (record != null) {
            try {
                record.stop();
            } catch (Throwable error) {
                Logger.w(TAG, "stop local capture failed", error);
            }
            try {
                record.release();
            } catch (Throwable error) {
                Logger.w(TAG, "release local capture failed", error);
            }
        }
        Thread thread = captureThread;
        captureThread = null;
        if (thread != null && thread != Thread.currentThread()) {
            try {
                thread.join(200L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        releaseCaptureEffectsLocked();
    }

    private void releaseCaptureEffectsLocked() {
        AcousticEchoCanceler aec = echoCanceler;
        echoCanceler = null;
        if (aec != null) {
            try {
                aec.setEnabled(false);
                aec.release();
            } catch (Throwable error) {
                Logger.w(TAG, "release echo canceler failed", error);
            }
        }
        NoiseSuppressor suppressor = noiseSuppressor;
        noiseSuppressor = null;
        if (suppressor != null) {
            try {
                suppressor.setEnabled(false);
                suppressor.release();
            } catch (Throwable error) {
                Logger.w(TAG, "release noise suppressor failed", error);
            }
        }
    }

    private static AcousticEchoCanceler createEchoCanceler(int sessionId) {
        if (!AcousticEchoCanceler.isAvailable()) {
            return null;
        }
        try {
            AcousticEchoCanceler canceler = AcousticEchoCanceler.create(sessionId);
            if (canceler != null) {
                canceler.setEnabled(true);
            }
            return canceler;
        } catch (Throwable error) {
            Logger.w(TAG, "enable echo canceler failed", error);
            return null;
        }
    }

    private static NoiseSuppressor createNoiseSuppressor(int sessionId) {
        if (!NoiseSuppressor.isAvailable()) {
            return null;
        }
        try {
            NoiseSuppressor suppressor = NoiseSuppressor.create(sessionId);
            if (suppressor != null) {
                suppressor.setEnabled(true);
            }
            return suppressor;
        } catch (Throwable error) {
            Logger.w(TAG, "enable noise suppressor failed", error);
            return null;
        }
    }
}
