package com.huixin.outbound.ui.workbench;

import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import com.huixin.outbound.util.AppExecutors;
import com.huixin.outbound.util.Logger;

import java.io.File;
import java.io.IOException;

/**
 * 本机录音回放控制器：封装 MediaPlayer 的异步准备、倍速、进度轮询与释放。
 *
 * <p>所有回调都在主线程触发；文件不可用时通过 {@link Listener#onUnavailable(String)} 明确告知，不做静默失败。
 */
final class RecordingPlayerController {

    interface Listener {
        /** 录音已就绪，可播放。 */
        void onPrepared(int durationMs);

        /** 播放进度更新（轮询）。 */
        void onProgress(int positionMs, int durationMs);

        /** 播放 / 暂停态变化。 */
        void onPlayingChanged(boolean playing);

        /** 播放到结尾。 */
        void onCompleted();

        /** 录音不可用（无文件 / 打开失败 / 播放出错）。 */
        void onUnavailable(String message);
    }

    private static final String TAG = "RecordingPlayer";
    private static final int POLL_INTERVAL_MS = 250;

    private final Listener listener;
    private final Handler pollHandler = new Handler(Looper.getMainLooper());

    private final Runnable pollRunnable = new Runnable() {
        @Override
        public void run() {
            if (player == null || !prepared || !playing) {
                return;
            }
            listener.onProgress(player.getCurrentPosition(), durationMs);
            pollHandler.postDelayed(this, POLL_INTERVAL_MS);
        }
    };

    private MediaPlayer player;
    private boolean prepared;
    private boolean playing;
    private boolean userSeeking;
    private int durationMs;
    private float speed = 1.0f;
    private int bindGeneration;

    RecordingPlayerController(Listener listener) {
        this.listener = listener;
    }

    boolean isPrepared() {
        return prepared;
    }

    boolean isPlaying() {
        return playing;
    }

    int durationMs() {
        return durationMs;
    }

    float speed() {
        return speed;
    }

    void setUserSeeking(boolean value) {
        userSeeking = value;
    }

    boolean isUserSeeking() {
        return userSeeking;
    }

    /** 绑定录音文件：IO 线程校验文件后异步准备播放器。 */
    void bind(String path, int fallbackDurationSec) {
        release();
        final int expectedGen = ++bindGeneration;
        durationMs = Math.max(0, fallbackDurationSec) * 1000;
        final String target = path == null ? "" : path.trim();
        if (TextUtils.isEmpty(target)) {
            listener.onUnavailable("暂无录音");
            return;
        }
        AppExecutors.io().execute(() -> {
            boolean available = new File(target).isFile() && new File(target).length() > 0L;
            AppExecutors.runOnMain(() -> {
                if (expectedGen != bindGeneration) {
                    return;
                }
                if (available) {
                    prepare(target);
                } else {
                    listener.onUnavailable("暂无录音");
                }
            });
        });
    }

    private void prepare(String path) {
        int currentGen = bindGeneration;
        releaseMediaPlayerOnly();
        bindGeneration = currentGen;
        MediaPlayer mediaPlayer = new MediaPlayer();
        mediaPlayer.setOnPreparedListener(mp -> {
            prepared = true;
            durationMs = Math.max(0, mp.getDuration());
            listener.onPrepared(durationMs);
        });
        mediaPlayer.setOnCompletionListener(mp -> {
            playing = false;
            pollHandler.removeCallbacks(pollRunnable);
            listener.onPlayingChanged(false);
            listener.onCompleted();
        });
        mediaPlayer.setOnErrorListener((mp, what, extra) -> {
            Logger.w(TAG, "录音播放失败 what=" + what + " extra=" + extra);
            release();
            listener.onUnavailable("录音文件无法播放");
            return true;
        });
        try {
            mediaPlayer.setDataSource(path);
            mediaPlayer.prepareAsync();
            player = mediaPlayer;
        } catch (IOException | IllegalArgumentException | IllegalStateException error) {
            Logger.w(TAG, "录音文件打开失败", error);
            mediaPlayer.release();
            player = null;
            listener.onUnavailable("录音文件无法播放");
        }
    }

    void toggle() {
        if (playing) {
            pause();
        } else {
            play();
        }
    }

    void play() {
        if (player == null || !prepared) {
            listener.onUnavailable("暂无录音");
            return;
        }
        try {
            player.start();
        } catch (IllegalStateException error) {
            Logger.w(TAG, "启动播放失败", error);
            listener.onUnavailable("录音文件无法播放");
            return;
        }
        if (speed != 1.0f) {
            applySpeed();
        }
        playing = true;
        listener.onPlayingChanged(true);
        pollHandler.removeCallbacks(pollRunnable);
        pollHandler.post(pollRunnable);
    }

    void pause() {
        if (player != null && prepared && player.isPlaying()) {
            try {
                player.pause();
            } catch (IllegalStateException error) {
                Logger.w(TAG, "暂停播放失败", error);
            }
        }
        playing = false;
        pollHandler.removeCallbacks(pollRunnable);
        listener.onPlayingChanged(false);
    }

    void setSpeed(float value) {
        speed = value <= 0f ? 1.0f : value;
        if (playing) {
            applySpeed();
        }
    }

    private void applySpeed() {
        if (player == null) {
            return;
        }
        try {
            PlaybackParams params = player.getPlaybackParams();
            params.setSpeed(speed);
            player.setPlaybackParams(params);
        } catch (IllegalStateException | IllegalArgumentException error) {
            Logger.w(TAG, "设置倍速失败: " + speed, error);
        }
    }

    void seekTo(int positionMs) {
        if (player == null || !prepared) {
            return;
        }
        int target = Math.max(0, Math.min(durationMs, positionMs));
        try {
            player.seekTo(target);
        } catch (IllegalStateException error) {
            Logger.w(TAG, "跳转播放位置失败", error);
            return;
        }
        listener.onProgress(target, durationMs);
    }

    void release() {
        bindGeneration++;
        releaseMediaPlayerOnly();
    }

    private void releaseMediaPlayerOnly() {
        pollHandler.removeCallbacks(pollRunnable);
        playing = false;
        prepared = false;
        MediaPlayer mediaPlayer = player;
        player = null;
        if (mediaPlayer == null) {
            return;
        }
        try {
            mediaPlayer.reset();
        } catch (IllegalStateException error) {
            Logger.w(TAG, "重置播放器失败", error);
        }
        mediaPlayer.release();
    }
}
