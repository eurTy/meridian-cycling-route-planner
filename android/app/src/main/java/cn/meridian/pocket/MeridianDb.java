package cn.meridian.pocket;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.room.ColumnInfo;
import androidx.room.Dao;
import androidx.room.Database;
import androidx.room.Entity;
import androidx.room.Ignore;
import androidx.room.Index;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.PrimaryKey;
import androidx.room.Query;
import androidx.room.RoomDatabase;
import java.util.List;

@Database(
    entities = {MeridianDb.DraftRow.class, MeridianDb.Area.class, MeridianDb.BookRow.class, MeridianDb.RideRow.class},
    version = 4,
    exportSchema = false
)
public abstract class MeridianDb extends RoomDatabase {
    @Entity(tableName = "drafts")
    public static class DraftRow {
        @PrimaryKey public int id = 1;
        @NonNull public byte[] data = new byte[0];
    }

    @Entity(tableName = "areas")
    public static class Area {
        @PrimaryKey @NonNull public String bucket = "";
        @NonNull public String title = "";
        @NonNull public String subtitle = "";
        public long updated;
    }

    @Entity(tableName = "books")
    public static class BookRow {
        @PrimaryKey @NonNull public String documentId = "";
        @NonNull public String manifestSha256 = "";
        @Nullable public String parentManifestSha256 = null;
        @NonNull public String title = "";
        public int revision = 1;
        public long updatedAtMs = 0L;
        public double distanceM = 0.0;
        public int waypointCount = 0;
        @NonNull public String syncState = "local"; // "synced" | "pending" | "conflict" | "local"
        public int deleted = 0;
        @NonNull public String filePath = "";
        @Nullable public String conflictOf = null;
        @Nullable public Double ascentM = null;
        @ColumnInfo(defaultValue = "0") public boolean partialElevation;
        @ColumnInfo(defaultValue = "0") public int steepCount;
        @ColumnInfo(defaultValue = "''") @NonNull public String previewPolyline = "";
        @ColumnInfo(defaultValue = "''") @NonNull public String startLabel = "";
        @ColumnInfo(defaultValue = "''") @NonNull public String endLabel = "";
        @ColumnInfo(defaultValue = "''") @NonNull public String regions = "";
        @ColumnInfo(defaultValue = "''") @NonNull public String tileNames = "";
        @ColumnInfo(defaultValue = "''") @NonNull public String offlineKey = "";
        @ColumnInfo(defaultValue = "0") public boolean offlineReady;
        @ColumnInfo(defaultValue = "0") public boolean newFromDesktop;
        @Ignore @NonNull public float[] miniature = new float[0];
    }

    @Entity(
        tableName = "rides",
        indices = {@Index(value = {"rawSha256"}, unique = true)}
    )
    public static class RideRow {
        @PrimaryKey @NonNull public String id = "";
        @NonNull public String rawSha256 = "";
        public long startTimeMs = 0L;
        public int durationS = 0;
        public double distanceM = 0.0;
        @Nullable public Double ascentM = null;
        @NonNull public String sourceFormat = "gpx"; // "fit" | "gpx" | "tcx"
        @Nullable public String sourceApp = null;
        @NonNull public String rawPath = "";
        @NonNull public String previewPolyline = "";
        @ColumnInfo(defaultValue = "''") @NonNull public String mapPolyline = "";
        @ColumnInfo(defaultValue = "''") @NonNull public String title = "";
        @Ignore @NonNull public float[] miniature = new float[0];
        @NonNull public String syncState = "pending"; // "pending" | "synced" | "failed"
        public long importedAtMs = 0L;
        @Nullable public Long deletedAtMs = null;
    }

    @Dao
    public interface Storage {
        @Query("SELECT * FROM drafts WHERE id=1") DraftRow read();
        @Insert(onConflict = OnConflictStrategy.REPLACE) void save(DraftRow row);
        @Query("SELECT * FROM areas WHERE bucket=:bucket") Area find(String bucket);
        @Insert(onConflict = OnConflictStrategy.REPLACE) void cache(Area area);
        @Query("DELETE FROM areas WHERE bucket IN (SELECT bucket FROM areas ORDER BY updated DESC LIMIT -1 OFFSET 3000)") void trim();
    }

    @Dao
    public interface BookDao {
        @Query("SELECT * FROM books ORDER BY updatedAtMs DESC") List<BookRow> listAll();
        @Query("SELECT * FROM books WHERE deleted=0 ORDER BY updatedAtMs DESC, documentId") List<BookRow> listActive();
        @Query("SELECT * FROM books WHERE deleted=0 AND previewPolyline=''") List<BookRow> missingSummaries();
        @Query("UPDATE books SET newFromDesktop=0 WHERE documentId=:id AND manifestSha256=:hash") void opened(String id, String hash);
        @Query("UPDATE books SET offlineReady=1 WHERE offlineKey=:key AND offlineReady=0") void markOfflineReady(String key);
        @Query("UPDATE books SET offlineReady=0 WHERE offlineReady=1") void resetOfflineReady();
        @Query("SELECT * FROM books WHERE documentId=:documentId LIMIT 1") BookRow findById(String documentId);
        @Insert(onConflict = OnConflictStrategy.REPLACE) void upsert(BookRow row);
        @Query("UPDATE books SET deleted=1, updatedAtMs=:nowMs, syncState=CASE WHEN syncState IN ('isolated','conflict') THEN syncState ELSE 'pending' END WHERE documentId=:documentId") void markDeleted(String documentId, long nowMs);
        @Query("DELETE FROM books WHERE documentId=:documentId") void deleteById(String documentId);
    }

    @Dao
    public interface RideDao {
        String SUMMARIES = "SELECT id, rawSha256, startTimeMs, durationS, distanceM, ascentM, sourceFormat, sourceApp, " +
            "rawPath, previewPolyline, '' AS mapPolyline, title, syncState, importedAtMs, deletedAtMs FROM rides ";
        @Query(SUMMARIES + "WHERE deletedAtMs IS NULL ORDER BY CASE WHEN startTimeMs > 0 THEN startTimeMs ELSE importedAtMs END DESC, importedAtMs DESC")
        List<RideRow> listActive();

        @Query(SUMMARIES + "ORDER BY importedAtMs DESC")
        List<RideRow> listAll();

        @Query("SELECT * FROM rides WHERE id=:id LIMIT 1")
        RideRow findById(String id);

        @Query("SELECT * FROM rides WHERE rawSha256=:sha LIMIT 1")
        RideRow findBySha(String sha);

        @Insert(onConflict = OnConflictStrategy.REPLACE)
        void upsert(RideRow row);

        @Query("UPDATE rides SET syncState=:state WHERE id=:id")
        void setSyncState(String id, String state);

        @Query("UPDATE rides SET rawPath='' WHERE id=:id")
        void clearRawPath(String id);

        @Query("UPDATE rides SET deletedAtMs=:nowMs WHERE id=:id")
        void markDeleted(String id, long nowMs);
    }

    public abstract Storage storage();
    public abstract BookDao books();
    public abstract RideDao rides();
}
