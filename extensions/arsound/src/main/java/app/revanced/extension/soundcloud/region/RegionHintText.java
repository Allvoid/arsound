package app.revanced.extension.soundcloud.region;

/**
 * What the hint dialog and inline label say. The names of screens and buttons are those of the Arsound settings (see
 * {@code ReVancedSettingsActivity}); when one is renamed there, it is renamed here.
 */
final class RegionHintText {
    /**
     * Why SoundCloud restricted a track, from {@code TrackAccess}, {@code Track} policy/monetization fields,
     * and the geo-lock icon.
     * <p>
     * Real subscription tracks always carry {@code subMidTier}/{@code subHighTier} ({@code requiredPlan = GO/GO_PLUS}).
     * When SoundCloud marks a track {@code blocked=true} OR {@code snipped=true} with NO subscription tier
     * ({@code monetization=NOT_APPLICABLE} or {@code AD_SUPPORTED}), it is a regional restriction (or stale cached
     * policy from a restricted region without ad-supported playback) — not Go/Go+.
     */
    enum Reason {
        REGION_BLOCKED,
        SUBSCRIPTION_GO,
        SUBSCRIPTION_GO_PLUS,
        UNKNOWN
    }

    private RegionHintText() {
    }

    /** One step of the text: a short lead-in in bold, then the explanation. The lead-in may be empty. */
    static final class Paragraph {
        final String lead;
        final String body;

        Paragraph(String lead, String body) {
            this.lead = lead;
            this.body = body;
        }
    }

    /** Short text replacing SoundCloud's generic "Unavailable" label, or null to keep SoundCloud's text. */
    static String inlineLabel(Reason reason, boolean russian) {
        if (reason == null) return null;
        switch (reason) {
            case REGION_BLOCKED:
                return russian ? "Недоступно в регионе" : "Region blocked";
            case SUBSCRIPTION_GO:
                return russian ? "Нужен Go (30 сек)" : "Go only (30s)";
            case SUBSCRIPTION_GO_PLUS:
                return russian ? "Нужен Go+ (30 сек)" : "Go+ only (30s)";
            default:
                return null;
        }
    }

    static String title(boolean russian) {
        return title(Reason.UNKNOWN, russian);
    }

    static String title(Reason reason, boolean russian) {
        if (reason == null) reason = Reason.UNKNOWN;
        switch (reason) {
            case REGION_BLOCKED:
                return russian ? "Недоступно в этом регионе" : "Not available in this region";
            case SUBSCRIPTION_GO:
                return russian ? "Трек по подписке Go" : "SoundCloud Go track";
            case SUBSCRIPTION_GO_PLUS:
                return russian ? "Трек по подписке Go+" : "SoundCloud Go+ track";
            default:
                return russian ? "Почему трек недоступен" : "Why this track is unavailable";
        }
    }

    /** Where the settings of Arsound are, as the first run of the app tells it. */
    static String settingsPath(boolean russian) {
        return russian
                ? "Библиотека → шестерёнка справа сверху → «Arsound»"
                : "Library → the gear at the top right → \"Arsound\"";
    }

    static Paragraph[] paragraphs(boolean russian) {
        return paragraphs(Reason.UNKNOWN, russian);
    }

