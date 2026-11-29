package com.binancemanager.futures.audit

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

@Entity(tableName = "audit_log")
data class AuditEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val ts: Long,
    val accountId: String?,
    val accountName: String?,
    val action: String,
    val symbol: String?,
    val status: String,
    val payload: String,
    val error: String?,
)

@Dao
interface AuditDao {
    @Insert
    suspend fun insert(entity: AuditEntity)

    @Query("SELECT * FROM audit_log ORDER BY ts DESC, id DESC LIMIT :limit")
    fun observe(limit: Int): Flow<List<AuditEntity>>

    @Query("DELETE FROM audit_log")
    suspend fun clear()

    @Query("DELETE FROM audit_log WHERE id NOT IN (SELECT id FROM audit_log ORDER BY ts DESC, id DESC LIMIT :keep)")
    suspend fun trim(keep: Int)
}

@Database(entities = [AuditEntity::class], version = 1, exportSchema = true)
abstract class AuditDatabase : RoomDatabase() {
    abstract fun dao(): AuditDao

    companion object {
        /**
         * Only the audit log lives in Room (API keys are in the separate encrypted prefs), so a schema change or
         * downgrade may safely rebuild this database from scratch.
         */
        fun build(context: android.content.Context, name: String? = "audit.db"): AuditDatabase {
            val builder = if (name == null) androidx.room.Room.inMemoryDatabaseBuilder(context, AuditDatabase::class.java)
            else androidx.room.Room.databaseBuilder(context, AuditDatabase::class.java, name)
            return builder.fallbackToDestructiveMigration().build()
        }
    }
}

data class AuditRecord(
    val accountId: String?,
    val accountName: String?,
    val action: String,
    val symbol: String?,
    val status: String, // success | failed
    val payload: JsonObject,
    val error: String? = null,
)

fun interface AuditSink {
    suspend fun record(record: AuditRecord)
}

object NoopAuditSink : AuditSink {
    override suspend fun record(record: AuditRecord) = Unit
}

/** Persists audit rows locally. Payloads are scrubbed so credentials can never reach the log. */
class RoomAuditSink(private val dao: AuditDao, private val clock: () -> Long = System::currentTimeMillis) : AuditSink {
    override suspend fun record(record: AuditRecord) {
        // The audit log must never break trading: a database problem is swallowed.
        try {
            write(record)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    private suspend fun write(record: AuditRecord) {
        dao.insert(
            AuditEntity(
                ts = clock(),
                accountId = record.accountId,
                accountName = record.accountName,
                action = record.action,
                symbol = record.symbol,
                status = record.status,
                payload = scrub(record.payload).toString(),
                error = record.error,
            ),
        )
        dao.trim(MAX_ROWS)
    }

    companion object {
        const val MAX_ROWS = 2000
        private val SENSITIVE = listOf("secret", "signature", "apikey", "api_key", "listenkey", "password")

        fun scrub(element: JsonElement): JsonElement = when (element) {
            is JsonObject -> JsonObject(
                element.mapValues { (k, v) ->
                    if (SENSITIVE.any { k.lowercase().contains(it) }) JsonPrimitive("***") else scrub(v)
                },
            )
            is kotlinx.serialization.json.JsonArray -> kotlinx.serialization.json.JsonArray(element.map(::scrub))
            JsonNull -> JsonNull
            else -> element
        }
    }
}

fun auditActionLabel(action: String): String = when (action) {
    "ORDER_CREATE" -> "Đặt lệnh"
    "ORDER_AMEND" -> "Sửa lệnh"
    "ORDER_CANCEL" -> "Hủy lệnh"
    "ORDER_CANCEL_ALL" -> "Hủy tất cả lệnh"
    "POSITION_TPSL" -> "Sửa TP/SL"
    "POSITION_CLOSE" -> "Đóng vị thế"
    "POSITION_CLOSE_ALL" -> "Đóng tất cả vị thế"
    "LEVERAGE_CHANGE" -> "Đổi đòn bẩy"
    "MARGIN_TYPE_CHANGE" -> "Đổi loại ký quỹ"
    "POSITION_MODE_CHANGE" -> "Đổi chế độ vị thế"
    "POSITION_MARGIN_CHANGE" -> "Nạp/rút margin"
    "KEY_ADD" -> "Thêm API Key"
    "KEY_DELETE" -> "Xóa API Key"
    "KEY_RENAME" -> "Đổi tên API Key"
    "KEY_TOGGLE" -> "Bật/tắt API Key"
    else -> action
}
