package cn.local.micompanion;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.TimeZone;
import org.json.JSONArray;
import org.json.JSONObject;

public final class HealthDailySummaryTest {
    private static final TimeZone SHANGHAI = TimeZone.getTimeZone("Asia/Shanghai");
    private static final LocalDate DAY = LocalDate.parse("2026-11-13");
    private static final long START = DAY.atStartOfDay(SHANGHAI.toZoneId()).toEpochSecond();
    private static final long LABEL = DAY.toEpochDay() * 86400;
    private static final long NOW = (START + 86400 + 3600) * 1000;
    private static final String[] REMOVED = {"low_sampling_periods", "typical_hourly_count", "comparison_hours", "sampling_note", "heart_rate_count"};

    public static void main(String[] args) throws Exception {
        Fixture fixture = new Fixture();
        for (int h = 0; h < 2; h++) for (int m = 0; m < 10; m++)
            fixture.heart(START + h * 3600 + m * 60, 60 + h * 20);
        fixture.heart(START, 60); // duplicate timestamp
        fixture.heart(START + 7200, 0); // invalid sensor value
        fixture.heart(START + 7500, 120); // future point for today's query
        fixture.totals.put(DAY.toString(), new JSONObject().put("steps", 3610)
                .put("activity_kcal", 95.25).put("moderate_vigorous_minutes", 0));
        fixture.totals.put(DAY.plusDays(1).toString(), new JSONObject().put("steps", 0)
                .put("activity_kcal", 0).put("moderate_vigorous_minutes", 18));
        fixture.totals.put(DAY.plusDays(2).toString(), new JSONObject().put("steps", 5));
        for (int i = 0; i < 110; i++) fixture.sport(START + i, LABEL, START + i, START + i + 10, 22, false);
        fixture.sport(START - 10, LABEL, START, START + 10, 22, false); // different DB key, duplicate projection
        fixture.sport(START - 1, LABEL - 86400, START + 60, START + 650, 22, false); // old LA label + displaced DB key
        fixture.sport(START - 5, LABEL, START, START + 10, 23, false); // distinct type, same start/end
        fixture.sport(START - 7, LABEL, START, START + 11, 22, false); // distinct end, same start/type
        fixture.sport(START + 900, LABEL, START - 900, START + 900, 22, false); // only payload decides local date
        fixture.sport(START + 901, LABEL, START + 901, START + 950, 22, true); // deleted
        fixture.sport(START + 902, LABEL, START + 902, START + 900, 22, false); // malformed bounds
        fixture.sport(START + 86390, LABEL, START + 86390, START + 86410, 22, false); // cross-midnight
        fixture.sport(START + 86401, LABEL + 86400, START + 86401, START + 90900, 22, false); // not ended yet

        JSONObject result = fixture.query(day(DAY), NOW, SHANGHAI);
        JSONObject hr = result.getJSONObject("heart_rate").getJSONObject("summary");
        eq(21, hr.getInt("count")); eq(60, hr.getInt("min")); eq(120, hr.getInt("max"));
        JSONObject empty = result.getJSONObject("stress").getJSONObject("summary");
        eq(0, empty.getInt("count")); nullField(empty, "min"); nullField(empty, "average");
        if (!result.has("sleep")) throw new AssertionError(result);
        for (String removed : REMOVED) if (result.toString().contains(removed)) throw new AssertionError(result);
        JSONObject activity = activity(result);
        eq(114, activity.getInt("activity_count")); eq(3610, activity.getInt("steps"));
        eq(0, activity.getInt("moderate_vigorous_minutes"));
        if (activity.getDouble("activity_kcal") != 95.25) throw new AssertionError(activity);

        JSONObject partial = fixture.query(new JSONObject(), (START + 7250) * 1000, SHANGHAI);
        eq(20, partial.getJSONObject("heart_rate").getJSONObject("summary").getInt("count"));
        eq(113, activity(partial).getInt("activity_count")); // underway and future records excluded
        if (partial.getJSONObject("heart_rate").getJSONObject("summary").getDouble("average") != 70) throw new AssertionError(partial);
        JSONObject range = fixture.query(new JSONObject().put("start_date", DAY.toString()).put("end_date", DAY.plusDays(2).toString()), NOW, SHANGHAI);
        JSONArray days = range.getJSONArray("days"); eq(3, days.length());
        eq(114, activity(days.getJSONObject(0)).getInt("activity_count"));
        eq(0, activity(days.getJSONObject(1)).getInt("activity_count"));
        eq(0, activity(days.getJSONObject(1)).getInt("steps"));
        eq(18, activity(days.getJSONObject(1)).getInt("moderate_vigorous_minutes"));
        JSONObject future = days.getJSONObject(2);
        if (!"missing".equals(future.getString("status"))) throw new AssertionError(future);
        allMissing(activity(future));

        fixture.noProjectionTable = true;
        activity = activity(fixture.query(day(DAY), NOW, SHANGHAI));
        eq(114, activity.getInt("activity_count")); nullField(activity, "steps");
        fixture.noSportTable = true;
        allMissing(activity(fixture.query(day(DAY), NOW, SHANGHAI)));
        fixture.noSportTable = false;
        fixture.sports = new JSONArray().put(new JSONObject().put("time", START).put("label", LABEL).put("value", "{broken"));
        allMissing(activity(fixture.query(day(DAY), NOW, SHANGHAI)));
        fixture.noProjectionTable = false;
        fixture.totals.put(DAY.toString(), new JSONObject().put("steps", -1).put("activity_kcal", "0").put("moderate_vigorous_minutes", 9000));
        allMissing(activity(fixture.query(day(DAY), NOW, SHANGHAI)));
        fixture.sports = new JSONArray();
        for (int i = 0; i < 2048; i++) fixture.sport(START + 40, LABEL, START + 40, START + 50, 22, false);
        eq(1, activity(fixture.query(day(DAY), NOW, SHANGHAI)).getInt("activity_count"));
        fixture.sport(START + 41, LABEL, START + 41, START + 51, 22, false);
        nullField(activity(fixture.query(day(DAY), NOW, SHANGHAI)), "activity_count");
        fixture.sports = new JSONArray();
        fixture.sport(START + 40, LABEL, START + 40, START + 50, 22, false);
        String unicode = String.join("", java.util.Collections.nCopies(1366, "喵")); // 4098 bytes, 1366 chars
        fixture.sports.put(new JSONObject().put("time", START).put("label", LABEL).put("value", unicode));
        nullField(activity(fixture.query(day(DAY), NOW, SHANGHAI)), "activity_count");
        fixture.totals.put(DAY.toString(), new JSONObject().put("activity_kcal", 0));
        fixture.noSportTable = true;
        fixture.vitals.clear();
        result = fixture.query(day(DAY), NOW, SHANGHAI);
        if (!"ok".equals(result.getString("status"))) throw new AssertionError(result);
        eq(0, activity(result).getInt("activity_kcal"));

        // The live module passes a same-account projection; range must retain that input for every day.
        JSONObject live = HealthQuery.query(fixture, new JSONObject().put("action", "daily_summary")
                .put("start_date", DAY.toString()).put("end_date", DAY.plusDays(1).toString()), NOW, SHANGHAI,
                null, date -> new JSONObject().put("steps", date.getDayOfMonth()));
        eq(13, activity(live.getJSONArray("days").getJSONObject(0)).getInt("steps"));
        eq(14, activity(live.getJSONArray("days").getJSONObject(1)).getInt("steps"));

        fixture.reject(new JSONObject().put("start_date", "2026-10-01").put("end_date", "2026-11-01"));
        fixture.reject(new JSONObject().put("start_date", "2026-11-01"));
        fixture.reject(day(DAY).put("start_date", "2026-11-01").put("end_date", "2026-11-02"));
        fixture.reject(new JSONObject().put("date", "2026-02-30"));
        fixture.reject(day(DAY).put("start_time", "01:00"));

        // Both real occurrences of the repeated hour belong to the same local date.
        Fixture dst = new Fixture();
        LocalDate repeatedDay = LocalDate.parse("2026-10-25");
        long repeatLabel = repeatedDay.toEpochDay() * 86400;
        long first = epoch("2026-10-25T02:15:00+02:00"), second = epoch("2026-10-25T02:15:00+01:00");
        long last = epoch("2026-10-25T23:59:00+01:00");
        for (long at : new long[]{first, second, last}) dst.sport(at, repeatLabel, at, at + 1, 22, false);
        dst.sport(last + 60, repeatLabel, last + 60, last + 61, 22, false);
        result = dst.query(day(repeatedDay), (last + 70) * 1000, TimeZone.getTimeZone("Europe/Berlin"));
        eq(3, activity(result).getInt("activity_count"));

        // UTC+14 on 11/13 at 00:01 is still 11/11 in UTC-11. The stored key can also
        // precede the previous day's lower bound. The payload alone decides the start date.
        Fixture dateLine = new Fixture();
        TimeZone kiribati = TimeZone.getTimeZone("Pacific/Kiritimati");
        TimeZone samoa = TimeZone.getTimeZone("Pacific/Pago_Pago");
        long actualStart = epoch("2026-11-13T00:01:00+14:00");
        long oldLabel = java.time.Instant.ofEpochSecond(actualStart).atZone(samoa.toZoneId()).toLocalDate().toEpochDay() * 86400L;
        if (oldLabel != LABEL - 2 * 86400L) throw new AssertionError("expected two-day date line shift");
        dateLine.sport(epoch("2026-11-11T23:59:59+14:00"), oldLabel, actualStart, actualStart + 60, 22, false);
        long afterSport = (actualStart + 90) * 1000;
        eq(1, activity(dateLine.query(day(DAY), afterSport, kiribati)).getInt("activity_count"));
        eq(0, activity(dateLine.query(day(DAY.minusDays(2)), afterSport, kiribati)).getInt("activity_count"));
        System.out.println("HealthDailySummaryTest passed");
    }

