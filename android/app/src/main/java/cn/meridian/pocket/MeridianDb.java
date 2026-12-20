package cn.meridian.pocket;

import androidx.annotation.NonNull;
import androidx.room.Dao;
import androidx.room.Database;
import androidx.room.Entity;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.PrimaryKey;
import androidx.room.Query;
import androidx.room.RoomDatabase;

@Database(entities = {MeridianDb.DraftRow.class, MeridianDb.Area.class}, version = 1, exportSchema = false)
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

    @Dao
    public interface Storage {
        @Query("SELECT * FROM drafts WHERE id=1") DraftRow read();
        @Insert(onConflict = OnConflictStrategy.REPLACE) void save(DraftRow row);
        @Query("SELECT * FROM areas WHERE bucket=:bucket") Area find(String bucket);
        @Insert(onConflict = OnConflictStrategy.REPLACE) void cache(Area area);
        @Query("DELETE FROM areas WHERE bucket IN (SELECT bucket FROM areas ORDER BY updated DESC LIMIT -1 OFFSET 3000)") void trim();
    }
    public abstract Storage storage();
}