    static Paragraph[] paragraphs(Reason reason, boolean russian) {
        if (reason == null) reason = Reason.UNKNOWN;
        String path = settingsPath(russian);
        if (reason == Reason.REGION_BLOCKED) {
            if (russian) {
                return new Paragraph[]{
                        new Paragraph("", "Это НЕ подписка Go+: у трека нет флага подписки. SoundCloud закрыл или "
                                + "урезал его для страны вашего подключения/аккаунта (либо эта пометка осталась в "
                                + "старом кэше, например после входа с российского IP)."),
                        new Paragraph("1. Включите VPN другой страны.",
                                "Выберите страну, где SoundCloud работает полностью (например, Швецию, Германию "
                                        + "или Нидерланды), и подождите пару секунд."),
                        new Paragraph("2. Сбросьте данные SoundCloud.",
                                "Иначе приложение помнит старые ограничения из кэша. Откройте настройки Arsound ("
                                        + path + "), раздел «Обновления и данные», кнопка «Сбросить данные SoundCloud». "
                                        + "Вход в аккаунт, настройки Arsound, скачанные и импортированные треки и порядок "
                                        + "плейлистов останутся."),
                        new Paragraph("3. Закройте дорогу российскому IP.",
                                "В настройках Arsound откройте раздел «Сеть» и включите «Не выходить в сеть с IP выбранных "
                                        + "стран» (Россия отмечена по умолчанию), чтобы аккаунт не пометили снова."),
                };
            }
            return new Paragraph[]{
                    new Paragraph("", "This is NOT a Go+ subscription track: it has no subscription tier flag. "
                            + "SoundCloud blocked or snipped it for your connection/account country (or this mark stayed "
                            + "in the cache from a restricted IP)."),
                    new Paragraph("1. Turn on a VPN in another country.",
                            "Pick a country where SoundCloud works in full, such as Sweden, Germany, or the "
                                    + "Netherlands, and wait a few seconds."),
                    new Paragraph("2. Reset SoundCloud data.",
                            "Otherwise the app keeps the old restriction in its cache. Open Arsound settings (" + path
                                    + "), \"Updates and data\", \"Reset SoundCloud data\". Your login, Arsound settings, "
                                    + "downloaded and imported tracks and playlist order stay."),
                    new Paragraph("3. Shut the door on a Russian IP.",
                            "In the Arsound settings open \"Network\" and turn on \"Stay offline on IPs of chosen "
                                    + "countries\" (Russia is ticked by default) so the account is not marked again."),
            };
        }
        if (reason == Reason.SUBSCRIPTION_GO || reason == Reason.SUBSCRIPTION_GO_PLUS) {
            String plan = reason == Reason.SUBSCRIPTION_GO ? "Go" : "Go+";
            if (russian) {
                return new Paragraph[]{
                        new Paragraph("", "Это трек по платной подписке SoundCloud " + plan + ". Без подписки сервер "
                                + "SoundCloud отдаёт только 30-секундный отрывок — полного трека у приложения нет."),
                        new Paragraph("1. Смена региона не поможет.",
                                "Это ограничение подписки, а не региональная блокировка: VPN или смена страны его не снимут."),
                        new Paragraph("2. Где послушать целиком.",
                                "Обойти это в приложении нельзя — попробуйте найти этот же трек в поиске на вкладке «Arsound»."),
                };
            }
            return new Paragraph[]{
                    new Paragraph("", "This track requires a paid SoundCloud " + plan + " subscription. Without it, the "
                            + "SoundCloud server serves only a 30-second preview — the app never receives the full track."),
                    new Paragraph("1. Changing region will not help.",
                            "This is a subscription limit, not a regional block: a VPN or another country will not lift it."),
                    new Paragraph("2. Where to listen in full.",
                            "This cannot be bypassed in the app — try finding the same track in Search under the \"Arsound\" tab."),
            };
        }
        if (russian) {
            return new Paragraph[]{
                    new Paragraph("", "Трек с пометкой Go+, надписью «Недоступно в вашей стране» или серой подложкой "
                            + "ограничен самим SoundCloud. Причина зависит от пометки:"),
                    new Paragraph("1. Треки Go+ не обходятся.",
                            "Если на обложке значок Go+ и трек выделен серым, целиком он играет только с платной "
                                    + "подпиской SoundCloud Go+ (без неё доступен лишь 30-секундный отрывок). Обойти "
                                    + "это в приложении нельзя — можно найти этот же трек в поиске на вкладке «Arsound»."),
                    new Paragraph("2. Для заблокированных по стране — включите VPN.",
                            "Если трек недоступен в вашей стране (или выделен серым без Go+), значит SoundCloud "
                                    + "считает, что ваш аккаунт или подключение из России или другой страны с "
                                    + "блокировками. Включите VPN с другой страной (например, Германией или Нидерландами) "
                                    + "и подождите пару секунд."),
                    new Paragraph("3. Очистите кэш.",
                            "Иначе SoundCloud помнит старые блокировки. Откройте настройки Arsound (" + path
                                    + "), раздел «Обновления и данные», кнопка «Сбросить данные SoundCloud». "
                                    + "SoundCloud перезапустится и заново загрузит библиотеку, поэтому нужен интернет. "
                                    + "Вход в аккаунт, настройки Arsound, скачанные и импортированные треки и порядок "
                                    + "плейлистов останутся."),
                    new Paragraph("4. Закройте дорогу российскому IP.",
                            "В настройках Arsound откройте раздел «Сеть» и включите «Не выходить в сеть с IP выбранных "
                                    + "стран» (Россия отмечена по умолчанию). Когда VPN выключен или отвалился, "
                                    + "Arsound не будет обращаться к SoundCloud с российского IP, и аккаунт не "
                                    + "пометят снова."),
            };
        }
        return new Paragraph[]{
                new Paragraph("", "A track with a Go+ badge, a \"Not available in your country\" label, or a grey "
                        + "background is restricted by SoundCloud itself. The reason depends on the mark:"),
                new Paragraph("1. Go+ tracks cannot be bypassed.",
                        "Tracks with a Go+ badge and grey background play in full only with a paid SoundCloud Go+ "
                                + "subscription (without one only a 30-second preview is available). You can find the "
                                + "same track in Search under the \"Arsound\" tab."),
                new Paragraph("2. For region-blocked tracks, turn on a VPN.",
                        "If a track is unavailable in your country (or greyed out without Go+), SoundCloud thinks your "
                                + "account or connection is from Russia or another restricted country. Pick a country "
                                + "where SoundCloud works without limits, such as Germany or the Netherlands, and wait "
                                + "a few seconds."),
                new Paragraph("3. Clear the cache.",
                        "Otherwise SoundCloud remembers the old blocks. Open the Arsound settings (" + path
                                + "), the \"Updates and data\" section, the \"Reset SoundCloud data\" button. SoundCloud "
                                + "restarts and downloads your library again, so a connection is needed. Your login, "
                                + "Arsound settings, downloaded and imported tracks and playlist order stay."),
                new Paragraph("4. Shut the door on a Russian IP.",
                        "In the Arsound settings open the \"Network\" section and turn on \"Stay offline on IPs of "
                                + "chosen countries\" (Russia is ticked by default). While the VPN is off or has "
                                + "dropped, Arsound does not contact SoundCloud from a Russian IP, so the account "
                                + "is not marked again."),
        };
    }

