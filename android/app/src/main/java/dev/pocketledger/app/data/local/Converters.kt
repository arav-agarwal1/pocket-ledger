package dev.pocketledger.app.data.local

import androidx.room.TypeConverter
import dev.pocketledger.app.domain.model.Direction
import dev.pocketledger.app.domain.model.EntryKind
import dev.pocketledger.app.domain.model.NoteSource
import dev.pocketledger.app.domain.model.RecordStatus
import java.time.Instant
import java.time.LocalDate

/**
 * Room's converters, and the one place `docs/SPEC.md` §14's two time rules are enforced.
 *
 * > `entry_date` is a local calendar date with no timezone — store and transmit as `yyyy-MM-dd`,
 * > never as an instant.
 * > `client_ts`, `created_at` and all others are UTC instants, ISO-8601 with `Z`.
 *
 * Both are stored as TEXT in exactly their wire form. That is not laziness about column types: it
 * means the value SQLite holds, the value MySQL holds and the value on the wire are the same
 * characters, so a `/sync/push` payload is built by reading the column and a `/sync/pull` row is
 * applied by writing it. Nothing reformats a date in transit, and there is no epoch-millis
 * representation for `entry_date` anywhere in the app that a timezone could later be applied to.
 *
 * Both formats also sort lexicographically in the order they sort chronologically, which is what
 * lets `ORDER BY entry_date` and `BETWEEN` work on TEXT columns.
 *
 * Enums are stored by their wire value rather than by [Enum.name], so renaming a constant in Kotlin
 * cannot change what is on disk or what `/sync/push` sends.
 */
class Converters {
    @TypeConverter
    fun localDateToString(value: LocalDate?): String? = value?.toString()

    @TypeConverter
    fun stringToLocalDate(value: String?): LocalDate? = value?.let(LocalDate::parse)

    @TypeConverter
    fun instantToString(value: Instant?): String? = value?.toString()

    @TypeConverter
    fun stringToInstant(value: String?): Instant? = value?.let(Instant::parse)

    @TypeConverter
    fun directionToString(value: Direction?): String? = value?.wire

    @TypeConverter
    fun stringToDirection(value: String?): Direction? = value?.let(Direction::fromWire)

    @TypeConverter
    fun kindToString(value: EntryKind?): String? = value?.wire

    @TypeConverter
    fun stringToKind(value: String?): EntryKind? = value?.let(EntryKind::fromWire)

    @TypeConverter
    fun statusToString(value: RecordStatus?): String? = value?.wire

    @TypeConverter
    fun stringToStatus(value: String?): RecordStatus? = value?.let(RecordStatus::fromWire)

    @TypeConverter
    fun noteSourceToString(value: NoteSource?): String? = value?.wire

    @TypeConverter
    fun stringToNoteSource(value: String?): NoteSource? = value?.let(NoteSource::fromWire)
}
