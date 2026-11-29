package com.example.siftai;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 生产历史数据入口。所有数据库读写都在单独线程串行执行。
 */
public final class HistoryRepository {

    private static final String TAG = "HistoryRepository";
    private static final long HOUR_MS = 60L * 60L * 1000L;
    private static final int SQLITE_BATCH_SIZE = 500;

    public enum Period {
        TODAY(1, true),
        LAST_7_DAYS(7, false),
        LAST_30_DAYS(30, false);

        final int days;
        final boolean hourly;

        Period(int days, boolean hourly) {
            this.days = days;
            this.hourly = hourly;
        }
    }

    public static final class Summary {
        public final int total;
        public final int pass;
        public final int fail;
        public final float passRate;

        Summary(int total, int pass, int fail) {
            this.total = total;
            this.pass = pass;
            this.fail = fail;
            this.passRate = total == 0 ? 0f : pass * 100f / total;
        }
    }

    public static final class TrendPoint {
        public final long bucketStart;
        public final int total;
        public final int pass;
        public final int fail;

        TrendPoint(long bucketStart, int total, int pass, int fail) {
            this.bucketStart = bucketStart;
            this.total = total;
            this.pass = pass;
            this.fail = fail;
        }

        public float passRate() {
            return total == 0 ? 0f : pass * 100f / total;
        }
    }

    public static final class Report {
        public final long startAt;
        public final long endAt;
        public final boolean hourly;
        public final Summary summary;
        public final List<TrendPoint> points;

        Report(long startAt, long endAt, boolean hourly, Summary summary,
               List<TrendPoint> points) {
            this.startAt = startAt;
            this.endAt = endAt;
            this.hourly = hourly;
            this.summary = summary;
            this.points = points;
        }
    }

    /** 单条识别记录，供月份明细列表展示。 */
    public static final class RecordEntry {
        public final long id;
        public final long receivedAt;
        public final String day;
        public final String label;
        public final boolean passed;
        public final Double millimeters;

        RecordEntry(long id, long receivedAt, String day, String label,
                    boolean passed, Double millimeters) {
            this.id = id;
            this.receivedAt = receivedAt;
            this.day = day;
            this.label = label;
            this.passed = passed;
            this.millimeters = millimeters;
        }
    }

    /** 一个自然月内的原始记录与月度汇总。 */
    public static final class MonthReport {
        public final int year;
        public final int month;
        public final Summary summary;
        public final List<RecordEntry> records;

        MonthReport(int year, int month, Summary summary, List<RecordEntry> records) {
            this.year = year;
            this.month = month;
            this.summary = summary;
            this.records = records;
        }
    }

    /** 有历史记录的月份，用于月份选择。 */
    public static final class MonthOption {
        public final String key;
        public final int total;
        public final int pass;
        public final int fail;

        MonthOption(String key, int total, int pass, int fail) {
            this.key = key;
            this.total = total;
            this.pass = pass;
            this.fail = fail;
        }
    }

    public interface Callback {
        void onSuccess(Report report);
        void onError(Exception error);
    }

    public interface MonthCallback {
        void onSuccess(MonthReport report);
        void onError(Exception error);
    }

    public interface MonthOptionsCallback {
        void onSuccess(List<MonthOption> options);
        void onError(Exception error);
    }

    public interface MutationCallback {
        void onSuccess(int affectedCount);
        void onError(Exception error);
    }

    /** 历史记录发生变化时，通知所有可见页面重新读取同一份 SQLite 数据。 */
    public interface Listener {
        void onHistoryChanged();
    }

    private static volatile HistoryRepository instance;

    private final HistoryDbHelper dbHelper;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final ExecutorService databaseExecutor = Executors.newSingleThreadExecutor(
            new ThreadFactory() {
                @Override
                public Thread newThread(Runnable runnable) {
                    Thread thread = new Thread(runnable, "production-history-db");
                    thread.setDaemon(true);
                    return thread;
                }
            });

    private HistoryRepository(Context context) {
        dbHelper = new HistoryDbHelper(context);
    }

    public static HistoryRepository getInstance(Context context) {
        if (instance == null) {
            synchronized (HistoryRepository.class) {
                if (instance == null) {
                    instance = new HistoryRepository(context);
                }
            }
        }
        return instance;
    }

