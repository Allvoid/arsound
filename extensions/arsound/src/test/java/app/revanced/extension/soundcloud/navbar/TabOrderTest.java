package app.revanced.extension.soundcloud.navbar;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.Test;

import app.revanced.extension.soundcloud.navbar.TabOrder.Placement;

public class TabOrderTest {
    private static final List<String> TABS = Arrays.asList("home", "feed", "search", "library");

    private static TabOrder.Arranged<String> arrange(List<String> tabs, String... hidden) {
        Set<String> away = new HashSet<>(Arrays.asList(hidden));
        return TabOrder.arrange(tabs, tab -> tab.equals("upgrade") ? Placement.LAST
                : away.contains(tab) ? Placement.HIDDEN : Placement.STAYS);
    }

    @Test
    public void nothingHiddenKeepsTheOrder() {
        TabOrder.Arranged<String> arranged = arrange(TABS);
        assertEquals(TABS, arranged.tabs);
        assertEquals(0, arranged.hiddenCount());
    }

    @Test
    public void hiddenTabsGoToTheEndInTheirOwnOrder() {
        TabOrder.Arranged<String> arranged = arrange(TABS, "home", "search");
        assertEquals(Arrays.asList("feed", "library", "home", "search"), arranged.tabs);
        assertEquals(Arrays.asList(true, true, false, false), arranged.shown);
    }

    @Test
    public void onlyTheLibraryCanStay() {
        TabOrder.Arranged<String> arranged = arrange(TABS, "home", "feed", "search");
        assertEquals("library", arranged.tabs.get(0));
        assertEquals(3, arranged.hiddenCount());
    }

    @Test
    public void theUpgradeTabStaysLastSoTheOthersDoNotShiftWhenItArrives() {
        List<String> withUpgrade = Arrays.asList("home", "feed", "search", "library", "upgrade");
        TabOrder.Arranged<String> before = arrange(TABS, "home", "search");
        TabOrder.Arranged<String> after = arrange(withUpgrade, "home", "search");
        assertEquals(Arrays.asList("feed", "library", "home", "search", "upgrade"), after.tabs);
        assertEquals(before.tabs, after.tabs.subList(0, 4));
        assertEquals(true, after.shown.get(4));
    }

    @Test
    public void arrangingTwiceChangesNothing() {
        TabOrder.Arranged<String> once = arrange(TABS, "feed");
        TabOrder.Arranged<String> twice = arrange(once.tabs, "feed");
        assertEquals(once.tabs, twice.tabs);
        assertEquals(once.shown, twice.shown);
    }

    @Test
    public void theInputIsNotChanged() {
        List<String> input = Arrays.asList("home", "library");
        TabOrder.Arranged<String> arranged = arrange(input, "home");
        assertEquals(Arrays.asList("home", "library"), input);
        assertEquals(Arrays.asList("library", "home"), arranged.tabs);
    }

    @Test
    public void theWaveComesRightAfterHome() {
        List<String> tabs = TabOrder.withExtra(TABS, "wave", "home"::equals, "wave"::equals);
        assertEquals(Arrays.asList("home", "wave", "feed", "search", "library"), tabs);
    }

    @Test
    public void withoutHomeTheWaveComesFirst() {
        List<String> tabs = TabOrder.withExtra(Arrays.asList("feed", "library"), "wave", "home"::equals, "wave"::equals);
        assertEquals(Arrays.asList("wave", "feed", "library"), tabs);
    }

    @Test
    public void theWaveIsNotAddedTwice() {
        List<String> once = TabOrder.withExtra(TABS, "wave", "home"::equals, "wave"::equals);
        assertEquals(once, TabOrder.withExtra(once, "wave", "home"::equals, "wave"::equals));
    }

    @Test
    public void aHiddenHomeLeavesTheWaveFirstOfTheShownTabs() {
        List<String> tabs = TabOrder.withExtra(TABS, "wave", "home"::equals, "wave"::equals);
        TabOrder.Arranged<String> arranged = arrange(tabs, "home");
        assertEquals(Arrays.asList("wave", "feed", "search", "library", "home"), arranged.tabs);
    }

