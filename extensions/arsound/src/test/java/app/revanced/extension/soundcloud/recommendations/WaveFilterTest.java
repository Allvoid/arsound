package app.revanced.extension.soundcloud.recommendations;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import org.junit.Test;

public class WaveFilterTest {
    private static WaveTraits closeTraits() {
        return WaveTraits.from("Deep House", "\"house\" \"happy\"", "Sunny Love", "upbeat summer song", "en", 124);
    }

    private static WaveTraits farTraits() {
        return WaveTraits.from("Metal", "\"metal\" \"aggressive\"", "Dark War", "heavy brutal scream", "ru", 180);
    }

    @Test
    public void traitsReadGenreMoodEnergyAndLanguage() {
        WaveTraits traits = closeTraits();
        assertTrue(traits.matchesGenre("house"));
        assertTrue(traits.matchesGenre("deep house"));
        assertFalse(traits.matchesGenre("metal"));
        assertEquals("happy", traits.mood);
        assertEquals(WaveTraits.ENERGY_MEDIUM, traits.energyLevel());
        assertEquals("en", traits.language);
    }

    @Test
    public void missingPartsAreGuessedFromTagsAndTempo() {
        WaveTraits aggressive = WaveTraits.from("", "hardstyle", "Big Drop", "", "", 0);
        assertEquals("aggressive", aggressive.mood);
        assertEquals(WaveTraits.ENERGY_HIGH, aggressive.energyLevel());

        WaveTraits calm = WaveTraits.from("", "piano lullaby", "Sleep", "", "", 0);
        assertEquals("calm", calm.mood);
        assertEquals(WaveTraits.ENERGY_LOW, calm.energyLevel());
    }

    @Test
    public void languageComesFromTheFieldOrTheScript() {
        assertEquals("ru", WaveTraits.from("house", "", "\u041c\u043e\u044f \u043f\u0435\u0441\u043d\u044f", "", "", 0).language);
        assertEquals("uk", WaveTraits.from("", "", "\u041c\u043e\u044f \u043f\u0456\u0441\u043d\u044f", "", "", 0).language);
        assertEquals("ja", WaveTraits.from("", "", "\u6771\u4eac\u306e\u6b4c", "", "", 0).language);
        assertEquals("ru", WaveTraits.from("", "", "English title", "", "ru-RU", 0).language);
        assertEquals("en", WaveTraits.from("", "", "English title", "", "", 0).language);
        assertEquals("ru", WaveTraits.normalizeLanguage("\u0440\u0443\u0441\u0441\u043a\u0438\u0439"));
        assertEquals("en", WaveTraits.normalizeLanguage("English"));
    }

    @Test
    public void filterSpecKeepsOnlyMatchingTracks() {
        WaveFilterSpec spec = new WaveFilterSpec("house", "happy", WaveFilterSpec.ENERGY_MEDIUM, "en",
                WaveFilterSpec.SIMILAR_NORMAL);
        assertTrue(spec.hasTraitFilter());
        assertTrue(spec.matches(closeTraits()));
        assertFalse(spec.matches(farTraits()));
        assertFalse(spec.matches(null));

        assertFalse(new WaveFilterSpec("metal", "", 0, "", WaveFilterSpec.SIMILAR_NORMAL).matches(closeTraits()));
        assertFalse(new WaveFilterSpec("", "sad", 0, "", WaveFilterSpec.SIMILAR_NORMAL).matches(closeTraits()));
        assertFalse(new WaveFilterSpec("", "", WaveFilterSpec.ENERGY_HIGH, "", WaveFilterSpec.SIMILAR_NORMAL).matches(closeTraits()));
        assertFalse(new WaveFilterSpec("", "", 0, "ru", WaveFilterSpec.SIMILAR_NORMAL).matches(closeTraits()));
        assertTrue(WaveFilterSpec.DEFAULT.matches(null));
    }

    @Test
    public void tasteIsCloserToTracksLikeTheSeeds() {
        WaveTaste taste = WaveTaste.of(Collections.singletonList(closeTraits()));
        assertTrue(taste.similarity(closeTraits()) > taste.similarity(farTraits()));
        assertEquals(0.5, WaveTaste.of(Collections.emptyList()).similarity(closeTraits()), 0.0001);
    }

    @Test
    public void moreAndLessSimilarChangeTheOrder() {
        Map<String, WaveTraits> traits = new LinkedHashMap<>();
        traits.put("close", closeTraits());
        traits.put("far", farTraits());
        List<WaveMixer.Offer> offers = Arrays.asList(
                new WaveMixer.Offer("close", 1.0), new WaveMixer.Offer("far", 1.0));
        WaveTaste taste = WaveTaste.of(Collections.singletonList(closeTraits()));

        WaveMixer more = new WaveMixer(Collections.emptyList(), Collections.emptyList(), new Random(21),
                urn -> "", Collections.emptyMap(), Collections.emptyList(), 2,
                traits::get, taste, WaveFilterSpec.SIMILAR_MORE,
                Collections.emptySet(), Collections.emptySet());
        assertEquals("close", more.mix(offers, 2).get(0));

        WaveMixer less = new WaveMixer(Collections.emptyList(), Collections.emptyList(), new Random(21),
                urn -> "", Collections.emptyMap(), Collections.emptyList(), 2,
                traits::get, taste, WaveFilterSpec.SIMILAR_LESS,
                Collections.emptySet(), Collections.emptySet());
        assertEquals("far", less.mix(offers, 2).get(0));
    }

    @Test
    public void manualBanRemovesAnArtistAndBoostPutsItFirst() {
        Map<String, String> artists = new LinkedHashMap<>();
        artists.put("banned", "bad");
        artists.put("boosted", "star");
        artists.put("regular", "plain");
        WaveMixer mixer = new WaveMixer(Collections.emptyList(), Collections.emptyList(), new Random(22),
                artists::get, Collections.emptyMap(), Collections.emptyList(), 2,
                null, null, WaveFilterSpec.SIMILAR_NORMAL,
                new HashSet<>(Collections.singletonList("bad")),
                new HashSet<>(Collections.singletonList("star")));
        List<String> mixed = mixer.mix(Arrays.asList(
                new WaveMixer.Offer("banned", 100.0),
                new WaveMixer.Offer("boosted", 1.0),
                new WaveMixer.Offer("regular", 1.0)), 3);
        assertFalse(mixed.contains("banned"));
        assertEquals("boosted", mixed.get(0));
    }
}
