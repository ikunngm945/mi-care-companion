package cn.local.micompanion;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.TimeZone;
import org.json.JSONArray;
import org.json.JSONObject;

public final class HealthQueryTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final long DAY = LocalDate.of(2026, 10, 31).atStartOfDay(ZONE).toEpochSecond();
    private static final long BED = DAY + 1 * 3600 + 49 * 60;
    private static final long WAKE = BED + 4 * 3600 + 49 * 60;

    private static JSONObject sleepValue() throws Exception {
        JSONArray items = new JSONArray()
                .put(new JSONObject().put("start_time", BED).put("end_time", BED + 20 * 60).put("state", 3))
                .put(new JSONObject().put("start_time", BED + 20 * 60).put("end_time", BED + 25 * 60).put("state", 5))
                .put(new JSONObject().put("start_time", BED + 2 * 3600 + 39 * 60).put("end_time", BED + 2 * 3600 + 59 * 60).put("state", 4))
                .put(new JSONObject().put("start_time", WAKE - 30 * 60).put("end_time", WAKE).put("state", 2));
        return new JSONObject().put("bedtime", BED).put("wake_up_time", WAKE).put("duration", 289)
                .put("sleep_deep_duration", 30).put("sleep_light_duration", 20).put("sleep_rem_duration", 20)
                .put("sleep_awake_duration", 5).put("items", items);
    }

    private static JSONArray row(String value, long time) throws Exception {
        return new JSONArray().put(new JSONObject().put("value", value).put("time", time)
                .put("updateTime", time).put("endTime", time).put("sid", "s").put("key", "k"));
    }

    private static HealthSource.Reader reader() {
        return (sql, args) -> {
            if (sql.contains("FROM sleep_segment")) return row(sleepValue().toString(), BED);
            if (sql.contains("FROM sport_report")) {
                long workoutStart = DAY + 8 * 3600;
                JSONObject sport = new JSONObject().put("start_time", workoutStart).put("end_time", workoutStart + 481)
                        .put("sport_type", 22).put("duration", 481).put("distance", 960).put("calories", 50)
                        .put("total_cal", 61).put("avg_pace", 501).put("max_pace", 285).put("avg_cadence", 148)
                        .put("max_cadence", 174).put("avg_stride", 88).put("avg_hrm", 149).put("max_hrm", 161)
                        .put("steps", 1133).put("hrm_warm_up_duration", 0).put("hrm_fat_burning_duration", 54)
                        .put("hrm_aerobic_duration", 408).put("hrm_anaerobic_duration", 0).put("hrm_extreme_duration", 0);
                return row(sport.toString(), workoutStart);
            }
            if (sql.contains("FROM hr_record")) {
                return new JSONArray().put(new JSONObject().put("value", new JSONObject().put("bpm", 60).put("time", BED + 5 * 60).toString()).put("time", BED + 5 * 60))
                        .put(new JSONObject().put("value", new JSONObject().put("bpm", 65).put("time", BED + 10 * 60).toString()).put("time", BED + 10 * 60))
                        .put(new JSONObject().put("value", new JSONObject().put("bpm", 55).put("time", BED + 2 * 3600 + 45 * 60).toString()).put("time", BED + 2 * 3600 + 45 * 60))
                        .put(new JSONObject().put("value", new JSONObject().put("bpm", 68).put("time", BED + 2 * 3600 + 50 * 60).toString()).put("time", BED + 2 * 3600 + 50 * 60));
            }
            if (sql.contains("FROM spo2_record")) {
                return new JSONArray().put(new JSONObject().put("value", new JSONObject().put("spo2", 97).put("time", BED + 2 * 3600 + 45 * 60).toString()).put("time", BED + 2 * 3600 + 45 * 60))
                        .put(new JSONObject().put("value", new JSONObject().put("spo2", 99).put("time", BED + 2 * 3600 + 50 * 60).toString()).put("time", BED + 2 * 3600 + 50 * 60));
            }
            if (sql.contains("FROM stress_record")) {
                return new JSONArray().put(new JSONObject().put("value", new JSONObject().put("stress", 36).put("time", BED + 2 * 3600).toString()).put("time", BED + 2 * 3600));
            }
            return new JSONArray();
        };
    }

    public static void main(String[] args) throws Exception {
        JSONObject detail = HealthQuery.query(reader(), new JSONObject().put("action", "sleep_detail").put("date", "2026-10-31"),
                (DAY + 86400) * 1000, TimeZone.getTimeZone(ZONE));
        check("ok".equals(detail.getString("status")), "sleep status");
        JSONObject session = detail.getJSONArray("sessions").getJSONObject(0);
        check(session.getJSONArray("segments").length() == 4, "all sleep segments");
        check(session.getJSONObject("summary").getLong("total_minutes") == 70, "sleep total excludes awake");
        JSONObject rem = session.getJSONArray("segments").getJSONObject(2);
        check("rem".equals(rem.getString("stage")), "REM stage");
        check(rem.getJSONObject("heart_rate").getInt("min") == 55, "segment HR range");
        check(rem.getJSONObject("spo2").getInt("min") == 97, "segment SpO2 range");
        JSONObject awake = session.getJSONArray("segments").getJSONObject(1);
        check("awake".equals(awake.getString("stage")) && awake.isNull("heart_rate") && awake.isNull("spo2"), "missing segment ranges are null");
        check(rem.getLong("start_epoch_seconds") == BED + 2 * 3600 + 39 * 60, "segment start epoch");
        check(rem.getLong("end_epoch_seconds") == BED + 2 * 3600 + 59 * 60, "segment end epoch");
        JSONObject remHr = rem.getJSONObject("heart_rate");
        check(remHr.getLong("start_epoch_seconds") == BED + 2 * 3600 + 39 * 60, "HR window start");
        check(remHr.getLong("end_epoch_seconds") == BED + 2 * 3600 + 59 * 60, "HR window end");
        check(remHr.getLong("min_at_epoch_seconds") == BED + 2 * 3600 + 45 * 60, "HR min time");

        JSONObject window = HealthQuery.query(reader(), new JSONObject().put("action", "sleep_detail")
                        .put("date", "2026-10-31").put("start_time", "01:49").put("end_time", "02:20"),
                (DAY + 86400) * 1000, TimeZone.getTimeZone(ZONE));
        JSONObject windowSession = window.getJSONArray("sessions").getJSONObject(0);
        check(windowSession.getJSONArray("segments").length() == 2, "time window filters sleep segments");

        JSONObject endOfDay = HealthQuery.query(reader(), new JSONObject().put("action", "sleep_detail")
                        .put("date", "2026-10-31").put("end_time", "24:00"),
                (DAY + 86400) * 1000, TimeZone.getTimeZone(ZONE));
        check(endOfDay.getJSONArray("sessions").length() == 1, "24:00 is the end of the day");

        JSONObject summary = HealthQuery.query(reader(), new JSONObject().put("action", "sleep_summary").put("date", "2026-10-31"),
                (DAY + 86400) * 1000, TimeZone.getTimeZone(ZONE));
        check(!summary.getJSONArray("sessions").getJSONObject(0).has("segments"), "summary omits segments");

        JSONObject ranged = HealthQuery.query(reader(), new JSONObject().put("action", "sleep_summary")
                        .put("start_date", "2026-10-31").put("end_date", "2026-11-01"),
                (DAY + 86400) * 1000, TimeZone.getTimeZone(ZONE));
        check("ok".equals(ranged.getString("status")) && ranged.getJSONArray("days").length() == 2, "range summary days");
        overlappingSleepSources();
        sleepOverlapBoundaries();

        long hrAt = DAY + 8 * 3600 + 2 * 60;
        HealthSource.Reader vital = (sql, bound) -> sql.contains("FROM hr_record")
                ? new JSONArray().put(new JSONObject().put("value", new JSONObject().put("bpm", 82).put("time", hrAt).toString()).put("time", hrAt))
                  .put(new JSONObject().put("value", new JSONObject().put("bpm", 98).put("time", hrAt + 15 * 60).toString()).put("time", hrAt + 15 * 60))
                : new JSONArray();
        JSONObject heart = HealthQuery.query(vital, new JSONObject().put("action", "heart_rate_detail").put("date", "2026-10-31"),
                (DAY + 86400) * 1000, TimeZone.getTimeZone(ZONE));
        check(heart.getJSONObject("summary").getInt("min") == 82, "heart min");
        check(heart.getJSONArray("buckets").length() == 2, "15-minute buckets");
        check(heart.getJSONArray("buckets").getJSONObject(0).getString("start").endsWith("08:00:00+08:00"), "bucket start");

        JSONObject missing = HealthQuery.query((sql, bound) -> new JSONArray(), new JSONObject().put("action", "stress_summary").put("date", "2026-10-31"),
                (DAY + 86400) * 1000, TimeZone.getTimeZone(ZONE));
        check("missing".equals(missing.getString("status")), "missing not zero-filled");

        JSONObject exercises = HealthQuery.query(reader(), new JSONObject().put("action", "exercise_records")
                        .put("start_date", "2026-10-31").put("end_date", "2026-10-31"),
                (DAY + 86400) * 1000, TimeZone.getTimeZone(ZONE));
        check("ok".equals(exercises.getString("status")) && exercises.getInt("count") == 1, "exercise range");
        JSONObject workout = exercises.getJSONArray("records").getJSONObject(0);
        check(workout.getString("id").equals((DAY + 8 * 3600) + ":" + (DAY + 8 * 3600 + 481) + ":22"), "exercise id");
        check(workout.getJSONObject("pace").getInt("avg_seconds_per_km") == 501, "exercise pace");
        check(workout.getJSONObject("stride").getInt("avg_cm") == 88, "exercise stride");
        check(workout.getJSONObject("heart_rate_zones").getInt("aerobic_seconds") == 408, "exercise zones");
        JSONObject one = HealthQuery.query(reader(), new JSONObject().put("action", "exercise_detail")
                        .put("id", workout.getString("id")), (DAY + 86400) * 1000, TimeZone.getTimeZone(ZONE));
        check("ok".equals(one.getString("status")), "detail summary status");
        check("missing".equals(one.getJSONObject("detail").getString("status")), "detail file missing is contained");
        System.out.println("HealthQueryTest OK");
    }

    private static void overlappingSleepSources() throws Exception {
        long day = LocalDate.of(2026, 11, 29).atStartOfDay(ZONE).toEpochSecond();
        long bed = day + 150 * 60, wake = day + 456 * 60;
        long shadowBed = day + 144 * 60 + 26, shadowWake = day + 463 * 60 + 10;
        long napBed = day + 13 * 3600;
        JSONObject rich = sleepRow(bed, wake, "wearable", 290,
                new int[][]{{1800, 3}, {6000, 2}, {12000, 4}, {12960, 5}, {18360, 3}});
        JSONObject shadow = sleepRow(shadowBed, shadowWake, "other", 319,
                new int[][]{{4800, 3}, {19124, 2}});
        JSONObject nap = sleepRow(napBed, napBed + 25 * 60, "other", 25, new int[0][]);
        long now = (day + 86400) * 1000;
        TimeZone zone = TimeZone.getTimeZone(ZONE);
        JSONObject summaryRequest = new JSONObject().put("action", "sleep_summary").put("date", "2026-11-29");
        JSONObject summary = HealthQuery.query(sleepReader(rich, shadow, nap), summaryRequest, now, zone);
        JSONArray sessions = summary.getJSONArray("sessions");
        check(sessions.length() == 2, "overlapping source variant is not a separate session; keep the nap");
        check(sessions.getJSONObject(0).getString("start").endsWith("02:30:00+08:00")
                && sessions.getJSONObject(0).getString("end").endsWith("07:36:00+08:00"), "keep the richer source's real bounds");
        check(summary.getJSONObject("totals").getInt("total_minutes") == 315, "do not add the shadow's 319 minutes");

        JSONObject detailRequest = new JSONObject().put("action", "sleep_detail").put("date", "2026-11-29");
        JSONObject detail = HealthQuery.query(sleepReader(nap, shadow, rich), detailRequest, now, zone);
        check(detail.getJSONArray("sessions").length() == 2 && detail.getJSONArray("segments").length() == 5,
                "detail and summary agree irrespective of row ordering; do not merge phase arrays");
        JSONObject daily = HealthQuery.query(sleepReader(rich, shadow), new JSONObject().put("action", "daily_summary"),
                (day + 8 * 3600 + 54 * 60) * 1000, zone);
        check(daily.getJSONObject("sleep").getJSONArray("sessions").length() == 1
                && daily.getJSONObject("sleep").getJSONObject("totals").getInt("total_minutes") == 290,
                "default today daily summary uses the same sessions");
        JSONObject tail = HealthQuery.query(sleepReader(shadow, rich), detailRequest.put("start_time", "07:37"), now, zone);
        check("missing".equals(tail.getString("status")), "filter after selection so a discarded source cannot reappear in a clipped query");

        JSONObject sameBounds = sleepRow(bed, wake, "other", 306, new int[][]{{18360, 3}});
        JSONObject exact = HealthQuery.query(sleepReader(sameBounds, rich), summaryRequest, now, zone);
        check(exact.getJSONArray("sessions").length() == 1 && exact.getJSONObject("totals").getInt("total_minutes") == 290,
                "equal bounds use the richer source");
        JSONObject weakOnly = HealthQuery.query(sleepReader(shadow), summaryRequest, now, zone);
        check(weakOnly.getJSONObject("totals").getInt("total_minutes") == 319, "standalone coarse sleep remains visible");

        JSONObject partial = sleepRow(wake - 30 * 60, wake + 20 * 60, "other", 50, new int[][]{{3000, 3}});
        JSONObject distinct = HealthQuery.query(sleepReader(partial, rich), summaryRequest, now, zone);
        check(distinct.getJSONArray("sessions").length() == 2, "partial overlap alone does not imply duplication");
        JSONObject sameSource = sleepRow(shadowBed, shadowWake, "wearable", 319, new int[][]{{19124, 3}});
        JSONObject sameSourceSummary = HealthQuery.query(sleepReader(sameSource, rich), summaryRequest, now, zone);
        check(sameSourceSummary.getJSONArray("sessions").length() == 2, "unequal bounds from the same source are not assumed duplicates");
        JSONObject equallyDetailed = sleepRow(shadowBed, shadowWake, "other", 319, new int[][]{{4800, 4}, {19124, 3}});
        JSONObject ambiguous = HealthQuery.query(sleepReader(equallyDetailed, rich), summaryRequest, now, zone);
        check(ambiguous.getJSONArray("sessions").length() == 2, "do not infer a winner between two detailed sources with different bounds");
        JSONObject sparseRem = sleepRow(bed, wake, "wearable", 290, new int[][]{{60, 4}});
        JSONObject sparse = HealthQuery.query(sleepReader(sparseRem, shadow), summaryRequest, now, zone);
        check(sparse.getJSONArray("sessions").length() == 2, "a stray REM segment cannot displace another source");
        JSONObject nestedNap = sleepRow(bed + 60, bed + 25 * 60, "other", 24, new int[0][]);
        JSONObject nested = HealthQuery.query(sleepReader(nestedNap, rich), summaryRequest, now, zone);
        check(nested.getJSONArray("sessions").length() == 2, "a short record contained in a much longer session is not a near-duplicate");
    }

    private static void sleepOverlapBoundaries() throws Exception {
        long day = LocalDate.of(2026, 11, 29).atStartOfDay(ZONE).toEpochSecond();
        TimeZone zone = TimeZone.getTimeZone(ZONE);
        long now = (day + 86400) * 1000, bed = day + 3600, wake = bed + 3600;
        JSONObject request = new JSONObject().put("action", "sleep_summary").put("date", "2026-11-29");
        JSONObject detailed = sleepRow(bed, wake, "a", 60, new int[][]{{1800, 3}, {3240, 4}});
        JSONObject edge = sleepRow(bed + 360, wake + 360, "b", 60, new int[0][]);
        check(HealthQuery.query(sleepReader(edge, detailed), request, now, zone).getJSONArray("sessions").length() == 1,
                "exactly 90% overlap and stage coverage qualifies");
        JSONObject lessOverlap = sleepRow(bed + 361, wake + 361, "b", 60, new int[0][]);
        JSONObject lessCoverage = sleepRow(bed, wake, "a", 60, new int[][]{{1800, 3}, {3239, 4}});
        check(HealthQuery.query(sleepReader(lessOverlap, detailed), request, now, zone).getJSONArray("sessions").length() == 2,
                "one second less overlap is not enough");
        check(HealthQuery.query(sleepReader(edge, lessCoverage), request, now, zone).getJSONArray("sessions").length() == 2,
                "one second less stage coverage is not enough");
        JSONObject partialStages = sleepRow(bed, wake, "b", 60, new int[][]{{1800, 3}});
        JSONObject onlyDuration = sleepRow(bed, wake, "a", 60, new int[0][]);
        check(HealthQuery.query(sleepReader(onlyDuration, partialStages), request, now, zone)
                        .getJSONObject("totals").getInt("total_minutes") == 30,
                "partial measured stages win an exact duplicate over duration alone");
        JSONObject exactDetailed = sleepRow(bed, wake, "b", 60, new int[][]{{1800, 3}, {3240, 4}});
        JSONObject sameSourceEdge = sleepRow(bed + 360, wake + 360, "a", 60, new int[0][]);
        check(HealthQuery.query(sleepReader(detailed, exactDetailed, sameSourceEdge), request, now, zone)
                        .getJSONArray("sessions").length() == 1,
                "detailed duplicates do not erase the evidence of another source");

        long previousBed = day - 4 * 3600;
        JSONObject previous = sleepRow(previousBed, day - 60, "a", 238, new int[][]{{600, 4}, {14340, 3}});
        JSONObject next = sleepRow(previousBed, day + 60, "b", 241, new int[0][]);
        HealthSource.Reader midnight = sleepReader(previous, next);
        check("missing".equals(HealthQuery.query(midnight, request, now, zone).getString("status")),
                "the variant waking after midnight is not counted again");
        check(HealthQuery.query(midnight, request.put("date", "2026-11-28"), now, zone)
                        .getJSONArray("sessions").length() == 1,
                "attribute by the chosen source's actual wake date");

        request.put("date", "2026-11-29");
        JSONObject aggregate = sleepRow(bed, wake, "b", 0, new int[][]{{3600, 6}});
        JSONObject aggregateRaw = new JSONObject(aggregate.getString("value")).put("sleep_light_duration", 45);
        aggregate.put("value", aggregateRaw.toString());
        check(HealthQuery.query(sleepReader(onlyDuration, aggregate), request, now, zone)
                        .getJSONObject("totals").getInt("total_minutes") == 45,
                "unknown stages do not hide a known source aggregate");

        JSONObject[] crowded = new JSONObject[65];
        for (int i = 0; i < crowded.length; i++) {
            long end = i < 25 ? day - 3600 + i * 30 : day + 3600 + i * 30;
            crowded[i] = sleepRow(end - 600, end, "a", 10, new int[0][]);
        }
        check(HealthQuery.query(sleepReader(crowded), request, now, zone).getJSONArray("sessions").length() == 40,
                "the adjacent-day candidates do not consume the queried day's 64-row budget");
    }

    private static JSONObject sleepRow(long bed, long wake, String source, int duration, int[][] phases) throws Exception {
        JSONArray items = new JSONArray();
        long start = bed;
        for (int[] phase : phases) {
            long end = bed + phase[0];
            items.put(new JSONObject().put("start_time", start).put("end_time", end).put("state", phase[1]));
            start = end;
        }
        JSONObject raw = new JSONObject().put("bedtime", bed).put("wake_up_time", wake)
                .put("duration", duration).put("items", items);
        return new JSONObject().put("value", raw.toString()).put("time", wake).put("endTime", wake + 60)
                .put("sid", source).put("key", "sleep");
    }

    private static HealthSource.Reader sleepReader(JSONObject... rows) {
        return (sql, args) -> {
            JSONArray result = new JSONArray();
            if (sql.contains("FROM sleep_segment")) {
                long from = Long.parseLong(args[0]), to = Long.parseLong(args[1]);
                int limit = Integer.parseInt(sql.substring(sql.lastIndexOf(" LIMIT ") + 7));
                for (JSONObject row : rows) {
                    long end = row.getLong("endTime");
                    if (end >= from && end <= to && result.length() < limit) result.put(row);
                }
            }
            return result;
        };
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
