package com.binancemanager.futures.account

import com.binancemanager.futures.crypto.AesGcmCipher
import com.binancemanager.futures.crypto.DecryptionException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AccountRepositoryTest {
    private val key = "vmPUabcdefghijklmnopqrstuvwxyz8k9L"
    private val secret = "TheVerySecretValue0123456789abcdef"

    private fun repo(storage: AccountStorage = InMemoryAccountStorage(), k: javax.crypto.SecretKey = AesGcmCipher.softwareKey()) =
        AccountRepository(storage, AesGcmCipher { k })

    @Test fun `key and secret never reach storage in plaintext`() {
        val storage = InMemoryAccountStorage()
        repo(storage).add("Chính", Env.TESTNET, key, secret)
        val blob = storage.value!!
        assertFalse(blob.contains(secret))
        assertFalse(blob.contains(key))
        assertFalse(blob.contains("TheVerySecret"))
    }

    @Test fun `only the masked key is exposed`() {
        val acc = repo().add("Chính", Env.MAINNET, key, secret)
        assertEquals("vmPU...8k9L", acc.maskedKey)
        assertFalse(acc.toString().contains(secret))
        assertFalse(acc.toString().contains(key))
    }

    @Test fun `credentials round trip through a new repository instance`() {
        val storage = InMemoryAccountStorage()
        val k = AesGcmCipher.softwareKey()
        val id = repo(storage, k).add("A", Env.TESTNET, key, secret).id
        val again = repo(storage, k)
        assertEquals(1, again.accounts.value.size)
        val c = again.credentials(id)!!
        assertEquals(key, c.apiKey)
        assertEquals(secret, c.apiSecret)
    }

    @Test fun `rename toggle and delete`() {
        val r = repo()
        val id = r.add("A", Env.TESTNET, key, secret).id
        r.rename(id, "B")
        r.setEnabled(id, false)
        assertEquals("B", r.get(id)!!.name)
        assertFalse(r.get(id)!!.enabled)
        r.delete(id)
        assertTrue(r.accounts.value.isEmpty())
        assertNull(r.credentials(id))
    }

    @Test fun `invalid input is rejected`() {
        val r = repo()
        for ((n, k, s) in listOf(Triple("", key, secret), Triple("A", "short", secret), Triple("A", key, "has space in it 12345678901"))) {
            try {
                r.add(n, Env.TESTNET, k, s)
                fail()
            } catch (_: InvalidAccountInput) {
            }
        }
        assertTrue(r.accounts.value.isEmpty())
    }

    @Test fun `unknown env or corrupt ciphertext never crashes and keeps the stored record`() {
        val storage = InMemoryAccountStorage()
        val k = AesGcmCipher.softwareKey()
        val id = repo(storage, k).add("A", Env.TESTNET, key, secret).id
        storage.value = storage.value!!.replace("TESTNET", "FUTURE_ENV")
        val again = repo(storage, k)
        assertTrue(again.accounts.value.isEmpty())
        again.setEnabled("nope", true)
        assertTrue(storage.value!!.contains("FUTURE_ENV"))

        storage.value = storage.value!!.replace("FUTURE_ENV", "TESTNET").replace(Regex("\"keyEnc\":\"[^\"]*\""), "\"keyEnc\":\"!!notbase64!!\"")
        try {
            repo(storage, k).credentials(id)
            fail()
        } catch (_: DecryptionException) {
        }
    }

    @Test fun `keys with invisible or non ascii characters are rejected`() {
        val r = repo()
        for (bad in listOf("\u200b" + key, key + "\u00e9", key.replace('a', '\u00e0'))) {
            try {
                r.add("A", Env.TESTNET, bad, secret)
                fail()
            } catch (_: InvalidAccountInput) {
            }
        }
    }

    @Test fun `data encrypted with another key cannot be decrypted`() {
        val storage = InMemoryAccountStorage()
        val id = repo(storage).add("A", Env.TESTNET, key, secret).id
        try {
            repo(storage).credentials(id)
            fail()
        } catch (_: DecryptionException) {
        }
    }
}

class SecretCipherTest {
    @Test fun `gcm uses a fresh iv and detects tampering`() {
        val c = AesGcmCipher.softwareKey().let { k -> AesGcmCipher { k } }
        val a = c.encrypt("hello".toByteArray())
        val b = c.encrypt("hello".toByteArray())
        assertNotEquals(a.toList(), b.toList())
        assertEquals("hello", String(c.decrypt(a)))
        a[a.size - 1] = (a[a.size - 1].toInt() xor 1).toByte()
        try {
            c.decrypt(a)
            fail()
        } catch (_: DecryptionException) {
        }
    }

    @Test fun `mask hides short keys entirely`() {
        assertEquals("********", maskKey("12345678"))
        assertEquals("abcd...wxyz", maskKey("abcdefghijklmnopqrstuvwxyz"))
    }
}
