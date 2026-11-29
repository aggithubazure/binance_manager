package com.binancemanager.futures

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import com.binancemanager.futures.account.AccountRepository
import com.binancemanager.futures.account.Env
import com.binancemanager.futures.crash.CrashReportDialog
import com.binancemanager.futures.crash.CrashReporter
import com.binancemanager.futures.crash.StartupFailureScreen
import com.binancemanager.futures.data.Authenticator
import com.binancemanager.futures.data.KeyManager
import com.binancemanager.futures.data.TradingStore
import com.binancemanager.futures.data.UiBus
import com.binancemanager.futures.notify.FillNotifier
import com.binancemanager.futures.ui.common.Badge
import com.binancemanager.futures.ui.dashboard.DashboardScreen
import com.binancemanager.futures.ui.keys.KeysScreen
import com.binancemanager.futures.ui.positions.PositionsScreen
import com.binancemanager.futures.ui.settings.SettingsScreen
import com.binancemanager.futures.ui.terminal.TerminalScreen
import com.binancemanager.futures.ui.theme.Bg
import com.binancemanager.futures.ui.theme.BinanceTheme
import com.binancemanager.futures.ui.theme.Down
import com.binancemanager.futures.ui.theme.Gold
import com.binancemanager.futures.ui.theme.Surface1
import com.binancemanager.futures.ui.theme.TextDim
import com.binancemanager.futures.ui.theme.Up
import com.binancemanager.futures.ws.ConnState
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.koin.compose.koinInject

private enum class Tab(val label: String, val icon: ImageVector) {
    TERMINAL("Terminal", Icons.Filled.Home),
    POSITIONS("Vị thế", Icons.AutoMirrored.Filled.List),
    DASHBOARD("Dashboard", Icons.Filled.DateRange),
    KEYS("Key", Icons.Filled.Lock),
    SETTINGS("Cài đặt", Icons.Filled.Settings),
}

class MainActivity : FragmentActivity() {
    private val authenticator: Authenticator by inject()
    private val store: TradingStore by inject()

