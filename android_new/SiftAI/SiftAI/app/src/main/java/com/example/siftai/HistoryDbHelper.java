package com.example.siftai;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

/**
 * 生产历史数据库。原始记录用于当日小时趋势，日汇总用于跨天和长期趋势。
 */
final class HistoryDbHelper extends SQLiteOpenHelper {

    static final String DB_NAME = "lingyan_production.db";
    private static final int DB_VERSION = 1;

    static final String TABLE_RECORDS = "production_records";
    static final String COLUMN_ID = "id";
    static final String COLUMN_RECEIVED_AT = "received_at";
    static final String COLUMN_DAY = "day";
    static final String COLUMN_LABEL = "label";
    static final String COLUMN_OK = "is_ok";
    static final String COLUMN_MM = "millimeters";

    static final String TABLE_DAILY = "daily_statistics";
    static final String COLUMN_TOTAL = "total_count";
    static final String COLUMN_PASS = "pass_count";
    static final String COLUMN_FAIL = "fail_count";
    static final String COLUMN_UPDATED_AT = "updated_at";

    HistoryDbHelper(Context context) {
        super(context.getApplicationContext(), DB_NAME, null, DB_VERSION);
        setWriteAheadLoggingEnabled(true);
    }

    @Override
    public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        db.setForeignKeyConstraintsEnabled(true);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE " + TABLE_RECORDS + " (" +
                COLUMN_ID + " INTEGER PRIMARY KEY AUTOINCREMENT, " +
                COLUMN_RECEIVED_AT + " INTEGER NOT NULL, " +
                COLUMN_DAY + " TEXT NOT NULL, " +
                COLUMN_LABEL + " TEXT NOT NULL, " +
                COLUMN_OK + " INTEGER NOT NULL, " +
                COLUMN_MM + " REAL" +
                ")");
        db.execSQL("CREATE INDEX idx_records_received_at ON " + TABLE_RECORDS +
                "(" + COLUMN_RECEIVED_AT + ")");
        db.execSQL("CREATE INDEX idx_records_day ON " + TABLE_RECORDS +
                "(" + COLUMN_DAY + ")");

        db.execSQL("CREATE TABLE " + TABLE_DAILY + " (" +
                "day TEXT PRIMARY KEY, " +
                COLUMN_TOTAL + " INTEGER NOT NULL, " +
                COLUMN_PASS + " INTEGER NOT NULL, " +
                COLUMN_FAIL + " INTEGER NOT NULL, " +
                COLUMN_UPDATED_AT + " INTEGER NOT NULL" +
                ")");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // 首版数据库不做破坏性重建。后续版本应在这里逐级执行迁移。
    }
}
