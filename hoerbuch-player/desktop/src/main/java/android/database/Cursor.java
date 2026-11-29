package android.database;

import java.io.Closeable;

/**
 * Rows of a query result, read the Android way. Written in Java on purpose: as on Android,
 * getString() is seen from Kotlin as "String!" (may be null, need not be checked).
 */
public interface Cursor extends Closeable {
    int getCount();
    int getPosition();
    int getColumnCount();
    String[] getColumnNames();
    boolean isAfterLast();
    boolean isClosed();
    boolean moveToFirst();
    boolean moveToNext();
    boolean moveToPosition(int position);
    boolean moveToLast();
    int getColumnIndex(String columnName);
    int getColumnIndexOrThrow(String columnName);
    String getColumnName(int columnIndex);
    String getString(int columnIndex);
    long getLong(int columnIndex);
    int getInt(int columnIndex);
    short getShort(int columnIndex);
    float getFloat(int columnIndex);
    double getDouble(int columnIndex);
    byte[] getBlob(int columnIndex);
    boolean isNull(int columnIndex);
    @Override
    void close();
}
