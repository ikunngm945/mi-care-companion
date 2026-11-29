package cn.local.micompanion;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.TreeMap;
import org.json.JSONObject;

/** Opens the health account database read-only for one bounded MCP query. */
public final class HealthQueryService {
    private HealthQueryService() { }
    private static final int DAILY_SYNC_DAYS = 366;
    private static final int MAX_REPORT_KEYS = 8192;
    private static final int MAX_REPORT_VALUE_BYTES = 16384;
    private static final int CANDIDATES_PER_TYPE = 4;
    private static final String[] REPORT_TYPES = {"STEP", "CALORIE", "MH_STRENGTH"};
    private static final String[] REPORT_FIELDS = {"steps", "activity_kcal", "moderate_vigorous_minutes"};

    public static JSONObject query(Context context, JSONObject request) throws Exception {
        File dir = HealthSource.account(context);
        if (dir == null) throw new IllegalStateException("健康账号库未找到或存在多个账号");
        try (SQLiteDatabase data = HealthSource.open(new File(dir, "fitness_data"))) {
            File fitnessRoot = new File(context.getFilesDir(), "fitness");
            long now = System.currentTimeMillis();
            TimeZone zone = TimeZone.getDefault();
            if (!"daily_summary".equals(request.optString("action")))
                return HealthQuery.query(HealthSource.reader(data), request, now, zone, fitnessRoot);
            SQLiteDatabase summary = null;
            try {
                summary = HealthSource.open(new File(dir, "fitness_summary"));
            } catch (Exception ignored) { /* Detail data remains available without the optional summary DB. */ }
            final SQLiteDatabase source = summary;
            try {
                return HealthQuery.query(HealthSource.reader(data), request, now, zone, fitnessRoot, day -> {
                    if (source == null) return null;
                    JSONObject[] values = new JSONObject[1];
                    readDailyActivity(source, day.toEpochDay(), day.toEpochDay() + 1, now, zone,
                            (date, totals) -> values[0] = totals);
                    return values[0];
                });
            } finally {
                if (summary != null) try { summary.close(); } catch (Exception ignored) { }
            }
        }
    }

    /** Copy only the documented activity totals into the temporary detail database, not the native summary DB. */
    public static void copyDailyActivity(File summaryFile, SQLiteDatabase target) throws Exception {
        if (!summaryFile.isFile()) return;
        try (SQLiteDatabase summary = HealthSource.open(summaryFile)) {
            copyDailyActivity(summary, target, System.currentTimeMillis(), TimeZone.getDefault());
        }
    }

    static void copyDailyActivity(SQLiteDatabase summary, SQLiteDatabase target, long now, TimeZone zone) throws Exception {
        long last = Instant.ofEpochMilli(now).atZone(zone.toZoneId()).toLocalDate().toEpochDay();
        target.beginTransaction();
        try {
            target.execSQL("CREATE TABLE " + HealthQuery.DAILY_ACTIVITY_TABLE + " (date TEXT PRIMARY KEY, value TEXT NOT NULL)");
            readDailyActivity(summary, last - DAILY_SYNC_DAYS + 1, last + 1, now, zone, (date, totals) ->
                    target.execSQL("INSERT INTO " + HealthQuery.DAILY_ACTIVITY_TABLE + " (date,value) VALUES (?,?)",
                            new Object[]{date.toString(), totals.toString()}));
            target.setTransactionSuccessful();
        } finally {
            target.endTransaction();
        }
    }

    private interface ActivityDay { void accept(LocalDate date, JSONObject totals) throws Exception; }

