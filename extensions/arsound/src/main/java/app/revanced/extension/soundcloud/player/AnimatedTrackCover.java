package app.revanced.extension.soundcloud.player;

import android.app.Activity;
import android.content.Context;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.Drawable;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.PowerManager;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;

import java.io.File;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.ResourceType;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.local.LocalCovers;
import app.revanced.extension.soundcloud.shared.Dimens;

/**
 * Plays animated covers (video or GIF / animated WebP) set on imported tracks inside the full-screen player.
 * <p>
 * Lives inside {@code artwork_holder} aligned exactly over {@code artwork_image_view}, so it works seamlessly with both
 * the rounded square cover ({@link WholeCover}) and SoundCloud's stretched full-bleed cover. The still poster frame stays
 * underneath for instant display, lists, notifications, widgets and {@link WholeCover}'s blurred backdrop, and the
 * animated layer crossfades in once its first frame is ready. Muted, looping, taking no audio focus, and released as soon
 * as the player collapses, switches track or leaves the foreground.
 */
public final class AnimatedTrackCover {
    private static final float WHOLE_COVER_CORNER_DP = 10f;
    private static final Map<View, WeakReference<Slot>> SLOTS = Collections.synchronizedMap(new WeakHashMap<>());
    private static int artworkId = -1, holderId, imageId;
    private static volatile boolean appResumed = true;
    private static volatile float lastExpand = 1f;

    private AnimatedTrackCover() {
    }

    /** Called from {@code LyricsHooks.onBind} for every player page bind (even when lyrics are disabled). */
    public static void onBind(View page, String urn, boolean current) {
        if (page == null) return;
        try {
            File audio = LocalCovers.localFileForUrnText(urn);
            LocalCovers.AnimatedCover media = audio == null ? null : LocalCovers.animatedCoverFor(audio);
            Slot slot = slotFor(page);
            if (media == null) {
                if (slot != null) slot.bind(null, null, false);
                return;
            }
            if (slot == null) {
                slot = Slot.create(page);
                if (slot == null) return;
                SLOTS.put(page, new WeakReference<>(slot));
            }
            slot.bind(audio, media, current);
        } catch (Throwable ex) {
            Logger.printException(() -> "Animated cover: could not bind page", ex);
        }
    }

    /** Called from {@code LyricsHooks.onSlide} as the player sheet opens or closes. */
    public static void onSlide(View page, float fraction) {
        lastExpand = fraction;
        Slot slot = slotFor(page);
        if (slot != null) slot.onSlide(fraction);
    }

    /** Called from {@code UpdateChecker}'s screen hooks when an activity resumes. */
    public static void onActivityResumed(Activity activity) {
        appResumed = true;
        refreshAll();
    }

    /** Called from {@code UpdateChecker}'s screen hooks when an activity pauses. */
    public static void onActivityPaused(Activity activity) {
        appResumed = false;
        refreshAll();
    }

    /** Called from {@code LyricsManager.onClockChanged} when the active playing track changes. */
    public static void onClockChanged(String playingUrn) {
        if (playingUrn == null) return;
        File playingAudio = LocalCovers.localFileForUrnText(playingUrn);
        for (Slot slot : snapshotSlots()) {
            try {
                slot.onPlayingAudioChanged(playingAudio);
            } catch (Throwable ex) {
                Logger.printException(() -> "Animated cover: could not follow clock change", ex);
            }
        }
    }

    /** Called when an imported track's cover is set or removed so an open player page updates immediately. */
    public static void onCoverChanged(File audio) {
        if (audio == null) return;
        Utils.runOnMainThread(() -> {
            LocalCovers.AnimatedCover updated = LocalCovers.animatedCoverFor(audio);
            for (Slot slot : snapshotSlots()) {
                try {
                    slot.onCoverUpdated(audio, updated);
                } catch (Throwable ex) {
                    Logger.printException(() -> "Animated cover: could not refresh cover", ex);
                }
            }
        });
    }

    private static void refreshAll() {
        for (Slot slot : snapshotSlots()) {
            try {
                slot.updatePlayback();
            } catch (Throwable ex) {
                Logger.printException(() -> "Animated cover: could not update playback", ex);
            }
        }
    }