    /** Said under the steps: how to bring the hint back after "Don't show again". */
    static String bringBack(boolean russian) {
        return russian
                ? "Вернуть эту подсказку можно в разделе «Сеть» настроек Arsound."
                : "You can bring this hint back in the \"Network\" section of the Arsound settings.";
    }

    static String dontShowAgain(boolean russian) {
        return russian ? "Больше не показывать" : "Don't show again";
    }

    static String badgeDescription(boolean russian) {
        return russian ? "Почему трек недоступен" : "Why the track is not available";
    }

    static String hiddenToast(boolean russian) {
        return russian
                ? "Подсказки скрыты. Вернуть: настройки Arsound → Сеть"
                : "Hints hidden. To bring them back: Arsound settings → Network";
    }

    static String settingTitle(boolean russian) {
        return russian ? "Подсказка у недоступных и Go+ треков" : "Hint on unavailable and Go+ tracks";
    }

    static String settingDescription(boolean russian) {
        return russian
                ? "У недоступных, серых и Go+ треков стоит значок «?»: нажмите на него, и Arsound объяснит, почему "
                + "трек недоступен и что делать. Выключено — значков нет."
                : "A \"?\" stands on unavailable, greyed-out, and Go+ tracks: tap it and Arsound explains why the "
                + "track is unavailable and what to do. Off means no icons.";
    }
}
