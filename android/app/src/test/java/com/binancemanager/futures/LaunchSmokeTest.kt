package com.binancemanager.futures

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import com.binancemanager.futures.account.AccountRepository
import com.binancemanager.futures.account.Env
import com.binancemanager.futures.crypto.AesGcmCipher
import com.binancemanager.futures.crypto.KeystoreKeys
import com.binancemanager.futures.settings.SettingsRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = BinanceApp::class)
class LaunchSmokeTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @After
    fun tearDown() = org.koin.core.context.stopKoin()

    @Test
    fun launchesWithSeededAccountAndVisitsEveryTab() {
        val key = AesGcmCipher.softwareKey()
        KeystoreKeys.testKeyFactory = { key }
        assertNull(com.binancemanager.futures.crash.CrashReporter.startupFailure)
        val koin = GlobalContext.get()
        val acc = koin.get<AccountRepository>().add("Test", Env.MAINNET, "k".repeat(24), "s".repeat(24))
        runBlocking {
            val s = koin.get<SettingsRepository>()
            s.setActiveAccount(acc.id)
            s.setBackgroundNotify(true)
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            for (tab in listOf("Terminal", "Vị thế", "Dashboard", "Key", "Cài đặt", "Terminal")) {
                compose.waitUntil(20_000) { compose.onAllNodesWithText(tab).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText(tab).performClick()
                Thread.sleep(1500)
                compose.waitForIdle()
            }
        }
    }
}
