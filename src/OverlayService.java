package local.youtubeoverlay;

import android.accessibilityservice.AccessibilityService;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.service.notification.NotificationListenerService;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;

import java.util.ArrayList;
import java.util.List;

public final class OverlayService extends AccessibilityService {
    private static final String TAG = "TvIdleDimmer";
    private static final int IDLE_MS = 60_000;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable dim = this::dimIfIdle;
    private final List<MediaController> controllers = new ArrayList<>();
    private AudioManager audio;
    private MediaSessionManager mediaSessions;
    private PowerManager power;
    private View shade;
    private boolean playback;

    private final MediaController.Callback mediaCallback = new MediaController.Callback() {
        @Override
        public void onPlaybackStateChanged(PlaybackState state) {
            updatePlayback();
        }
    };
    private final MediaSessionManager.OnActiveSessionsChangedListener sessionListener =
            this::setControllers;
    private final AudioManager.AudioPlaybackCallback audioCallback =
            new AudioManager.AudioPlaybackCallback() {
                @Override
                public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> configs) {
                    updatePlayback();
                }
            };
    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            restartTimer();
        }
    };

    // The enabled listener gives access to MediaSession. Notification contents are unused.
    public static final class MediaListener extends NotificationListenerService {}

    @Override
    protected void onServiceConnected() {
        audio = getSystemService(AudioManager.class);
        mediaSessions = getSystemService(MediaSessionManager.class);
        power = getSystemService(PowerManager.class);
        audio.registerAudioPlaybackCallback(audioCallback, handler);

        ComponentName listener = new ComponentName(this, MediaListener.class);
        try {
            mediaSessions.addOnActiveSessionsChangedListener(sessionListener, listener, handler);
            setControllers(mediaSessions.getActiveSessions(listener));
        } catch (SecurityException error) {
            Log.w(TAG, "Media session access is disabled. Using playback audio only.");
        }

        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        registerReceiver(screenReceiver, filter);
        updatePlayback();
        restartTimer();
    }

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN && power != null) {
            restartTimer();
        }
        return false;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {}

    @Override
    public void onInterrupt() {
        restartTimer();
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (power != null) {
            unregisterReceiver(screenReceiver);
            mediaSessions.removeOnActiveSessionsChangedListener(sessionListener);
            audio.unregisterAudioPlaybackCallback(audioCallback);
            clearControllers();
        }
        hideShade();
        super.onDestroy();
    }

    private void setControllers(List<MediaController> active) {
        clearControllers();
        if (active != null) {
            for (MediaController controller : active) {
                controller.registerCallback(mediaCallback, handler);
                controllers.add(controller);
            }
        }
        updatePlayback();
    }

    private void clearControllers() {
        for (MediaController controller : controllers) {
            controller.unregisterCallback(mediaCallback);
        }
        controllers.clear();
    }

    private boolean isPlaying() {
        for (MediaController controller : controllers) {
            PlaybackState state = controller.getPlaybackState();
            if (state != null && isActive(state.getState())) {
                return true;
            }
        }
        // shortcut: silent players without a MediaSession expose neither signal.
        // Revisit this fallback if the device exposes a supported video playback API.
        for (AudioPlaybackConfiguration config : audio.getActivePlaybackConfigurations()) {
            if (config.getAudioAttributes().getUsage() == AudioAttributes.USAGE_MEDIA) {
                return true;
            }
        }
        return false;
    }

    private static boolean isActive(int state) {
        switch (state) {
            case PlaybackState.STATE_PLAYING:
            case PlaybackState.STATE_BUFFERING:
            case PlaybackState.STATE_CONNECTING:
            case PlaybackState.STATE_FAST_FORWARDING:
            case PlaybackState.STATE_REWINDING:
            case PlaybackState.STATE_SKIPPING_TO_NEXT:
            case PlaybackState.STATE_SKIPPING_TO_PREVIOUS:
            case PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM:
                return true;
            default:
                return false;
        }
    }

    private void updatePlayback() {
        boolean playing = isPlaying();
        if (playing != playback) {
            playback = playing;
            restartTimer();
        }
    }

    private void restartTimer() {
        handler.removeCallbacks(dim);
        hideShade();
        if (power != null && power.isInteractive() && !playback) {
            handler.postDelayed(dim, IDLE_MS);
        }
    }

    private void dimIfIdle() {
        updatePlayback();
        if (playback || !power.isInteractive() || shade != null) {
            return;
        }
        WindowManager.LayoutParams layout = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        layout.setFitInsetsTypes(0);
        layout.setTitle("TV Idle Dimmer");
        View view = new View(this);
        view.setBackgroundColor(Color.argb(179, 0, 0, 0));
        getSystemService(WindowManager.class).addView(view, layout);
        shade = view;
    }

    private void hideShade() {
        if (shade != null) {
            getSystemService(WindowManager.class).removeViewImmediate(shade);
            shade = null;
        }
    }
}
