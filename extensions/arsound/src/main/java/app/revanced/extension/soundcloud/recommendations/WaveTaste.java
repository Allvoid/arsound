package app.revanced.extension.soundcloud.recommendations;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/** The traits of the seeds of a wave, so a candidate can be scored by how close it is to the taste. Pure, no Android. */
final class WaveTaste {
    private static final int MAX_SAMPLES = 48;

    private final List<WaveTraits> samples;

    private WaveTaste(List<WaveTraits> samples) {
        this.samples = samples;
    }

    static WaveTaste of(Collection<WaveTraits> traits) {
        if (traits == null || traits.isEmpty()) return new WaveTaste(Collections.emptyList());
        List<WaveTraits> kept = new ArrayList<>();
        for (WaveTraits value : traits) {
            if (value == null) continue;
            kept.add(value);
            if (kept.size() >= MAX_SAMPLES) break;
        }
        return new WaveTaste(kept);
    }

    boolean isEmpty() {
        return samples.isEmpty();
    }

    /** How close the candidate is to the seeds on average, 0 to 1; 0.5 when there is nothing to compare. */
    double similarity(WaveTraits traits) {
        if (traits == null || samples.isEmpty()) return 0.5;
        double total = 0;
        for (WaveTraits sample : samples) total += traits.similarityTo(sample);
        return total / samples.size();
    }
}
