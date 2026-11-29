package app.arsound.patches.soundcloud.analytics

import app.revanced.patcher.accessFlags
import app.revanced.patcher.definingClass
import app.revanced.patcher.gettingFirstMethodDeclaratively
import app.revanced.patcher.name
import app.revanced.patcher.parameterTypes
import app.revanced.patcher.patch.BytecodePatchContext
import app.revanced.patcher.returnType
import com.android.tools.smali.dexlib2.AccessFlags

private const val EVENT_LOGGER_PROVIDER =
    "Lcom/soundcloud/android/analytics/eventlogger/EventLoggerAnalyticsProvider;"

internal val BytecodePatchContext.trackEventMethod by gettingFirstMethodDeclaratively {
    definingClass(EVENT_LOGGER_PROVIDER)
    name("b")
    accessFlags(AccessFlags.PUBLIC)
    returnType("V")
    parameterTypes("Lcom/soundcloud/android/foundation/events/TrackingEvent;")
}

internal val BytecodePatchContext.trackPlaybackPerformanceMethod by gettingFirstMethodDeclaratively {
    definingClass(EVENT_LOGGER_PROVIDER)
    name("e")
    accessFlags(AccessFlags.PUBLIC)
    returnType("V")
    parameterTypes("Lcom/soundcloud/android/foundation/events/PlaybackPerformanceEvent;")
}

internal val BytecodePatchContext.trackPlaybackErrorMethod by gettingFirstMethodDeclaratively {
    definingClass(EVENT_LOGGER_PROVIDER)
    name("g")
    accessFlags(AccessFlags.PUBLIC)
    returnType("V")
    parameterTypes("Lcom/soundcloud/android/foundation/events/PlaybackErrorEvent;")
}

