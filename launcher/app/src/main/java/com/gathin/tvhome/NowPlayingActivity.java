package com.gathin.tvhome;

import android.app.Activity;
import android.content.ComponentName;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.List;

/**
 * now_playing_fullscreen: the playing track full screen.
 *
 * Against OLED burn-in nothing stays put: the background (the artwork's colours, blurred by scaling) zooms
 * and pans slowly, the artwork breathes, the whole content drifts along a slow figure of eight, and after
 * {@link #DIM_AFTER_MS} without a key the controls fade out and the picture dims. The first key after that only
 * wakes the view. Everything stops in onPause; the view closes a few seconds after playback stops.
 */
public class NowPlayingActivity extends Activity {
    static final long DIM_AFTER_MS = 2 * 60 * 1000L;
    private static final long CLOSE_AFTER_STOP_MS = 15 * 1000L;
    private static final long SCREEN_OFF_ALLOWED_AFTER_PAUSE_MS = 10 * 60 * 1000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private MediaSessionManager sessions;
    private ComponentName listener;
    private MediaController current;
    private String artKey;
    private boolean dimmed;
    private boolean active;
    private int accent = Color.WHITE;
    private float density;

    private ImageView bg, bgNext, art;
    private View content, controls, dim;
    private TextView app, title, artist, album, elapsed, remaining;
    private ProgressBar progress;
    private ImageButton play;

