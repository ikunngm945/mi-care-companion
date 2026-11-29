package cn.local.micompanion;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Resolve the snapshot once, before the new event ID is persisted. No Android or network I/O. */
final class EventSnapshotChoice {
    static final long HISTORY_MAX_MS = 60 * 60_000L;
    private static final long WEEK_MS = 7 * 86_400_000L;

    interface Sources {
        JSONObject collect(String kind);
        JSONObject screenFor(JSONObject health);
    }
    interface History {
        void search(EventSnapshotChoice choice);
    }

    private final long now;
    private final boolean missingWeather, missingHealth, missingScreen;
    private final JSONObject weather, health, screen;
    private final long[] currentBounds;
    private Candidate oldWeather, oldHealth, oldScreen;

    private EventSnapshotChoice(Sources sources, long now) {
        this.now = now;
        weather = sources.collect("weather");
        health = sources.collect("health");
        screen = sources.screenFor(health);
        currentBounds = usableCycle(health, now);
        // A usable current weather cache, including one labelled stale, still takes priority over historical copies.
        missingWeather = !usable(weather);
        missingHealth = currentBounds == null && !partialHealth(health);
        missingScreen = !matchingScreen(screen, currentBounds);
    }

    static void collectInto(JSONObject body, boolean manual, long now, Sources sources, History history) throws JSONException {
        EventSnapshotChoice choice = new EventSnapshotChoice(sources, now);
        if (!manual && (choice.missingWeather || choice.missingHealth
                || (choice.missingScreen && choice.currentBounds != null))) history.search(choice);
        choice.write(body, manual);
    }

    void offer(String id, JSONObject past) {
        if (missingWeather) {
            JSONObject candidate = past.optJSONObject("weather");
            if (usable(candidate)) {
                long observed = epoch(candidate.opt("source_updated_at"));
                if (observed <= 0) observed = cacheTime(candidate.optJSONObject("fields").opt("cache_updated_at_epoch_ms"));
                long at = historyTime(candidate, observed);
                if (at > 0 && (oldWeather == null || at > oldWeather.at)) oldWeather = new Candidate(id, at, candidate, null);
            }
        }
        JSONObject priorScreen = past.optJSONObject("screen");
        if (missingScreen && currentBounds != null) {
            // UsageCollector stores its own zone and exact interval. A historical health object is not needed here.
            long at = historicalScreenTime(priorScreen, health, currentBounds);
            if (at > 0 && (oldScreen == null || at > oldScreen.at)) oldScreen = new Candidate(id, at, priorScreen, null);
        }
        if (missingHealth) {
            JSONObject candidate = past.optJSONObject("health");
            long[] bounds = usableCycle(candidate, now);
            if (bounds == null) return;
            long at = historyTime(candidate, bounds[1]);
            if (at <= 0) return;
            long screenAt = historicalScreenTime(priorScreen, candidate, bounds);
            JSONObject paired = screenAt > 0 ? priorScreen : null;
            if (paired != null) at = Math.min(at, screenAt);
            if (oldHealth == null || (oldHealth.screen == null && paired != null)
                    || ((oldHealth.screen == null) == (paired == null) && at > oldHealth.at)) {
                oldHealth = new Candidate(id, at, candidate, paired);
            }
        }
    }

    private long historicalScreenTime(JSONObject screen, JSONObject selectedHealth, long[] bounds) {
        if (!matchingScreen(screen, bounds)) return -1;
        String healthZone = selectedHealth.optJSONObject("fields").optJSONObject("cycle").optString("timezone");
        String screenZone = screen.optJSONObject("fields").optString("timezone");
        return healthZone.equals(screenZone) ? historyTime(screen, bounds[1]) : -1;
    }

    private long historyTime(JSONObject category, long observed) {
        // Normalization timestamps when the app read a cache; retain the source observation/cycle end as well.
        long collected = epoch(category.opt("collected_at"));
        long oldest = Math.min(collected, observed);
        return oldest > 0 && collected <= now && observed <= now && now - oldest <= HISTORY_MAX_MS ? oldest : -1;
    }

