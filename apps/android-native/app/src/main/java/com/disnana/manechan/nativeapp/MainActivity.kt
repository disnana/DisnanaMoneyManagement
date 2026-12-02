package com.disnana.manechan.nativeapp

import android.content.SharedPreferences
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.fragment.app.FragmentActivity
import com.disnana.manechan.nativeapp.attachments.AttachmentCompressionSettingsScreen
import com.disnana.manechan.nativeapp.attachments.AttachmentRetirement
import com.disnana.manechan.nativeapp.attachments.TransactionAttachmentsScreen
import com.disnana.manechan.nativeapp.data.FinanceDomain
import com.disnana.manechan.nativeapp.data.FinanceRepository
import com.disnana.manechan.nativeapp.credits.CreditWalletOwner
import com.disnana.manechan.nativeapp.credits.CreditWalletRoute
import com.disnana.manechan.nativeapp.flows.AccountEditorScreen
import com.disnana.manechan.nativeapp.flows.AccountSettingsScreen
import com.disnana.manechan.nativeapp.flows.AccountDetailScreen
import com.disnana.manechan.nativeapp.flows.AccountsScreen
import com.disnana.manechan.nativeapp.flows.AdvancesSettingsScreen
import com.disnana.manechan.nativeapp.flows.AnalyticsScreen
import com.disnana.manechan.nativeapp.flows.CardPaymentDraft
import com.disnana.manechan.nativeapp.flows.CardStatementEditorScreen
import com.disnana.manechan.nativeapp.flows.CategorySettingsScreen
import com.disnana.manechan.nativeapp.flows.FinanceTabCache
import com.disnana.manechan.nativeapp.flows.HomeScreen
import com.disnana.manechan.nativeapp.flows.LedgerSettingsScreen
import com.disnana.manechan.nativeapp.flows.LocalBackButtonHaptics
import com.disnana.manechan.nativeapp.flows.LedgerOrderSurface
import com.disnana.manechan.nativeapp.flows.NativeGuide
import com.disnana.manechan.nativeapp.flows.PlanningScreen
import com.disnana.manechan.nativeapp.flows.SettingsScreen
import com.disnana.manechan.nativeapp.flows.TaxSettingsScreen
import com.disnana.manechan.nativeapp.flows.TransactionEditorScreen
import com.disnana.manechan.nativeapp.flows.TransactionRowActions
import com.disnana.manechan.nativeapp.flows.TransactionsScreen
import com.disnana.manechan.nativeapp.flows.finishNativeGuide
import com.disnana.manechan.nativeapp.flows.shouldShowNativeGuide
import com.disnana.manechan.nativeapp.receipt.ReceiptFinanceTarget
import com.disnana.manechan.nativeapp.lock.AndroidAppLock
import com.disnana.manechan.nativeapp.lock.AndroidDocumentResults
import com.disnana.manechan.nativeapp.lock.AppLockGate
import com.disnana.manechan.nativeapp.lock.DocumentPurpose
import com.disnana.manechan.nativeapp.lock.DocumentScope
import com.disnana.manechan.nativeapp.lock.LocalDocumentResults
import com.disnana.manechan.nativeapp.lock.LockSession
import com.disnana.manechan.nativeapp.lock.LockVisibility
import com.disnana.manechan.nativeapp.receipt.ReceiptScreen
import com.disnana.manechan.nativeapp.receipt.ReceiptConnectionOwner
import com.disnana.manechan.nativeapp.receipt.rememberForegroundReceiptReceiver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

