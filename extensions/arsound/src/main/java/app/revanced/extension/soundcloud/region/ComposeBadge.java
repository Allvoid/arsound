package app.revanced.extension.soundcloud.region;

import android.content.Context;

import androidx.compose.runtime.Composer;
import androidx.compose.ui.Modifier;
import androidx.compose.ui.viewinterop.AndroidView_androidKt;

import java.util.EnumMap;
import java.util.Map;

import app.revanced.extension.soundcloud.shared.KotlinUnit;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;
import kotlin.jvm.functions.Function3;

/**
 * The hint badge as a piece of a Compose screen. Compose draws labels from lists of such pieces (a function of a
 * modifier, the composer and the change flags); this one hosts the badge view and carries the track's reason.
 */
final class ComposeBadge implements Function3<Object, Object, Object, Object> {
    private static final Map<RegionHintText.Reason, ComposeBadge> BY_REASON = new EnumMap<>(RegionHintText.Reason.class);

    static {
        for (RegionHintText.Reason reason : RegionHintText.Reason.values()) {
            BY_REASON.put(reason, new ComposeBadge(reason));
        }
    }

    static ComposeBadge of(RegionHintText.Reason reason) {
        ComposeBadge badge = BY_REASON.get(reason == null ? RegionHintText.Reason.UNKNOWN : reason);
        return badge != null ? badge : BY_REASON.get(RegionHintText.Reason.UNKNOWN);
    }

    private final Function1<Context, RegionHintBadge> factory;
    private final Function1<RegionHintBadge, Unit> update;

    private ComposeBadge(RegionHintText.Reason reason) {
        this.factory = context -> new RegionHintBadge(context, reason);
        this.update = badge -> {
            badge.setReason(reason);
            return KotlinUnit.INSTANCE;
        };
    }

    @Override
    public Object invoke(Object modifier, Object composer, Object changed) {
        AndroidView_androidKt.AndroidView(factory, (Modifier) modifier, update, (Composer) composer, 0, 0);
        return KotlinUnit.INSTANCE;
    }
}
