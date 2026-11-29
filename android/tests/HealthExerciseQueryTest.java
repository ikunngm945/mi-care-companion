package cn.local.micompanion;

import java.time.LocalDate;
import java.util.TimeZone;
import org.json.JSONArray;
import org.json.JSONObject;

public final class HealthExerciseQueryTest {
    private static final TimeZone ZONE = TimeZone.getTimeZone("Asia/Shanghai");
    private static final LocalDate DATE = LocalDate.parse("2026-11-29");
    private static final long DAY = DATE.atStartOfDay(ZONE.toZoneId()).toEpochSecond();
    private static final long NOW = (DAY + 86400) * 1000;

    public static void main(String[] args) throws Exception {
        long a = DAY + 3600;
        long label = DATE.toEpochDay() * 86400;
        HealthSource.Reader source = reader(
                sport(a, label, a, a + 600, 22, 101),
                sport(a, label, a, a + 600, 23, 202),
                sport(a + 2, label, a, a + 600, 23, 999), // exact duplicate, another source
                sport(a + 5, label, a, a + 601, 22, 303),
                sport(DAY - 1, label - 86400, DAY, DAY + 600, 22, 404), // key lies on the previous day
                sport(DAY + 86400 * 4, label, a + 1200, a + 1800, 22, 505), // old key; only the label finds it
                sport(DAY + 12345, label, DAY - 86400, DAY - 85800, 22, 606), // wrong payload date
                withPadding(sport(a + 2400, label, a + 2400, a + 3000, 22, 707))); // valid report larger than 4 KiB
        JSONObject list = request(source, "exercise_records", null);
        JSONArray records = list.getJSONArray("records");
        check(records.length() == 6, "three same-start records, two displaced records, and one larger report");
        long previous = 0;
        for (int i = 0; i < records.length(); i++) {
            JSONObject row = records.getJSONObject(i);
            long start = row.getLong("start_epoch_seconds");
            check(start >= DAY && start >= previous, "timestamp order and payload date");
            previous = start;
            JSONObject detail = request(source, "exercise_detail", row.getString("id"));
            check("ok".equals(detail.getString("status")), "all listed IDs resolve");
            check(row.getString("id").equals(detail.getString("id")), "the exact ID is resolved");
            check(row.getInt("distance_m") == detail.getInt("distance_m"), "same duplicate representative in list and detail");
        }
        check("missing".equals(request(source, "exercise_detail", a + ":" + (a + 600) + ":24").getString("status")),
                "detail does not fall back to a different workout");
        JSONObject valid = sport(a, label, a, a + 600, 22, 101);
        JSONObject invalid = sport(DAY + 86400, label + 86400, a, a + 600, 24, 222);
        invalid.put("value", JSONObject.NULL);
        JSONObject oversized = sport(DAY - 86400, label - 86400, a, a + 600, 24, 222);
        StringBuilder unicode = new StringBuilder("{\"padding\":\"");
        for (int i = 0; i < HealthSource.MAX_INPUT / 2; i++) unicode.appendCodePoint(0x1F642);
        oversized.put("value", unicode.append("\"}").toString());
        HealthSource.Reader withUnreadable = reader(invalid, valid, oversized);
        JSONObject partial = request(withUnreadable, "exercise_records", null);
        check(partial.optBoolean("partial") && partial.getJSONArray("records").length() == 1,
                "unreadable adjacent candidate does not suppress a valid list and is reported");
        check(McpServer.View.render(partial).contains("结果可能不完整"), "MCP text preserves partial-result warning");
        String knownId = a + ":" + (a + 600) + ":22";
        check("ok".equals(request(withUnreadable, "exercise_detail", knownId).getString("status")),
                "unreadable candidate does not prevent an exact detail match");
        check("error".equals(request(withUnreadable, "exercise_detail", a + ":" + (a + 600) + ":24").getString("status")),
                "unreadable candidates do not establish absence");
        HealthSource.Reader stopAfterMatch = new HealthSource.Reader() {
            @Override public JSONArray query(String sql, String[] args) { throw new AssertionError("expected scan"); }
            @Override public void scan(String sql, String[] args, HealthSource.RowVisitor visit) throws Exception {
                check(!visit.next(valid), "detail stops scanning once the ID matches");
            }
        };
        check("ok".equals(request(stopAfterMatch, "exercise_detail", knownId).getString("status")), "stopped details return the result");
        System.out.println("HealthExerciseQueryTest OK");
    }

    private static JSONObject sport(long time, long dayLabel, long start, long end, int type, int distance) throws Exception {
        return new JSONObject().put("time", time).put("endTime", dayLabel).put("sid", "sample")
                .put("value", new JSONObject().put("start_time", start).put("end_time", end)
                        .put("sport_type", type).put("distance", distance).toString());
    }

    private static JSONObject withPadding(JSONObject row) throws Exception {
        char[] padding = new char[5000];
        java.util.Arrays.fill(padding, 'x');
        return row.put("value", new JSONObject(row.getString("value")).put("unused_native_field", new String(padding)).toString());
    }

    private static HealthSource.Reader reader(JSONObject... rows) {
        return (sql, args) -> {
            JSONArray result = new JSONArray();
            if (!sql.contains("FROM sport_report")) return result;
            long lo = Long.parseLong(args[0]);
            for (JSONObject row : rows) {
                long key = row.getLong("time"), label = row.getLong("endTime");
                boolean match = args.length == 1 ? key == lo : key >= lo && key < Long.parseLong(args[1]);
                if (args.length == 4) match |= label >= Long.parseLong(args[2]) && label < Long.parseLong(args[3]);
                if (match) {
                    String value = row.optString("value", "");
                    int limitAt = sql.indexOf("length(CAST(value AS BLOB))<=");
                    int cap = limitAt < 0 ? Integer.MAX_VALUE : Integer.parseInt(sql.substring(sql.indexOf("<=", limitAt) + 2, sql.indexOf(" THEN", limitAt)));
                    if (limitAt >= 0 && (row.isNull("value") || value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > cap
                            || value.length() > HealthSource.MAX_INPUT))
                        result.put(new JSONObject(row.toString()).put("value", ""));
                    else {
                        if (row.isNull("value") || value.length() > HealthSource.MAX_INPUT)
                            throw new IllegalArgumentException("record size");
                        result.put(row);
                    }
                }
            }
            return result;
        };
    }

    private static JSONObject request(HealthSource.Reader source, String action, String id) throws Exception {
        JSONObject request = new JSONObject().put("action", action);
        if (id == null) request.put("start_date", DATE.toString()).put("end_date", DATE.toString());
        else request.put("id", id);
        return HealthQuery.query(source, request, NOW, ZONE);
    }

    private static void check(boolean okay, String why) {
        if (!okay) throw new AssertionError(why);
    }
}
