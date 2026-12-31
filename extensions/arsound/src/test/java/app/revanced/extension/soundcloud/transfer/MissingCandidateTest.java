package app.revanced.extension.soundcloud.transfer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import app.revanced.extension.soundcloud.download.ClientProfiles;

public class MissingCandidateTest {
    @Test
    public void cleanLabelStripsNotCheckedNotes() {
        assertEquals("Artist — Song",
                MissingCandidate.cleanLabel("Artist — Song (не проверен: ошибка сети)"));
        assertEquals("Artist — Song",
                MissingCandidate.cleanLabel("Artist — Song (not checked: network error)"));
        assertEquals("Artist — Song (Live)",
                MissingCandidate.cleanLabel("Artist — Song (Live)"));
    }

    @Test
    public void queryAndFallbackParseArtistAndTitle() {
        assertEquals("Daft Punk Around the World",
                MissingCandidate.queryOfLabel("Daft Punk — Around the World"));
        assertEquals("Around the World",
                MissingCandidate.titleFallbackOfLabel("Daft Punk — Around the World"));
        assertEquals("Solo Title", MissingCandidate.queryOfLabel("Solo Title"));
        assertEquals("", MissingCandidate.titleFallbackOfLabel("Solo Title"));
        assertEquals("Band Track",
                MissingCandidate.queryOfLabel("Band - Track (не проверен: ошибка сети)"));
    }

    @Test
    public void pickFirstCandidateSkipsBlockedAndGoPlusSnipTracks() {
        ClientProfiles.FoundTrack blocked = new ClientProfiles.FoundTrack("1", "Blocked", "U", "BLOCK", 120_000);
        ClientProfiles.FoundTrack snip = new ClientProfiles.FoundTrack("2", "Preview", "U", "SNIP", 180_000);
        ClientProfiles.FoundTrack allow = new ClientProfiles.FoundTrack("3", "Full", "U", "ALLOW", 200_000);
        ClientProfiles.FoundTrack monetize = new ClientProfiles.FoundTrack("4", "Full2", "U", "MONETIZE", 210_000);

        assertEquals("3", MissingCandidate.pickFirstCandidate(Arrays.asList(blocked, snip, allow, monetize)).id);
        assertEquals("4", MissingCandidate.pickFirstCandidate(Arrays.asList(snip, monetize)).id);
        assertNull(MissingCandidate.pickFirstCandidate(Arrays.asList(blocked, snip)));
        assertNull(MissingCandidate.pickFirstCandidate(Collections.emptyList()));
        assertEquals(2, MissingCandidate.fullCandidates(Arrays.asList(blocked, snip, allow, monetize, allow)).size());
    }

    @Test
    public void jsonRoundTripAndBackwardCompatWork() throws Exception {
        SourceTrack source = new SourceTrack("ya:42", Collections.singletonList("Кино"), "Группа крови", null, 285_000);
        ClientProfiles.FoundTrack hit = new ClientProfiles.FoundTrack("98765", "Kino - Gruppa Krovi", "Uploader", "SNIP", 284_000);
        MissingCandidate candidate = MissingCandidate.fromSource(source, source.label(), hit, true);

        assertTrue(candidate.hasCandidate());
        assertTrue(candidate.previewOnly);
        assertTrue(candidate.searched);
        assertEquals("soundcloud:tracks:98765", candidate.urn);
        assertEquals("4:44", MissingCandidate.formatDuration(candidate.durationMs));

        TransferRecord record = new TransferRecord("PLAYLIST:u:1", "My Mix", 123456789L, 10, 9,
                Collections.singletonList("soundcloud:playlists:555"),
                Collections.singletonList(source.label()), TransferRecord.LIKES_NOT_ASKED,
                Collections.singletonList(candidate));
        JSONObject json = record.toJson();
        TransferRecord parsed = TransferRecord.fromJson(json);

        assertEquals(1, parsed.candidates.size());
        MissingCandidate back = parsed.candidates.get(0);
        assertEquals("ya:42", back.sourceId);
        assertEquals("soundcloud:tracks:98765", back.urn);
        assertEquals("98765", back.trackId);
        assertEquals("Kino - Gruppa Krovi", back.title);
        assertEquals("Uploader", back.artist);
        assertEquals(284_000L, back.durationMs);
        assertTrue(back.previewOnly);
        assertTrue(back.searched);

        // Older history JSON without "candidates" still parses cleanly with an empty list.
        JSONObject legacy = new JSONObject()
                .put("key", "PLAYLIST:u:1")
                .put("title", "Legacy")
                .put("time", 100L)
                .put("total", 5)
                .put("found", 4)
                .put("playlists", new JSONArray(Collections.singletonList("soundcloud:playlists:1")))
                .put("missing", new JSONArray(Collections.singletonList("Artist — Missing Song")))
                .put("liked", -1);
        TransferRecord legacyParsed = TransferRecord.fromJson(legacy);
        assertEquals(1, legacyParsed.missing.size());
        assertTrue(legacyParsed.candidates.isEmpty());
        MissingCandidate fromLegacy = MissingCandidate.fromLabel(legacyParsed.missing.get(0));
        assertFalse(fromLegacy.hasCandidate());
        assertFalse(fromLegacy.searched);
        assertEquals("Artist Missing Song", fromLegacy.query);
        assertEquals("Missing Song", fromLegacy.titleFallback);
    }

    @Test
    public void exportFileNameSanitizesUnsafeCharacters() {
        String name = MissingCandidate.exportFileName("Rock / Metal: 2026*?", "not found");
        assertNotNull(name);
        assertFalse(name.contains("/"));
        assertFalse(name.contains(":"));
        assertFalse(name.contains("*"));
        assertTrue(name.endsWith(".txt"));
    }
}
