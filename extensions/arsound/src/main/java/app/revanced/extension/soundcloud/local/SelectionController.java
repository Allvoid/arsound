package app.revanced.extension.soundcloud.local;

import android.view.View;

import java.util.List;

/** Host list controller for {@link PlaylistMultiSelect}. */
interface SelectionController {
    void exitMode();

    Object itemForView(View child);

    List<Object> selectableItems();

    default void onSelectionChanged() {}
}
