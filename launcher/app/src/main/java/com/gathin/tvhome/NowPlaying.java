package com.gathin.tvhome;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Shader;
import android.graphics.PorterDuff;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.ShapeDrawable;
import android.graphics.drawable.shapes.OvalShape;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * now_playing_pill: the media session playing in the background, as a pill before the top buttons.
 *
 * Follows Android's media session callbacks only while Home is in front (start in onResume, stop in onPause):
 * no timer, no network. Reading sessions needs this launcher's notification listener (GuardRevival) allowed;
 * without it the pill simply stays hidden.
 */
final class NowPlaying {
    private static final String TAG = "NowPlaying";
    static final String KEY = "now_playing_pill";
    private static final int ART_DP = 30;

    private final Context ctx;
    private final TextView pill;
    private final MediaSessionManager sessions;
    private final ComponentName listener;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final float density;
    private MediaController current;
    private String artKey;
    private Drawable art;
    private boolean started;
    /** Whether the shown session was playing at the last render; null until the first render after start(). */
    private Boolean wasPlaying;
    private Runnable onPlaybackStart;

    private final MediaSessionManager.OnActiveSessionsChangedListener sessionsChanged = this::choose;

    private final MediaController.Callback callback = new MediaController.Callback() {
        @Override
        public void onPlaybackStateChanged(PlaybackState state) {
            if (!showable(state)) refresh();
            else render();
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

    private NowPlaying(Context ctx, TextView pill) {
        this.ctx = ctx;
        this.pill = pill;
        this.sessions = ctx.getSystemService(MediaSessionManager.class);
        this.listener = new ComponentName(ctx, GuardRevival.class);
        this.density = ctx.getResources().getDisplayMetrics().density;
    }

    /** The pill's controller, or null when the switch is off (config.xml or theme) or the layout has no pill. */
    static NowPlaying create(Context ctx, TextView pill) {
        if (pill == null || !enabled(ctx)) return null;
        NowPlaying np = new NowPlaying(ctx, pill);
        if (np.sessions == null) return null;
        pill.setOnClickListener(v -> np.toggle());
        return np;
    }

    /** config.xml's now_playing_pill, overridden by the theme's (read from the copy Config.load keeps). */
    static boolean enabled(Context ctx) {
        boolean on = ctx.getResources().getBoolean(R.bool.now_playing_pill);
        JSONObject theme = readTheme(new File(ctx.getFilesDir(), Config.FILE_NAME));
        if (theme != null) {
            Object v = theme.opt(KEY);
            if (v instanceof Boolean) on = (Boolean) v;
        }
        return on;
    }

    /** now_playing_fullscreen from config.xml, overridden by the theme. */
    static boolean fullscreen(Context ctx) {
        boolean on = ctx.getResources().getBoolean(R.bool.now_playing_fullscreen);
        JSONObject theme = readTheme(new File(ctx.getFilesDir(), Config.FILE_NAME));
        if (theme != null) {
            Object v = theme.opt("now_playing_fullscreen");
            if (v instanceof Boolean) on = (Boolean) v;
        }
        return on;
    }

    /** Play or pause the shown session. */
    void playPause() {
        toggle();
    }

    static JSONObject readTheme(File file) {
        if (!file.isFile() || file.length() > 64 * 1024) return null;
        try (InputStream in = new FileInputStream(file)) {
            byte[] bytes = new byte[(int) file.length()];
            int n = 0;
            while (n < bytes.length) {
                int r = in.read(bytes, n, bytes.length - n);
                if (r < 0) break;
                n += r;
            }
            return new JSONObject(new String(bytes, 0, n, StandardCharsets.UTF_8));
        } catch (IOException | org.json.JSONException e) {
            return null;
        }
    }

    /** Runs when playback starts while Home is in front (not when Home comes back to a session already playing). */
    void setOnPlaybackStart(Runnable action) {
        onPlaybackStart = action;
    }

    /** OK on the pill: this action instead of play/pause (the full-screen view). */
    void setOnOpen(Runnable action) {
        pill.setOnClickListener(v -> action.run());
    }

    void start() {
        if (started) return;
        wasPlaying = null;
        try {
            sessions.addOnActiveSessionsChangedListener(sessionsChanged, listener, handler);
            started = true;
            refresh();
        } catch (SecurityException e) {
            // The notification listener is not allowed: nothing to show.
            Log.i(TAG, "media sessions not readable: allow " + listener.flattenToShortString());
            hide();
        }
    }

    void stop() {
        if (!started) return;
        started = false;
        sessions.removeOnActiveSessionsChangedListener(sessionsChanged);
        follow(null);
    }

    private void refresh() {
        if (!started) return;
        try {
            choose(sessions.getActiveSessions(listener));
        } catch (SecurityException e) {
            choose(null);
        }
    }

    /** The session to show: the first one playing, else the first one paused with a title. */
    private void choose(List<MediaController> list) {
        follow(pick(list));
        render();
    }

    /** The session to show: the first one playing, else the first one paused with a title; null for none. */
    static MediaController pick(List<MediaController> list) {
        if (list == null) return null;
        for (MediaController c : list) {
            if (playing(c.getPlaybackState()) && hasTitle(c)) return c;
        }
        for (MediaController c : list) {
            if (showable(c.getPlaybackState()) && hasTitle(c)) return c;
        }
        return null;
    }

    private void follow(MediaController next) {
        if (current != null && next != null && current.getSessionToken().equals(next.getSessionToken())) return;
        if (current != null) current.unregisterCallback(callback);
        current = next;
        if (current != null) current.registerCallback(callback, handler);
    }

    static boolean playing(PlaybackState s) {
        return s != null && (s.getState() == PlaybackState.STATE_PLAYING || s.getState() == PlaybackState.STATE_BUFFERING);
    }

    /** Playing or paused: a stopped, errored or empty session is not shown. */
    static boolean showable(PlaybackState s) {
        return playing(s) || (s != null && s.getState() == PlaybackState.STATE_PAUSED);
    }

    static boolean hasTitle(MediaController c) {
        return !TextUtils.isEmpty(title(c.getMetadata()));
    }

    static CharSequence title(MediaMetadata m) {
        if (m == null) return null;
        CharSequence t = m.getText(MediaMetadata.METADATA_KEY_TITLE);
        return TextUtils.isEmpty(t) ? m.getDescription().getTitle() : t;
    }

    /** "Title · Artist", or the title alone. */
    static String label(CharSequence title, CharSequence artist) {
        String t = title == null ? "" : title.toString().trim();
        String a = artist == null ? "" : artist.toString().trim();
        if (a.isEmpty() || a.equalsIgnoreCase(t)) return t;
        return t.isEmpty() ? a : t + " · " + a;
    }

    private void render() {
        boolean now = current != null && playing(current.getPlaybackState());
        if (wasPlaying != null && !wasPlaying && now && onPlaybackStart != null) handler.post(onPlaybackStart);
        if (started) wasPlaying = now;
        if (current == null || !showable(current.getPlaybackState())) {
            hide();
            return;
        }
        MediaMetadata m = current.getMetadata();
        CharSequence artist = m == null ? null : m.getText(MediaMetadata.METADATA_KEY_ARTIST);
        if (TextUtils.isEmpty(artist) && m != null) artist = m.getDescription().getSubtitle();
        pill.setText(label(title(m), artist));
        boolean playing = playing(current.getPlaybackState());
        Drawable icon = ctx.getDrawable(playing ? R.drawable.ic_np_pause : R.drawable.ic_np_play);
        // The style's drawableTint (pill_text) colours the icon like the text, dark when focused; the artwork opts out.
        pill.setCompoundDrawablesRelativeWithIntrinsicBounds(artwork(m), null, icon, null);
        pill.setAlpha(playing ? 1f : 0.7f);
        pill.setVisibility(View.VISIBLE);
    }

    private void hide() {
        if (pill.getVisibility() == View.GONE) return;
        boolean focused = pill.hasFocus();
        pill.setVisibility(View.GONE);
        art = null;
        artKey = null;
        if (focused) {
            View next = pill.focusSearch(View.FOCUS_RIGHT);
            if (next != null) next.requestFocus();
        }
    }

    /** The track's artwork as a 30dp circle, scaled once per track; else the app's icon; else none. */
    private Drawable artwork(MediaMetadata m) {
        String key = current.getPackageName() + "|" + title(m);
        if (key.equals(artKey)) return art;
        artKey = key;
        art = null;
        int px = Math.round(ART_DP * density);
        Bitmap bmp = null;
        if (m != null) {
            bmp = m.getBitmap(MediaMetadata.METADATA_KEY_ART);
            if (bmp == null) bmp = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (bmp == null) bmp = m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
            if (bmp == null) bmp = m.getDescription().getIconBitmap();
        }
        if (bmp != null) {
            Bitmap small = Bitmap.createScaledBitmap(bmp, px, px, true);
            ShapeDrawable circle = new ShapeDrawable(new OvalShape());
            circle.getPaint().setShader(new BitmapShader(small, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
            circle.getPaint().setAntiAlias(true);
            circle.setIntrinsicWidth(px);
            circle.setIntrinsicHeight(px);
            art = new Untinted(circle, px);
        } else {
            try {
                Drawable icon = ctx.getPackageManager().getApplicationIcon(current.getPackageName());
                art = new Untinted(icon, px);
            } catch (PackageManager.NameNotFoundException ignored) {
                // no icon either: text only
            }
        }
        return art;
    }

    /** Artwork at a fixed size that keeps its colours: the pill's style tints every compound drawable. */
    private static final class Untinted extends InsetDrawable {
        private final int size;

        Untinted(Drawable d, int size) {
            super(d, 0);
            this.size = size;
        }

        @Override public int getIntrinsicWidth() { return size; }
        @Override public int getIntrinsicHeight() { return size; }
        @Override public void setTintList(ColorStateList tint) { }
        @Override public void setTintMode(PorterDuff.Mode mode) { }
    }

    private void toggle() {
        if (current == null) return;
        if (playing(current.getPlaybackState())) current.getTransportControls().pause();
        else current.getTransportControls().play();
    }

    void next() {
        if (current != null) current.getTransportControls().skipToNext();
    }

    void previous() {
        if (current != null) current.getTransportControls().skipToPrevious();
    }

    /** The playing app's own screen: its leanback launch intent, else its phone one; null when it has neither. */
    Intent openIntent() {
        if (current == null) return null;
        PackageManager pm = ctx.getPackageManager();
        String pkg = current.getPackageName();
        Intent intent = pm.getLeanbackLaunchIntentForPackage(pkg);
        if (intent == null) intent = pm.getLaunchIntentForPackage(pkg);
        if (intent != null) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return intent;
    }
}
