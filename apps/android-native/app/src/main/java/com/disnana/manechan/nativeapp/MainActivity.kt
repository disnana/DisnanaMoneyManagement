package com.disnana.manechan.nativeapp

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.disnana.manechan.nativeapp.attachments.AttachmentCompressionSettingsScreen
import com.disnana.manechan.nativeapp.attachments.TransactionAttachmentsScreen
import com.disnana.manechan.nativeapp.data.FinanceDomain
import com.disnana.manechan.nativeapp.data.FinanceRepository
import com.disnana.manechan.nativeapp.flows.AccountEditorScreen
import com.disnana.manechan.nativeapp.flows.AccountDetailScreen
import com.disnana.manechan.nativeapp.flows.AccountsScreen
import com.disnana.manechan.nativeapp.flows.AnalyticsScreen
import com.disnana.manechan.nativeapp.flows.CategorySettingsScreen
import com.disnana.manechan.nativeapp.flows.HomeScreen
import com.disnana.manechan.nativeapp.flows.LedgerSettingsScreen
import com.disnana.manechan.nativeapp.flows.PlanningScreen
import com.disnana.manechan.nativeapp.flows.SettingsScreen
import com.disnana.manechan.nativeapp.flows.TransactionEditorScreen
import com.disnana.manechan.nativeapp.flows.TransactionsScreen
import com.disnana.manechan.nativeapp.receipt.ReceiptScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.YearMonth

class MainActivity : ComponentActivity() {
    private val repository by lazy { FinanceRepository(applicationContext) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val preferences = getSharedPreferences("mane-native-preferences", MODE_PRIVATE)
        val storedAppearance = preferences.getString("appearance", "system") ?: "system"
        setContent {
            var appearance by rememberSaveable { mutableStateOf(storedAppearance) }
            var haptics by rememberSaveable { mutableStateOf(preferences.getBoolean("haptics", true)) }
            var reduceMotion by rememberSaveable { mutableStateOf(preferences.getBoolean("reduceMotion", false)) }
            val dark = maneDark(appearance)
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            ManeTheme(dark) {
                NativeRoot(
                    repository = repository,
                    appearance = appearance,
                    onAppearanceChange = {
                        preferences.edit().putString("appearance", it).apply()
                        appearance = it
                    },
                    haptics = haptics,
                    onHapticsChange = { haptics = it; preferences.edit().putBoolean("haptics", it).apply() },
                    reduceMotion = reduceMotion,
                    onReduceMotionChange = { reduceMotion = it; preferences.edit().putBoolean("reduceMotion", it).apply() },
                )
            }
        }
    }
}

private enum class Page {
    Tab, Settings, Backup, EditTransaction, AccountDetails, EditAccount, AddCard, Search, Receipt, Categories, Ledgers,
    Planning, Attachments, AttachmentCompression,
}