    // The holder owns its child. A strong map value would retain the weak key through the parent chain.
    private static Slot slotFor(View page) {
        WeakReference<Slot> ref = SLOTS.get(page);
        return ref == null ? null : ref.get();
    }

    private static List<Slot> snapshotSlots() {
        synchronized (SLOTS) {
            List<Slot> slots = new ArrayList<>();
            for (WeakReference<Slot> ref : SLOTS.values()) {
                Slot slot = ref.get();
                if (slot != null) slots.add(slot);
            }
            return slots;
        }
    }

    private static void loadIds() {
        if (artworkId >= 0) return;
        artworkId = Utils.getResourceIdentifier(ResourceType.ID, "artwork_view");
        if (artworkId == 0) artworkId = Utils.getResourceIdentifier(ResourceType.ID, "artwork");
        holderId = Utils.getResourceIdentifier(ResourceType.ID, "artwork_holder");
        imageId = Utils.getResourceIdentifier(ResourceType.ID, "artwork_image_view");
    }

    /** One animated cover overlay attached to a player page's {@code artwork_holder}. */
    private static final class Slot extends FrameLayout implements View.OnLayoutChangeListener {
        private final FrameLayout holder;
        private final View image;
        private File boundAudio;
        private LocalCovers.AnimatedCover boundMedia;
        private String mediaStamp = "";
        private boolean current;
        private float expand = lastExpand;
        private boolean windowVisible = true;
        private volatile boolean broken;

        private View mediaView;
        private MediaPlayer player;
        private Surface surface;
        private SurfaceTexture texture;
        private int videoWidth, videoHeight;
        private AnimatedImageDrawable animation;
        private WeakReference<Slot> pendingDecode;

        static Slot create(View page) {
            loadIds();
            View holderView = holderId == 0 ? null : page.findViewById(holderId);
            View imageView = imageId == 0 ? null : page.findViewById(imageId);
            if (!(holderView instanceof FrameLayout) || imageView == null) return null;
            return new Slot((FrameLayout) holderView, imageView);
        }

