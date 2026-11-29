package cn.local.micompanion;

import android.app.Instrumentation;
import android.database.sqlite.SQLiteDatabase;
import android.os.Bundle;
import java.net.Socket;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;
import org.json.JSONArray;

/** Read-only MCP acceptance. Never exports credentials or raw health results. */
public final class DailySummaryProbe extends Instrumentation {
    public void onCreate(Bundle args) { super.onCreate(args); start(); }
    public void onStart() { new Thread(this::verify, "daily-summary-probe").start(); }
    private void verify() {
        Bundle result = new Bundle();
        try {
            verifySyntheticSql();
            getTargetContext().startForegroundService(new android.content.Intent(getTargetContext(), MonitorService.class));
            String token = SettingsStore.load(getTargetContext()).token;
            // Instrumentation restarts the target process; wait boundedly for its service listener.
            long deadline = android.os.SystemClock.elapsedRealtime() + 10000;
            while (true) {
                try (Socket ready = new Socket("127.0.0.1", McpServer.PORT)) { break; }
                catch (java.net.ConnectException e) {
                    if (android.os.SystemClock.elapsedRealtime() >= deadline) throw e;
                    Thread.sleep(100);
                }
            }
            JSONObject list = rpc(token, "tools/list", null).getJSONObject("result");
            String actions = list.getJSONArray("tools").getJSONObject(0).getJSONObject("inputSchema")
                    .getJSONObject("properties").getJSONObject("action").getJSONArray("enum").toString();
            require(actions.contains("daily_summary") && !actions.contains("sleep_summary"), "action list");
            String date = java.time.LocalDate.now().toString();
            JSONObject daily = call(token, new JSONObject().put("action", "daily_summary").put("date", date));
            String text = daily.getJSONArray("content").getJSONObject(0).getString("text");
            require(!daily.optBoolean("isError") && text.contains("每日总结") && text.contains("心率")
                    && text.contains("压力") && text.contains("血氧") && text.contains("测量点")
                    && text.contains("活动次数") && text.contains("活动卡路里") && text.contains("全天步数")
                    && text.contains("活动时长") && !text.contains("数据较少") && !text.contains("同期心率"), "daily result");
            JSONObject range = call(token, new JSONObject().put("action", "daily_summary")
                    .put("start_date", java.time.LocalDate.now().minusDays(1).toString()).put("end_date", date));
            require(!range.optBoolean("isError") && range.toString().contains("每日总结"), "range result");
            for (String old : new String[]{"sleep_summary", "heart_rate_summary", "stress_summary", "spo2_summary"})
                require(call(token, new JSONObject().put("action", old)).optBoolean("isError"), "removed summary");
            for (String detail : new String[]{"sleep_detail", "heart_rate_detail", "stress_detail", "spo2_detail"})
                require(!call(token, new JSONObject().put("action", detail).put("date", date)).optBoolean("isError"), "detail result");
            result.putString("daily_summary", "PASS: synthetic projection, list, single day, range, removed summaries, retained details");
            finish(-1, result);
        } catch (Throwable e) {
            result.putString("daily_summary", "FAIL: " + e.getClass().getSimpleName() + " " + e.getMessage());
            finish(0, result);
        }
    }
    private void verifySyntheticSql() throws Exception {
        java.time.LocalDate date = java.time.LocalDate.parse("2026-11-13");
        java.util.TimeZone zone = java.util.TimeZone.getTimeZone("Asia/Shanghai");
        long label = date.toEpochDay() * 86400L;
        long start = date.atStartOfDay(zone.toZoneId()).toEpochSecond();
        long now = (start + 43200) * 1000;
        try (SQLiteDatabase summary = SQLiteDatabase.create(null); SQLiteDatabase detail = SQLiteDatabase.create(null)) {
            summary.execSQL("CREATE TABLE daily_report (sid TEXT NOT NULL,dataType TEXT,timeInZero INTEGER,updateTime INTEGER,viewTag TEXT,isDeleted INTEGER,value TEXT,"
                    + "PRIMARY KEY(dataType,sid,timeInZero,viewTag))");
            insertReport(summary, "STEP", label - 86400, 5, "days", 0, "{\"steps\":90}");
            insertReport(summary, "STEP", label, 3, "days", 0, "{\"steps\":-1}");
            insertReport(summary, "z", "STEP", label, 2, "days", 0, "{\"steps\":299}");
            insertReport(summary, "a", "STEP", label, 2, "days", 0, "{\"steps\":199,\"sid\":\"synthetic\"}");
            insertReport(summary, "STEP", label, 1, "days", 0, "{\"steps\":100}");
            insertReport(summary, "STEP", label, 5, "days", 1, "{\"steps\":300}");
            insertReport(summary, "STEP", label, 5, "hours", 0, "{\"steps\":400}");
            insertReport(summary, "STEP", label + 86400, 1, "days", 0, "{\"steps\":500}");
            insertReport(summary, "CALORIE", label, 2, "days", 0, "{\"calories\":20.25}");
            insertReport(summary, "MH_STRENGTH", label, 2, "days", 0, "{\"duration\":0}");
            insertReport(summary, "HR", label, 2, "days", 0, "{\"avgHr\":85}");
            insertReport(summary, "STEP", label - 365L * 86400L, 1, "days", 0, "{\"steps\":25}");
            insertReport(summary, "STEP", label - 366L * 86400L, 1, "days", 0, "{\"steps\":50}");
            insertReport(summary, "STEP", label - 86400, 6, "days", 0,
                    "{\"steps\":999,\"padding\":\"" + String.join("", java.util.Collections.nCopies(16384, "x")) + "\"}");
            for (int i = 1; i <= 4; i++) insertReport(summary, "CALORIE", label - 86400, i + 1, "days", 0, "{\"calories\":-1}");
            insertReport(summary, "CALORIE", label - 86400, 1, "days", 0, "{\"calories\":57}");
            HealthQueryService.copyDailyActivity(summary, detail, now, zone);
            try (android.database.Cursor row = detail.rawQuery("SELECT value FROM " + HealthQuery.DAILY_ACTIVITY_TABLE
                    + " WHERE date=?", new String[]{date.toString()})) {
                require(row.moveToFirst(), "synthetic daily projection row");
                JSONObject projected = new JSONObject(row.getString(0));
                require(projected.length() == 3 && projected.getInt("steps") == 199 && !projected.has("sid"), "whitelist and newest usable daily row");
            }
            for (String name : new String[]{"sleep_segment", "hr_record", "spo2_record", "stress_record"})
                detail.execSQL("CREATE TABLE " + name + " (value TEXT,time INTEGER,endTime INTEGER,sid TEXT,key TEXT,isDeleted INTEGER)");
            detail.execSQL("CREATE TABLE sport_report (value TEXT,time INTEGER,timeIn0Tz INTEGER,isDeleted INTEGER)");
            String sport = new JSONObject().put("start_time", start + 1).put("end_time", start + 60).put("sport_type", 22)
                    .put("steps", 20).put("calories", 1).put("duration", 59).toString();
            detail.execSQL("INSERT INTO sport_report VALUES (?,?,?,0)", new Object[]{sport, start - 1, label - 86400});
            String duplicate = new JSONObject(sport).put("sport_type", 24).toString();
            detail.execSQL("INSERT INTO sport_report VALUES (?,?,?,0)", new Object[]{duplicate, start + 1, label});
            detail.execSQL("INSERT INTO sport_report VALUES (?,?,?,0)", new Object[]{duplicate, start + 2, label});
            detail.execSQL("INSERT INTO sport_report VALUES (?,?,?,1)", new Object[]{sport.replace("22", "23"), start + 2, label});
            JSONArray days = HealthQuery.query(HealthSource.reader(detail), new JSONObject().put("action", "daily_summary")
                    .put("start_date", date.minusDays(1).toString()).put("end_date", date.plusDays(1).toString()), now, zone).getJSONArray("days");
            JSONObject previous = days.getJSONObject(0).getJSONObject("activity");
            require(previous.getInt("steps") == 90 && previous.isNull("activity_kcal") && previous.getInt("activity_count") == 0,
                    "historical projection, byte limit, top-four limit and source label not used as start day");
            JSONObject activity = days.getJSONObject(1).getJSONObject("activity");
            require(activity.getInt("activity_count") == 2 && activity.getInt("steps") == 199
                    && activity.getDouble("activity_kcal") == 20.25 && activity.getInt("moderate_vigorous_minutes") == 0, "synthetic activity values");
            require(days.getJSONObject(2).getJSONObject("activity").isNull("steps"), "future daily projection unavailable");
            try (android.database.Cursor rows = detail.rawQuery("SELECT count(*) FROM " + HealthQuery.DAILY_ACTIVITY_TABLE, null)) {
                require(rows.moveToFirst() && rows.getInt(0) == 3, "sync includes last 366 days only");
            }
            try (android.database.Cursor row = detail.rawQuery("SELECT value FROM " + HealthQuery.DAILY_ACTIVITY_TABLE
                    + " WHERE date=?", new String[]{date.minusDays(365).toString()})) {
                require(row.moveToFirst() && new JSONObject(row.getString(0)).getInt("steps") == 25, "inclusive sync lower bound");
            }
        }
    }
    private static void insertReport(SQLiteDatabase db, String type, long date, long update, String view, int deleted, String value) {
        insertReport(db, "revision-" + update + "-" + deleted, type, date, update, view, deleted, value);
    }
    private static void insertReport(SQLiteDatabase db, String sid, String type, long date, long update, String view, int deleted, String value) {
        db.execSQL("INSERT INTO daily_report VALUES (?,?,?,?,?,?,?)", new Object[]{sid, type, date, update, view, deleted, value});
    }
    private JSONObject call(String token, JSONObject args) throws Exception {
        return rpc(token, "tools/call", new JSONObject().put("name", "health").put("arguments", args)).getJSONObject("result");
    }
    private JSONObject rpc(String token, String method, JSONObject params) throws Exception {
        JSONObject req = new JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", method);
        if (params != null) req.put("params", params);
        byte[] body = req.toString().getBytes(StandardCharsets.UTF_8);
        try (Socket socket = new Socket("127.0.0.1", McpServer.PORT)) {
            socket.setSoTimeout(40000);
            OutputStream out = socket.getOutputStream();
            out.write(("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer " + token
                    + "\r\nContent-Type: application/json\r\nContent-Length: " + body.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            out.write(body); out.flush();
            ByteArrayOutputStream raw = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096]; int n;
            while ((n = socket.getInputStream().read(buffer)) != -1) raw.write(buffer, 0, n);
            String response = new String(raw.toByteArray(), StandardCharsets.UTF_8);
            require(response.startsWith("HTTP/1.1 200"), "HTTP status");
            return new JSONObject(response.substring(response.indexOf("\r\n\r\n") + 4));
        }
    }
    private void require(boolean valid, String message) { if (!valid) throw new AssertionError(message); }
}