@Composable
private fun NativeRoot(
    repository: FinanceRepository, appearance: String, onAppearanceChange: (String) -> Unit,
    haptics: Boolean, onHapticsChange: (Boolean) -> Unit,
    reduceMotion: Boolean, onReduceMotionChange: (Boolean) -> Unit,
) {
    var snapshot by remember { mutableStateOf<JSONObject?>(null) }
    var loadError by remember { mutableStateOf(false) }
    var loadAttempt by remember { mutableIntStateOf(0) }
    var page by rememberSaveable { mutableStateOf(Page.Tab) }
    var tab by rememberSaveable { mutableStateOf(MainTab.Home) }
    var tabHistory by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var monthKey by rememberSaveable { mutableStateOf(YearMonth.now().toString()) }
    var activeId by rememberSaveable { mutableStateOf<String?>(null) }
    var pageHistory by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var idHistory by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var analyticsLedger by rememberSaveable { mutableStateOf<String?>(null) }
    val tabStates = rememberSaveableStateHolder()
    val month = YearMonth.parse(monthKey)
    fun updateMonth(selected: YearMonth) { monthKey = selected.toString() }
    fun update(next: JSONObject) { snapshot = next; loadError = false }
    fun navigate(next: Page, id: String? = null) {
        if (page == next && activeId == id) return
        pageHistory = ArrayList(pageHistory + page.name)
        idHistory = ArrayList(idHistory + activeId.orEmpty())
        activeId = id
        page = next
    }
    fun tabSelected(next: MainTab) {
        if (next == tab) return
        tabStates.removeState(next.name)
        tabHistory = ArrayList(tabHistory.filterNot { it == next.name } + tab.name)
        tab = next
        updateMonth(YearMonth.now())
    }
    fun back() {
        if (pageHistory.isNotEmpty()) {
            page = Page.valueOf(pageHistory.last())
            activeId = idHistory.last().ifEmpty { null }
            pageHistory = ArrayList(pageHistory.dropLast(1))
            idHistory = ArrayList(idHistory.dropLast(1))
        } else if (tabHistory.isNotEmpty()) {
            tab = MainTab.valueOf(tabHistory.last())
            tabHistory = ArrayList(tabHistory.dropLast(1))
            updateMonth(YearMonth.now())
        }
    }
    BackHandler(page != Page.Tab || tabHistory.isNotEmpty()) { back() }

    LaunchedEffect(loadAttempt) {
        loadError = false
        val result = withContext(Dispatchers.IO) { runCatching { repository.load() } }
        result.onSuccess(::update).onFailure { loadError = true }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        val state = snapshot
        Column(Modifier.fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
            Box(
                Modifier.fillMaxWidth().weight(1f).then(
                    if (page != Page.Tab || state == null) Modifier.navigationBarsPadding().imePadding() else Modifier,
                ),
            ) {
                when {
                    page == Page.Backup -> BackupScreen(repository, state != null, ::update, ::back)
                    state == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (!loadError) CircularProgressIndicator()
                        else Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("保存されている家計データを読み取れません。")
                            Button(onClick = { loadAttempt++ }) { Text("もう一度読み込む") }
                            OutlinedButton(onClick = { navigate(Page.Backup) }) { Text("バックアップから復元") }
                        }
                    }
                    page == Page.Tab -> tabStates.SaveableStateProvider(tab.name) {
                        when (tab) {
                            MainTab.Home -> HomeScreen(state, month, ::updateMonth,
                                { tabSelected(MainTab.Transactions) }, { tabSelected(MainTab.Accounts) },
                                { navigate(Page.EditTransaction, it) }, { navigate(Page.Settings) },
                                onOpenAccount = { navigate(Page.AccountDetails, it) }, onPlanning = { navigate(Page.Planning) })
                            MainTab.Transactions -> TransactionsScreen(state, month, ::updateMonth,
                                { navigate(Page.EditTransaction, it) }, { navigate(Page.Receipt) }, { navigate(Page.Search) })
                            MainTab.Analytics -> AnalyticsScreen(state, monthKey, { monthKey = it }, analyticsLedger,
                                { analyticsLedger = it }, { navigate(Page.EditTransaction, it) }, onPlanning = { navigate(Page.Planning) })
                            MainTab.Accounts -> AccountsScreen(state, month,
                                { navigate(if (it == null) Page.EditAccount else Page.AccountDetails, it) },
                                { navigate(Page.Settings) }, onAddCard = { navigate(Page.AddCard) })
                        }
                    }
                    page == Page.EditTransaction -> TransactionEditorScreen(state, repository, activeId, ::update, ::back,
                        onAttachments = { navigate(Page.Attachments, it) })
                    page == Page.AccountDetails -> AccountDetailScreen(state, requireNotNull(activeId), month,
                        { navigate(Page.EditAccount, it) }, { navigate(Page.EditTransaction, it) }, ::back)
                    page == Page.EditAccount -> AccountEditorScreen(state, repository, activeId, ::update, ::back)
                    page == Page.AddCard -> AccountEditorScreen(state, repository, null, ::update, ::back, createCard = true)
                    page == Page.Settings -> SettingsScreen(onBack = ::back, appearance = appearance,
                        onAppearanceChange = onAppearanceChange, onDataManagement = { navigate(Page.Backup) },
                        onCategories = { navigate(Page.Categories) }, onLedgers = { navigate(Page.Ledgers) },
                        onRecord = { navigate(Page.EditTransaction) }, onReceipt = { navigate(Page.Receipt) },
                        onPlanning = { navigate(Page.Planning) },
                        onAttachmentCompression = { navigate(Page.AttachmentCompression) },
                        haptics = haptics, onHapticsChange = onHapticsChange,
                        reduceMotion = reduceMotion, onReduceMotionChange = onReduceMotionChange)
                    page == Page.Categories -> CategorySettingsScreen(state, repository, ::update, ::back)
                    page == Page.Ledgers -> LedgerSettingsScreen(state, repository, ::update, ::back)
                    page == Page.Planning -> PlanningScreen(state, repository, monthKey, { monthKey = it },
                        analyticsLedger, { analyticsLedger = it }, ::update, ::back)
                    page == Page.Attachments -> {
                        val transaction = remember(state, activeId) { FinanceDomain.rows(state, "transactions").find { it.optString("id") == activeId } }
                        if (transaction != null) {
                            TransactionAttachmentsScreen(transaction.getString("id"), transaction.optString("title"), ::back)
                        } else {
                            Text("取引が見つかりません。", Modifier.padding(16.dp))
                        }
                    }
                    page == Page.AttachmentCompression -> AttachmentCompressionSettingsScreen(::back)
                    page == Page.Search -> TransactionSearchScreen(state, { navigate(Page.EditTransaction, it) }, ::back)
                    page == Page.Receipt -> ReceiptScreen(client = null, onBack = ::back)
                }
            }
            if (state != null && page == Page.Tab) {
                BottomTabs(tab, reduceMotion, haptics, ::tabSelected, { navigate(Page.EditTransaction) })
            }
        }
    }
}
