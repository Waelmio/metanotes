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
    entities = [AccountEntity::class, NoteEntity::class, NoteFtsEntity::class, FolderEntity::class, SyncIssueEntity::class, AttachmentEntity::class,
        TaskListEntity::class, TaskEntity::class, TaskFtsEntity::class,
    ],
    version = 9,
    exportSchema = true,
    // 2: the base version's folder and favourite (Step 4). Two new empty columns: Room writes this step itself.
    // 3: pictures (Phase 2b): a new table, also written by Room itself.
    // 4: tasks (Phase 3): new tables and new columns with defaults, written by Room itself.
    // 5: tasks part B (Phase 4): who shared a list, moved tasks, creation time. New empty columns, written by Room.
    // 6: hidden task lists: one new column, 0 for every list there is, written by Room.
    // 7: reminders missed while a list was hidden: one new column, 0 for every list, written by Room.
    // 8: "Keep reminding": one new empty column, written by Room.
    // 9: a list order not sent yet: one new column, 0 for every list, written by Room.
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4), AutoMigration(from = 4, to = 5), AutoMigration(from = 5, to = 6), AutoMigration(from = 6, to = 7), AutoMigration(from = 7, to = 8), AutoMigration(from = 8, to = 9)],
)
@TypeConverters(Converters::class)
abstract class NotesDatabase : RoomDatabase() {
    abstract fun accounts(): AccountDao
    abstract fun notes(): NoteDao
    abstract fun folders(): FolderDao
    abstract fun issues(): SyncIssueDao
    abstract fun attachments(): AttachmentDao
    abstract fun taskLists(): TaskListDao
    abstract fun tasks(): TaskDao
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
    @TypeConverter fun taskState(v: TaskState): String = v.name
    @TypeConverter fun taskState(v: String): TaskState = TaskState.valueOf(v)
}
