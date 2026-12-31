package app.revanced.extension.soundcloud.player;

import android.app.Activity;
import android.content.Context;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.RenderEffect;
import android.graphics.Shader;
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
import app.revanced.extension.soundcloud.lyrics.LyricsClock;
import app.revanced.extension.soundcloud.shared.Dimens;

/**
 * Plays animated covers (video or GIF / animated WebP) set on imported tracks inside the full-screen player.
 * <p>
 * Lives inside {@code artwork_holder} aligned exactly over {@code artwork_image_view}, so it works seamlessly with both
 * the rounded square cover ({@link WholeCover}) and SoundCloud's stretched full-bleed cover. When {@link WholeCover} is
 * enabled and the cover is a GIF / animated WebP, a lightweight blurred and darkened backdrop animation also plays
 * behind the square cover so the whole player background animates too. The still poster frame stays underneath for
 * instant display, lists, notifications, widgets and battery-saver fallback.
 */
public final class AnimatedTrackCover {
    private static final float WHOLE_COVER_CORNER_DP = 10f;
    /** Dark veil matching {@link CoverBackdrop#KEEP} (0.55 brightness -> 0.45 black veil). */
    private static final int BACKDROP_SCRIM_COLOR = 0x73000000;
    private static final int COVER_MAX_SHORT_SIDE = 720;
    private static final int BACKDROP_BLUR_SIDE_S = 48;
    private static final int BACKDROP_BLUR_SIDE_LEGACY = 24;
    private static final float BACKDROP_BLUR_SIGMA = 24f;

    private static final Map<View, WeakReference<Slot>> SLOTS = Collections.synchronizedMap(new WeakHashMap<>());
    /** Tracks every bound local-file player page so picking a GIF cover animates an already-open page at once. */
    private static final Map<View, PageBinding> BOUND_PAGES = Collections.synchronizedMap(new WeakHashMap<>());

    private static int artworkId = -1, holderId, imageId;
    private static volatile boolean appResumed = true;
    private static volatile boolean expandKnown;
    private static volatile float lastExpand = 1f;
    private static volatile String playingUrn;
    private static volatile String playingAudioName;

    private AnimatedTrackCover() {
    }

    private static final class PageBinding {
        final String urn;
        final File audio;
        final boolean flagCurrent;

        PageBinding(String urn, File audio, boolean flagCurrent) {
            this.urn = urn;
            this.audio = audio;
            this.flagCurrent = flagCurrent;
        }
    }

    /** Called from {@code LyricsHooks.onBind} for every player page bind (even when lyrics are disabled). */
    public static void onBind(View page, String urn, boolean current) {
        if (page == null) return;
        try {
            syncPlayingFromClockIfUnknown();
            File audio = LocalCovers.localFileForUrnText(urn);
            if (audio != null) {
                BOUND_PAGES.put(page, new PageBinding(urn, audio, current));
            } else {
                BOUND_PAGES.remove(page);
            }
            LocalCovers.AnimatedCover media = audio == null ? null : LocalCovers.animatedCoverFor(audio);
            Slot slot = slotFor(page);
            if (media == null) {
                if (slot != null) slot.bind(null, null, null, false);
                return;
            }
            if (slot == null) {
                slot = Slot.create(page);
                if (slot == null) return;
                SLOTS.put(page, new WeakReference<>(slot));
            }
            slot.bind(urn, audio, media, current);
        } catch (Throwable ex) {
            Logger.printException(() -> "Animated cover: could not bind page", ex);
        }
    }