        private Slot(FrameLayout holder, View image) {
            super(holder.getContext());
            this.holder = holder;
            this.image = image;
            setClickable(false);
            setFocusable(false);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            setVisibility(GONE);
            if (WholeCover.isEnabled()) {
                float corner = Dimens.dpExact(getContext(), WHOLE_COVER_CORNER_DP);
                setOutlineProvider(new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, Outline outline) {
                        outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), corner);
                    }
                });
                setClipToOutline(true);
            }
            holder.addView(this, copyImageParams());
        }

        private FrameLayout.LayoutParams copyImageParams() {
            ViewGroup.LayoutParams src = image.getLayoutParams();
            if (src instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams from = (FrameLayout.LayoutParams) src;
                FrameLayout.LayoutParams copy = new FrameLayout.LayoutParams(from.width, from.height, from.gravity);
                copy.setMargins(from.leftMargin, from.topMargin, from.rightMargin, from.bottomMargin);
                return copy;
            }
            return new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }

        private void syncBounds() {
            ViewGroup.LayoutParams src = image.getLayoutParams();
            ViewGroup.LayoutParams dst = getLayoutParams();
            if (!(src instanceof FrameLayout.LayoutParams) || !(dst instanceof FrameLayout.LayoutParams)) return;
            FrameLayout.LayoutParams from = (FrameLayout.LayoutParams) src;
            FrameLayout.LayoutParams to = (FrameLayout.LayoutParams) dst;
            if (to.width == from.width && to.height == from.height && to.gravity == from.gravity
                    && to.leftMargin == from.leftMargin && to.topMargin == from.topMargin
                    && to.rightMargin == from.rightMargin && to.bottomMargin == from.bottomMargin) {
                return;
            }
            to.width = from.width;
            to.height = from.height;
            to.gravity = from.gravity;
            to.leftMargin = from.leftMargin;
            to.topMargin = from.topMargin;
            to.rightMargin = from.rightMargin;
            to.bottomMargin = from.bottomMargin;
            setLayoutParams(to);
        }

        void bind(File audio, LocalCovers.AnimatedCover media, boolean isCurrent) {
            boundAudio = audio;
            current = isCurrent;
            String nextStamp = media == null ? ""
                    : media.file.getPath() + "/" + media.file.lastModified() + "/" + media.file.length() + "/" + media.video;
            if (!nextStamp.equals(mediaStamp)) {
                stopPlaying();
                dropMedia();
                boundMedia = media;
                mediaStamp = nextStamp;
                broken = false;
                if (media != null) {
                    syncBounds();
                    buildMedia(media);
                }
            }
            if (media == null) {
                setVisibility(GONE);
                return;
            }
            setVisibility(VISIBLE);
            syncBounds();
            updatePlayback();
        }

        void onCoverUpdated(File audio, LocalCovers.AnimatedCover updated) {
            if (boundAudio == null || !boundAudio.getName().equals(audio.getName())) return;
            bind(audio, updated, current);
        }

        void onSlide(float fraction) {
            expand = fraction;
            updatePlayback();
        }

        void onPlayingAudioChanged(File playingAudio) {
            if (boundAudio == null) return;
            boolean nextCurrent = playingAudio != null && playingAudio.getName().equals(boundAudio.getName());
            if (nextCurrent != current) {
                current = nextCurrent;
                updatePlayback();
            }
        }

        @Override
        public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                   int oldLeft, int oldTop, int oldRight, int oldBottom) {
            if (boundMedia != null) {
                syncBounds();
                applyCrop();
            }
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            image.addOnLayoutChangeListener(this);
            syncBounds();
            windowVisible = getWindowVisibility() == VISIBLE;
            updatePlayback();
        }

        @Override
        protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            windowVisible = visibility == VISIBLE;
            updatePlayback();
        }

        @Override
        protected void onDetachedFromWindow() {
            windowVisible = false;
            image.removeOnLayoutChangeListener(this);
            stopPlaying();
            super.onDetachedFromWindow();
        }

        private void buildMedia(LocalCovers.AnimatedCover media) {
            if (media.video) {
                TextureView tv = new TextureView(getContext());
                tv.setOpaque(false);
                tv.setAlpha(0f);
                tv.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
                    @Override
                    public void onSurfaceTextureAvailable(SurfaceTexture surfaceTexture, int width, int height) {
                        texture = surfaceTexture;
                        applyCrop();
                        updatePlayback();
                    }

                    @Override
                    public void onSurfaceTextureSizeChanged(SurfaceTexture surfaceTexture, int width, int height) {
                        applyCrop();
                    }

                    @Override
                    public boolean onSurfaceTextureDestroyed(SurfaceTexture surfaceTexture) {
                        stopPlaying();
                        texture = null;
                        return true;
                    }

                    @Override
                    public void onSurfaceTextureUpdated(SurfaceTexture surfaceTexture) {
                        if (mediaView == tv && tv.getAlpha() < 0.01f) {
                            tv.animate().alpha(1f).setDuration(150).start();
                        }
                    }
                });
                mediaView = tv;
            } else {
                ImageView iv = new ImageView(getContext());
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                mediaView = iv;
            }
            addView(mediaView, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        private void dropMedia() {
            if (mediaView != null) {
                if (mediaView instanceof TextureView) ((TextureView) mediaView).setSurfaceTextureListener(null);
                mediaView.animate().cancel();
                removeView(mediaView);
            }
            mediaView = null;
            animation = null;
            texture = null;
            videoWidth = videoHeight = 0;
            mediaStamp = "";
        }

        private boolean mayPlay() {
            if (boundMedia == null || broken || mediaView == null) return false;
            if (!current || !appResumed || !windowVisible || !isAttachedToWindow() || expand <= 0.25f) return false;
            PowerManager power = (PowerManager) getContext().getSystemService(Context.POWER_SERVICE);
            return power == null || !power.isPowerSaveMode();
        }

        void updatePlayback() {
            if (!mayPlay()) {
                stopPlaying();
                return;
            }
            if (boundMedia.video) startVideo(boundMedia.file);
            else startAnimation(boundMedia.file);
        }

        private void startVideo(File file) {
            if (player != null || texture == null) return;
            MediaPlayer created = new MediaPlayer();
            try {
                surface = new Surface(texture);
                created.setSurface(surface);
                created.setDataSource(file.getPath());
                created.setLooping(true);
                created.setVolume(0f, 0f);
                created.setOnVideoSizeChangedListener((mp, width, height) -> {
                    if (mp != player) return;
                    videoWidth = width;
                    videoHeight = height;
                    applyCrop();
                });
                created.setOnInfoListener((mp, what, extra) -> {
                    if (mp == player && what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START && mediaView != null && mediaView.getAlpha() < 1f) {
                        mediaView.animate().alpha(1f).setDuration(150).start();
                    }
                    return false;
                });
                created.setOnPreparedListener(mp -> {
                    if (player == mp && mayPlay()) mp.start();
                });
                created.setOnErrorListener((mp, what, extra) -> {
                    if (mp != player) return true;
                    Logger.printInfo(() -> "Animated cover: video error " + what + "/" + extra);
                    broken = true;
                    stopPlaying();
                    return true;
                });
                player = created;
                created.prepareAsync();
            } catch (Exception | OutOfMemoryError ex) {
                Logger.printException(() -> "Animated cover: could not play video", ex);
                broken = true;
                player = created;
                stopPlaying();
            }
        }

        /** Center-crops the video inside the cover view so any aspect ratio fills the square/screen cleanly. */
        private void applyCrop() {
            if (!(mediaView instanceof TextureView) || videoWidth <= 0 || videoHeight <= 0) return;
            float width = mediaView.getWidth();
            float height = mediaView.getHeight();
            if (width <= 0 || height <= 0) return;
            float cover = Math.max(width / videoWidth, height / videoHeight);
            Matrix matrix = new Matrix();
            matrix.setScale(cover * videoWidth / width, cover * videoHeight / height, width / 2f, height / 2f);
            ((TextureView) mediaView).setTransform(matrix);
        }

        private void startAnimation(File file) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return;
            if (animation != null) {
                animation.start();
                return;
            }
            if (pendingDecode != null) return;
            pendingDecode = new WeakReference<>(this);
            decode(file, pendingDecode);
        }

        // Each request is its own identity. Neither the decoder nor its completion owns the page.
        private static void decode(File file, WeakReference<Slot> request) {
            Utils.runOnBackgroundThread(() -> {
                try {
                    Drawable drawable = ImageDecoder.decodeDrawable(ImageDecoder.createSource(file), (decoder, info, source) -> {
                        int w = info.getSize().getWidth(), h = info.getSize().getHeight();
                        int shortSide = Math.min(w, h);
                        if (shortSide > 720) {
                            float scale = 720f / shortSide;
                            decoder.setTargetSize(Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)));
                        }
                    });
                    Utils.runOnMainThread(() -> {
                        Slot slot = request.get();
                        if (slot != null) slot.finishDecode(request, drawable);
                    });
                } catch (Exception | OutOfMemoryError ex) {
                    Logger.printException(() -> "Animated cover: could not decode animation", ex);
                    Utils.runOnMainThread(() -> {
                        Slot slot = request.get();
                        if (slot != null) slot.finishDecode(request, null);
                    });
                }
            });
        }

        private void finishDecode(WeakReference<Slot> request, Drawable drawable) {
            if (pendingDecode != request) return;
            pendingDecode = null;
            if (!(drawable instanceof AnimatedImageDrawable)) {
                broken = true;
                return;
            }
            if (!mayPlay() || !(mediaView instanceof ImageView)) return;
            animation = (AnimatedImageDrawable) drawable;
            animation.setRepeatCount(AnimatedImageDrawable.REPEAT_INFINITE);
            ((ImageView) mediaView).setImageDrawable(animation);
            animation.start();
        }

        private void stopPlaying() {
            pendingDecode = null;
            if (animation != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                animation.stop();
            }
            MediaPlayer old = player;
            player = null;
            if (old != null) {
                try {
                    old.setOnPreparedListener(null);
                    old.setOnErrorListener(null);
                    old.setOnInfoListener(null);
                    old.setOnVideoSizeChangedListener(null);
                    old.reset();
                    old.release();
                } catch (Exception ignored) {
                }
            }
            if (surface != null) {
                surface.release();
                surface = null;
            }
            if (mediaView instanceof TextureView) {
                mediaView.animate().cancel();
                mediaView.setAlpha(0f);
            }
        }
    }
}