    @Test
    public void listsThatDifferOnlyByAnIgnoredTabAreTheSame() {
        List<String> before = Arrays.asList("home", "wave", "feed", "search", "library");
        List<String> now = Arrays.asList("home", "wave", "feed", "search", "library", "upgrade");
        assertTrue(TabOrder.sameWithout(now, before, tab -> "upgrade".equals(tab)));
    }

    @Test
    public void aDifferenceInAnotherTabStaysADifference() {
        List<String> before = Arrays.asList("home", "feed", "library");
        List<String> now = Arrays.asList("home", "feed", "search", "library", "upgrade");
        assertFalse(TabOrder.sameWithout(now, before, tab -> "upgrade".equals(tab)));
    }

    @Test
    public void withNothingIgnoredTheListsAreCompared_asTheyAre() {
        assertFalse(TabOrder.sameWithout(Arrays.asList("a", "upgrade"), Arrays.asList("a"), tab -> false));
    }

    @Test
    public void reorderPutsKeyedTabsInTheUsersOrderAndKeepsOthersInPlace() {
        List<String> tabs = Arrays.asList("home", "feed", "plus", "search", "library");
        List<String> order = Arrays.asList("library", "search", "feed", "home");
        assertEquals(Arrays.asList("library", "search", "plus", "feed", "home"),
                TabOrder.reorder(tabs, tab -> tab.equals("plus") ? null : tab, order));
    }

    @Test
    public void reorderWithNoOrderChangesNothing() {
        assertEquals(TABS, TabOrder.reorder(TABS, tab -> tab, java.util.Collections.emptyList()));
    }

    @Test
    public void reorderPutsUnnamedKeysAfterTheNamedOnes() {
        assertEquals(Arrays.asList("library", "home", "feed", "search"),
                TabOrder.reorder(Arrays.asList("home", "feed", "search", "library"), tab -> tab, Arrays.asList("library")));
    }

    @Test
    public void arrangeAndReorderIsIdempotentWithPlusButtonHiddenTabAndCustomOrder() {
        List<String> serverTabs = Arrays.asList("home", "feed", "plus", "search", "library");
        List<String> order = Arrays.asList("home", "feed", "search", "library");
        Set<String> hidden = new HashSet<>(Arrays.asList("home"));
        java.util.function.Function<String, Placement> placement = tab -> "upgrade".equals(tab) ? Placement.LAST
                : hidden.contains(tab) ? Placement.HIDDEN : Placement.STAYS;
        java.util.function.Function<String, String> key = tab -> "plus".equals(tab) || "upgrade".equals(tab) ? null : tab;

        TabOrder.Arranged<String> first = TabOrder.arrangeAndReorder(serverTabs, placement, key, order);
        TabOrder.Arranged<String> second = TabOrder.arrangeAndReorder(first.tabs, placement, key, order);

        // MainNavController gets first.tabs and MainNavigationView runs arrange a second time via filterNavigationTabs:
        // both must agree on every index, including where the non-selectable "plus" button sits.
        assertEquals(Arrays.asList("feed", "plus", "search", "library", "home"), first.tabs);
        assertEquals(first.tabs, second.tabs);
        assertEquals(first.shown, second.shown);
    }

    @Test
    public void arrangeAndReorderKeepsIndicesAlignedWhenUpgradeIsDroppedBeforeSecondPass() {
        List<String> serverTabs = Arrays.asList("home", "feed", "plus", "search", "library", "upgrade");
        List<String> order = Arrays.asList("library", "home", "search", "feed");
        Set<String> hidden = new HashSet<>(Arrays.asList("home"));
        java.util.function.Function<String, Placement> placement = tab -> "upgrade".equals(tab) ? Placement.LAST
                : hidden.contains(tab) ? Placement.HIDDEN : Placement.STAYS;
        java.util.function.Function<String, String> key = tab -> "plus".equals(tab) || "upgrade".equals(tab) ? null : tab;

        TabOrder.Arranged<String> controllerTabs = TabOrder.arrangeAndReorder(serverTabs, placement, key, order);
        List<String> withoutUpgrade = controllerTabs.tabs.subList(0, controllerTabs.tabs.size() - 1);
        TabOrder.Arranged<String> viewTabs = TabOrder.arrangeAndReorder(withoutUpgrade, placement, key, order);

        assertEquals(controllerTabs.tabs.subList(0, viewTabs.tabs.size()), viewTabs.tabs);
    }
}
