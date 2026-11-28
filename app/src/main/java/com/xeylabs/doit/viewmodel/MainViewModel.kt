package com.xeylabs.doit.viewmodel

import android.app.Application
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import com.xeylabs.doit.data.AppDatabase
import com.xeylabs.doit.data.BackupCodec
import com.xeylabs.doit.data.BackupData
import com.xeylabs.doit.data.Bill
import com.xeylabs.doit.data.BudgetAllocation
import com.xeylabs.doit.data.BudgetPosition
import com.xeylabs.doit.data.Category
import com.xeylabs.doit.data.CategoryRef
import com.xeylabs.doit.data.Currency
import com.xeylabs.doit.data.CustomCategory
import com.xeylabs.doit.data.Debt
import com.xeylabs.doit.data.DebtDirection
import com.xeylabs.doit.data.DebtKind
import com.xeylabs.doit.data.effectiveKind
import com.xeylabs.doit.data.POT_BELANJA
import com.xeylabs.doit.data.POT_DARURAT
import com.xeylabs.doit.data.POT_TABUNGAN
import com.xeylabs.doit.data.PendingRestore
import com.xeylabs.doit.data.Receipts
import com.xeylabs.doit.data.RecurringFrequency
import com.xeylabs.doit.data.RecurringTransaction
import com.xeylabs.doit.data.SavingsGoal
import com.xeylabs.doit.data.SettingsStore
import com.xeylabs.doit.data.Transaction
import com.xeylabs.doit.data.TxnType
import com.xeylabs.doit.data.Wallet
import com.xeylabs.doit.data.WalletType
import com.xeylabs.doit.data.customCategoryKey
import com.xeylabs.doit.data.customPotKey
import com.xeylabs.doit.data.fallbackCategoryKey
import com.xeylabs.doit.data.resolveCategoryRef
import com.xeylabs.doit.data.walletCurrency
import com.xeylabs.doit.widget.DoitWidgetProvider
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.ceil

data class DaySpend(val label: String, val amount: Long)
data class MonthSpend(val label: String, val amount: Long)
data class CategorySpend(val category: CategoryRef, val amount: Long, val count: Int = 0)
data class WalletBalance(val wallet: Wallet, val balance: Long)
data class IncomeSourceSpend(val category: CategoryRef, val amount: Long)
data class WalletMonthSpend(val wallet: Wallet, val income: Long, val expense: Long)
data class BillDue(val bill: Bill, val dueDate: LocalDate, val overdue: Boolean)

enum class InsightKind { GOOD, WARN, INFO }
data class Insight(val text: String, val kind: InsightKind)

data class HomeUiState(
    val monthIncome: Long = 0,
    val monthExpense: Long = 0,
    val defaultCurrency: String = "IDR",
    val monthIncomeByCurrency: Map<String, Long> = emptyMap(),
    val monthExpenseByCurrency: Map<String, Long> = emptyMap(),
    val totalBalanceByCurrency: Map<String, Long> = emptyMap(),
    val cashByCurrency: Map<String, Long> = emptyMap(),
    val emoneyByCurrency: Map<String, Long> = emptyMap(),
    val bankByCurrency: Map<String, Long> = emptyMap(),
    val belanjaSpent: Long = 0,
    val daruratSpent: Long = 0,
    val makanSpent: Long = 0,
    val transportSpent: Long = 0,
    val lainSpent: Long = 0,
    val budgetBelanja: Long = 200_000L,
    val budgetDarurat: Long = 100_000L,
    val budgetTabungan: Long = 700_000L,
    val monthlyIncome: Long = 1_000_000L,
    val paydayDay: Int = 0,
    val goals: List<SavingsGoal> = emptyList(),
    val avgMonthlyNet: Long = 0,
    val monthsToTarget: Long? = null,
    val projectedDate: LocalDate? = null,
    val last7Days: List<DaySpend> = emptyList(),
    val last7DaysNet: List<DaySpend> = emptyList(),
    val monthlyBars: List<MonthSpend> = emptyList(),
    val categoryBreakdown: List<CategorySpend> = emptyList(),
    val prevMonthExpense: Long = 0,
    val prevMonthIncome: Long = 0,
    val insights: List<Insight> = emptyList(),
    val recent: List<Transaction> = emptyList(),
    val wallets: List<WalletBalance> = emptyList(),
    val totalBalance: Long = 0,
    val incomeBySource: List<IncomeSourceSpend> = emptyList(),
    val dueBills: List<BillDue> = emptyList()
)

data class ReportUiState(
    val monthIncome: Long = 0,
    val monthExpense: Long = 0,
    val monthNet: Long = 0,
    val defaultCurrency: String = "IDR",
    val monthIncomeByCurrency: Map<String, Long> = emptyMap(),
    val monthExpenseByCurrency: Map<String, Long> = emptyMap(),
    val perCategory: List<CategorySpend> = emptyList(),
    val perWallet: List<WalletMonthSpend> = emptyList(),
    val perSource: List<IncomeSourceSpend> = emptyList(),
    val insightExpenseChangePct: Int? = null,
    val insightSavingsRatePct: Int? = null
)

private val indonesia = Locale("in", "ID")
private val dayAbbrev = DateTimeFormatter.ofPattern("EEE", indonesia)
private val monthAbbrev = DateTimeFormatter.ofPattern("MMM", indonesia)
private val monthYear = DateTimeFormatter.ofPattern("MMM yyyy", indonesia)

enum class ReportRange(val label: String) {
    WEEK("Minggu Ini"),
    MONTH("Bulan Ini"),
    QUARTER("3 Bulan"),
    YEAR("Tahun Ini"),
    CUSTOM("Kustom")
}

private fun millisToLocalDate(millis: Long): LocalDate =
    Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDate()

private fun reportRangeBounds(
    range: ReportRange,
    month: YearMonth,
    customRange: Pair<Long, Long>?
): Pair<LocalDate, LocalDate> {
    val today = LocalDate.now()
    return when (range) {
        ReportRange.WEEK -> today.minusDays(6) to today
        ReportRange.MONTH -> month.atDay(1) to month.atEndOfMonth()
        ReportRange.QUARTER -> {
            val nowYm = YearMonth.now()
            nowYm.minusMonths(2).atDay(1) to nowYm.atEndOfMonth()
        }
        ReportRange.YEAR -> LocalDate.of(today.year, 1, 1) to LocalDate.of(today.year, 12, 31)
        ReportRange.CUSTOM -> {
            val custom = customRange
            if (custom == null) today to today
            else millisToLocalDate(custom.first) to millisToLocalDate(custom.second)
        }
    }
}