    /**
     * 在 MQTT 已完成 JSON 解析并分发之后调用，不改变原接收链路。
     */
    public void recordResult(String label, String verdict, String millimeters) {
        final long receivedAt = System.currentTimeMillis();
        final String safeLabel = label == null || label.trim().isEmpty() ? "Unknown" : label.trim();
        final int passed = "OK".equalsIgnoreCase(verdict) ? 1 : 0;
        final Double mm = parseMillimeters(millimeters);
        final String day = dayKey(receivedAt);

        databaseExecutor.execute(() -> {
            SQLiteDatabase db = dbHelper.getWritableDatabase();
            db.beginTransaction();
            boolean changed = false;
            try {
                ContentValues record = new ContentValues();
                record.put(HistoryDbHelper.COLUMN_RECEIVED_AT, receivedAt);
                record.put(HistoryDbHelper.COLUMN_DAY, day);
                record.put(HistoryDbHelper.COLUMN_LABEL, safeLabel);
                record.put(HistoryDbHelper.COLUMN_OK, passed);
                if (mm == null) {
                    record.putNull(HistoryDbHelper.COLUMN_MM);
                } else {
                    record.put(HistoryDbHelper.COLUMN_MM, mm);
                }
                db.insertOrThrow(HistoryDbHelper.TABLE_RECORDS, null, record);
                updateDailySummary(db, day, passed, receivedAt);
                db.setTransactionSuccessful();
                changed = true;
            } catch (Exception error) {
                Log.e(TAG, "Failed to persist production record", error);
            } finally {
                db.endTransaction();
            }
            if (changed) notifyHistoryChanged();
        });
    }

    public void loadReport(Period period, Callback callback) {
        final Period requestedPeriod = period == null ? Period.TODAY : period;
        databaseExecutor.execute(() -> {
            try {
                Report report = buildReport(requestedPeriod);
                mainHandler.post(() -> callback.onSuccess(report));
            } catch (Exception error) {
                Log.e(TAG, "Failed to query production report", error);
                mainHandler.post(() -> callback.onError(error));
            }
        });
    }

    /**
     * 按自然月读取原始识别记录。
     *
     * @param selectedMonth 月份所在时区的 Calendar，只使用年和月字段
     * @param callback      在主线程返回月度汇总和按时间倒序排列的记录
     */
    public void loadMonth(Calendar selectedMonth, MonthCallback callback) {
        final Calendar requested = selectedMonth == null
                ? Calendar.getInstance()
                : (Calendar) selectedMonth.clone();
        final int year = requested.get(Calendar.YEAR);
        final int month = requested.get(Calendar.MONTH);

        databaseExecutor.execute(() -> {
            try {
                MonthReport report = buildMonthReport(year, month);
                mainHandler.post(() -> callback.onSuccess(report));
            } catch (Exception error) {
                Log.e(TAG, "Failed to query monthly records", error);
                mainHandler.post(() -> callback.onError(error));
            }
        });
    }

    /** 读取已有记录的月份及当月产量，按月份倒序。 */
    public void loadAvailableMonths(MonthOptionsCallback callback) {
        databaseExecutor.execute(() -> {
            try {
                List<MonthOption> options = queryAvailableMonths();
                mainHandler.post(() -> callback.onSuccess(options));
            } catch (Exception error) {
                Log.e(TAG, "Failed to query available months", error);
                mainHandler.post(() -> callback.onError(error));
            }
        });
    }

    /**
     * 删除指定原始记录，并在同一事务内重算受影响日期的汇总。
     * 该方法只操作历史库，不接触 MQTT 连接和报文解析。
     */
    public void deleteRecords(List<Long> recordIds, MutationCallback callback) {
        final List<Long> requestedIds = new ArrayList<>();
        if (recordIds != null) {
            for (Long id : recordIds) {
                if (id != null && id > 0 && !requestedIds.contains(id)) {
                    requestedIds.add(id);
                }
            }
        }
        if (requestedIds.isEmpty()) {
            callback.onSuccess(0);
            return;
        }

        databaseExecutor.execute(() -> {
            SQLiteDatabase db = dbHelper.getWritableDatabase();
            db.beginTransaction();
            try {
                Set<String> affectedDays = new LinkedHashSet<>();
                for (int from = 0; from < requestedIds.size(); from += SQLITE_BATCH_SIZE) {
                    List<Long> batch = requestedIds.subList(
                            from, Math.min(from + SQLITE_BATCH_SIZE, requestedIds.size()));
                    String[] args = longArgs(batch);
                    try (Cursor cursor = db.query(
                            HistoryDbHelper.TABLE_RECORDS,
                            new String[]{HistoryDbHelper.COLUMN_DAY},
                            HistoryDbHelper.COLUMN_ID + " IN (" + placeholders(batch.size()) + ")",
                            args,
                            null,
                            null,
                            null)) {
                        while (cursor.moveToNext()) {
                            affectedDays.add(cursor.getString(0));
                        }
                    }
                }

                int deleted = 0;
                for (int from = 0; from < requestedIds.size(); from += SQLITE_BATCH_SIZE) {
                    List<Long> batch = requestedIds.subList(
                            from, Math.min(from + SQLITE_BATCH_SIZE, requestedIds.size()));
                    deleted += db.delete(
                            HistoryDbHelper.TABLE_RECORDS,
                            HistoryDbHelper.COLUMN_ID + " IN (" + placeholders(batch.size()) + ")",
                            longArgs(batch));
                }

                for (String day : affectedDays) {
                    rebuildDailySummary(db, day);
                }
                db.setTransactionSuccessful();
                final int deletedCount = deleted;
                if (deletedCount > 0) notifyHistoryChanged();
                mainHandler.post(() -> callback.onSuccess(deletedCount));
            } catch (Exception error) {
                Log.e(TAG, "Failed to delete production records", error);
                mainHandler.post(() -> callback.onError(error));
            } finally {
                db.endTransaction();
            }
        });
    }

