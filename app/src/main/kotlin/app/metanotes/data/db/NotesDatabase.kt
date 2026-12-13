package app.metanotes.data.db

import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters

/**
 * The phone's database: the single source of truth for every screen, whatever the backend.
 * Until the user keeps real notes in the app, a change of layout may simply wipe it (see AppModule).
 */
@Database(
    entities = [AccountEntity::class, NoteEntity::class, NoteFtsEntity::class, FolderEntity::class, SyncIssueEntity::class, AttachmentEntity::class],
    version = 3,
    exportSchema = true,
    // 2: the base version's folder and favourite (Step 4). Two new empty columns: Room writes this step itself.
    // 3: pictures (Phase 2b): a new table, also written by Room itself.
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3)],
)
@TypeConverters(Converters::class)
abstract class NotesDatabase : RoomDatabase() {
    abstract fun accounts(): AccountDao
    abstract fun notes(): NoteDao
    abstract fun folders(): FolderDao
    abstract fun issues(): SyncIssueDao
    abstract fun attachments(): AttachmentDao
}

class Converters {
    @TypeConverter fun accountType(v: AccountType): String = v.name
    @TypeConverter fun accountType(v: String): AccountType = AccountType.valueOf(v)
    @TypeConverter fun noteState(v: NoteState): String = v.name
    @TypeConverter fun noteState(v: String): NoteState = NoteState.valueOf(v)
    @TypeConverter fun issueKind(v: SyncIssueKind): String = v.name
    @TypeConverter fun issueKind(v: String): SyncIssueKind = SyncIssueKind.valueOf(v)
    @TypeConverter fun pictureState(v: PictureState): String = v.name
    @TypeConverter fun pictureState(v: String): PictureState = PictureState.valueOf(v)
}
