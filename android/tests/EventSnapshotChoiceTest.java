package cn.local.micompanion;

import org.json.JSONArray;
import org.json.JSONObject;

public final class EventSnapshotChoiceTest {
    private static final long NOW = 1_800_000_000_000L, HOUR = 3_600_000L, MIN = 60_000L;

    public static void main(String[] args) throws Exception {
        JSONObject freshWeather = weather(NOW, NOW - MIN, 20);
        JSONObject freshHealth = health(NOW - HOUR, NOW - MIN, NOW, "ok");
        JSONObject freshScreen = screen(NOW - HOUR, NOW - MIN, NOW);
        JSONObject oldWeather = weather(NOW - 10 * MIN, NOW - 20 * MIN, 10);
        JSONObject oldHealth = health(NOW - 2 * HOUR, NOW - 35 * MIN, NOW - 30 * MIN, "stale");
        JSONObject oldScreen = screen(NOW - 2 * HOUR, NOW - 35 * MIN, NOW - 30 * MIN);
        JSONObject missing = category("missing", NOW, null, new JSONObject());
        JSONObject recentHistory = past(oldWeather, oldHealth, oldScreen);
        JSONObject twoDays = past(weather(NOW - 48 * HOUR, NOW - 48 * HOUR, 4),
                health(NOW - 49 * HOUR, NOW - 48 * HOUR, NOW - 48 * HOUR, "ok"),
                screen(NOW - 49 * HOUR, NOW - 48 * HOUR, NOW - 48 * HOUR));

        JSONObject body = choose(false, freshWeather, freshHealth, freshScreen, choice -> choice.offer("two-days-old", twoDays), false);
        assertSame(body, "weather", freshWeather);
        assertSame(body, "health", freshHealth);
        assertSame(body, "screen", freshScreen);
        check(!trigger(body).has("data_fallback"), "complete current sources must not report fallback");

        body = choose(false, missing, freshHealth, freshScreen, choice -> choice.offer("two-days-old", twoDays), true);
        assertSame(body, "weather", missing);
        assertSame(body, "health", freshHealth);
        assertSame(body, "screen", freshScreen);
        check("unavailable".equals(trigger(body).optString("data_fallback")), "old history cannot hide missing weather");
        check(unavailable(body, "weather") && !unavailable(body, "health"), "keep usable categories");

        body = choose(false, freshWeather, missing, missing, choice -> choice.offer("paired", recentHistory), true);
        assertSame(body, "weather", freshWeather);
        assertSame(body, "health", oldHealth);
        assertSame(body, "screen", oldScreen);
        check("previous_event".equals(trigger(body).optString("data_fallback")), "paired fallback not declared");
        check("paired".equals(trigger(body).getString("data_fallback_event_id")), "paired event ID");
        check(trigger(body).getLong("data_fallback_age_ms") == 35 * MIN, "history age comes from oldest evidence");

        JSONObject wrongWindow = screen(NOW - 2 * HOUR, NOW - 34 * MIN, NOW - 30 * MIN);
        JSONObject mismatched = past(oldWeather, oldHealth, wrongWindow);
        body = choose(false, freshWeather, missing, missing, choice -> choice.offer("wrong-screen", mismatched), true);
        assertSame(body, "health", oldHealth);
        check("missing".equals(body.getJSONObject("screen").getString("status")) && unavailable(body, "screen"),
                "a historical screen never follows health on a different interval");

        JSONObject boundaryWeather = weather(NOW, NOW - HOUR, 9);
        JSONObject weatherOnly = past(boundaryWeather, missing, missing);
        JSONObject healthOnly = past(missing, oldHealth, oldScreen);
        body = choose(false, missing, missing, missing, choice -> {
            choice.offer("weather", weatherOnly);
            choice.offer("health", healthOnly);
        }, true);
        assertSame(body, "weather", boundaryWeather);
        assertSame(body, "health", oldHealth);
        assertSame(body, "screen", oldScreen);
        check(!trigger(body).has("data_fallback_event_id"), "one ID would misdescribe mixed fallback");
        check("weather".equals(trigger(body).getJSONObject("data_fallback_event_ids").getString("weather"))
                && "health".equals(trigger(body).getJSONObject("data_fallback_event_ids").getString("screen")), "per-source origins");
        check(trigger(body).getLong("data_fallback_age_ms") == HOUR, "one hour inclusive");

        JSONObject renewedWeather = weather(NOW - MIN, NOW - HOUR - 1, 8);
        JSONObject renewedHealth = health(NOW - 2 * HOUR, NOW - HOUR - 1, NOW - MIN, "ok");
        JSONObject renewed = past(renewedWeather, renewedHealth, oldScreen).put("collected_at", ClientProtocol.timestamp(NOW - MIN));
        JSONObject future = past(weather(NOW, NOW + 1, 7), health(NOW - HOUR, NOW + 1, NOW, "ok"), oldScreen);
        JSONObject noEvidence = past(category("ok", NOW, null, new JSONObject().put("weather_code", "0")), missing, missing);
        JSONObject unusableStatus = past(category("missing", NOW, NOW - MIN, freshWeather.getJSONObject("fields")), missing, missing);
        JSONObject emptyFields = past(category("ok", NOW, NOW - MIN, new JSONObject()), missing, missing);
        body = choose(false, missing, missing, missing, choice -> {
            choice.offer("recollected-replay", renewed);
            choice.offer("future", future);
            choice.offer("no-timestamp", noEvidence);
            choice.offer("unusable-status", unusableStatus);
            choice.offer("empty-fields", emptyFields);
        }, true);
        check("unavailable".equals(trigger(body).optString("data_fallback")), "clock anomalies and renewed caches not eligible");
        check(unavailable(body, "weather") && unavailable(body, "health") && unavailable(body, "screen"), "all unavailable fields named");

        JSONObject cacheWeather = category("ok", NOW - MIN, null, new JSONObject().put("weather_code", "0")
                .put("cache_updated_at_epoch_ms", (double) (NOW - 2 * MIN)));
        JSONObject cacheHistory = past(cacheWeather, missing, missing);
        body = choose(false, missing, freshHealth, freshScreen, choice -> {
            choice.offer("observation", recentHistory);
            choice.offer("cache", cacheHistory);
        }, true);
        assertSame(body, "weather", cacheWeather);
        check("cache".equals(trigger(body).getString("data_fallback_event_id")), "newest real evidence wins");

        JSONObject partialHealth = category("missing", NOW, null, new JSONObject().put("daily_vitals",
                new JSONArray().put(new JSONObject().put("heart_rate_avg", 70))));
        body = choose(false, freshWeather, partialHealth, missing, choice -> choice.offer("older-pair", recentHistory), false);
        assertSame(body, "health", partialHealth);
        check(unavailable(body, "screen") && !unavailable(body, "health"), "partial new health survives without borrowing screen");
        JSONObject sameWindow = screen(NOW - HOUR, NOW - MIN, NOW - MIN);
        JSONObject otherZone = screen(NOW - HOUR, NOW - MIN, NOW - MIN);
        otherZone.getJSONObject("fields").put("timezone", "Asia/Singapore"); // Same UTC offset, different zone ID.
        JSONObject expiredScreen = screen(NOW - HOUR, NOW - MIN, NOW - HOUR - 1);
        JSONObject noScreenTime = screen(NOW - HOUR, NOW - MIN, NOW - MIN);
        noScreenTime.remove("collected_at");
        JSONObject noScreenZone = screen(NOW - HOUR, NOW - MIN, NOW - MIN);
        noScreenZone.getJSONObject("fields").remove("timezone");
        JSONObject[] rejected = {recentHistory, past(missing, missing, otherZone), past(missing, missing, expiredScreen),
                past(missing, missing, noScreenTime), past(missing, missing, noScreenZone)};
        body = choose(false, freshWeather, freshHealth, missing, choice -> {
            for (int i = 0; i < rejected.length; i++) choice.offer("invalid-" + i, rejected[i]);
        }, true);
        assertSame(body, "health", freshHealth);
        assertSame(body, "screen", missing);
        check(unavailable(body, "screen"), "do not reuse unmatched, untimed, expired, or zone-less screens");

        JSONObject screenOnly = past(oldWeather, freshHealth, sameWindow);
        body = choose(false, freshWeather, freshHealth, missing, choice -> choice.offer("same-window", screenOnly), true);
        assertSame(body, "weather", freshWeather);
        assertSame(body, "health", freshHealth);
        assertSame(body, "screen", sameWindow);
        check(!unavailable(body, "screen") && "same-window".equals(trigger(body).getString("data_fallback_event_id")),
                "matching historical screen alone can fill the missing category");
        JSONObject screenOrigins = trigger(body).getJSONObject("data_fallback_event_ids");
        check(screenOrigins.length() == 1 && "same-window".equals(screenOrigins.getString("screen")), "only screen is historical");

        JSONObject staleWeather = weather(NOW, NOW - 7 * HOUR, 20).put("status", "stale");
        body = choose(false, staleWeather, freshHealth, freshScreen, choice -> choice.offer("recent", recentHistory), false);
        assertSame(body, "weather", staleWeather);
        check(!trigger(body).has("data_fallback"), "current stale-but-usable weather retains its status and original data");
        JSONObject independentCycle = health(NOW - HOUR, NOW - MIN, NOW, "missing");
        body = choose(false, freshWeather, independentCycle, freshScreen, choice -> choice.offer("older-pair", recentHistory), false);
        assertSame(body, "health", independentCycle);
        assertSame(body, "screen", freshScreen);
        check(!trigger(body).has("data_fallback"), "cycle has its own valid status even if regular health rollups are missing");

        body = choose(false, freshWeather, missing, missing, choice -> { }, true);
        assertSame(body, "weather", freshWeather);
        check("unavailable".equals(trigger(body).optString("data_fallback")) && unavailable(body, "health")
                && unavailable(body, "screen"), "no stored payload is an explicit unavailable result");

        body = choose(true, missing, freshHealth, missing, choice -> choice.offer("older-pair", recentHistory), false);
        assertSame(body, "weather", missing);
        assertSame(body, "health", freshHealth);
        assertSame(body, "screen", missing);
        check(!trigger(body).has("data_fallback") && !trigger(body).has("data_unavailable"), "manual collection unchanged");
        System.out.println("EventSnapshotChoice: fresh, partial, bounded, paired, replay, and manual paths passed");
    }