    public void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) listeners.add(listener);
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    private void notifyHistoryChanged() {
        mainHandler.post(() -> {
            for (Listener listener : listeners) listener.onHistoryChanged();
        });
    }

    private MonthReport buildMonthReport(int year, int month) {
        Calendar start = Calendar.getInstance();
        start.clear();
        start.set(year, month, 1);
        Calendar end = (Calendar) start.clone();
        end.add(Calendar.MONTH, 1);

        SimpleDateFormat dayFormat = dayFormatter();
        String startDay = dayFormat.format(start.getTime());
        String endDay = dayFormat.format(end.getTime());
        String sql = "SELECT " + HistoryDbHelper.COLUMN_ID + ", " +
                HistoryDbHelper.COLUMN_RECEIVED_AT + ", " +
                HistoryDbHelper.COLUMN_DAY + ", " +
                HistoryDbHelper.COLUMN_LABEL + ", " +
                HistoryDbHelper.COLUMN_OK + ", " +
                HistoryDbHelper.COLUMN_MM +
                " FROM " + HistoryDbHelper.TABLE_RECORDS +
                " WHERE " + HistoryDbHelper.COLUMN_DAY + " >= ? AND " +
                HistoryDbHelper.COLUMN_DAY + " < ?" +
                " ORDER BY " + HistoryDbHelper.COLUMN_RECEIVED_AT + " DESC, " +
                HistoryDbHelper.COLUMN_ID + " DESC";

        List<RecordEntry> records = new ArrayList<>();
        int total = 0;
        int pass = 0;
        int fail = 0;
        SQLiteDatabase db = dbHelper.getReadableDatabase();
        try (Cursor cursor = db.rawQuery(sql, new String[]{startDay, endDay})) {
            while (cursor.moveToNext()) {
                boolean passed = cursor.getInt(4) == 1;
                Double millimeters = cursor.isNull(5) ? null : cursor.getDouble(5);
                records.add(new RecordEntry(
                        cursor.getLong(0),
                        cursor.getLong(1),
                        cursor.getString(2),
                        cursor.getString(3),
                        passed,
                        millimeters
                ));
                total++;
                if (passed) pass++;
                else fail++;
            }
        }
        return new MonthReport(year, month, new Summary(total, pass, fail), records);
    }

    private List<MonthOption> queryAvailableMonths() {
        List<MonthOption> options = new ArrayList<>();
        String monthExpression = "substr(" + HistoryDbHelper.COLUMN_DAY + ", 1, 7)";
        String passExpression = "SUM(CASE WHEN " + HistoryDbHelper.COLUMN_OK + " = 1 THEN 1 ELSE 0 END)";
        String failExpression = "SUM(CASE WHEN " + HistoryDbHelper.COLUMN_OK + " = 0 THEN 1 ELSE 0 END)";
        String sql = "SELECT " + monthExpression + " AS month_key, COUNT(*), " +
                passExpression + ", " + failExpression +
                " FROM " + HistoryDbHelper.TABLE_RECORDS +
                " GROUP BY month_key ORDER BY month_key DESC";
        SQLiteDatabase db = dbHelper.getReadableDatabase();
        try (Cursor cursor = db.rawQuery(sql, null)) {
            while (cursor.moveToNext()) {
                options.add(new MonthOption(
                        cursor.getString(0), cursor.getInt(1), cursor.getInt(2), cursor.getInt(3)));
            }
        }
        return options;
    }

    /** 日期失去原始记录后，日汇总必须同步重建，避免趋势图继续显示旧值。 */
    private void rebuildDailySummary(SQLiteDatabase db, String day) {
        String sql = "SELECT COUNT(*), " +
                "SUM(CASE WHEN " + HistoryDbHelper.COLUMN_OK + " = 1 THEN 1 ELSE 0 END), " +
                "SUM(CASE WHEN " + HistoryDbHelper.COLUMN_OK + " = 0 THEN 1 ELSE 0 END), " +
                "MAX(" + HistoryDbHelper.COLUMN_RECEIVED_AT + ") FROM " +
                HistoryDbHelper.TABLE_RECORDS + " WHERE " + HistoryDbHelper.COLUMN_DAY + " = ?";
        int total = 0;
        int pass = 0;
        int fail = 0;
        long updatedAt = System.currentTimeMillis();
        try (Cursor cursor = db.rawQuery(sql, new String[]{day})) {
            if (cursor.moveToFirst()) {
                total = cursor.getInt(0);
                if (!cursor.isNull(1)) pass = cursor.getInt(1);
                if (!cursor.isNull(2)) fail = cursor.getInt(2);
                if (!cursor.isNull(3)) updatedAt = cursor.getLong(3);
            }
        }

        if (total == 0) {
            db.delete(HistoryDbHelper.TABLE_DAILY, "day = ?", new String[]{day});
            return;
        }

        ContentValues values = new ContentValues();
        values.put(HistoryDbHelper.COLUMN_TOTAL, total);
        values.put(HistoryDbHelper.COLUMN_PASS, pass);
        values.put(HistoryDbHelper.COLUMN_FAIL, fail);
        values.put(HistoryDbHelper.COLUMN_UPDATED_AT, updatedAt);
        int rows = db.update(
                HistoryDbHelper.TABLE_DAILY, values, "day = ?", new String[]{day});
        if (rows == 0) {
            values.put("day", day);
            db.insertOrThrow(HistoryDbHelper.TABLE_DAILY, null, values);
        }
    }

    private static String placeholders(int count) {
        StringBuilder result = new StringBuilder(count * 2);
        for (int i = 0; i < count; i++) {
            if (i > 0) result.append(',');
            result.append('?');
        }
        return result.toString();
    }

    private static String[] longArgs(List<Long> values) {
        String[] args = new String[values.size()];
        for (int i = 0; i < values.size(); i++) {
            args[i] = String.valueOf(values.get(i));
        }
        return args;
    }

    private void updateDailySummary(SQLiteDatabase db, String day, int passed, long updatedAt) {
        ContentValues initial = new ContentValues();
        initial.put("day", day);
        initial.put(HistoryDbHelper.COLUMN_TOTAL, 1);
        initial.put(HistoryDbHelper.COLUMN_PASS, passed);
        initial.put(HistoryDbHelper.COLUMN_FAIL, 1 - passed);
        initial.put(HistoryDbHelper.COLUMN_UPDATED_AT, updatedAt);

        long inserted = db.insertWithOnConflict(
                HistoryDbHelper.TABLE_DAILY,
                null,
                initial,
                SQLiteDatabase.CONFLICT_IGNORE
        );
        if (inserted == -1L) {
            db.execSQL("UPDATE " + HistoryDbHelper.TABLE_DAILY + " SET " +
                            HistoryDbHelper.COLUMN_TOTAL + " = " + HistoryDbHelper.COLUMN_TOTAL + " + 1, " +
                            HistoryDbHelper.COLUMN_PASS + " = " + HistoryDbHelper.COLUMN_PASS + " + ?, " +
                            HistoryDbHelper.COLUMN_FAIL + " = " + HistoryDbHelper.COLUMN_FAIL + " + ?, " +
                            HistoryDbHelper.COLUMN_UPDATED_AT + " = ? WHERE day = ?",
                    new Object[]{passed, 1 - passed, updatedAt, day});
        }
    }

    private Report buildReport(Period period) {
        Calendar now = Calendar.getInstance();
        Calendar rangeStart = startOfDay(now);
        Calendar rangeEnd = startOfDay(now);
        rangeEnd.add(Calendar.DAY_OF_MONTH, 1);

        if (!period.hourly) {
            rangeStart.add(Calendar.DAY_OF_MONTH, -(period.days - 1));
        }

        List<TrendPoint> points = period.hourly
                ? loadHourlyPoints(rangeStart.getTimeInMillis(), rangeEnd.getTimeInMillis())
                : loadDailyPoints(rangeStart, rangeEnd);

        int total = 0;
        int pass = 0;
        int fail = 0;
        for (TrendPoint point : points) {
            total += point.total;
            pass += point.pass;
            fail += point.fail;
        }

        return new Report(
                rangeStart.getTimeInMillis(),
                rangeEnd.getTimeInMillis(),
                period.hourly,
                new Summary(total, pass, fail),
                points
        );
    }

    private List<TrendPoint> loadHourlyPoints(long startAt, long endAt) {
        Map<Long, TrendPoint> stored = new HashMap<>();
        SQLiteDatabase db = dbHelper.getReadableDatabase();
        String bucketExpression = "(" + HistoryDbHelper.COLUMN_RECEIVED_AT + " / " + HOUR_MS + ")";
        String passExpression = "SUM(CASE WHEN " + HistoryDbHelper.COLUMN_OK + " = 1 THEN 1 ELSE 0 END)";
        String failExpression = "SUM(CASE WHEN " + HistoryDbHelper.COLUMN_OK + " = 0 THEN 1 ELSE 0 END)";
        String sql = "SELECT " + bucketExpression + " AS bucket, COUNT(*) AS total, " +
                passExpression + " AS pass_count, " + failExpression + " AS fail_count FROM " +
                HistoryDbHelper.TABLE_RECORDS + " WHERE " + HistoryDbHelper.COLUMN_RECEIVED_AT +
                " >= ? AND " + HistoryDbHelper.COLUMN_RECEIVED_AT + " < ? GROUP BY bucket ORDER BY bucket";

        try (Cursor cursor = db.rawQuery(sql, new String[]{
                String.valueOf(startAt), String.valueOf(endAt)})) {
            while (cursor.moveToNext()) {
                long bucketStart = cursor.getLong(0) * HOUR_MS;
                stored.put(bucketStart, new TrendPoint(
                        bucketStart, cursor.getInt(1), cursor.getInt(2), cursor.getInt(3)));
            }
        }

        List<TrendPoint> result = new ArrayList<>(24);
        Calendar hour = Calendar.getInstance();
        hour.setTimeInMillis(startAt);
        for (int i = 0; i < 24; i++) {
            long bucketStart = hour.getTimeInMillis();
            TrendPoint point = stored.get(bucketStart);
            result.add(point == null ? new TrendPoint(bucketStart, 0, 0, 0) : point);
            hour.add(Calendar.HOUR_OF_DAY, 1);
        }
        return result;
    }

    private List<TrendPoint> loadDailyPoints(Calendar rangeStart, Calendar rangeEnd) {
        Map<String, int[]> stored = new HashMap<>();
        SQLiteDatabase db = dbHelper.getReadableDatabase();
        String sql = "SELECT day, " + HistoryDbHelper.COLUMN_TOTAL + ", " +
                HistoryDbHelper.COLUMN_PASS + ", " + HistoryDbHelper.COLUMN_FAIL +
                " FROM " + HistoryDbHelper.TABLE_DAILY + " WHERE day >= ? AND day < ? ORDER BY day";
        SimpleDateFormat dayFormat = dayFormatter();
        String startDay = dayFormat.format(new Date(rangeStart.getTimeInMillis()));
        String endDay = dayFormat.format(new Date(rangeEnd.getTimeInMillis()));

        try (Cursor cursor = db.rawQuery(sql, new String[]{startDay, endDay})) {
            while (cursor.moveToNext()) {
                stored.put(cursor.getString(0),
                        new int[]{cursor.getInt(1), cursor.getInt(2), cursor.getInt(3)});
            }
        }

        List<TrendPoint> result = new ArrayList<>();
        Calendar day = (Calendar) rangeStart.clone();
        while (day.before(rangeEnd)) {
            String key = dayFormat.format(day.getTime());
            int[] values = stored.get(key);
            if (values == null) values = new int[]{0, 0, 0};
            result.add(new TrendPoint(day.getTimeInMillis(), values[0], values[1], values[2]));
            day.add(Calendar.DAY_OF_MONTH, 1);
        }
        return result;
    }

    private static Calendar startOfDay(Calendar source) {
        Calendar day = (Calendar) source.clone();
        day.set(Calendar.HOUR_OF_DAY, 0);
        day.set(Calendar.MINUTE, 0);
        day.set(Calendar.SECOND, 0);
        day.set(Calendar.MILLISECOND, 0);
        return day;
    }

    private static String dayKey(long timestamp) {
        return dayFormatter().format(new Date(timestamp));
    }

    private static SimpleDateFormat dayFormatter() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US);
    }

    private static Double parseMillimeters(String value) {
        if (value == null || value.trim().isEmpty() || "-".equals(value.trim())) return null;
        try {
            return Double.parseDouble(value.trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
