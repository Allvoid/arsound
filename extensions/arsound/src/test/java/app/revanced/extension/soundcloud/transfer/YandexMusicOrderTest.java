package app.revanced.extension.soundcloud.transfer;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class YandexMusicOrderTest {
    private static SourceTrack track(String id) {
        return new SourceTrack(id, Collections.singletonList("Artist"), "Title " + id, null, 0);
    }

    private static List<String> ids(List<SourceTrack> tracks) {
        List<String> ids = new ArrayList<>();
        for (SourceTrack track : tracks) ids.add(track.id);
        return ids;
    }

    @Test
    public void tracksAskedForByKeyTakeTheirOwnPlaces() {
        // The playlist: a whole track, two keys (one with its album), a whole track.
        List<Object> slots = Arrays.<Object>asList(track("1"), "2:77", "3", track("4"));
        List<SourceTrack> asked = Arrays.asList(track("2"), track("3"));
        assertEquals(Arrays.asList("1", "2", "3", "4"), ids(YandexMusic.inOrder(slots, asked)));
    }

    @Test
    public void aKeyWithoutATrackIsLeftOut() {
        List<Object> slots = Arrays.<Object>asList("1", track("2"), "3");
        assertEquals(Arrays.asList("2", "3"), ids(YandexMusic.inOrder(slots, Collections.singletonList(track("3")))));
    }

    @Test
    public void onlyKeysKeepTheOrderOfTheKeys() {
        // The service answers in its own order.
        List<Object> slots = Arrays.<Object>asList("5", "6", "7");
        List<SourceTrack> asked = Arrays.asList(track("7"), track("5"), track("6"));
        assertEquals(Arrays.asList("5", "6", "7"), ids(YandexMusic.inOrder(slots, asked)));
    }

    @Test
    public void aTrackListedTwiceStaysTwice() {
        List<Object> slots = Arrays.<Object>asList("5", track("1"), "5");
        assertEquals(Arrays.asList("5", "1", "5"), ids(YandexMusic.inOrder(slots, Collections.singletonList(track("5")))));
    }

    @Test
    public void partialYandexPlaylistStillKeepsReceivedEntries() throws Exception {
        List<String> notes = new ArrayList<>();
        // Declared trackCount > actual returned entries without pager.
        YandexMusic.PlaylistPage firstTwo = new YandexMusic.PlaylistPage(
                Arrays.<Object>asList(track("1"), track("2")), 2, "1\n2\n");
        List<Object> slots = YandexMusic.collectPlaylistSlots(firstTwo, 5, false, 0, 0, (page, perPage) -> {
            throw new AssertionError("Should not paginate without pager");
        }, notes::add);
        assertEquals(Arrays.asList("1", "2"), ids(YandexMusic.inOrder(slots, Collections.emptyList())));

        // Paged playlist where page 1 is empty, repeated, or fails: all stop cleanly and keep page 0.
        YandexMusic.PlaylistPage page0 = new YandexMusic.PlaylistPage(
                Collections.<Object>singletonList(track("1")), 1, "1\n");
        YandexMusic.PlaylistPage emptyPage = new YandexMusic.PlaylistPage(Collections.emptyList(), 0, "");
        List<Object> emptyNext = YandexMusic.collectPlaylistSlots(page0, 2, true, 1, 2, (p, pp) -> emptyPage, notes::add);
        assertEquals(Collections.singletonList("1"), ids(YandexMusic.inOrder(emptyNext, Collections.emptyList())));

        List<Object> repeatedNext = YandexMusic.collectPlaylistSlots(page0, 2, true, 1, 2, (p, pp) -> page0, notes::add);
        assertEquals(Collections.singletonList("1"), ids(YandexMusic.inOrder(repeatedNext, Collections.emptyList())));

        List<Object> failingNext = YandexMusic.collectPlaylistSlots(page0, 2, true, 1, 2, (p, pp) -> {
            throw new java.io.IOException("transient error");
        }, notes::add);
        assertEquals(Collections.singletonList("1"), ids(YandexMusic.inOrder(failingNext, Collections.emptyList())));

        // Normal second page still appends and preserves order even when total > received.
        YandexMusic.PlaylistPage page1 = new YandexMusic.PlaylistPage(
                Collections.<Object>singletonList(track("2")), 1, "2\n");
        List<Object> twoPages = YandexMusic.collectPlaylistSlots(page0, 4, true, 1, 3,
                (p, pp) -> p == 1 ? page1 : emptyPage, notes::add);
        assertEquals(Arrays.asList("1", "2"), ids(YandexMusic.inOrder(twoPages, Collections.emptyList())));
        org.junit.Assert.assertFalse(notes.isEmpty());
    }
}