    // Locked at cold start; AppRoot opens immediately when the app lock is disabled.
    private val locked = mutableStateOf(true)
    private val requestedTab = mutableStateOf<String?>(null)
    private var startupFailed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (CrashReporter.startupFailure != null) {
            // The app could not initialise: show the report rather than touching the (missing) dependencies.
            startupFailed = true
            setContent {
                BinanceTheme {
                    StartupFailureScreen(CrashReporter.startupFailure.orEmpty(), onRetryClear = { CrashReporter.clear(); finish() })
                }
            }
            return
        }
        authenticator.attach(this)
        requestedTab.value = intent?.getStringExtra(FillNotifier.EXTRA_TAB)
        val previousCrash = mutableStateOf(CrashReporter.pendingReport())
        setContent {
            BinanceTheme {
                AppRoot(
                    locked = locked.value,
                    onUnlocked = { locked.value = false },
                    requestedTab = requestedTab.value,
                    onTabConsumed = { requestedTab.value = null },
                    setSecure = { secure ->
                        if (secure) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    },
                )
                previousCrash.value?.let { report ->
                    CrashReportDialog(report) {
                        CrashReporter.clear()
                        previousCrash.value = null
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(FillNotifier.EXTRA_TAB)?.let { requestedTab.value = it }
    }

    override fun onStop() {
        super.onStop()
        if (startupFailed) return
        if (store.settings.value.appLock && !authenticator.prompting && !isChangingConfigurations) locked.value = true
    }

    override fun onDestroy() {
        if (!startupFailed) authenticator.detach(this)
        super.onDestroy()
    }
}

@Composable
private fun AppRoot(
    locked: Boolean,
    onUnlocked: () -> Unit,
    requestedTab: String?,
    onTabConsumed: () -> Unit,
    setSecure: (Boolean) -> Unit,
) {
    val store: TradingStore = koinInject()
    val authenticator: Authenticator = koinInject()
    val settings by store.settings.collectAsState()
    var tab by remember { mutableIntStateOf(Tab.TERMINAL.ordinal) }
    val currentTab = Tab.entries[tab]
    val showLock = locked && settings.appLock

    LaunchedEffect(requestedTab) {
        Tab.entries.firstOrNull { it.name == requestedTab }?.let { tab = it.ordinal }
        if (requestedTab != null) onTabConsumed()
    }
    LaunchedEffect(locked, settings.appLock) {
        if (locked && !settings.appLock) onUnlocked()
    }
    LaunchedEffect(currentTab, settings.secureKeyScreen, showLock) {
        setSecure(showLock || (currentTab == Tab.KEYS && settings.secureKeyScreen))
    }

    if (showLock) {
        LockScreen(authenticator, onUnlocked)
    } else {
        Shell(currentTab) { tab = it.ordinal }
    }
}

@Composable
private fun LockScreen(authenticator: Authenticator, onUnlocked: () -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        if (authenticator.authenticate("Mở khóa Binance Manager")) onUnlocked()
    }
    Column(
        Modifier.fillMaxSize().background(Bg).padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Filled.Lock, contentDescription = null, tint = Gold, modifier = Modifier.size(56.dp))
        Text("Ứng dụng đã bị khóa", fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 12.dp))
        Button(onClick = { attempt++ }) { Text("Mở khóa") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Shell(currentTab: Tab, onTab: (Tab) -> Unit) {
    val ui: UiBus = koinInject()
    val symbolNav: com.binancemanager.futures.data.SymbolNav = koinInject()
    val store: TradingStore = koinInject()
    val keyManager: KeyManager = koinInject()
    val accountRepo: AccountRepository = koinInject()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val session by store.session.collectAsState()
    val conn by store.connState.collectAsState()
    val accounts by accountRepo.accounts.collectAsState()
    var menu by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        ui.messages.collect { m ->
            snackbar.currentSnackbarData?.dismiss()
            scope.launch {
                snackbar.showSnackbar(
                    (if (m.isError) "⚠ " else "") + m.text,
                    duration = if (m.isError) SnackbarDuration.Long else SnackbarDuration.Short,
                )
            }
        }
    }

    Scaffold(
        containerColor = Bg,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Surface1),
                title = {
                    Row(Modifier.clickable { menu = true }, verticalAlignment = Alignment.CenterVertically) {
                        Column {
                            Text(session.account?.name ?: "Chưa có key", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                            Text(session.account?.maskedKey ?: "Vào tab Key để thêm", fontSize = 11.sp, color = TextDim)
                        }
                        Icon(Icons.Filled.ArrowDropDown, contentDescription = "Đổi tài khoản")
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            if (accounts.isEmpty()) DropdownMenuItem(text = { Text("Chưa có key") }, onClick = { menu = false })
                            accounts.filter { it.enabled }.forEach { a ->
                                DropdownMenuItem(
                                    text = { Text("${a.name} • ${a.env.label}") },
                                    onClick = {
                                        menu = false
                                        scope.launch { keyManager.setActive(a.id) }
                                    },
                                )
                            }
                        }
                    }
                },
                actions = {
                    session.account?.let { Badge(it.env.label, if (it.env == Env.MAINNET) Down else Gold) }
                    ConnDot(conn)
                },
            )
        },
        bottomBar = {
            NavigationBar(containerColor = Surface1) {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = t == currentTab,
                        onClick = { onTab(t) },
                        icon = { Icon(t.icon, contentDescription = t.label) },
                        label = { Text(t.label, fontSize = 10.sp, maxLines = 1) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Color.Black,
                            selectedTextColor = Gold,
                            indicatorColor = Gold,
                            unselectedIconColor = TextDim,
                            unselectedTextColor = TextDim,
                        ),
                    )
                }
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            when (currentTab) {
                Tab.TERMINAL -> TerminalScreen()
                Tab.POSITIONS -> PositionsScreen(onOpenChart = { symbol ->
                    symbolNav.request(symbol)
                    onTab(Tab.TERMINAL)
                })
                Tab.DASHBOARD -> DashboardScreen()
                Tab.KEYS -> KeysScreen()
                Tab.SETTINGS -> SettingsScreen()
            }
        }
    }
}

@Composable
private fun ConnDot(conn: ConnState) {
    val color = when (conn) {
        ConnState.CONNECTED -> Up
        ConnState.CONNECTING, ConnState.RECONNECTING -> Gold
        ConnState.ERROR -> Down
        ConnState.DISCONNECTED -> TextDim
    }
    Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.foundation.layout.Box(Modifier.size(10.dp).background(color, CircleShape))
    }
}