class ManeContentActivity : FragmentActivity() {
    private val repository by lazy { FinanceRepository(applicationContext) }
    private val lockSession: LockSession by viewModels()
    private lateinit var appLock: AndroidAppLock
    private lateinit var documentResults: AndroidDocumentResults

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appLock = AndroidAppLock(this, lockSession)
        documentResults = AndroidDocumentResults(this, lockSession)
        enableEdgeToEdge()
        val preferences = getSharedPreferences("mane-native-preferences", MODE_PRIVATE)
        val storedAppearance = preferences.getString("appearance", "system") ?: "system"
        setContent {
            LaunchedEffect(Unit) {
                withContext(Dispatchers.IO) { runCatching { NativeLauncherIcons(applicationContext).recover() } }
            }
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
                CompositionLocalProvider(
                    LocalDocumentResults provides documentResults,
                    LocalBackButtonHaptics provides haptics,
                ) {
                    AppLockGate(lockSession, appLock::unlock, ::synchronizeLock) {
                        NativeRoot(
                            repository = repository,
                            preferences = preferences,
                            lockEnabled = lockSession.state.enabled,
                            lockBusy = lockSession.state.busy,
                            onLockChange = appLock::setEnabled,
                            receiptGateOpen = {
                                val state = lockSession.state
                                state.visibility == LockVisibility.FOREGROUND && !state.showCover
                            },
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
    }

    override fun onPostResume() {
        super.onPostResume()
        val lockedAtResume = appLock.resumed()
        documentResults.resumed(lockedAtResume)
    }

    override fun onPause() {
        documentResults.paused()
        appLock.paused()
        super.onPause()
    }

    override fun onStop() {
        appLock.backgrounded()
        super.onStop()
    }

    private fun synchronizeLock() {
        appLock.protectWindow()
        documentResults.synchronizeAuthorization()
    }
}

private enum class Page {
    Tab, Settings, AccountSettings, Backup, EditTransaction, AccountDetails, EditAccount, AddCard, Search, Receipt, Categories, Ledgers,
    Planning, Attachments, AttachmentCompression, AppIcon, CardStatement, CardPayment, AccountExpense, Tax, Advances,
}

private data class AttachmentOwner(val state: JSONObject, val generation: String?)

@Composable
private fun NativeRoot(
    repository: FinanceRepository, preferences: SharedPreferences,
    lockEnabled: Boolean, lockBusy: Boolean, onLockChange: (Boolean) -> Unit,
    receiptGateOpen: () -> Boolean,
    appearance: String, onAppearanceChange: (String) -> Unit,
    haptics: Boolean, onHapticsChange: (Boolean) -> Unit,
    reduceMotion: Boolean, onReduceMotionChange: (Boolean) -> Unit,
) {
    val application = LocalContext.current.applicationContext
    val creditSource = (application as? CreditWalletOwner)?.creditWalletSource
    val receiptOwner = application as? ReceiptConnectionOwner
    val receiptConnection = receiptOwner?.receiptConnection
    var snapshot by remember { mutableStateOf<JSONObject?>(null) }
    var attachmentOwner by remember { mutableStateOf<AttachmentOwner?>(null) }
    var attachmentOwnerError by remember { mutableStateOf<JSONObject?>(null) }
    val documentResults = LocalDocumentResults.current
    var documentVisit by rememberSaveable { mutableStateOf(UUID.randomUUID().toString()) }
    var loadError by remember { mutableStateOf(false) }
    var loadAttempt by remember { mutableIntStateOf(0) }
    var guideClosed by rememberSaveable { mutableStateOf(false) }
    var page by rememberSaveable { mutableStateOf(Page.Tab) }
    val receiptReceiver = rememberForegroundReceiptReceiver(
        receiptConnection?.client, receiptConnection?.accountId, reviewing = page == Page.Receipt,
    ) {
        receiptGateOpen() && receiptOwner?.receiptConnection?.let { current ->
            current.client === receiptConnection?.client && current.accountId == receiptConnection?.accountId
        } == true
    }
    var tab by rememberSaveable { mutableStateOf(MainTab.Home) }
    var tabHistory by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var monthKey by rememberSaveable { mutableStateOf(YearMonth.now().toString()) }
    var transactionFilter by rememberSaveable { mutableStateOf("all") }
    var activeId by rememberSaveable { mutableStateOf<String?>(null) }
    var transactionAction by remember { mutableStateOf<JSONObject?>(null) }
    var pageHistory by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var idHistory by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var activeLedgerId by rememberSaveable { mutableStateOf<String?>(null) }
    var statementKey by rememberSaveable { mutableStateOf<String?>(null) }
    var statementHistory by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val tabStates = rememberSaveableStateHolder()
    val pageStates = rememberSaveableStateHolder()
    val month = YearMonth.parse(monthKey)
    val today = LocalDate.now()
    val tabCache = remember(snapshot, today) { snapshot?.let { FinanceTabCache(it, today) } }
    var preparedTab by remember(tabCache, month, activeLedgerId) {
        mutableStateOf(tabCache?.cached(month, activeLedgerId))
    }
    LaunchedEffect(tabCache, month, activeLedgerId) {
        val cache = tabCache ?: return@LaunchedEffect
        val ledger = activeLedgerId
        if (preparedTab == null) {
            preparedTab = withContext(Dispatchers.Default) { cache.prepare(month, ledger) }
        }
    }
    fun updateMonth(selected: YearMonth) { monthKey = selected.toString() }
    fun update(next: JSONObject) {
        if (activeLedgerId != null && FinanceDomain.ledgers(next).none { it.optString("id") == activeLedgerId }) {
            activeLedgerId = null
        }
        snapshot = next
        loadError = false
    }
    fun selectLedger(id: String?) { activeLedgerId = id }
    fun showSavedTransaction(date: LocalDate, type: String, ledgerId: String) {
        updateMonth(YearMonth.from(date))
        if (transactionFilter != type) transactionFilter = "all"
        if (activeLedgerId != null) selectLedger(ledgerId)
    }
    fun navigate(next: Page, id: String? = null, statementMonth: YearMonth? = null) {
        if (page == next && activeId == id && statementKey == statementMonth?.toString()) return
        if (next == Page.Search) pageStates.removeState(Page.Search.name)
        pageHistory = ArrayList(pageHistory + page.name)
        idHistory = ArrayList(idHistory + activeId.orEmpty())
        statementHistory = ArrayList(statementHistory + statementKey.orEmpty())
        activeId = id
        statementKey = statementMonth?.toString()
        page = next
        documentVisit = UUID.randomUUID().toString()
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
            documentVisit = UUID.randomUUID().toString()
            page = Page.valueOf(pageHistory.last())
            activeId = idHistory.last().ifEmpty { null }
            statementKey = statementHistory.lastOrNull()?.ifEmpty { null }
            pageHistory = ArrayList(pageHistory.dropLast(1))
            idHistory = ArrayList(idHistory.dropLast(1))
            statementHistory = ArrayList(statementHistory.dropLast(1))
        } else if (tabHistory.isNotEmpty()) {
            tab = MainTab.valueOf(tabHistory.last())
            tabHistory = ArrayList(tabHistory.dropLast(1))
        }
    }
    BackHandler(page != Page.Tab || tabHistory.isNotEmpty()) { back() }

    LaunchedEffect(loadAttempt) {
        loadError = false
        val result = withContext(Dispatchers.IO) {
            runCatching { repository.load() }.also { AttachmentRetirement.start(application, repository, it.isSuccess) }
        }
        result.onSuccess(::update).onFailure { loadError = true }
    }
    LaunchedEffect(snapshot) {
        val loaded = snapshot ?: return@LaunchedEffect
        if ((loaded.optJSONArray("transactions")?.length() ?: 0) > 0) finishNativeGuide(preferences)
        withContext(Dispatchers.IO) { runCatching { repository.attachmentGeneration() } }
            .onSuccess { attachmentOwner = AttachmentOwner(loaded, it) }
            .onFailure { attachmentOwnerError = loaded }
    }

    LedgerOrderSurface(repository, ::update) {
        val state = snapshot
        val owner = attachmentOwner?.takeIf { it.state === state }
        val ownerUnavailable = (state != null && attachmentOwnerError === state) || loadError
        val visit = documentVisit
        val transaction = remember(page, state, activeId) {
            if (page == Page.Attachments && state != null) {
                FinanceDomain.rows(state, "transactions").find { it.optString("id") == activeId }
            } else null
        }
        val unavailablePurpose = when {
            page == Page.Attachments && (ownerUnavailable || (state != null && transaction == null)) ->
                DocumentPurpose.ADD_IMAGE
            page == Page.Backup && state == null && loadError -> DocumentPurpose.MONEMY_READ
            else -> null
        }
        SideEffect { documentResults.currentVisit(visit, unavailablePurpose) }
        val showGuide = page == Page.Tab && tab == MainTab.Home && !guideClosed &&
            shouldShowNativeGuide(preferences, state)
        Column(Modifier.fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
            Box(
                Modifier.fillMaxWidth().weight(1f).then(
                    if (page != Page.Tab || state == null || showGuide) Modifier.navigationBarsPadding().imePadding()
                    else Modifier,
                ),
            ) {
                when {
                    page == Page.Backup -> BackupScreen(
                        repository, state,
                        onReplaced = { next, resetMonth ->
                            activeLedgerId = null
                            transactionFilter = "all"
                            tabStates.removeState(MainTab.Transactions.name)
                            if (resetMonth) updateMonth(YearMonth.now())
                            update(next)
                        },
                        onImported = ::update, onBack = ::back,
                        archiveAvailable = owner != null, attachmentGeneration = owner?.generation,
                        documentVisit = visit,
                        documentScope = when {
                            owner != null -> DocumentScope.Ledger(owner.generation)
                            state == null && loadError -> DocumentScope.Recovery
                            ownerUnavailable -> DocumentScope.Unavailable
                            else -> DocumentScope.Loading
                        },
                    )
                    state == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (!loadError) CircularProgressIndicator()
                        else Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("保存されている家計データを読み取れません。")
                            Button(onClick = { loadAttempt++ }) { Text("もう一度読み込む") }
                            OutlinedButton(onClick = { navigate(Page.Backup) }) { Text("バックアップから復元") }
                        }
                    }
                    showGuide -> NativeGuide(review = false, onClose = {
                        finishNativeGuide(preferences)
                        guideClosed = true
                    })
                    page == Page.Tab && preparedTab == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                    page == Page.Tab -> tabStates.SaveableStateProvider(tab.name) {
                        val tabData = requireNotNull(preparedTab)
                        when (tab) {
                            MainTab.Home -> HomeScreen(state, tabData, month, ::updateMonth,
                                { tabSelected(MainTab.Transactions) }, { tabSelected(MainTab.Accounts) },
                                { navigate(Page.EditTransaction, it) }, { navigate(Page.Settings) },
                                onOpenAccount = { navigate(Page.AccountDetails, it) }, onPlanning = { navigate(Page.Planning) },
                                activeLedgerId = activeLedgerId, onActiveLedgerChange = ::selectLedger, haptics = haptics,
                                onRowActions = { transactionAction = it })
                            MainTab.Transactions -> TransactionsScreen(state, tabData, month, ::updateMonth,
                                { navigate(Page.EditTransaction, it) }, { navigate(Page.Receipt) }, { navigate(Page.Search) },
                                filter = transactionFilter, onFilterChange = { transactionFilter = it },
                                activeLedgerId = activeLedgerId, onActiveLedgerChange = ::selectLedger, haptics = haptics,
                                onRowActions = { transactionAction = it })
                            MainTab.Analytics -> AnalyticsScreen(state, tabData, monthKey, { monthKey = it }, activeLedgerId,
                                ::selectLedger, { navigate(Page.EditTransaction, it) }, onPlanning = { navigate(Page.Planning) },
                                haptics = haptics, preferences = preferences,
                                onCategoryOrderChange = { kind, ids, expected ->
                                    withContext(NonCancellable) {
                                        update(withContext(Dispatchers.IO) { repository.setCategoryOrder(kind, ids, expected) })
                                    }
                                })
                            MainTab.Accounts -> AccountsScreen(state, tabData, month,
                                { navigate(if (it == null) Page.EditAccount else Page.AccountDetails, it) },
                                { navigate(Page.Settings) },
                                onReorder = { ids, expected ->
                                    withContext(NonCancellable) {
                                        update(withContext(Dispatchers.IO) { repository.reorderAccounts(ids, expected) })
                                    }
                                }, onAddCard = { navigate(Page.AddCard) },
                                activeLedgerId = activeLedgerId, onActiveLedgerChange = ::selectLedger)
                        }
                    }
                    page == Page.EditTransaction -> TransactionEditorScreen(state, repository, activeId, ::update, ::back,
                        onAttachments = { navigate(Page.Attachments, it) }, activeLedgerId = activeLedgerId,
                        onSaved = ::showSavedTransaction)
                    page == Page.AccountDetails -> AccountDetailScreen(state, requireNotNull(activeId), month,
                        { navigate(Page.EditAccount, it) }, { navigate(Page.EditTransaction, it) }, ::back,
                        onMoveLedger = { account, ledgerId ->
                            val patch = JSONObject().put("id", account.getString("id")).put("ledgerId", ledgerId)
                            val updated = withContext(Dispatchers.IO) { repository.upsertAccount(patch, expected = account) }
                            update(updated)
                        },
                        onMonthChange = ::updateMonth, onEditBilling = { id, date -> navigate(Page.CardStatement, id, date) },
                        onRecordPayment = { id, date -> navigate(Page.CardPayment, id, date) },
                        onRecordExpense = { navigate(Page.AccountExpense, it) }, haptics = haptics,
                        onRowActions = { transactionAction = it })
                    page == Page.EditAccount -> AccountEditorScreen(state, repository, activeId, ::update, ::back,
                        activeLedgerId = activeLedgerId)
                    page == Page.AddCard -> AccountEditorScreen(state, repository, null, ::update, ::back,
                        createCard = true, activeLedgerId = activeLedgerId)
                    page == Page.CardStatement -> CardStatementEditorScreen(state, repository, requireNotNull(activeId),
                        statementKey?.let(YearMonth::parse) ?: month, ::update, ::back)
                    page == Page.CardPayment -> TransactionEditorScreen(state, repository, null, ::update, ::back,
                        cardPayment = CardPaymentDraft(requireNotNull(activeId), statementKey?.let(YearMonth::parse) ?: month),
                        activeLedgerId = activeLedgerId, onSaved = ::showSavedTransaction)
                    page == Page.AccountExpense -> TransactionEditorScreen(state, repository, null, ::update, ::back,
                        presetAccountId = requireNotNull(activeId), activeLedgerId = activeLedgerId,
                        onSaved = ::showSavedTransaction)
                    page == Page.Settings -> SettingsScreen(state = state, onBack = ::back, appearance = appearance,
                        onAppearanceChange = onAppearanceChange, onDataManagement = { navigate(Page.Backup) },
                        onCategories = { navigate(Page.Categories) }, onLedgers = { navigate(Page.Ledgers) },
                        onTax = { navigate(Page.Tax) }, onAdvances = { navigate(Page.Advances) },
                        onAccountSettings = { navigate(Page.AccountSettings) }, accountStatus = creditSource?.accountLabel ?: "未ログイン",
                        onAttachmentCompression = { navigate(Page.AttachmentCompression) },
                        onAppIcon = { navigate(Page.AppIcon) },
                        haptics = haptics, onHapticsChange = onHapticsChange,
                        reduceMotion = reduceMotion, onReduceMotionChange = onReduceMotionChange,
                        lockEnabled = lockEnabled, lockBusy = lockBusy, onLockChange = onLockChange)
                    page == Page.AccountSettings -> {
                        if (creditSource == null) AccountSettingsScreen(::back)
                        else key(creditSource) {
                            val diagnostics = receiptConnection?.diagnostics
                            CreditWalletRoute(creditSource, ::back, diagnostics)
                        }
                    }
                    page == Page.Categories -> CategorySettingsScreen(state, repository, ::update, ::back)
                    page == Page.Ledgers -> LedgerSettingsScreen(state, repository, ::update, ::back,
                        reduceMotion = reduceMotion,
                        onDeleted = { id, destination, next ->
                            if (activeLedgerId == id) activeLedgerId = destination
                            update(next)
                        })
                    page == Page.Tax -> TaxSettingsScreen(state, repository, activeLedgerId, ::selectLedger, ::update, ::back)
                    page == Page.Advances -> AdvancesSettingsScreen(state, repository, ::update, ::back)
                    page == Page.Planning -> PlanningScreen(state, repository, monthKey, { monthKey = it },
                        activeLedgerId, ::selectLedger, ::update, ::back)
                    page == Page.Attachments -> {
                        if (transaction == null) {
                            Text("取引が見つかりません。", Modifier.padding(16.dp))
                        } else if (owner == null) {
                            Text("添付画像の保存先を確認できません。", Modifier.padding(16.dp))
                        } else {
                            val transactionId = transaction.getString("id")
                            TransactionAttachmentsScreen(transactionId, transaction.optString("title"), ::back,
                                generation = owner.generation, documentVisit = visit,
                                withOwner = { operation ->
                                    repository.withAttachmentOwner(owner.generation, transactionId, operation)
                                })
                        }
                    }
                    page == Page.AttachmentCompression -> AttachmentCompressionSettingsScreen(::back)
                    page == Page.AppIcon -> LauncherIconSettings(::back)
                    page == Page.Search -> pageStates.SaveableStateProvider(Page.Search.name) {
                        TransactionSearchScreen(state, activeLedgerId, ::selectLedger, { navigate(Page.EditTransaction, it) }, ::back)
                    }
                    page == Page.Receipt -> {
                        ReceiptScreen(
                            client = receiptConnection?.client, accountId = receiptConnection?.accountId,
                            finance = ReceiptFinanceTarget(state, repository, activeLedgerId, ::update), onBack = ::back,
                            diagnostics = receiptConnection?.diagnostics, receiver = receiptReceiver,
                        )
                    }
                }
            }
            if (state != null && page == Page.Tab && !showGuide) {
                BottomTabs(tab, reduceMotion, haptics, ::tabSelected, { navigate(Page.EditTransaction) })
            }
        }
        transactionAction?.let { target ->
            TransactionRowActions(target, repository, ::update,
                onEdit = { navigate(Page.EditTransaction, it) },
                onDismiss = { transactionAction = null })
        }
    }
}