    private static JSONObject choose(boolean manual, JSONObject weather, JSONObject health, JSONObject screen,
                                     EventSnapshotChoice.History rows, boolean expectLookup) throws Exception {
        StringBuilder calls = new StringBuilder();
        JSONObject body = new JSONObject().put("trigger", new JSONObject().put("collection_note", "fixed event time"));
        EventSnapshotChoice.collectInto(body, manual, NOW, new EventSnapshotChoice.Sources() {
            public JSONObject collect(String kind) { calls.append(kind).append(' '); return "weather".equals(kind) ? weather : health; }
            public JSONObject screenFor(JSONObject frozenHealth) {
                calls.append("screen ");
                check(frozenHealth == health, "screen collection must use the actual current health");
                return screen;
            }
        }, choice -> { calls.append("history"); rows.search(choice); });
        check(("weather health screen " + (expectLookup ? "history" : "")).contentEquals(calls), "collection order: " + calls);
        check("fixed event time".equals(trigger(body).getString("collection_note")), "original trigger timing note survives");
        return body;
    }

    private static JSONObject category(String status, long collected, Long source, JSONObject fields) throws Exception {
        return new JSONObject().put("status", status).put("collected_at", ClientProtocol.timestamp(collected))
                .put("source_updated_at", source == null ? JSONObject.NULL : ClientProtocol.timestamp(source)).put("fields", fields);
    }
    private static JSONObject weather(long collected, long observed, int temp) throws Exception {
        return category("ok", collected, observed, new JSONObject().put("temperature", new JSONObject().put("value", temp)));
    }
    private static JSONObject health(long start, long end, long collected, String overall) throws Exception {
        return category(overall, collected, null, new JSONObject().put("cycle", new JSONObject().put("status", "ok")
                .put("start_ms", start).put("end_ms", end).put("timezone", "Asia/Shanghai")));
    }
    private static JSONObject screen(long start, long end, long collected) throws Exception {
        return category("ok", collected, end, new JSONObject().put("interval_start", ClientProtocol.timestamp(start))
                .put("interval_end", ClientProtocol.timestamp(end)).put("timezone", "Asia/Shanghai")
                .put("screen_on_ms", 200).put("unlocked_use_ms", 100));
    }
    private static JSONObject past(JSONObject weather, JSONObject health, JSONObject screen) throws Exception {
        return new JSONObject().put("weather", weather).put("health", health).put("screen", screen);
    }
    private static JSONObject trigger(JSONObject body) throws Exception { return body.getJSONObject("trigger"); }
    private static boolean unavailable(JSONObject body, String kind) throws Exception {
        JSONArray list = trigger(body).optJSONArray("data_unavailable");
        for (int i = 0; list != null && i < list.length(); i++) if (kind.equals(list.optString(i))) return true;
        return false;
    }
    private static void assertSame(JSONObject body, String key, JSONObject expected) throws Exception {
        check(body.getJSONObject(key) == expected, "did not preserve selected " + key);
    }
    private static void check(boolean pass, String message) { if (!pass) throw new AssertionError(message); }
}