    /** Called from {@code LyricsHooks.onSlide} as the player sheet opens or closes. */
    public static void onSlide(View page, float fraction) {
        expandKnown = true;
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
    public static void onClockChanged(String urn) {
        if (urn == null) return;
        playingUrn = urn;
        File playingAudio = LocalCovers.localFileForUrnText(urn);
        playingAudioName = playingAudio == null ? null : playingAudio.getName();
        for (Slot slot : snapshotSlots()) {
            try {
                slot.onPlayingTrackChanged();
            } catch (Throwable ex) {
                Logger.printException(() -> "Animated cover: could not follow clock change", ex);
            }
        }
    }

    /** Called when an imported track's cover is set or removed so an open player page updates immediately. */
    public static void onCoverChanged(File audio) {
        if (audio == null) return;
        final String targetName = audio.getName();
        Utils.runOnMainThread(() -> {
            LocalCovers.AnimatedCover updated = LocalCovers.animatedCoverFor(audio);
            List<Map.Entry<View, PageBinding>> pages = snapshotBoundPages();
            for (Map.Entry<View, PageBinding> entry : pages) {
                View page = entry.getKey();
                PageBinding binding = entry.getValue();
                if (page == null || binding == null || binding.audio == null) continue;
                if (!targetName.equals(binding.audio.getName())) continue;
                try {
                    Slot slot = slotFor(page);
                    if (updated == null) {
                        if (slot != null) slot.bind(null, null, null, false);
                    } else {
                        if (slot == null) {
                            slot = Slot.create(page);
                            if (slot == null) continue;
                            SLOTS.put(page, new WeakReference<>(slot));
                        }
                        slot.bind(binding.urn, audio, updated, binding.flagCurrent);
                    }
                } catch (Throwable ex) {
                    Logger.printException(() -> "Animated cover: could not refresh cover", ex);
                }
            }
            for (Slot slot : snapshotSlots()) {
                try {
                    slot.onCoverUpdated(audio, updated);
                } catch (Throwable ex) {
                    Logger.printException(() -> "Animated cover: could not refresh cover", ex);
                }
            }
        });
    }

    private static void syncPlayingFromClockIfUnknown() {
        if (playingUrn != null) return;
        String clockUrn = LyricsClock.urn();
        if (clockUrn != null) {
            playingUrn = clockUrn;
            File file = LocalCovers.localFileForUrnText(clockUrn);
            playingAudioName = file == null ? null : file.getName();
        }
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

    private static List<Map.Entry<View, PageBinding>> snapshotBoundPages() {
        synchronized (BOUND_PAGES) {
            return new ArrayList<>(BOUND_PAGES.entrySet());
        }
    }

    private static void loadIds() {
        if (artworkId >= 0) return;
        artworkId = Utils.getResourceIdentifier(ResourceType.ID, "artwork_view");
        if (artworkId == 0) artworkId = Utils.getResourceIdentifier(ResourceType.ID, "artwork");
        holderId = Utils.getResourceIdentifier(ResourceType.ID, "artwork_holder");
        imageId = Utils.getResourceIdentifier(ResourceType.ID, "artwork_image_view");
    }

    private static final class DecodedAnimation {
        final AnimatedImageDrawable cover;
        final AnimatedImageDrawable backdrop;

        DecodedAnimation(AnimatedImageDrawable cover, AnimatedImageDrawable backdrop) {
            this.cover = cover;
            this.backdrop = backdrop;
        }
    }

    /** One animated cover overlay attached to a player page's {@code artwork_holder}. */
    private static final class Slot extends FrameLayout implements View.OnLayoutChangeListener {
        private final View page;
        private final FrameLayout artwork;
        private final FrameLayout holder;
        private final View image;
        private final FrameLayout backdropLayer;
        private final ImageView backdropImage;

        private String boundUrn;
        private File boundAudio;
        private LocalCovers.AnimatedCover boundMedia;
        private String mediaStamp = "";
        private boolean flagCurrent;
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
        private AnimatedImageDrawable backdropAnimation;
        private WeakReference<Slot> pendingDecode;

        static Slot create(View page) {
            loadIds();
            View holderView = holderId == 0 ? null : page.findViewById(holderId);
            View imageView = imageId == 0 ? null : page.findViewById(imageId);
            if (!(holderView instanceof FrameLayout) || imageView == null) return null;
            FrameLayout holderFrame = (FrameLayout) holderView;
            FrameLayout artworkFrame = holderFrame.getParent() instanceof FrameLayout
                    ? (FrameLayout) holderFrame.getParent()
                    : (artworkId != 0 && page.findViewById(artworkId) instanceof FrameLayout
                    ? (FrameLayout) page.findViewById(artworkId) : null);
            return new Slot(page, artworkFrame, holderFrame, imageView);
        }

        private Slot(View page, FrameLayout artwork, FrameLayout holder, View image) {
            super(holder.getContext());
            this.page = page;
            this.artwork = artwork;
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
            if (WholeCover.isEnabled() && artwork != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                backdropLayer = new FrameLayout(getContext());
                backdropLayer.setClickable(false);
                backdropLayer.setFocusable(false);
                backdropLayer.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                backdropLayer.setVisibility(GONE);

                backdropImage = new ImageView(getContext());
                backdropImage.setScaleType(ImageView.ScaleType.CENTER_CROP);
                backdropImage.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    backdropImage.setRenderEffect(RenderEffect.createBlurEffect(
                            BACKDROP_BLUR_SIGMA, BACKDROP_BLUR_SIGMA, Shader.TileMode.CLAMP));
                }
                backdropLayer.addView(backdropImage, new LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                View scrim = new View(getContext());
                scrim.setBackgroundColor(BACKDROP_SCRIM_COLOR);
                scrim.setClickable(false);
                scrim.setFocusable(false);
                backdropLayer.addView(scrim, new LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                // Placed right beneath artwork_holder (above WholeCover's static backdrop at index 0) regardless of init order.
                int holderIndex = artwork.indexOfChild(holder);
                int insertIndex = holderIndex >= 0 ? holderIndex : 0;
                artwork.addView(backdropLayer, insertIndex, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            } else {
                backdropLayer = null;
                backdropImage = null;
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

        private float guessExpand() {
            if (page.getHeight() == 0 || !page.isShown()) return expand;
            int[] position = new int[2];
            page.getLocationInWindow(position);
            View root = page.getRootView();
            return root != null && root.getHeight() > 0 && position[1] < root.getHeight() * 0.35f ? 1f : 0f;
        }

        private void resyncState() {
            expand = AnimatedCoverPolicy.effectiveExpand(expandKnown, lastExpand, guessExpand());
            current = AnimatedCoverPolicy.isCurrentTrack(
                    boundUrn,
                    boundAudio == null ? null : boundAudio.getName(),
                    flagCurrent,
                    playingUrn,
                    playingAudioName);
        }

        void bind(String urn, File audio, LocalCovers.AnimatedCover media, boolean isCurrent) {
            boundUrn = urn;
            boundAudio = audio;
            flagCurrent = isCurrent;
            resyncState();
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
                hideBackdrop();
                return;
            }
            setVisibility(VISIBLE);
            syncBounds();
            updatePlayback();
        }

        void onCoverUpdated(File audio, LocalCovers.AnimatedCover updated) {
            if (boundAudio == null || !boundAudio.getName().equals(audio.getName())) return;
            bind(boundUrn, audio, updated, flagCurrent);
        }

        void onSlide(float fraction) {
            expand = fraction;
            updatePlayback();
        }

        void onPlayingTrackChanged() {
            if (boundAudio == null) return;
            boolean wasCurrent = current;
            resyncState();
            if (wasCurrent != current) {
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
            resyncState();
            updatePlayback();
        }

        @Override
        protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            windowVisible = visibility == VISIBLE;
            resyncState();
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
            backdropAnimation = null;
            if (backdropImage != null) backdropImage.setImageDrawable(null);
            hideBackdrop();
            texture = null;
            videoWidth = videoHeight = 0;
            mediaStamp = "";
        }

        private void hideBackdrop() {
            if (backdropLayer != null) backdropLayer.setVisibility(GONE);
        }

        private boolean mayPlay() {
            PowerManager power = (PowerManager) getContext().getSystemService(Context.POWER_SERVICE);
            boolean powerSave = power != null && power.isPowerSaveMode();
            return AnimatedCoverPolicy.mayPlay(
                    boundMedia != null, broken, mediaView != null,
                    current, appResumed, windowVisible, isAttachedToWindow(), expand, powerSave);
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
            hideBackdrop();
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
                // Stop then start so an AnimatedImageDrawable detached and re-attached always restarts its frame loop.
                animation.stop();
                animation.start();
                if (backdropAnimation != null && backdropLayer != null) {
                    backdropLayer.setVisibility(VISIBLE);
                    backdropAnimation.stop();
                    backdropAnimation.start();
                }
                return;
            }
            if (pendingDecode != null) return;
            pendingDecode = new WeakReference<>(this);
            decode(file, backdropImage != null, pendingDecode);
        }

        // Each request is its own identity. Neither the decoder nor its completion owns the page.
        private static void decode(File file, boolean withBackdrop, WeakReference<Slot> request) {
            Utils.runOnBackgroundThread(() -> {
                try {
                    Drawable coverDrawable = decodeOne(file, COVER_MAX_SHORT_SIDE, false);
                    AnimatedImageDrawable cover = coverDrawable instanceof AnimatedImageDrawable
                            ? (AnimatedImageDrawable) coverDrawable : null;
                    AnimatedImageDrawable backdrop = null;
                    if (cover != null && withBackdrop) {
                        int side = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                                ? BACKDROP_BLUR_SIDE_S : BACKDROP_BLUR_SIDE_LEGACY;
                        try {
                            Drawable bg = decodeOne(file, side, true);
                            if (bg instanceof AnimatedImageDrawable) backdrop = (AnimatedImageDrawable) bg;
                        } catch (Exception | OutOfMemoryError bgEx) {
                            Logger.printInfo(() -> "Animated cover: backdrop decode skipped: " + bgEx);
                        }
                    }
                    DecodedAnimation decoded = cover == null ? null : new DecodedAnimation(cover, backdrop);
                    Utils.runOnMainThread(() -> {
                        Slot slot = request.get();
                        if (slot != null) slot.finishDecode(request, decoded);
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

        private static Drawable decodeOne(File file, int limit, boolean byLongSide) throws Exception {
            return ImageDecoder.decodeDrawable(ImageDecoder.createSource(file), (decoder, info, source) -> {
                int w = info.getSize().getWidth(), h = info.getSize().getHeight();
                int[] target = byLongSide
                        ? AnimatedCoverPolicy.scaledSizeByLongSide(w, h, limit)
                        : AnimatedCoverPolicy.scaledSizeByShortSide(w, h, limit);
                if (target != null) {
                    decoder.setTargetSize(target[0], target[1]);
                }
            });
        }

        private void finishDecode(WeakReference<Slot> request, DecodedAnimation decoded) {
            if (pendingDecode != request) return;
            pendingDecode = null;
            if (decoded == null) {
                Logger.printInfo(() -> "Animated cover: file did not decode as AnimatedImageDrawable");
                broken = true;
                return;
            }
            if (!mayPlay() || !(mediaView instanceof ImageView)) return;
            animation = decoded.cover;
            animation.setRepeatCount(AnimatedImageDrawable.REPEAT_INFINITE);
            ((ImageView) mediaView).setImageDrawable(animation);
            animation.start();

            if (decoded.backdrop != null && backdropImage != null && backdropLayer != null) {
                backdropAnimation = decoded.backdrop;
                backdropAnimation.setRepeatCount(AnimatedImageDrawable.REPEAT_INFINITE);
                backdropImage.setImageDrawable(backdropAnimation);
                backdropLayer.setVisibility(VISIBLE);
                backdropAnimation.start();
            }
        }

        private void stopPlaying() {
            pendingDecode = null;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                if (animation != null) animation.stop();
                if (backdropAnimation != null) backdropAnimation.stop();
            }
            hideBackdrop();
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
