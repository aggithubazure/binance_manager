package com.binancemanager.futures.crash

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.binancemanager.futures.account.AccountRepository
import com.binancemanager.futures.account.Env
import com.binancemanager.futures.account.InMemoryAccountStorage
import com.binancemanager.futures.audit.AuditDatabase
import com.binancemanager.futures.audit.AuditRecord
import com.binancemanager.futures.audit.RoomAuditSink
import com.binancemanager.futures.crypto.AesGcmCipher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AuditMigrationTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test fun `an audit db from a different schema version is rebuilt and keys are untouched`() = runBlocking {
        val key = AesGcmCipher.softwareKey()
        val storage = InMemoryAccountStorage()
        val accounts = AccountRepository(storage, AesGcmCipher { key })
        accounts.add("A", Env.TESTNET, "k".repeat(30), "s".repeat(30))

        val file = context.getDatabasePath("audit-test.db")
        file.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use {
            it.execSQL("CREATE TABLE audit_log (junk TEXT)")
            it.version = 7
        }

        val db = AuditDatabase.build(context, "audit-test.db")
        RoomAuditSink(db.dao()).record(AuditRecord(null, null, "PLACE", null, "OK", kotlinx.serialization.json.JsonObject(emptyMap()), null))
        db.close()

        assertEquals(1, accounts.accounts.value.size)
        assertEquals("k".repeat(30), accounts.credentials(accounts.accounts.value.first().id)!!.apiKey)
    }
}