    private static long epoch(String text) { return OffsetDateTime.parse(text).toEpochSecond(); }
    private static JSONObject day(LocalDate day) throws Exception { return new JSONObject().put("date", day.toString()); }
    private static JSONObject activity(JSONObject day) throws Exception { return day.getJSONObject("activity"); }
    private static void allMissing(JSONObject out) {
        for (String key : new String[]{"activity_kcal", "steps", "moderate_vigorous_minutes", "activity_count"}) nullField(out, key);
    }
    private static void nullField(JSONObject out, String key) {
        if (!out.has(key) || !out.isNull(key)) throw new AssertionError("expected null " + key + ": " + out);
    }
    private static void eq(int expected, int actual) {
        if (expected != actual) throw new AssertionError("expected " + expected + " got " + actual);
    }

    private static final class Fixture implements HealthSource.Reader {
        final Map<String,JSONObject> totals = new HashMap<>();
        final JSONArray vitals = new JSONArray();
        JSONArray sports = new JSONArray();
        boolean noSportTable, noProjectionTable;

        JSONObject query(JSONObject request, long now, TimeZone zone) throws Exception {
            return HealthQuery.query(this, request.put("action", "daily_summary"), now, zone);
        }
        @Override public JSONArray query(String sql, String[] args) throws Exception {
            if (sql.contains("FROM " + HealthQuery.DAILY_ACTIVITY_TABLE)) {
                if (noProjectionTable) throw new IllegalStateException("old copy");
                JSONObject total = totals.get(args[0]);
                return total == null ? new JSONArray() : new JSONArray().put(new JSONObject().put("value", total.toString()));
            }
            if (sql.contains("FROM sport_report")) {
                if (noSportTable) throw new IllegalStateException("missing table");
                if (!sql.contains("isDeleted=0") || !sql.contains("timeIn0Tz") || args.length != 4
                        || !sql.contains("length(CAST(value AS BLOB))<=4096") || !sql.endsWith(" LIMIT 2049")) throw new AssertionError(sql);
                long lo = Long.parseLong(args[0]), hi = Long.parseLong(args[1]), label = Long.parseLong(args[2]), next = Long.parseLong(args[3]);
                JSONArray out = new JSONArray();
                for (int i = 0; i < sports.length() && out.length() < 2049; i++) {
                    JSONObject row = sports.getJSONObject(i);
                    long time = row.getLong("time"), tag = row.getLong("label");
                    if (!row.optBoolean("deleted") && ((time >= lo && time < hi) || (tag >= label && tag < next))) {
                        String value = row.getString("value");
                        out.put(new JSONObject().put("time", time).put("value",
                                value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 4096 ? value : ""));
                    }
                }
                return out;
            }
            return sql.contains("FROM hr_record") ? vitals : new JSONArray();
        }
        void heart(long at, int value) throws Exception {
            vitals.put(new JSONObject().put("time", at).put("value", new JSONObject().put("time", at).put("bpm", value).toString()));
        }
        void sport(long storageTime, long label, long start, long end, int type, boolean deleted) throws Exception {
            sports.put(new JSONObject().put("time", storageTime).put("label", label).put("deleted", deleted)
                    .put("value", new JSONObject().put("start_time", start).put("end_time", end).put("sport_type", type)
                            .put("steps", 7).put("calories", 4).put("duration", 6).toString()));
        }
        void reject(JSONObject request) throws Exception {
            try { query(request, NOW, SHANGHAI); throw new AssertionError("accepted invalid date request " + request); }
            catch (IllegalArgumentException expected) { }
        }
    }
}
