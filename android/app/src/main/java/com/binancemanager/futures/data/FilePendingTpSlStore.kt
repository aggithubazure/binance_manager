package com.binancemanager.futures.data

import com.binancemanager.futures.domain.PendingTpSl
import com.binancemanager.futures.domain.PendingTpSlStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/** Pending TP/SL requests persisted in the app's private files dir (prices only, no secrets). */
class FilePendingTpSlStore(dir: File) : PendingTpSlStore {
    private val file = File(dir, "pending_tpsl.json")
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(PendingTpSl.serializer())
    private val mutex = Mutex()

    private fun load(): MutableList<PendingTpSl> =
        runCatching { json.decodeFromString(serializer, file.readText()).toMutableList() }.getOrDefault(mutableListOf())

    private fun save(items: List<PendingTpSl>) = file.writeText(json.encodeToString(serializer, items))

    override suspend fun all(accountId: String): List<PendingTpSl> = mutex.withLock {
        withContext(Dispatchers.IO) { load().filter { it.accountId == accountId } }
    }

    override suspend fun put(item: PendingTpSl) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val items = load()
            items.removeAll { it.accountId == item.accountId && it.symbol == item.symbol && it.orderId == item.orderId }
            items += item
            save(items)
        }
    }

    override suspend fun remove(accountId: String, symbol: String, orderId: Long) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val items = load()
            if (items.removeAll { it.accountId == accountId && it.symbol == symbol && it.orderId == orderId }) save(items)
        }
    }
}
