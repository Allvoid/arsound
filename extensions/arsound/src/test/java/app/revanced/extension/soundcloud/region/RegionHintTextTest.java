package app.revanced.extension.soundcloud.region;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class RegionHintTextTest {
    private static String all(boolean russian) {
        StringBuilder text = new StringBuilder();
        for (RegionHintText.Paragraph paragraph : RegionHintText.paragraphs(russian)) {
            text.append(paragraph.lead).append(' ').append(paragraph.body).append('\n');
        }
        return text.toString();
    }

    @Test
    public void russianTextNamesEveryButtonTheUserHasToPress() {
        String text = all(true);
        assertTrue(text.contains("VPN"));
        assertTrue(text.contains("«Обновления и данные»"));
        assertTrue(text.contains("«Сбросить данные SoundCloud»"));
        assertTrue(text.contains("«Сеть»"));
        assertTrue(text.contains("«Не выходить в сеть с IP выбранных стран»"));
    }

    @Test
    public void englishTextNamesEveryButtonTheUserHasToPress() {
        String text = all(false);
        assertTrue(text.contains("VPN"));
        assertTrue(text.contains("\"Updates and data\""));
        assertTrue(text.contains("\"Reset SoundCloud data\""));
        assertTrue(text.contains("\"Network\""));
        assertTrue(text.contains("\"Stay offline on IPs of chosen countries\""));
    }

    @Test
    public void bothLanguagesHaveTheSameSteps() {
        assertEquals(RegionHintText.paragraphs(true).length, RegionHintText.paragraphs(false).length);
        for (boolean russian : new boolean[]{true, false}) {
            RegionHintText.Paragraph[] paragraphs = RegionHintText.paragraphs(russian);
            assertEquals("", paragraphs[0].lead);
            for (int i = 1; i < paragraphs.length; i++) {
                assertTrue(paragraphs[i].lead.startsWith(i + ". "));
            }
        }
    }

    @Test
    public void textsAreNotEmptyAndDiffer() {
        assertFalse(RegionHintText.title(true).isEmpty());
        assertFalse(RegionHintText.title(true).equals(RegionHintText.title(false)));
        assertFalse(RegionHintText.dontShowAgain(true).equals(RegionHintText.dontShowAgain(false)));
        assertFalse(RegionHintText.bringBack(true).equals(RegionHintText.bringBack(false)));
    }

    @Test
    public void eachReasonHasDistinctTitleAndInlineLabel() {
        for (RegionHintText.Reason reason : new RegionHintText.Reason[]{
                RegionHintText.Reason.REGION_BLOCKED,
                RegionHintText.Reason.SUBSCRIPTION_GO,
                RegionHintText.Reason.SUBSCRIPTION_GO_PLUS,
        }) {
            assertFalse(RegionHintText.inlineLabel(reason, true).isEmpty());
            assertFalse(RegionHintText.inlineLabel(reason, false).isEmpty());
            assertFalse(RegionHintText.title(reason, true).equals(RegionHintText.title(reason, false)));
            assertEquals(RegionHintText.paragraphs(reason, true).length,
                    RegionHintText.paragraphs(reason, false).length);
        }
        assertEquals(RegionHintText.Reason.REGION_BLOCKED, RegionHint.reasonFor("BLOCKED", null, true));
        assertEquals(RegionHintText.Reason.SUBSCRIPTION_GO_PLUS, RegionHint.reasonFor("UPSELLABLE", "GO_PLUS", true));
        assertEquals(RegionHintText.Reason.SUBSCRIPTION_GO, RegionHint.reasonFor("UPSELLABLE", "GO", true));
        assertEquals(RegionHintText.Reason.REGION_BLOCKED,
                RegionHint.reasonFor("NOT_FOR_SALE", null, true, false, true, false, false, "AD_SUPPORTED", "SNIP"));
        assertEquals(RegionHintText.Reason.REGION_BLOCKED,
                RegionHint.reasonFor("NOT_FOR_SALE", null, true, false, true, false, false, "NOT_APPLICABLE", "SNIP"));
        assertEquals(RegionHintText.Reason.SUBSCRIPTION_GO_PLUS,
                RegionHint.reasonFor("NOT_FOR_SALE", null, true, false, true, false, true, "SUB_HIGH_TIER", "SNIP"));
        assertEquals(RegionHintText.Reason.UNKNOWN, RegionHint.reasonFor("AVAILABLE", null, true));
        assertEquals(null, RegionHint.reasonFor("AVAILABLE", null, false));
        assertEquals(RegionHintText.Reason.REGION_BLOCKED, RegionHint.reasonForFlags(true, false, false, false, null));
        assertEquals(RegionHintText.Reason.SUBSCRIPTION_GO_PLUS, RegionHint.reasonForFlags(false, true, false, true, "GO_PLUS"));
        assertEquals(RegionHintText.Reason.SUBSCRIPTION_GO, RegionHint.reasonForFlags(false, true, true, false, "GO"));
        assertEquals(RegionHintText.Reason.REGION_BLOCKED, RegionHint.reasonForFlags(false, true, false, false, null));
        assertEquals(null, RegionHint.reasonForFlags(false, false, false, false, null));
    }

    @Test
    public void reasonDialogsExplainWhatWorks() {
        String regionRu = RegionHintText.paragraphs(RegionHintText.Reason.REGION_BLOCKED, true)[0].body
                + RegionHintText.paragraphs(RegionHintText.Reason.REGION_BLOCKED, true)[1].lead
                + RegionHintText.paragraphs(RegionHintText.Reason.REGION_BLOCKED, true)[1].body;
        assertTrue(regionRu.contains("VPN"));
        assertTrue(regionRu.contains("НЕ подписка Go+"));

        String goPlusRu = RegionHintText.paragraphs(RegionHintText.Reason.SUBSCRIPTION_GO_PLUS, true)[0].body
                + RegionHintText.paragraphs(RegionHintText.Reason.SUBSCRIPTION_GO_PLUS, true)[1].lead
                + RegionHintText.paragraphs(RegionHintText.Reason.SUBSCRIPTION_GO_PLUS, true)[1].body;
        assertTrue(goPlusRu.contains("30-секундный"));
        assertTrue(goPlusRu.contains("Go+"));
    }
}