private fun inReportRange(
    date: LocalDate,
    range: ReportRange,
    month: YearMonth,
    customRange: Pair<Long, Long>? = null
): Boolean {
    val (start, end) = reportRangeBounds(range, month, customRange)
    return !date.isBefore(start) && !date.isAfter(end)
}

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val db = AppDatabase.get(app)
    private val dao = db.transactionDao()
    private val goalDao = db.savingsGoalDao()
    private val walletDao = db.walletDao()
    private val recurringDao = db.recurringDao()
    private val debtDao = db.debtDao()
    private val billDao = db.billDao()
    private val budgetPositionDao = db.budgetPositionDao()
    private val customCategoryDao = db.customCategoryDao()
    private val allocationDao = db.budgetAllocationDao()
    private val settings = SettingsStore(app)

    val selectedMonth = MutableStateFlow(YearMonth.now())
    val reportRange = MutableStateFlow(ReportRange.MONTH)
    val customRange = MutableStateFlow<Pair<Long, Long>?>(null)
    val reportRangeSelection: StateFlow<Pair<ReportRange, Pair<Long, Long>?>> =
        combine(reportRange, customRange) { range, custom -> range to custom }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ReportRange.MONTH to null)
    val historyCategory = MutableStateFlow<String?>(null)
    val historyWalletId = MutableStateFlow<Long?>(null)
    val searchQuery = MutableStateFlow("")

    val onboardingDone: StateFlow<Boolean> = settings.onboardingDone
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val lastCategory: StateFlow<String?> = settings.lastCategory
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val lastWalletId: StateFlow<Long> = settings.lastWalletId
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0L)

    val displayName: StateFlow<String> = settings.displayName
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "Adrien")

    val defaultCurrency: StateFlow<String> = settings.defaultCurrency
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "IDR")

    private val allTransactions: StateFlow<List<Transaction>> = dao.getAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val goals: StateFlow<List<SavingsGoal>> = goalDao.getAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val wallets: StateFlow<List<Wallet>> = walletDao.getAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recurrings: StateFlow<List<RecurringTransaction>> = recurringDao.getAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val debts: StateFlow<List<Debt>> = debtDao.getAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val bills: StateFlow<List<Bill>> = billDao.getAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val budgetPositions: StateFlow<List<BudgetPosition>> = budgetPositionDao.getAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val allocations: StateFlow<List<BudgetAllocation>> = allocationDao.getAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val monthAllocations: StateFlow<Map<String, Long>> = combine(
        allocations, selectedMonth
    ) { allocationList, month ->
        allocationList.filter { it.monthKey == month.toString() }
            .groupBy { it.potKey }
            .mapValues { (_, list) -> list.sumOf { it.amount } }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val autoAllocate: StateFlow<Boolean> = settings.autoAllocate
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val allocationPercents: StateFlow<Triple<Int, Int, Int>> = combine(
        settings.allocPctBelanja, settings.allocPctDarurat, settings.allocPctTabungan
    ) { belanja, darurat, tabungan -> Triple(belanja, darurat, tabungan) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), Triple(20, 10, 70))

    val hiddenFixedPots: StateFlow<Set<String>> = settings.hiddenFixedPots
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    val customCategories: StateFlow<List<CustomCategory>> = customCategoryDao.getAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val transactionCount: StateFlow<Int> = allTransactions
        .map { it.size }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    private val _pendingRestore = MutableStateFlow<PendingRestore?>(null)
    val pendingRestore: StateFlow<PendingRestore?> = _pendingRestore

    private val _backupMessage = MutableStateFlow<String?>(null)
    val backupMessage: StateFlow<String?> = _backupMessage

    val monthCategorySpent: StateFlow<Map<String, Long>> = combine(
        allTransactions, selectedMonth, wallets
    ) { txs, month, walletList ->
        val defaultId = walletList.firstOrNull()?.id
        txs.filter {
            it.type == TxnType.EXPENSE.name &&
                YearMonth.from(LocalDate.ofEpochDay(it.dateEpochDay)) == month &&
                (walletList.firstOrNull { w -> w.id == (it.walletId ?: defaultId) }?.currency ?: "IDR") == "IDR"
        }.groupBy { it.category }
            .mapValues { (_, list) -> list.sumOf { it.amount } }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val recentCategories: StateFlow<List<CategoryRef>> = combine(
        allTransactions, customCategories
    ) { txs, customs ->
        txs.groupingBy { it.category }
            .eachCount()
            .entries.sortedByDescending { it.value }
            .map { resolveCategoryRef(it.key, customs) }
            .take(8)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Saldo tiap dompet = saldo awal + pemasukan − pengeluaran − transfer keluar + transfer masuk (jumlah diterima untuk beda mata uang). */
    val walletBalances: StateFlow<List<WalletBalance>> = combine(
        wallets, allTransactions
    ) { walletList, txs ->
        computeWalletBalances(walletList, txs)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Pemasukan per sumber (Gaji pokok / Lembur / Sampingan / Lain-lain) di bulan terpilih, mata uang utama saja. */
    val incomeBySource: StateFlow<List<IncomeSourceSpend>> = combine(
        allTransactions, selectedMonth, settings.defaultCurrency, wallets, customCategories
    ) { txs, month, currency, walletList, customs ->
        computeIncomeBySource(txs, month, currency, walletList, customs)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val reportState: StateFlow<ReportUiState> = combine(
        combine(allTransactions, customCategories) { txs, customs -> txs to customs },
        selectedMonth, wallets, settings.defaultCurrency, reportRangeSelection
    ) { txsAndCustoms, month, walletList, currency, rangeSelection ->
        val (txs, customs) = txsAndCustoms
        val (range, custom) = rangeSelection
        val defaultId = walletList.firstOrNull()?.id
        fun txCurrency(tx: Transaction): String =
            walletList.firstOrNull { it.id == (tx.walletId ?: defaultId) }?.currency ?: "IDR"
        val dcTxs = txs.filter { txCurrency(it) == currency }
        val inRange = dcTxs.filter { inReportRange(LocalDate.ofEpochDay(it.dateEpochDay), range, month, custom) }
        val income = inRange.filter { it.type == TxnType.INCOME.name }.sumOf { it.amount }
        val expense = inRange.filter { it.type == TxnType.EXPENSE.name }.sumOf { it.amount }
        val incomeByCurrency = txs
            .filter { it.type == TxnType.INCOME.name && inReportRange(LocalDate.ofEpochDay(it.dateEpochDay), range, month, custom) }
            .groupBy { txCurrency(it) }
            .mapValues { (_, list) -> list.sumOf { it.amount } }
        val expenseByCurrency = txs
            .filter { it.type == TxnType.EXPENSE.name && inReportRange(LocalDate.ofEpochDay(it.dateEpochDay), range, month, custom) }
            .groupBy { txCurrency(it) }
            .mapValues { (_, list) -> list.sumOf { it.amount } }
        val (rangeStart, rangeEnd) = reportRangeBounds(range, month, custom)
        val prevEnd = rangeStart.minusDays(1)
        val prevStart = prevEnd.minusDays(ChronoUnit.DAYS.between(rangeStart, rangeEnd))
        val prevExpense = dcTxs.filter {
            it.type == TxnType.EXPENSE.name &&
                !LocalDate.ofEpochDay(it.dateEpochDay).isBefore(prevStart) &&
                !LocalDate.ofEpochDay(it.dateEpochDay).isAfter(prevEnd)
        }.sumOf { it.amount }
        val expenseChangePct = if (prevExpense > 0) {
            ((expense - prevExpense) * 100 / prevExpense).toInt()
        } else {
            null
        }
        val savingsRatePct = if (income > 0) {
            ((income - expense) * 100 / income).toInt()
        } else {
            null
        }
        ReportUiState(
            monthIncome = income,
            monthExpense = expense,
            monthNet = income - expense,
            defaultCurrency = currency,
            monthIncomeByCurrency = incomeByCurrency,
            monthExpenseByCurrency = expenseByCurrency,
            perCategory = inRange
                .filter { it.type == TxnType.EXPENSE.name }
                .groupBy { it.category }
                .map { (key, catTxs) -> CategorySpend(resolveCategoryRef(key, customs), catTxs.sumOf { it.amount }, catTxs.size) }
                .sortedByDescending { it.amount },
            perWallet = walletList.map { wallet ->
                val walletTxs = txs.filter { (it.walletId ?: defaultId) == wallet.id }
                val walletInRange = walletTxs.filter { inReportRange(LocalDate.ofEpochDay(it.dateEpochDay), range, month, custom) }
                val transferIn = walletInRange
                    .filter { it.type == TxnType.TRANSFER.name && it.transferToWalletId == wallet.id }
                    .sumOf { it.transferReceivedAmount ?: it.amount }
                val transferOut = walletInRange
                    .filter { it.type == TxnType.TRANSFER.name && (it.walletId ?: defaultId) == wallet.id }
                    .sumOf { it.amount }
                WalletMonthSpend(
                    wallet = wallet,
                    income = walletInRange.filter { it.type == TxnType.INCOME.name }.sumOf { it.amount } + transferIn,
                    expense = walletInRange.filter { it.type == TxnType.EXPENSE.name }.sumOf { it.amount } + transferOut
                )
            },
            perSource = computeIncomeBySourceRange(txs, range, month, currency, walletList, custom, customs),
            insightExpenseChangePct = expenseChangePct,
            insightSavingsRatePct = savingsRatePct
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ReportUiState())

    init {
        viewModelScope.launch {
            val existingGoals = goalDao.getAllOnce()
            if (existingGoals.isEmpty()) {
                goalDao.insert(
                    SavingsGoal(
                        name = "PC Full Set",
                        target = 7_000_000L,
                        saved = 0,
                        isDefault = true
                    )
                )
            } else if (existingGoals.size == 1) {
                // Satu-satunya target adalah default bawaan lama yang belum
                // pernah diutak-atik (Laptop Rp3jt, belum ada isi) — naikkan
                // ke keputusan barunya: PC Full Set Rp7jt. Target yang sudah
                // diisi atau sudah diubah namanya/jumlahnya tidak disentuh.
                val only = existingGoals.first()
                if (only.name == "Laptop" && only.target == 3_000_000L &&
                    only.saved == 0L && only.isDefault
                ) {
                    goalDao.update(only.copy(name = "PC Full Set", target = 7_000_000L))
                }
            }
            if (walletDao.getAllOnce().isEmpty()) {
                walletDao.insert(Wallet(name = "Tunai", type = WalletType.TUNAI.name, initialBalance = 0))
                walletDao.insert(Wallet(name = "SeaBank", type = WalletType.BANK.name, initialBalance = 0))
            }
            evaluateRecurrings()
        }
    }

    private data class HomeInputs(
        val txs: List<Transaction>,
        val month: YearMonth,
        val budgetBelanja: Long,
        val budgetDarurat: Long,
        val budgetTabungan: Long
    )

    private val settingsPair: StateFlow<Triple<Long, String, Int>> = combine(
        settings.monthlyIncome, settings.defaultCurrency, settings.paydayDay
    ) { income, currency, payday -> Triple(income, currency, payday) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), Triple(1_000_000L, "IDR", 0))

    val uiState: StateFlow<HomeUiState> = combine(
        combine(
            allTransactions,
            selectedMonth,
            settings.budgetBelanja,
            settings.budgetDarurat,
            settings.budgetTabungan
        ) { txs, month, bBelanja, bDarurat, bTabungan ->
            HomeInputs(txs, month, bBelanja, bDarurat, bTabungan)
        },
        combine(goals, customCategories) { goals, customs -> goals to customs },
        settingsPair,
        wallets,
        bills
    ) { inputs, goalsAndCustoms, pair, walletList, billList ->
        val (goals, customs) = goalsAndCustoms
        buildHomeState(inputs, goals, customs, pair.first, pair.second, pair.third, walletList, billList)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), HomeUiState())

    private fun computeWalletBalances(
        walletList: List<Wallet>,
        txs: List<Transaction>
    ): List<WalletBalance> {
        val defaultId = walletList.firstOrNull()?.id
        return walletList.map { wallet ->
            var balance = wallet.initialBalance
            txs.forEach { tx ->
                val effectiveWallet = tx.walletId ?: defaultId
                when (tx.type) {
                    TxnType.INCOME.name -> if (effectiveWallet == wallet.id) balance += tx.amount
                    TxnType.EXPENSE.name -> if (effectiveWallet == wallet.id) balance -= tx.amount
                    TxnType.TRANSFER.name -> {
                        if (effectiveWallet == wallet.id) balance -= tx.amount
                        if (tx.transferToWalletId == wallet.id) {
                            balance += tx.transferReceivedAmount ?: tx.amount
                        }
                    }
                }
            }
            WalletBalance(wallet, balance)
        }
    }

    private fun computeIncomeBySource(
        txs: List<Transaction>,
        month: YearMonth,
        currency: String,
        walletList: List<Wallet>,
        customs: List<CustomCategory>
    ): List<IncomeSourceSpend> {
        val defaultId = walletList.firstOrNull()?.id
        return txs.filter {
            it.type == TxnType.INCOME.name &&
                YearMonth.from(LocalDate.ofEpochDay(it.dateEpochDay)) == month &&
                (walletList.firstOrNull { w -> w.id == (it.walletId ?: defaultId) }?.currency ?: "IDR") == currency
        }
            .groupBy { it.category }
            .map { (key, list) -> IncomeSourceSpend(resolveCategoryRef(key, customs), list.sumOf { it.amount }) }
            .sortedByDescending { it.amount }
    }

    private fun computeIncomeBySourceRange(
        txs: List<Transaction>,
        range: ReportRange,
        month: YearMonth,
        currency: String,
        walletList: List<Wallet>,
        customRange: Pair<Long, Long>? = null,
        customs: List<CustomCategory>
    ): List<IncomeSourceSpend> {
        val defaultId = walletList.firstOrNull()?.id
        return txs.filter {
            it.type == TxnType.INCOME.name &&
                inReportRange(LocalDate.ofEpochDay(it.dateEpochDay), range, month, customRange) &&
                (walletList.firstOrNull { w -> w.id == (it.walletId ?: defaultId) }?.currency ?: "IDR") == currency
        }
            .groupBy { it.category }
            .map { (key, list) -> IncomeSourceSpend(resolveCategoryRef(key, customs), list.sumOf { it.amount }) }
            .sortedByDescending { it.amount }
    }

    private fun computeDueBills(billList: List<Bill>): List<BillDue> {
        val today = LocalDate.now()
        val currentMonthKey = YearMonth.now().toString()
        val ym = YearMonth.now()
        return billList.mapNotNull { bill ->
            if (bill.paidMonth == currentMonthKey) return@mapNotNull null
            val dueDate = ym.atDay(bill.dueDayOfMonth.coerceIn(1, ym.lengthOfMonth()))
            val overdue = dueDate.isBefore(today)
            val dueSoon = !overdue && !dueDate.isAfter(today.plusDays(7))
            if (!overdue && !dueSoon) return@mapNotNull null
            BillDue(bill, dueDate, overdue)
        }.sortedBy { it.dueDate }
    }

    private fun buildHomeState(
        inputs: HomeInputs,
        goals: List<SavingsGoal>,
        customs: List<CustomCategory>,
        monthlyIncome: Long,
        defaultCurrency: String,
        paydayDay: Int,
        walletList: List<Wallet>,
        billList: List<Bill>
    ): HomeUiState {
        val txs = inputs.txs
        val month = inputs.month
        val today = LocalDate.now()
        val defaultWalletId = walletList.firstOrNull()?.id
        fun txCurrency(tx: Transaction): String =
            walletList.firstOrNull { it.id == (tx.walletId ?: defaultWalletId) }?.currency ?: "IDR"
        val dcTxs = txs.filter { txCurrency(it) == defaultCurrency }
        val inMonth = dcTxs.filter { YearMonth.from(LocalDate.ofEpochDay(it.dateEpochDay)) == month }
        val prevMonth = month.minusMonths(1)
        val inPrevMonth = dcTxs.filter { YearMonth.from(LocalDate.ofEpochDay(it.dateEpochDay)) == prevMonth }

        fun expenseOf(list: List<Transaction>) =
            list.filter { it.type == TxnType.EXPENSE.name }.sumOf { it.amount }
        fun incomeOf(list: List<Transaction>) =
            list.filter { it.type == TxnType.INCOME.name }.sumOf { it.amount }
        fun categorySpent(list: List<Transaction>, category: Category) =
            list.filter { it.category == category.name }.sumOf { it.amount }

        val monthIncome = incomeOf(inMonth)
        val monthExpense = expenseOf(inMonth)
        val prevMonthExpense = expenseOf(inPrevMonth)
        val prevMonthIncome = incomeOf(inPrevMonth)

        val monthlyNets = dcTxs.groupBy { YearMonth.from(LocalDate.ofEpochDay(it.dateEpochDay)) }
            .values.map { monthTxs -> incomeOf(monthTxs) - expenseOf(monthTxs) }
        val avgMonthlyNet = if (monthlyNets.isEmpty()) 0 else monthlyNets.sum() / monthlyNets.size

        val defaultGoal = goals.firstOrNull { it.isDefault } ?: goals.firstOrNull()
        val monthsToTarget: Long?
        val projectedDate: LocalDate?
        if (defaultGoal == null) {
            monthsToTarget = null
            projectedDate = null
        } else {
            val remaining = (defaultGoal.target - defaultGoal.saved).coerceAtLeast(0)
            monthsToTarget = when {
                remaining <= 0 -> 0L
                avgMonthlyNet > 0 -> ceil(remaining.toDouble() / avgMonthlyNet.toDouble()).toLong()
                else -> null
            }
            projectedDate = monthsToTarget?.let { today.plusMonths(it) }
        }

        val last7Days = (6 downTo 0).map { back ->
            val date = today.minusDays(back.toLong())
            val amount = dcTxs.filter {
                it.type == TxnType.EXPENSE.name && LocalDate.ofEpochDay(it.dateEpochDay) == date
            }.sumOf { it.amount }
            DaySpend(date.format(dayAbbrev), amount)
        }

        val last7DaysNet = (6 downTo 0).map { back ->
            val date = today.minusDays(back.toLong())
            val dayTxs = dcTxs.filter { LocalDate.ofEpochDay(it.dateEpochDay) == date }
            DaySpend(date.format(dayAbbrev), incomeOf(dayTxs) - expenseOf(dayTxs))
        }

        val monthlyBars = (5 downTo 0).map { back ->
            val ym = YearMonth.now().minusMonths(back.toLong())
            val amount = dcTxs.filter {
                it.type == TxnType.EXPENSE.name &&
                    YearMonth.from(LocalDate.ofEpochDay(it.dateEpochDay)) == ym
            }.sumOf { it.amount }
            MonthSpend(ym.atDay(1).format(monthAbbrev), amount)
        }

        val categoryBreakdown = inMonth
            .filter { it.type == TxnType.EXPENSE.name }
            .groupBy { it.category }
            .map { (key, list) -> CategorySpend(resolveCategoryRef(key, customs), list.sumOf { it.amount }) }
            .sortedByDescending { it.amount }

        val insights = buildInsights(
            txs = dcTxs,
            month = month,
            monthIncome = monthIncome,
            monthExpense = monthExpense,
            prevMonthExpense = prevMonthExpense,
            categoryBreakdown = categoryBreakdown,
            belanjaSpent = categorySpent(inMonth, Category.BELANJA),
            daruratSpent = categorySpent(inMonth, Category.DARURAT),
            budgetBelanja = inputs.budgetBelanja,
            budgetDarurat = inputs.budgetDarurat,
            defaultGoal = defaultGoal,
            projectedDate = projectedDate
        )

        val walletBalanceList = computeWalletBalances(walletList, txs)
        val balanceByCurrency = walletBalanceList
            .groupBy { it.wallet.currency ?: "IDR" }
            .mapValues { (_, list) -> list.sumOf { it.balance } }
        fun typeBalanceByCurrency(type: WalletType): Map<String, Long> =
            walletBalanceList
                .filter { WalletType.fromName(it.wallet.type) == type }
                .groupBy { it.wallet.currency ?: "IDR" }
                .mapValues { (_, list) -> list.sumOf { it.balance } }

        return HomeUiState(
            monthIncome = monthIncome,
            monthExpense = monthExpense,
            defaultCurrency = defaultCurrency,
            monthIncomeByCurrency = txs
                .filter { it.type == TxnType.INCOME.name && YearMonth.from(LocalDate.ofEpochDay(it.dateEpochDay)) == month }
                .groupBy { txCurrency(it) }
                .mapValues { (_, list) -> list.sumOf { it.amount } },
            monthExpenseByCurrency = txs
                .filter { it.type == TxnType.EXPENSE.name && YearMonth.from(LocalDate.ofEpochDay(it.dateEpochDay)) == month }
                .groupBy { txCurrency(it) }
                .mapValues { (_, list) -> list.sumOf { it.amount } },
            totalBalanceByCurrency = balanceByCurrency,
            cashByCurrency = typeBalanceByCurrency(WalletType.TUNAI),
            emoneyByCurrency = typeBalanceByCurrency(WalletType.EWALLET),
            bankByCurrency = typeBalanceByCurrency(WalletType.BANK),
            belanjaSpent = categorySpent(inMonth, Category.BELANJA),
            daruratSpent = categorySpent(inMonth, Category.DARURAT),
            makanSpent = categorySpent(inMonth, Category.MAKAN),
            transportSpent = categorySpent(inMonth, Category.TRANSPORT),
            lainSpent = categorySpent(inMonth, Category.LAIN_KELUAR),
            budgetBelanja = inputs.budgetBelanja,
            budgetDarurat = inputs.budgetDarurat,
            budgetTabungan = inputs.budgetTabungan,
            monthlyIncome = monthlyIncome,
            paydayDay = paydayDay,
            goals = goals,
            avgMonthlyNet = avgMonthlyNet,
            monthsToTarget = monthsToTarget,
            projectedDate = projectedDate,
            last7Days = last7Days,
            last7DaysNet = last7DaysNet,
            monthlyBars = monthlyBars,
            categoryBreakdown = categoryBreakdown,
            prevMonthExpense = prevMonthExpense,
            prevMonthIncome = prevMonthIncome,
            insights = insights,
            recent = txs.take(5),
            wallets = walletBalanceList,
            totalBalance = balanceByCurrency[defaultCurrency] ?: 0,
            incomeBySource = computeIncomeBySource(txs, month, defaultCurrency, walletList, customs),
            dueBills = computeDueBills(billList)
        )
    }

    private fun buildInsights(
        txs: List<Transaction>,
        month: YearMonth,
        monthIncome: Long,
        monthExpense: Long,
        prevMonthExpense: Long,
        categoryBreakdown: List<CategorySpend>,
        belanjaSpent: Long,
        daruratSpent: Long,
        budgetBelanja: Long,
        budgetDarurat: Long,
        defaultGoal: SavingsGoal?,
        projectedDate: LocalDate?
    ): List<Insight> {
        if (txs.isEmpty()) {
            return listOf(Insight("Belum ada catatan — ketuk + untuk mulai mencatat.", InsightKind.INFO))
        }
        val out = mutableListOf<Insight>()

        if (prevMonthExpense > 0) {
            val diffPct = ((monthExpense - prevMonthExpense) * 100.0 / prevMonthExpense).toInt()
            when {
                diffPct > 0 -> out += Insight(
                    "Pengeluaran naik $diffPct% dibanding bulan lalu.",
                    InsightKind.WARN
                )
                diffPct < 0 -> out += Insight(
                    "Pengeluaran turun ${-diffPct}% dibanding bulan lalu — bagus!",
                    InsightKind.GOOD
                )
                else -> out += Insight("Pengeluaran sama seperti bulan lalu.", InsightKind.INFO)
            }
        }

        val top = categoryBreakdown.firstOrNull()
        if (top != null && monthExpense > 0) {
            val pct = (top.amount * 100 / monthExpense).toInt()
            out += Insight(
                "Kategori terbesar: ${top.category.label} · $pct% dari pengeluaran bulan ini.",
                InsightKind.INFO
            )
        }

        if (month == YearMonth.now()) {
            val dayOfMonth = LocalDate.now().dayOfMonth
            val totalBudget = budgetBelanja + budgetDarurat
            val spent = belanjaSpent + daruratSpent
            val remaining = totalBudget - spent
            val dailyBurn = if (dayOfMonth > 0) spent / dayOfMonth else 0
            if (remaining > 0 && dailyBurn > 0) {
                val daysLeft = (remaining / dailyBurn).toInt()
                out += Insight(
                    "Anggaran belanja + darurat cukup untuk sekitar $daysLeft hari lagi.",
                    if (daysLeft < 7) InsightKind.WARN else InsightKind.INFO
                )
            } else if (remaining <= 0 && totalBudget > 0) {
                out += Insight(
                    "Anggaran belanja + darurat bulan ini sudah habis.",
                    InsightKind.WARN
                )
            }
        }

        if (defaultGoal != null) {
            if (defaultGoal.saved >= defaultGoal.target) {
                out += Insight(
                    "Target ${defaultGoal.name} tercapai — selamat!",
                    InsightKind.GOOD
                )
            } else if (projectedDate != null) {
                out += Insight(
                    "${defaultGoal.name} tercapai sekitar ${projectedDate.format(monthYear)}.",
                    InsightKind.INFO
                )
            } else if (monthIncome == 0L && monthExpense == 0L) {
                out += Insight(
                    "Catat pemasukan rutin supaya proyeksi tabungan bisa dihitung.",
                    InsightKind.INFO
                )
            }
        }

        return out.take(4)
    }

    val historyList: StateFlow<List<Transaction>> = combine(
        combine(allTransactions, customCategories) { txs, customs -> txs to customs },
        selectedMonth, historyCategory, searchQuery, historyWalletId
    ) { txsAndCustoms, month, categoryKey, query, walletId ->
        val (txs, customs) = txsAndCustoms
        val q = query.trim()
        val defaultId = wallets.value.firstOrNull()?.id
        txs.filter { YearMonth.from(LocalDate.ofEpochDay(it.dateEpochDay)) == month }
            .filter { categoryKey == null || it.category == categoryKey }
            .filter { walletId == null || (it.walletId ?: defaultId) == walletId }
            .filter {
                q.isEmpty() ||
                    it.note.contains(q, ignoreCase = true) ||
                    resolveCategoryRef(it.category, customs).label.contains(q, ignoreCase = true) ||
                    it.amount.toString().contains(q)
            }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())


    private fun nextDueDate(recurring: RecurringTransaction, after: LocalDate): LocalDate {
        return when (RecurringFrequency.fromName(recurring.frequency)) {
            RecurringFrequency.MONTHLY -> {
                var ym = YearMonth.from(after)
                var candidate = ym.atDay(recurring.dayOfMonth.coerceIn(1, ym.lengthOfMonth()))
                if (!candidate.isAfter(after)) {
                    ym = ym.plusMonths(1)
                    candidate = ym.atDay(recurring.dayOfMonth.coerceIn(1, ym.lengthOfMonth()))
                }
                candidate
            }
            RecurringFrequency.WEEKLY -> {
                val targetDow = DayOfWeek.of(recurring.dayOfWeek.coerceIn(1, 7))
                var candidate = after.plusDays(1)
                while (candidate.dayOfWeek != targetDow) candidate = candidate.plusDays(1)
                candidate
            }
        }
    }

    private suspend fun evaluateRecurrings() {
        val today = LocalDate.now()
        var createdAny = false
        recurringDao.getAllOnce().filter { it.isActive }.forEach { recurring ->
            var anchor = recurring.lastRunEpochDay?.let { LocalDate.ofEpochDay(it) }
                ?: LocalDate.ofEpochDay(recurring.createdEpochDay)
            var lastDue: LocalDate? = null
            var guard = 0
            while (guard < 36) {
                val nextDue = nextDueDate(recurring, anchor)
                if (nextDue.isAfter(today)) break
                dao.insert(
                    Transaction(
                        type = recurring.type,
                        category = recurring.category,
                        amount = recurring.amount,
                        dateEpochDay = nextDue.toEpochDay(),
                        note = recurring.name + " · otomatis",
                        walletId = recurring.walletId
                    )
                )
                lastDue = nextDue
                anchor = nextDue
                createdAny = true
                guard++
            }
            if (lastDue != null) {
                recurringDao.update(recurring.copy(lastRunEpochDay = lastDue.toEpochDay()))
            }
        }
        if (createdAny) DoitWidgetProvider.refresh(getApplication())
    }

    private suspend fun resolveDefaultWalletId(): Long? {
        val walletList = walletDao.getAllOnce()
        if (walletList.isEmpty()) return null
        walletList.firstOrNull { it.isDefault }?.let { return it.id }
        val last = settings.lastWalletId.value
        return if (walletList.any { it.id == last }) last else walletList.first().id
    }

    fun walletName(id: Long?): String {
        return wallets.value.firstOrNull { it.id == id }?.name
            ?: wallets.value.firstOrNull()?.name
            ?: "Dompet"
    }

    /** Mata uang dompet sebuah transaksi (null = dompet pertama). */
    fun walletCurrency(id: Long?): Currency {
        val wallet = wallets.value.firstOrNull { it.id == id } ?: wallets.value.firstOrNull()
        return walletCurrency(wallet)
    }

    fun addTransaction(
        type: TxnType,
        categoryKey: String,
        amount: Long,
        date: LocalDate,
        note: String,
        walletId: Long? = null,
        receiptPath: String? = null
    ) {
        viewModelScope.launch {
            val resolved = walletId ?: resolveDefaultWalletId()
            dao.insert(
                Transaction(
                    type = type.name,
                    category = categoryKey,
                    amount = amount,
                    dateEpochDay = date.toEpochDay(),
                    note = note.trim(),
                    walletId = resolved,
                    receiptPath = receiptPath
                )
            )
            if (type == TxnType.INCOME && categoryKey != Category.PIUTANG.name && settings.autoAllocate.value) {
                autoAllocateIncome(amount, date, resolved)
            }
            if (resolved != null) settings.setLastWalletId(resolved)
            settings.setLastCategory(categoryKey)
            DoitWidgetProvider.refresh(getApplication())
        }
    }

    private suspend fun autoAllocateIncome(amount: Long, date: LocalDate, walletId: Long?) {
        if (amount <= 0) return
        val walletList = walletDao.getAllOnce()
        val currency = walletList.firstOrNull { it.id == walletId }?.currency
            ?: walletList.firstOrNull()?.currency ?: "IDR"
        if (currency != "IDR") return
        val hidden = settings.hiddenFixedPots.value
        val pots = listOf(
            POT_BELANJA to settings.allocPctBelanja.value,
            POT_DARURAT to settings.allocPctDarurat.value,
            POT_TABUNGAN to settings.allocPctTabungan.value
        ).filter { (key, _) -> key !in hidden }
        val totalPct = pots.sumOf { it.second }
        if (pots.isEmpty() || totalPct <= 0) return
        val shares = pots.map { (_, pct) -> amount * pct / totalPct }
        val remainder = amount - shares.sum()
        val rows = pots.mapIndexed { index, (key, _) ->
            val share = shares[index] + if (index == 0) remainder else 0
            BudgetAllocation(
                potKey = key,
                amount = share,
                source = "AUTO",
                monthKey = YearMonth.from(date).toString(),
                dateEpochDay = date.toEpochDay(),
                note = "Otomatis"
            )
        }.filter { it.amount > 0 }
        if (rows.isNotEmpty()) allocationDao.insertAll(rows)
    }

    fun addManualAllocation(potKey: String, amount: Long, note: String) {
        if (amount <= 0) return
        viewModelScope.launch {
            allocationDao.insert(
                BudgetAllocation(
                    potKey = potKey,
                    amount = amount,
                    source = "MANUAL",
                    monthKey = selectedMonth.value.toString(),
                    dateEpochDay = LocalDate.now().toEpochDay(),
                    note = note.trim()
                )
            )
        }
    }

    fun setAutoAllocate(value: Boolean) = settings.setAutoAllocate(value)

    fun setAllocationPercents(belanja: Int, darurat: Int, tabungan: Int) =
        settings.setAllocationPercents(belanja, darurat, tabungan)

    fun deleteFixedPot(potKey: String) {
        viewModelScope.launch {
            settings.setFixedPotHidden(potKey, true)
            allocationDao.deleteByPotKey(potKey)
        }
    }

    fun restoreFixedPot(potKey: String) = settings.setFixedPotHidden(potKey, false)

    /** Transfer antar dompet: BUKAN pemasukan/pengeluaran, satu baris tipe TRANSFER.
     * Beda mata uang: receivedAmount = jumlah yang diterima dompet tujuan (diisi
     * manual pengguna, tanpa kurs otomatis); null = sama dengan amount. */
    fun addTransfer(
        fromWalletId: Long,
        toWalletId: Long,
        amount: Long,
        receivedAmount: Long? = null,
        date: LocalDate = LocalDate.now(),
        note: String = ""
    ) {
        if (fromWalletId == toWalletId || amount <= 0) return
        if (receivedAmount != null && receivedAmount <= 0) return
        viewModelScope.launch {
            val walletList = walletDao.getAllOnce()
            val fromName = walletList.firstOrNull { it.id == fromWalletId }?.name ?: ""
            val toName = walletList.firstOrNull { it.id == toWalletId }?.name ?: ""
            val fullNote = listOf("$fromName → $toName", note.trim())
                .filter { it.isNotBlank() }.joinToString(" · ")
            dao.insert(
                Transaction(
                    type = TxnType.TRANSFER.name,
                    category = Category.TRANSFER.name,
                    amount = amount,
                    dateEpochDay = date.toEpochDay(),
                    note = fullNote,
                    walletId = fromWalletId,
                    transferToWalletId = toWalletId,
                    transferReceivedAmount = receivedAmount
                )
            )
            settings.setLastWalletId(fromWalletId)
            DoitWidgetProvider.refresh(getApplication())
        }
    }

    fun updateTransaction(tx: Transaction) {
        viewModelScope.launch {
            dao.update(tx)
            DoitWidgetProvider.refresh(getApplication())
        }
    }

    fun deleteTransaction(tx: Transaction) {
        viewModelScope.launch {
            dao.delete(tx)
            Receipts.deleteReceipt(getApplication(), tx.receiptPath)
            DoitWidgetProvider.refresh(getApplication())
        }
    }


    fun addWallet(name: String, type: WalletType, currency: Currency, initialBalance: Long) {
        viewModelScope.launch {
            walletDao.insert(
                Wallet(
                    name = name.trim(),
                    type = type.name,
                    initialBalance = initialBalance,
                    currency = currency.code
                )
            )
        }
    }

    fun updateWallet(wallet: Wallet) {
        viewModelScope.launch { walletDao.update(wallet) }
    }

    fun setDefaultWallet(wallet: Wallet) {
        viewModelScope.launch { walletDao.setDefaultWallet(wallet.id) }
    }

    fun deleteWallet(wallet: Wallet) {
        viewModelScope.launch {
            val all = walletDao.getAllOnce()
            if (all.size <= 1) return@launch
            val fallback = all.firstOrNull { it.id != wallet.id } ?: return@launch
            db.withTransaction {
                dao.updateWalletId(wallet.id, fallback.id)
                dao.updateTransferToWalletId(wallet.id, fallback.id)
                recurringDao.updateWalletId(wallet.id, fallback.id)
                walletDao.delete(wallet)
            }
            if (settings.lastWalletId.value == wallet.id) settings.setLastWalletId(fallback.id)
            if (historyWalletId.value == wallet.id) historyWalletId.value = null
            DoitWidgetProvider.refresh(getApplication())
        }
    }


    fun addRecurring(recurring: RecurringTransaction) {
        viewModelScope.launch { recurringDao.insert(recurring) }
    }

    fun updateRecurring(recurring: RecurringTransaction) {
        viewModelScope.launch { recurringDao.update(recurring) }
    }

    fun setRecurringActive(recurring: RecurringTransaction, active: Boolean) {
        viewModelScope.launch { recurringDao.update(recurring.copy(isActive = active)) }
    }

    fun deleteRecurring(recurring: RecurringTransaction) {
        viewModelScope.launch { recurringDao.delete(recurring) }
    }


    fun addDebt(
        personName: String,
        amount: Long,
        direction: DebtDirection,
        kind: DebtKind,
        provider: String,
        date: LocalDate
    ) {
        viewModelScope.launch {
            debtDao.insert(
                Debt(
                    personName = personName.trim(),
                    amount = amount,
                    direction = direction.name,
                    paid = 0,
                    isSettled = false,
                    dateEpochDay = date.toEpochDay(),
                    kind = kind.name,
                    provider = provider.trim().ifBlank { null }
                )
            )
        }
    }

    fun recordDebtPayment(debt: Debt, payment: Long, walletId: Long? = null) {
        if (payment <= 0) return
        viewModelScope.launch {
            val newPaid = (debt.paid + payment).coerceAtMost(debt.amount)
            val applied = newPaid - debt.paid
            if (applied <= 0) return@launch
            debtDao.update(
                debt.copy(paid = newPaid, isSettled = newPaid >= debt.amount)
            )
            val label = debt.provider?.ifBlank { null } ?: debt.personName
            if (debt.direction == DebtDirection.LENT.name) {
                addTransaction(
                    TxnType.INCOME,
                    Category.PIUTANG.name,
                    applied,
                    LocalDate.now(),
                    "Terima piutang dari $label",
                    walletId
                )
            } else {
                val note = if (debt.effectiveKind() == DebtKind.PAYLATER) {
                    "Bayar paylater $label"
                } else {
                    "Bayar utang $label"
                }
                addTransaction(
                    TxnType.EXPENSE,
                    Category.PAYLATER_UTANG.name,
                    applied,
                    LocalDate.now(),
                    note,
                    walletId
                )
            }
        }
    }

    fun deleteDebt(debt: Debt) {
        viewModelScope.launch { debtDao.delete(debt) }
    }

    fun updateDebt(debt: Debt) {
        viewModelScope.launch {
            val paid = debt.paid.coerceAtMost(debt.amount)
            debtDao.update(debt.copy(paid = paid, isSettled = paid >= debt.amount))
        }
    }


    fun addBill(name: String, amount: Long, dueDayOfMonth: Int) {
        viewModelScope.launch {
            billDao.insert(
                Bill(
                    name = name.trim(),
                    amount = amount,
                    dueDayOfMonth = dueDayOfMonth.coerceIn(1, 31)
                )
            )
        }
    }

    fun updateBill(bill: Bill) {
        viewModelScope.launch { billDao.update(bill) }
    }

    fun deleteBill(bill: Bill) {
        viewModelScope.launch { billDao.delete(bill) }
    }


    fun addBudgetPosition(name: String, categoryKey: String, limitAmount: Long) {
        viewModelScope.launch {
            budgetPositionDao.insert(
                BudgetPosition(name = name.trim(), category = categoryKey, limitAmount = limitAmount)
            )
        }
    }

    fun updateBudgetPosition(position: BudgetPosition) {
        viewModelScope.launch { budgetPositionDao.update(position) }
    }

    fun deleteBudgetPosition(position: BudgetPosition) {
        viewModelScope.launch {
            allocationDao.deleteByPotKey(customPotKey(position.id))
            budgetPositionDao.delete(position)
        }
    }

    fun addCustomCategory(
        name: String,
        type: TxnType,
        iconKey: String,
        colorHex: Long,
        onCreated: (Long) -> Unit = {}
    ) {
        viewModelScope.launch {
            val id = customCategoryDao.insert(
                CustomCategory(name = name.trim(), type = type.name, iconKey = iconKey, colorHex = colorHex)
            )
            onCreated(id)
        }
    }

    fun updateCustomCategory(category: CustomCategory) {
        viewModelScope.launch { customCategoryDao.update(category) }
    }

    fun deleteCustomCategory(category: CustomCategory) {
        viewModelScope.launch {
            val fallback = fallbackCategoryKey(
                runCatching { TxnType.valueOf(category.type) }.getOrDefault(TxnType.EXPENSE)
            )
            val key = customCategoryKey(category.id)
            db.withTransaction {
                dao.updateCategory(key, fallback)
                recurringDao.updateCategory(key, fallback)
                budgetPositionDao.updateCategory(key, fallback)
                customCategoryDao.delete(category)
            }
            if (settings.lastCategory.value == key) settings.setLastCategory(fallback)
            if (historyCategory.value == key) historyCategory.value = null
        }
    }

    fun categoryLabel(key: String): String =
        resolveCategoryRef(key, customCategories.value).label

    /** Tandai tagihan bulan ini lunas + catat sebagai pengeluaran (Rp) di dompet Rupiah. */
    fun markBillPaid(bill: Bill) {
        viewModelScope.launch {
            val currentMonthKey = YearMonth.now().toString()
            if (bill.paidMonth == currentMonthKey) return@launch
            billDao.update(bill.copy(paidMonth = currentMonthKey))
            val walletList = walletDao.getAllOnce()
            val idrWalletId = walletList.firstOrNull { (it.currency ?: "IDR") == "IDR" }?.id
            val walletId = idrWalletId ?: resolveDefaultWalletId()
            dao.insert(
                Transaction(
                    type = TxnType.EXPENSE.name,
                    category = Category.LAIN_KELUAR.name,
                    amount = bill.amount,
                    dateEpochDay = LocalDate.now().toEpochDay(),
                    note = "Tagihan: " + bill.name,
                    walletId = walletId
                )
            )
            DoitWidgetProvider.refresh(getApplication())
        }
    }


    fun exportCsv() {
        viewModelScope.launch {
            val month = selectedMonth.value
            val txs = allTransactions.value
                .filter { YearMonth.from(LocalDate.ofEpochDay(it.dateEpochDay)) == month }
                .sortedBy { it.dateEpochDay }
            val walletList = wallets.value
            fun nameOf(id: Long?): String =
                walletList.firstOrNull { it.id == id }?.name
                    ?: walletList.firstOrNull()?.name ?: "Dompet"
            fun currencyOf(id: Long?): String =
                walletList.firstOrNull { it.id == id }?.currency
                    ?: walletList.firstOrNull()?.currency ?: "IDR"
            fun csvEscape(text: String): String = text.replace("\"", "\"\"")
            val csv = StringBuilder("tanggal,tipe,kategori,dompet,mata_uang,jumlah,catatan\n")
            txs.forEach { tx ->
                val typeLabel = when (tx.type) {
                    TxnType.INCOME.name -> "Pemasukan"
                    TxnType.EXPENSE.name -> "Pengeluaran"
                    else -> "Transfer"
                }
                val walletLabel = if (tx.type == TxnType.TRANSFER.name) {
                    nameOf(tx.walletId) + " -> " + nameOf(tx.transferToWalletId)
                } else {
                    nameOf(tx.walletId)
                }
                csv.append(LocalDate.ofEpochDay(tx.dateEpochDay))
                    .append(',').append(typeLabel)
                    .append(',').append(categoryLabel(tx.category))
                    .append(',').append(walletLabel)
                    .append(',').append(currencyOf(tx.walletId))
                    .append(',').append(tx.amount)
                    .append(",\"").append(csvEscape(tx.note)).append("\"\n")
            }
            val app = getApplication<Application>()
            val dir = File(app.cacheDir, "exports").apply { mkdirs() }
            val fileName = "doit-" + month.toString() + ".csv"
            val file = File(dir, fileName)
            file.writeText(csv.toString())
            val uri = FileProvider.getUriForFile(app, "com.xeylabs.doit.fileprovider", file)
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/csv"
                putExtra(Intent.EXTRA_SUBJECT, "do.it — transaksi " + formatMonthCsv(month))
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(shareIntent, "Bagikan CSV").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            app.startActivity(chooser)
        }
    }

    private fun formatMonthCsv(month: YearMonth): String {
        return month.format(DateTimeFormatter.ofPattern("MMMM yyyy", indonesia))
    }

    private fun formatAmountPdf(amount: Long, currency: Currency): String {
        return when (currency) {
            Currency.IDR -> "Rp" + java.text.NumberFormat.getNumberInstance(indonesia).format(amount)
            Currency.USD -> "$" + java.text.NumberFormat.getNumberInstance(java.util.Locale.US).format(amount)
        }
    }

    private fun formatShortRangeLabel(start: LocalDate, end: LocalDate): String {
        val fmt = DateTimeFormatter.ofPattern("d MMM yyyy", indonesia)
        return start.format(fmt) + " – " + end.format(fmt)
    }

    fun exportPdf() {
        viewModelScope.launch {
            try {
                val report = reportState.value
                val range = reportRange.value
                val month = selectedMonth.value
                val custom = customRange.value
                val currency = Currency.fromCode(report.defaultCurrency)
                val (start, end) = reportRangeBounds(range, month, custom)
                val periodLabel = when (range) {
                    ReportRange.MONTH -> month.format(DateTimeFormatter.ofPattern("MMMM yyyy", indonesia))
                    ReportRange.CUSTOM -> formatShortRangeLabel(start, end)
                    else -> range.label + " · " + formatShortRangeLabel(start, end)
                }
                val walletList = wallets.value
                val defaultId = walletList.firstOrNull()?.id
                fun txCurrency(tx: Transaction): String =
                    walletList.firstOrNull { it.id == (tx.walletId ?: defaultId) }?.currency ?: "IDR"
                val inRange = allTransactions.value.filter {
                    val date = LocalDate.ofEpochDay(it.dateEpochDay)
                    !date.isBefore(start) && !date.isAfter(end) && txCurrency(it) == report.defaultCurrency
                }
                val incomeCount = inRange.count { it.type == TxnType.INCOME.name }
                val expenseCount = inRange.count { it.type == TxnType.EXPENSE.name }

                val app = getApplication<Application>()
                val pdf = PdfDocument()
                val pageWidth = 595
                val pageHeight = 842
                var pageNo = 1
                var page = pdf.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNo).create())
                var canvas: Canvas = page.canvas
                var y = 56f
                val titlePaint = Paint().apply { textSize = 20f; isFakeBoldText = true; color = Color.BLACK }
                val sectionPaint = Paint().apply { textSize = 14f; isFakeBoldText = true; color = Color.BLACK }
                val bodyPaint = Paint().apply { textSize = 12f; color = Color.BLACK }
                val mutedPaint = Paint().apply { textSize = 11f; color = Color.DKGRAY }
                val greenPaint = Paint().apply { textSize = 13f; isFakeBoldText = true; color = Color.rgb(16, 185, 129) }
                val redPaint = Paint().apply { textSize = 13f; isFakeBoldText = true; color = Color.rgb(244, 63, 94) }
                fun line(text: String, paint: Paint, gap: Float = 20f) {
                    if (y + gap > pageHeight - 48) {
                        pdf.finishPage(page)
                        pageNo++
                        page = pdf.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNo).create())
                        canvas = page.canvas
                        y = 56f
                    }
                    canvas.drawText(text, 48f, y, paint)
                    y += gap
                }
                line("do.it — Laporan Arus Kas", titlePaint, 30f)
                line("Periode: $periodLabel", mutedPaint)
                line("Dibuat: " + LocalDate.now().format(DateTimeFormatter.ofPattern("d MMMM yyyy", indonesia)), mutedPaint, 28f)
                line("Pemasukan: " + formatAmountPdf(report.monthIncome, currency), bodyPaint)
                line("Pengeluaran: " + formatAmountPdf(report.monthExpense, currency), bodyPaint)
                line(
                    "Arus kas bersih: " + (if (report.monthNet >= 0) "+" else "-") + formatAmountPdf(kotlin.math.abs(report.monthNet), currency),
                    if (report.monthNet >= 0) greenPaint else redPaint,
                    28f
                )
                line("Distribusi Pengeluaran", sectionPaint, 26f)
                if (report.perCategory.isEmpty()) {
                    line("Belum ada pengeluaran di periode ini.", mutedPaint, 26f)
                } else {
                    report.perCategory.forEach { item ->
                        val pct = if (report.monthExpense > 0) (item.amount * 100 / report.monthExpense).toInt() else 0
                        line(item.category.label + " · $pct% · " + formatAmountPdf(item.amount, currency), bodyPaint)
                    }
                    line("", bodyPaint, 8f)
                }
                line("Kategori Pengeluaran Terbesar", sectionPaint, 26f)
                if (report.perCategory.isEmpty()) {
                    line("Belum ada pengeluaran di periode ini.", mutedPaint, 26f)
                } else {
                    report.perCategory.forEachIndexed { index, item ->
                        line("${index + 1}. ${item.category.label} · ${item.count} transaksi · " + formatAmountPdf(item.amount, currency), bodyPaint)
                    }
                    line("", bodyPaint, 8f)
                }
                line("Jumlah transaksi: ${inRange.size} ($incomeCount pemasukan, $expenseCount pengeluaran)", bodyPaint)
                pdf.finishPage(page)
                val dir = File(app.cacheDir, "exports").apply { mkdirs() }
                val fileName = "doit-laporan-" + pdfFileSuffix(range, month) + ".pdf"
                val file = File(dir, fileName)
                FileOutputStream(file).use { pdf.writeTo(it) }
                pdf.close()
                val uri = FileProvider.getUriForFile(app, "com.xeylabs.doit.fileprovider", file)
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "application/pdf"
                    putExtra(Intent.EXTRA_SUBJECT, "do.it — Laporan Arus Kas")
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val chooser = Intent.createChooser(shareIntent, "Bagikan Laporan PDF").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                app.startActivity(chooser)
            } catch (e: Exception) {
            }
        }
    }

    private fun pdfFileSuffix(range: ReportRange, month: YearMonth): String {
        return when (range) {
            ReportRange.MONTH -> month.toString()
            else -> range.name.lowercase()
        }
    }


    fun addGoal(name: String, target: Long) {
        viewModelScope.launch {
            goalDao.insert(SavingsGoal(name = name.trim(), target = target, saved = 0))
            DoitWidgetProvider.refresh(getApplication())
        }
    }

    fun addToGoal(goal: SavingsGoal, amount: Long) {
        viewModelScope.launch {
            goalDao.update(goal.copy(saved = (goal.saved + amount).coerceAtLeast(0)))
            DoitWidgetProvider.refresh(getApplication())
        }
    }

    fun updateGoal(goal: SavingsGoal) {
        viewModelScope.launch {
            goalDao.update(goal)
            DoitWidgetProvider.refresh(getApplication())
        }
    }

    fun deleteGoal(goal: SavingsGoal) {
        viewModelScope.launch {
            goalDao.delete(goal)
            if (goal.isDefault) {
                val remaining = goalDao.getAllOnce()
                val oldest = remaining.minByOrNull { it.id }
                if (oldest != null) {
                    goalDao.update(oldest.copy(isDefault = true))
                }
            }
            DoitWidgetProvider.refresh(getApplication())
        }
    }

    fun completeOnboarding(
        income: Long,
        budgetBelanja: Long,
        budgetDarurat: Long,
        budgetTabungan: Long,
        target: Long
    ) {
        viewModelScope.launch {
            settings.setMonthlyIncome(income)
            settings.setBudgetBelanja(budgetBelanja)
            settings.setBudgetDarurat(budgetDarurat)
            settings.setBudgetTabungan(budgetTabungan)
            settings.setSavingsTarget(target)
            val existing = goalDao.getAllOnce()
            val defaultGoal = existing.firstOrNull { it.isDefault }
            if (defaultGoal != null) {
                goalDao.update(defaultGoal.copy(target = target))
            } else if (existing.isEmpty()) {
                goalDao.insert(SavingsGoal(name = "PC Full Set", target = target, saved = 0, isDefault = true))
            }
            settings.setOnboardingDone(true)
        }
    }

    fun skipOnboarding() {
        settings.setOnboardingDone(true)
    }

    fun prevMonth() {
        selectedMonth.value = selectedMonth.value.minusMonths(1)
    }

    fun nextMonth() {
        val next = selectedMonth.value.plusMonths(1)
        if (!next.isAfter(YearMonth.now())) selectedMonth.value = next
    }

    fun setReportRange(range: ReportRange, custom: Pair<Long, Long>? = null) {
        if (range == ReportRange.CUSTOM && custom != null) customRange.value = custom
        reportRange.value = range
    }

    fun clearCustomRange() {
        customRange.value = null
        reportRange.value = ReportRange.MONTH
    }

    fun setHistoryCategory(categoryKey: String?) {
        historyCategory.value = categoryKey
    }

    fun setHistoryWallet(walletId: Long?) {
        historyWalletId.value = walletId
    }

    fun setSearchQuery(query: String) {
        searchQuery.value = query
    }

    fun setMonthlyIncome(value: Long) = settings.setMonthlyIncome(value)
    fun setPaydayDay(value: Int) = settings.setPaydayDay(value)
    fun setBudgetBelanja(value: Long) = settings.setBudgetBelanja(value)
    fun setBudgetDarurat(value: Long) = settings.setBudgetDarurat(value)
    fun setBudgetTabungan(value: Long) = settings.setBudgetTabungan(value)
    fun setDisplayName(value: String) = settings.setDisplayName(value)
    fun setDefaultCurrency(code: String) = settings.setDefaultCurrency(code)

    fun clearBackupMessage() {
        _backupMessage.value = null
    }

    fun exportBackup() {
        viewModelScope.launch {
            try {
                val data = BackupData(
                    transactions = dao.getAllOnce(),
                    wallets = walletDao.getAllOnce(),
                    goals = goalDao.getAllOnce(),
                    recurrings = recurringDao.getAllOnce(),
                    debts = debtDao.getAllOnce(),
                    bills = billDao.getAllOnce(),
                    budgetPositions = budgetPositionDao.getAllOnce(),
                    customCategories = customCategoryDao.getAllOnce(),
                    settings = settings.snapshot(),
                    allocations = allocationDao.getAllOnce()
                )
                val app = getApplication<Application>()
                val dir = File(app.cacheDir, "exports").apply { mkdirs() }
                val stamp = LocalDate.now().toString()
                val file = File(dir, "doit-cadangan-$stamp.json")
                file.writeText(BackupCodec.toJson(data))
                val uri = FileProvider.getUriForFile(app, "com.xeylabs.doit.fileprovider", file)
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "application/json"
                    putExtra(Intent.EXTRA_SUBJECT, "do.it — cadangan $stamp")
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val chooser = Intent.createChooser(shareIntent, "Simpan / bagikan cadangan").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                app.startActivity(chooser)
                _backupMessage.value = "Cadangan dibuat (${data.transactions.size} transaksi) — simpan filenya di tempat aman."
            } catch (e: Exception) {
                _backupMessage.value = "Cadangan gagal dibuat."
            }
        }
    }

    fun prepareRestore(jsonText: String?) {
        viewModelScope.launch {
            if (jsonText.isNullOrBlank()) {
                _backupMessage.value = "File cadangan tidak bisa dibaca."
                return@launch
            }
            try {
                val data = BackupCodec.fromJson(jsonText)
                _pendingRestore.value = PendingRestore(
                    summary = "Cadangan berisi ${data.transactions.size} transaksi, ${data.wallets.size} dompet, " +
                        "${data.goals.size} target tabungan, ${data.recurrings.size} transaksi berulang, " +
                        "${data.debts.size} utang/piutang, ${data.bills.size} tagihan, " +
                        "${data.budgetPositions.size} pos anggaran, ${data.customCategories.size} kategori kustom, " +
                        "dan ${data.allocations.size} alokasi.",
                    data = data
                )
            } catch (e: Exception) {
                _backupMessage.value = "Cadangan tidak valid: " + (e.message ?: "format tidak dikenal")
            }
        }
    }

    fun confirmRestore() {
        viewModelScope.launch {
            val pending = _pendingRestore.value ?: return@launch
            _pendingRestore.value = null
            val data = pending.data
            try {
                db.withTransaction {
                    dao.deleteAll()
                    goalDao.deleteAll()
                    walletDao.deleteAll()
                    recurringDao.deleteAll()
                    debtDao.deleteAll()
                    billDao.deleteAll()
                    budgetPositionDao.deleteAll()
                    customCategoryDao.deleteAll()
                    allocationDao.deleteAll()
                    data.transactions.forEach { dao.insert(it) }
                    data.wallets.forEach { walletDao.insert(it) }
                    data.goals.forEach { goalDao.insert(it) }
                    data.recurrings.forEach { recurringDao.insert(it) }
                    data.debts.forEach { debtDao.insert(it) }
                    data.bills.forEach { billDao.insert(it) }
                    data.budgetPositions.forEach { budgetPositionDao.insert(it) }
                    data.customCategories.forEach { customCategoryDao.insert(it) }
                    data.allocations.forEach { allocationDao.insert(it) }
                }
                data.settings?.let { settings.restore(it) }
                settings.setOnboardingDone(true)
                if (walletDao.getAllOnce().isEmpty()) {
                    walletDao.insert(Wallet(name = "Tunai", type = WalletType.TUNAI.name, initialBalance = 0))
                    walletDao.insert(Wallet(name = "SeaBank", type = WalletType.BANK.name, initialBalance = 0))
                }
                if (goalDao.getAllOnce().isEmpty()) {
                    goalDao.insert(
                        SavingsGoal(name = "PC Full Set", target = settings.savingsTarget.value, saved = 0, isDefault = true)
                    )
                }
                historyCategory.value = null
                searchQuery.value = ""
                selectedMonth.value = YearMonth.now()
                reportRange.value = ReportRange.MONTH
                customRange.value = null
                DoitWidgetProvider.refresh(getApplication())
                _backupMessage.value = "Cadangan dipulihkan: ${data.transactions.size} transaksi, ${data.wallets.size} dompet."
            } catch (e: Exception) {
                _backupMessage.value = "Pemulihan gagal: " + (e.message ?: "kesalahan tidak dikenal")
            }
        }
    }

    fun cancelRestore() {
        _pendingRestore.value = null
    }

    fun resetAllData() {
        viewModelScope.launch {
            db.withTransaction {
                dao.deleteAll()
                goalDao.deleteAll()
                walletDao.deleteAll()
                recurringDao.deleteAll()
                debtDao.deleteAll()
                billDao.deleteAll()
                budgetPositionDao.deleteAll()
                customCategoryDao.deleteAll()
                allocationDao.deleteAll()
            }
            Receipts.deleteAllReceipts(getApplication())
            settings.resetAll()
            settings.setOnboardingDone(true)
            walletDao.insert(Wallet(name = "Tunai", type = WalletType.TUNAI.name, initialBalance = 0))
            walletDao.insert(Wallet(name = "SeaBank", type = WalletType.BANK.name, initialBalance = 0))
            goalDao.insert(
                SavingsGoal(name = "PC Full Set", target = settings.savingsTarget.value, saved = 0, isDefault = true)
            )
            historyCategory.value = null
            historyWalletId.value = null
            searchQuery.value = ""
            selectedMonth.value = YearMonth.now()
            reportRange.value = ReportRange.MONTH
            customRange.value = null
            DoitWidgetProvider.refresh(getApplication())
        }
    }
}