    private void write(JSONObject body, boolean manual) throws JSONException {
        JSONObject historicalScreen = oldScreen != null ? oldScreen.data : oldHealth != null ? oldHealth.screen : null;
        body.put("weather", oldWeather == null ? weather : oldWeather.data);
        body.put("health", oldHealth == null ? health : oldHealth.data);
        body.put("screen", historicalScreen != null ? historicalScreen : oldHealth != null ? unpairedScreen() : screen);
        if (manual) return;

        JSONObject trigger = body.getJSONObject("trigger");
        JSONArray unavailable = new JSONArray();
        if (missingWeather && oldWeather == null) unavailable.put("weather");
        if (missingHealth && oldHealth == null) unavailable.put("health");
        if (missingScreen && historicalScreen == null) unavailable.put("screen");
        if (unavailable.length() > 0) trigger.put("data_unavailable", unavailable);
        if (oldWeather == null && oldHealth == null && oldScreen == null) {
            if (unavailable.length() > 0) trigger.put("data_fallback", "unavailable");
            return;
        }
        JSONObject origins = new JSONObject();
        long oldest = now;
        String commonId = null;
        boolean singleOrigin = true;
        Candidate screenOrigin = oldScreen != null ? oldScreen : historicalScreen != null ? oldHealth : null;
        String[] names = {"weather", "health", "screen"};
        Candidate[] candidates = {oldWeather, oldHealth, screenOrigin};
        for (int i = 0; i < names.length; i++) {
            Candidate candidate = candidates[i];
            if (candidate == null) continue;
            origins.put(names[i], candidate.id);
            oldest = Math.min(oldest, candidate.at);
            if (commonId == null) commonId = candidate.id;
            else if (!commonId.equals(candidate.id)) singleOrigin = false;
        }
        trigger.put("data_fallback", "previous_event").put("data_fallback_event_ids", origins)
                .put("data_fallback_age_ms", now - oldest);
        if (singleOrigin) trigger.put("data_fallback_event_id", commonId);
    }

    private JSONObject unpairedScreen() throws JSONException {
        return new JSONObject().put("status", "missing").put("source_package", "android")
                .put("collected_at", ClientProtocol.timestamp(now)).put("source_updated_at", JSONObject.NULL)
                .put("fields", new JSONObject()).put("reason", "没有与回退健康快照同区间的历史屏幕数据");
    }

    private static final class Candidate {
        final String id;
        final long at;
        final JSONObject data, screen;
        Candidate(String id, long at, JSONObject data, JSONObject screen) {
            this.id = id; this.at = at; this.data = data; this.screen = screen;
        }
    }

    private static boolean usable(JSONObject category) {
        if (category == null) return false;
        String status = category.optString("status");
        JSONObject fields = category.optJSONObject("fields");
        return ("ok".equals(status) || "stale".equals(status)) && fields != null && fields.length() > 0;
    }

    private static boolean partialHealth(JSONObject category) {
        JSONObject fields = category == null ? null : category.optJSONObject("fields");
        if (fields == null) return false;
        JSONObject week = fields.optJSONObject("week_activity");
        if (week != null && "ok".equals(week.optString("status"))) return true;
        for (String name : new String[]{"daily_vitals", "today_workouts", "sleep_week"}) {
            JSONArray rows = fields.optJSONArray(name);
            if (rows != null && rows.length() > 0) return true;
        }
        return false;
    }

    private static long[] usableCycle(JSONObject category, long now) {
        // HealthSource's overall status reflects other measurements; the cycle has its own status.
        long[] bounds = screenBounds(category, now);
        if (bounds == null) return null;
        try { ZoneId.of(category.optJSONObject("fields").optJSONObject("cycle").optString("timezone")); }
        catch (java.time.DateTimeException invalid) { return null; }
        return bounds;
    }

    static long[] screenBounds(JSONObject category, long now) {
        JSONObject fields = category == null ? null : category.optJSONObject("fields");
        JSONObject cycle = fields == null ? null : fields.optJSONObject("cycle");
        if (cycle == null || !"ok".equals(cycle.optString("status"))) return null;
        long start = integer(cycle.opt("start_ms")), end = integer(cycle.opt("end_ms"));
        return start > 0 && end > start && end <= now && end - start <= WEEK_MS ? new long[]{start, end} : null;
    }

    private static boolean matchingScreen(JSONObject screen, long[] bounds) {
        if (bounds == null || !usable(screen)) return false;
        JSONObject fields = screen.optJSONObject("fields");
        long on = integer(fields.opt("screen_on_ms")), unlocked = integer(fields.opt("unlocked_use_ms"));
        return on >= 0 && on <= bounds[1] - bounds[0] && unlocked >= 0 && unlocked <= on
                && epoch(fields.opt("interval_start")) == bounds[0] && epoch(fields.opt("interval_end")) == bounds[1];
    }

    private static long integer(Object value) {
        return value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long
                ? ((Number) value).longValue() : -1;
    }

    private static long cacheTime(Object value) {
        // The weather projection stores epoch milliseconds as a JSON number, possibly a double.
        if (!(value instanceof Number)) return -1;
        double number = ((Number) value).doubleValue();
        return number > 0 && number <= 5_000_000_000_000L && number == Math.rint(number) ? (long) number : -1;
    }

    private static long epoch(Object value) {
        if (!(value instanceof String)) return -1;
        try { return OffsetDateTime.parse((String) value).toInstant().toEpochMilli(); }
        catch (RuntimeException invalid) { return -1; }
    }
}