    private static void readDailyActivity(SQLiteDatabase summary, long first, long end, long now, TimeZone zone,
                                          ActivityDay result) throws Exception {
        // The date key is a UTC civil label. Search only the requested window, without asking SQLite
        // to sort payloads. First take bounded metadata; then load at most 12 small values per date.
        TreeMap<Long, List<ReportKey>> days = new TreeMap<>();
        try (Cursor rows = summary.rawQuery("SELECT rowid,dataType,timeInZero,updateTime,substr(sid,1,64) FROM daily_report "
                + "WHERE viewTag='days' AND isDeleted=0 AND timeInZero>0 AND timeInZero>=? AND timeInZero<? "
                + "AND dataType IN ('STEP','CALORIE','MH_STRENGTH') LIMIT " + (MAX_REPORT_KEYS + 1),
                new String[]{Long.toString(first * 86400L), Long.toString(end * 86400L)})) {
            int examined = 0;
            while (rows.moveToNext()) {
                if (++examined > MAX_REPORT_KEYS) throw new IllegalStateException("daily report key limit");
                String type = rows.getString(1);
                int index = "STEP".equals(type) ? 0 : "CALORIE".equals(type) ? 1 : 2;
                long at = rows.getLong(2), day = at / 86400L;
                List<ReportKey> candidates = days.computeIfAbsent(day, date -> new ArrayList<>());
                candidates.add(new ReportKey(rows.getLong(0), index, at, rows.getLong(3), rows.getString(4)));
            }
        }
        for (Map.Entry<Long, List<ReportKey>> entry : days.entrySet()) {
            List<ReportKey> candidates = entry.getValue();
            candidates.sort(Comparator.comparingLong((ReportKey key) -> key.updated).reversed()
                    .thenComparing(Comparator.comparingLong((ReportKey key) -> key.label).reversed())
                    .thenComparing(key -> key.sid).thenComparingLong(key -> key.id));
            int[] examined = new int[REPORT_TYPES.length];
            List<ReportKey> selected = new ArrayList<>();
            for (ReportKey key : candidates) if (++examined[key.type] <= CANDIDATES_PER_TYPE) selected.add(key);
            JSONObject totals = projectActivity(summary, selected, now, zone);
            if (totals.length() > 0) result.accept(LocalDate.ofEpochDay(entry.getKey()), totals);
        }
    }

    private static JSONObject projectActivity(SQLiteDatabase summary, List<ReportKey> selected, long now, TimeZone zone) throws Exception {
        JSONObject totals = new JSONObject();
        String[] ids = new String[selected.size()];
        StringBuilder slots = new StringBuilder();
        Map<Long, ReportKey> byId = new HashMap<>();
        for (int i = 0; i < ids.length; i++) {
            ReportKey key = selected.get(i);
            if (i > 0) slots.append(',');
            slots.append('?');
            ids[i] = Long.toString(key.id);
            byId.put(key.id, key);
        }
        Map<Long, String> values = new HashMap<>();
        try (Cursor rows = summary.rawQuery("SELECT rowid,dataType,timeInZero,updateTime,substr(sid,1,64),"
                + "CASE WHEN length(CAST(value AS BLOB))<=" + MAX_REPORT_VALUE_BYTES + " THEN value END FROM daily_report "
                + "WHERE viewTag='days' AND isDeleted=0 AND rowid IN (" + slots + ")", ids)) {
            while (rows.moveToNext()) {
                ReportKey key = byId.get(rows.getLong(0));
                if (key != null && key.label == rows.getLong(2) && key.updated == rows.getLong(3)
                        && REPORT_TYPES[key.type].equals(rows.getString(1)) && key.sid.equals(rows.getString(4)) && !rows.isNull(5)) {
                    values.put(key.id, rows.getString(5));
                }
            }
        }
        for (ReportKey key : selected) {
            String field = REPORT_FIELDS[key.type];
            String valueText = values.get(key.id);
            if (valueText == null || totals.has(field)) continue;
            try {
                JSONObject raw = HealthSource.value(new JSONObject().put("value", valueText));
                Object value = HealthProjection.daily(REPORT_TYPES[key.type], raw, key.label, key.updated, now, zone).opt(field);
                if (value instanceof Number) totals.put(field, value);
            } catch (Exception ignored) { /* unusable candidate; consider the next one */ }
        }
        return totals;
    }

    private static final class ReportKey {
        final long id, label, updated;
        final int type;
        final String sid;

        ReportKey(long id, int type, long label, long updated, String sid) {
            this.id = id;
            this.type = type;
            this.label = label;
            this.updated = updated;
            this.sid = sid == null ? "" : sid;
        }
    }
}
