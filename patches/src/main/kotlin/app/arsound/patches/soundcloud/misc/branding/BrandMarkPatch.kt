package app.arsound.patches.soundcloud.misc.branding

import app.arsound.patches.soundcloud.misc.SOUNDCLOUD_VERSION
import app.arsound.util.findInstructionIndicesReversed
import app.arsound.util.indexOfFirstInstruction
import app.revanced.com.android.tools.smali.dexlib2.mutable.MutableMethod
import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.extensions.fieldReference
import app.revanced.patcher.extensions.getInstruction
import app.revanced.patcher.firstClassDef
import app.revanced.patcher.patch.PatchException
import app.revanced.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction

private const val BRAND_MARK = "Lapp/revanced/extension/soundcloud/branding/BrandMark;"
private const val SETTINGS_ENTRY = "Lapp/revanced/extension/soundcloud/settings/SettingsEntry;"
private const val ICON_CHANGER = "Lcom/soundcloud/android/launcher/IconChanger;"
private const val APP_ICON = "Lcom/soundcloud/android/launcher/AppIcon;"
private const val SETTINGS_NAVIGATOR = "Lcom/soundcloud/android/listeners/navigation/DefaultSettingsFragmentNavigator;"
private const val ICON_CHANGE_TARGET = "Lcom/soundcloud/android/navigation/NavigationLinks\$Target\$IconChange;"
private const val ICON_CHANGE_FRAGMENT = "Lcom/soundcloud/android/settings/icon/change/IconChangeFragment;"

/** SoundCloud's small icon of every notification, which the branding makes the Arsound letter. */
private const val NOTIFICATION_ICON = "Lcom/soundcloud/android/ui/components/R\$drawable;->ic_logo_cloud_light:I"

private const val PLAYER_NOTIFICATION = "Lcom/soundcloud/android/playback/PlaybackNotificationProvider;"

/** The field the player's notification keeps its small icon in, set once when the class is loaded. */
private const val PLAYER_NOTIFICATION_ICON = "$PLAYER_NOTIFICATION->e:I"

/**
 * Where SoundCloud builds its notifications: the player (also what a "live island" beside the clock shows), the
 * downloads, an upload, a message, a follow that failed, a push message and the cast notification.
 */
private val NOTIFICATION_CLASSES = listOf(
    PLAYER_NOTIFICATION,
    "Lcom/soundcloud/android/offline/DownloadNotificationController;",
    "Lcom/soundcloud/android/creators/uploadv2/data/UploaderNotificationController;",
    "Lcom/soundcloud/android/messages/notification/DefaultMessagingNotificationController;",
    "Lcom/soundcloud/android/sync/affiliations/MyFollowingsSyncer\$FollowErrorNotificationBuilder;",
    "Lcom/soundcloud/android/moengage/DefaultMoEngageSdk;",
    "Lcom/soundcloud/android/cast/core/CastOptionsProvider;",
    // Not a notification: the logo in the corner of the community widget on the home screen, the same picture.
    "Lcom/soundcloud/android/widget/community/ui/components/SoundCloudLogoKt;",
)

/** After every read of the field into a register, the extension answers which icon it is to be. */
private fun MutableMethod.chooseIconAfterReads(field: String): Int {
    val reads = findInstructionIndicesReversed { opcode == Opcode.SGET && fieldReference?.toString() == field }
    reads.forEach { index ->
        val register = getInstruction<OneRegisterInstruction>(index).registerA
        addInstructions(
            index + 1,
            """
                invoke-static/range { v$register .. v$register }, $BRAND_MARK->mark(I)I
                move-result v$register
            """,
        )
    }
    return reads.size
}

/**
 * The small icon of SoundCloud's notifications follows the app icon the user chose: SoundCloud's cloud for one of
 * SoundCloud's icons, the Arsound letter otherwise (`BrandMark.mark`). The choice is made when a
 * notification is built, so a new icon shows with the next one. Part of the "Arsound" patch, not shown on its own.
 */
val brandMarkPatch = bytecodePatch {
    dependsOn(brandingPatch)

    compatibleWith("com.soundcloud.android"(SOUNDCLOUD_VERSION))

    apply {
        NOTIFICATION_CLASSES.forEach { type ->
            // The class initialiser of the player's notification only fills the field that is read below: answered
            // there, the icon would stay as it was when the class was loaded.
            val chosen = firstClassDef(type).methods.filter { it.name != "<clinit>" }
                .sumOf { it.chooseIconAfterReads(NOTIFICATION_ICON) }
            if (chosen == 0 && type != PLAYER_NOTIFICATION) throw PatchException("$type takes no notification icon any more")
        }
        val player = firstClassDef(PLAYER_NOTIFICATION).methods.sumOf { it.chooseIconAfterReads(PLAYER_NOTIFICATION_ICON) }
        if (player == 0) throw PatchException("The player's notification does not read its icon where expected")

        // SoundCloud's own icon switcher would disable LauncherActivity (breaking all ArsoundIcon_* aliases) and try
        // to enable SoundCloud's removed aliases: stop it and send native "App icon" entry points to Arsound's picker.
        val changerMethod = firstClassDef(ICON_CHANGER).methods.firstOrNull {
            it.parameterTypes == listOf(APP_ICON, APP_ICON) && it.returnType == "V"
        } ?: throw PatchException("SoundCloud IconChanger method not found")
        changerMethod.addInstructions(0, "return-void")

        val navMethod = firstClassDef(SETTINGS_NAVIGATOR).methods.firstOrNull { method ->
            method.indexOfFirstInstruction {
                (this as? ReferenceInstruction)?.reference?.toString()?.contains(ICON_CHANGE_TARGET) == true
            } >= 0
        } ?: throw PatchException("Settings navigator IconChange method not found")
        navMethod.addInstructions(
            0,
            """
                invoke-static {}, $SETTINGS_ENTRY->openAppIcons()V
                return-void
            """,
        )

        val fragmentMethod = firstClassDef(ICON_CHANGE_FRAGMENT).methods.firstOrNull {
            it.name == "onCreateView"
        } ?: throw PatchException("IconChangeFragment.onCreateView not found")
        fragmentMethod.addInstructions(
            0,
            """
                invoke-static { p0 }, $SETTINGS_ENTRY->openAppIconsFromFragment(Ljava/lang/Object;)Landroid/view/View;
                move-result-object v0
                if-eqz v0, :arsound_keep_icon_fragment
                return-object v0
                :arsound_keep_icon_fragment
            """,
        )
    }
}