    private final Runnable dimNow = this::dim;
    private final Runnable closeNow = this::finish;
    private final Runnable allowScreenOff = () -> getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            updateProgress();
            handler.postDelayed(this, 1000);
        }
    };

    private final MediaSessionManager.OnActiveSessionsChangedListener sessionsChanged = list -> follow(NowPlaying.pick(list));

    private final MediaController.Callback callback = new MediaController.Callback() {
        @Override
        public void onPlaybackStateChanged(PlaybackState state) {
            render();
        }

        @Override
        public void onMetadataChanged(MediaMetadata metadata) {
            render();
        }

        @Override
        public void onSessionDestroyed() {
            refresh();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_now_playing);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE);
        density = getResources().getDisplayMetrics().density;
        sessions = getSystemService(MediaSessionManager.class);
        listener = new ComponentName(this, GuardRevival.class);
        bg = findViewById(R.id.npBg);
        bgNext = findViewById(R.id.npBgNext);
        art = findViewById(R.id.npArt);
        content = findViewById(R.id.npContent);
        controls = findViewById(R.id.npControls);
        dim = findViewById(R.id.npDim);
        app = findViewById(R.id.npApp);
        title = findViewById(R.id.npTitle);
        artist = findViewById(R.id.npArtist);
        album = findViewById(R.id.npAlbum);
        elapsed = findViewById(R.id.npElapsed);
        remaining = findViewById(R.id.npRemaining);
        progress = findViewById(R.id.npProgress);
        play = findViewById(R.id.npPlay);
        final float radius = 18 * density;
        art.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
            }
        });
        art.setClipToOutline(true);
        play.setOnClickListener(v -> {
            if (current == null) return;
            if (NowPlaying.playing(current.getPlaybackState())) current.getTransportControls().pause();
            else current.getTransportControls().play();
        });
        findViewById(R.id.npNext).setOnClickListener(v -> {
            if (current != null) current.getTransportControls().skipToNext();
        });
        findViewById(R.id.npPrev).setOnClickListener(v -> {
            if (current != null) current.getTransportControls().skipToPrevious();
        });
        // Only the background moves inside its own layer: a transform of a hardware layer costs no redraw.
        bg.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        bgNext.setLayerType(View.LAYER_TYPE_HARDWARE, null);
    }

    @Override
    protected void onResume() {
        super.onResume();
        active = true;
        try {
            sessions.addOnActiveSessionsChangedListener(sessionsChanged, listener, handler);
        } catch (SecurityException e) {
            finish();
            return;
        }
        refresh();
        if (current == null) {
            finish();
            return;
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        startMotion();
        undim();
        play.requestFocus();
        handler.post(tick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        active = false;
        sessions.removeOnActiveSessionsChangedListener(sessionsChanged);
        follow(null);
        stopMotion();
        handler.removeCallbacksAndMessages(null);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    @Override
    protected void onStop() {
        super.onStop();
        finish();   // Home or another app: never left behind in the back stack
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getKeyCode() != KeyEvent.KEYCODE_BACK) {
            if (dimmed) {
                undim();
                return true;   // the first key only wakes the view
            }
            handler.removeCallbacks(dimNow);
            handler.postDelayed(dimNow, DIM_AFTER_MS);
        }
        return super.dispatchKeyEvent(event);
    }

    private void refresh() {
        try {
            follow(NowPlaying.pick(sessions.getActiveSessions(listener)));
        } catch (SecurityException e) {
            follow(null);
        }
    }

    private void follow(MediaController next) {
        boolean same = current != null && next != null && current.getSessionToken().equals(next.getSessionToken());
        if (!same) {
            if (current != null) current.unregisterCallback(callback);
            current = next;
            if (current != null && active) current.registerCallback(callback, handler);
        }
        if (active) render();
    }

    private void render() {
        PlaybackState state = current == null ? null : current.getPlaybackState();
        if (!NowPlaying.showable(state)) {
            handler.removeCallbacks(closeNow);
            handler.postDelayed(closeNow, CLOSE_AFTER_STOP_MS);
            return;
        }
        handler.removeCallbacks(closeNow);
        boolean playing = NowPlaying.playing(state);
        play.setImageResource(playing ? R.drawable.ic_np_pause : R.drawable.ic_np_play);
        handler.removeCallbacks(allowScreenOff);
        if (playing) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else handler.postDelayed(allowScreenOff, SCREEN_OFF_ALLOWED_AFTER_PAUSE_MS);

        MediaMetadata m = current.getMetadata();
        CharSequence t = NowPlaying.title(m);
        CharSequence a = m == null ? null : m.getText(MediaMetadata.METADATA_KEY_ARTIST);
        if (TextUtils.isEmpty(a) && m != null) a = m.getDescription().getSubtitle();
        CharSequence al = m == null ? null : m.getText(MediaMetadata.METADATA_KEY_ALBUM);
        title.setText(t);
        artist.setText(a);
        album.setText(TextUtils.equals(al, t) || TextUtils.equals(al, a) ? null : al);
        album.setVisibility(TextUtils.isEmpty(album.getText()) ? View.GONE : View.VISIBLE);
        app.setText(appName(current.getPackageName()));

        String key = current.getPackageName() + "|" + t;
        if (!key.equals(artKey)) {
            artKey = key;
            showArtwork(artwork(m));
        }
        updateProgress();
    }

    private CharSequence appName(String pkg) {
        try {
            return getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(pkg, 0));
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            return pkg;
        }
    }

    private static Bitmap artwork(MediaMetadata m) {
        if (m == null) return null;
        Bitmap b = m.getBitmap(MediaMetadata.METADATA_KEY_ART);
        if (b == null) b = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
        if (b == null) b = m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
        if (b == null) b = m.getDescription().getIconBitmap();
        return b;
    }

    /** A new track: the artwork and the background wash cross-fade, and the accent follows the artwork. */
    private void showArtwork(Bitmap bmp) {
        Bitmap wash = bmp == null ? null : wash(bmp);
        accent = bmp == null ? Color.WHITE : accent(bmp);
        progress.setProgressTintList(ColorStateList.valueOf(accent));
        art.animate().cancel();
        art.animate().alpha(0f).setDuration(250).withEndAction(() -> {
            if (bmp != null) art.setImageBitmap(bmp);
            else art.setImageResource(R.drawable.ic_np_play);
            art.animate().alpha(1f).setDuration(450).start();
        }).start();
        bgNext.setImageBitmap(wash);
        bgNext.setAlpha(0f);
        bgNext.animate().alpha(1f).setDuration(1200).withEndAction(() -> {
            bg.setImageBitmap(wash);
            bgNext.setAlpha(0f);
        }).start();
    }

    /** The artwork's colours as a soft wash: shrunk to 12 px, then grown back with filtering. Cheap blur. */
    static Bitmap wash(Bitmap src) {
        Bitmap tiny = Bitmap.createScaledBitmap(src, 12, 12, true);
        return Bitmap.createScaledBitmap(tiny, 96, 96, true);
    }

    /** The most saturated of the artwork's colours, lifted so it reads on the dark scrim. */
    static int accent(Bitmap src) {
        Bitmap s = Bitmap.createScaledBitmap(src, 8, 8, true);
        float[] best = null;
        float[] hsv = new float[3];
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 8; x++) {
                Color.colorToHSV(s.getPixel(x, y), hsv);
                float score = hsv[1] * Math.min(1f, hsv[2] * 1.6f);
                if (best == null || score > best[1] * Math.min(1f, best[2] * 1.6f)) best = hsv.clone();
            }
        }
        if (best == null || best[1] < 0.15f) return Color.WHITE;
        best[1] = Math.min(best[1], 0.75f);
        best[2] = Math.max(best[2], 0.85f);
        return Color.HSVToColor(best);
    }

    private void updateProgress() {
        if (current == null) return;
        PlaybackState s = current.getPlaybackState();
        MediaMetadata m = current.getMetadata();
        long duration = m == null ? 0 : m.getLong(MediaMetadata.METADATA_KEY_DURATION);
        if (s == null || duration <= 0) {
            progress.setVisibility(View.INVISIBLE);
            elapsed.setText(null);
            remaining.setText(null);
            return;
        }
        long pos = s.getPosition();
        if (s.getState() == PlaybackState.STATE_PLAYING) {
            pos += (long) ((SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime()) * s.getPlaybackSpeed());
        }
        pos = Math.max(0, Math.min(duration, pos));
        progress.setVisibility(View.VISIBLE);
        progress.setProgress((int) (pos * 1000 / duration));
        elapsed.setText(clock(pos));
        remaining.setText("-" + clock(duration - pos));
    }

    static String clock(long ms) {
        long s = ms / 1000;
        return s >= 3600 ? String.format(java.util.Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
                : String.format(java.util.Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }

    /**
     * The slow motions, at about 15 frames a second: they move under a pixel per frame, so 60 would only cost
     * CPU. The wash zooms and pans there and back in 45 s, the artwork breathes in 7 s, and everything drifts
     * along a figure of eight in 4 minutes so no pixel holds the same picture for long.
     */
    private final Runnable motion = new Runnable() {
        @Override
        public void run() {
            float t = (SystemClock.uptimeMillis() - motionStart) / 1000f;
            float pan = wave(t, 45f);
            float scale = 1.2f + 0.25f * pan;
            float tx = (-80 + 160 * pan) * density;
            float ty = (30 - 60 * pan) * density;
            for (View v : new View[]{bg, bgNext}) {
                v.setScaleX(scale);
                v.setScaleY(scale);
                v.setTranslationX(tx);
                v.setTranslationY(ty);
            }
            float breath = 1f + 0.035f * wave(t, 7f);
            art.setScaleX(breath);
            art.setScaleY(breath);
            double a = 2 * Math.PI * t / 240f;
            content.setTranslationX(40 * density * (float) Math.sin(a));
            content.setTranslationY(26 * density * (float) Math.sin(2 * a));
            handler.postDelayed(this, FRAME_MS);
        }
    };
    private static final long FRAME_MS = 66;
    private long motionStart;

    /** 0 to 1 and back over twice {@code half} seconds, eased at both ends. */
    static float wave(float t, float half) {
        return (float) (0.5 - 0.5 * Math.cos(Math.PI * t / half));
    }

    private void startMotion() {
        motionStart = SystemClock.uptimeMillis();
        handler.removeCallbacks(motion);
        handler.post(motion);
    }

    private void stopMotion() {
        handler.removeCallbacks(motion);
    }

    /** No key for a while: the controls go, the picture dims (and keeps moving). */
    private void dim() {
        dimmed = true;
        controls.animate().alpha(0f).setDuration(1500).start();
        dim.animate().alpha(0.55f).setDuration(4000).start();
    }

    private void undim() {
        dimmed = false;
        controls.animate().alpha(1f).setDuration(300).start();
        dim.animate().alpha(0f).setDuration(600).start();
        handler.removeCallbacks(dimNow);
        handler.postDelayed(dimNow, DIM_AFTER_MS);
    }
}
