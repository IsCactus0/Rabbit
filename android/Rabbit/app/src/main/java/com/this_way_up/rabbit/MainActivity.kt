package com.this_way_up.rabbit

import com.this_way_up.rabbit.ui.components.RabbitSheet
import com.this_way_up.rabbit.food.MealEntry
import com.this_way_up.rabbit.food.MealMethod
import com.this_way_up.rabbit.ui.catalogue.CatalogueScreen
import com.this_way_up.rabbit.ui.log.MealLogRequest
import com.this_way_up.rabbit.ui.log.MealLogScreen
import com.this_way_up.rabbit.ui.log.MealDetailSheet
import com.this_way_up.rabbit.ui.log.MedicationDetailSheet
import com.this_way_up.rabbit.ui.log.MealLogViewModel
import com.this_way_up.rabbit.data.remote.ServerUploadScheduler
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import androidx.health.connect.client.PermissionController
import com.this_way_up.rabbit.data.remote.ServerSyncViewModel
import com.this_way_up.rabbit.events.EventType
import com.this_way_up.rabbit.events.MedicationEvent
import com.this_way_up.rabbit.notifications.Notifications
import com.this_way_up.rabbit.notifications.Reminders
import com.this_way_up.rabbit.pump.PumpViewModel
import com.this_way_up.rabbit.settings.AppSettingsStore
import com.this_way_up.rabbit.settings.LocalAppSettings
import com.this_way_up.rabbit.ui.components.FooterHeight
import com.this_way_up.rabbit.ui.components.LocalFooterHeight
import com.this_way_up.rabbit.ui.components.LocalOpenSources
import com.this_way_up.rabbit.ui.components.LocalPageEnterKey
import com.this_way_up.rabbit.ui.components.RabbitFooter
import com.this_way_up.rabbit.ui.components.Tab
import com.this_way_up.rabbit.ui.data.DataScreen
import com.this_way_up.rabbit.ui.history.HistoryScreen
import com.this_way_up.rabbit.ui.history.HistoryViewModel
import com.this_way_up.rabbit.ui.home.HomeScreen
import com.this_way_up.rabbit.ui.home.HomeViewModel
import com.this_way_up.rabbit.ui.insights.InsightsScreen
import com.this_way_up.rabbit.ui.insights.InsightsViewModel
import com.this_way_up.rabbit.ui.insights.MealResponsesViewModel
import com.this_way_up.rabbit.ui.insights.SessionExplorerViewModel
import com.this_way_up.rabbit.ui.log.LogEventHost
import com.this_way_up.rabbit.ui.settings.SettingsScreen
import com.this_way_up.rabbit.ui.sources.SourcesScreen
import com.this_way_up.rabbit.ui.theme.RabbitColors
import com.this_way_up.rabbit.ui.theme.RabbitMotion
import com.this_way_up.rabbit.ui.theme.RabbitTheme

class MainActivity : ComponentActivity() {
    private val healthViewModel: HealthViewModel by viewModels()
    private val homeViewModel: HomeViewModel by viewModels()
    private val historyViewModel: HistoryViewModel by viewModels()
    private val insightsViewModel: InsightsViewModel by viewModels()
    private val sessionExplorerViewModel: SessionExplorerViewModel by viewModels()
    private val mealResponsesViewModel: MealResponsesViewModel by viewModels()
    private val pumpViewModel: PumpViewModel by viewModels()
    private val mealLogViewModel: MealLogViewModel by viewModels()
    private val serverSyncViewModel: ServerSyncViewModel by viewModels()
    /** Set when a reminder notification is tapped: the Log Event sheet opens on this type. */
    private val logRequest = mutableStateOf<EventType?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Light status- and navigation-bar icons over the black design.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        val settingsStore = AppSettingsStore.getInstance(this)
        Notifications.ensureChannels(this)
        // Make sure the reminders that are switched on are queued (keeps any already waiting).
        Reminders.schedule(this, settingsStore.settings.value, replace = false)
        ServerUploadScheduler.restore(this, settingsStore.settings.value)
        ServerUploadScheduler.uploadSoon(this) // Anything left from last time.
        handleIntent(intent)
        setContent {
            RabbitTheme {
                val settings by settingsStore.settings.collectAsState()
                CompositionLocalProvider(LocalAppSettings provides settings) {
                    RabbitApp(
                        healthViewModel, homeViewModel, historyViewModel, insightsViewModel, mealResponsesViewModel, sessionExplorerViewModel,
                        serverSyncViewModel, mealLogViewModel, pumpViewModel,
                        logRequest = logRequest.value,
                        onLogRequestHandled = { logRequest.value = null },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    /** A tapped reminder names the event type to log; consumed once so a rotation doesn't reopen the sheet. */
    private fun handleIntent(intent: Intent?) {
        val name = intent?.getStringExtra(Notifications.EXTRA_LOG_TYPE) ?: return
        intent.removeExtra(Notifications.EXTRA_LOG_TYPE)
        logRequest.value = EventType.entries.firstOrNull { it.name == name }
    }

    override fun onStart() {
        super.onStart()
        homeViewModel.onAppForeground()
        pumpViewModel.onAppForeground()
    }

    override fun onStop() {
        homeViewModel.onAppBackground()
        pumpViewModel.onAppBackground()
        super.onStop()
    }
}

/**
 * Screens that slide over the tabs: Settings (from the gear beside the date) and Data & sync, which it opens;
 * Sources (from the Connections button beside the date); and logging a meal from the catalogue (from the meal form's link, or
 * editing a meal logged that way).
 */
private enum class Overlay { SETTINGS, DATA, SOURCES, MEAL_LOG }

/** The sliding screens move over the tabs on the navigation timing, without springing past the edge. */
private val PageSpec = tween<IntOffset>(RabbitMotion.NAV, easing = RabbitMotion.ContentEase)

@Composable
private fun RabbitApp(
    health: HealthViewModel,
    home: HomeViewModel,
    history: HistoryViewModel,
    insights: InsightsViewModel,
    mealResponses: MealResponsesViewModel,
    sessionExplorer: SessionExplorerViewModel,
    server: ServerSyncViewModel,
    meals: MealLogViewModel,
    pump: PumpViewModel,
    logRequest: EventType?,
    onLogRequestHandled: () -> Unit,
) {
    // The four tabs are pages you can swipe between; tapping a tab animates there over 480 ms.
    val pager = rememberPagerState { Tab.entries.size }
    var overlay by rememberSaveable { mutableStateOf<Overlay?>(null) }
    var logOpen by rememberSaveable { mutableStateOf(false) }
    // A logged meal's detail sheet, and the meal being edited in the Log Event sheet.
    var mealDetailId by rememberSaveable { mutableStateOf<String?>(null) }
    var editingMeal by remember { mutableStateOf<MealEntry?>(null) }
    // A logged medication dose's detail sheet.
    var medicationId by rememberSaveable { mutableStateOf<String?>(null) }
    val openMeal: (String) -> Unit = { id -> mealDetailId = id }
    // The meal the log-from-catalogue screen is editing (null to log a new one). Kept while it slides away.
    var mealLog by remember { mutableStateOf<MealLogRequest?>(null) }
    val openMealLog: (MealLogRequest) -> Unit = { request ->
        mealLog = request
        overlay = Overlay.MEAL_LOG
    }
    // The type an Insights card's log button asked for (a reminder's request comes in as logRequest).
    var cardLogType by remember { mutableStateOf<EventType?>(null) }
    var footerHeight by remember { mutableStateOf(FooterHeight) }
    val scope = rememberCoroutineScope()
    val currentTab = Tab.entries[pager.currentPage]
    // Bumped when you tap through to a tab, so its content staggers in as it arrives (Today plays on launch).
    val enterKeys = remember { mutableStateListOf(1, 0, 0, 0) }
    val selectTab: (Tab) -> Unit = { tab ->
        overlay = null
        if (tab.ordinal != pager.currentPage) enterKeys[tab.ordinal] = enterKeys[tab.ordinal] + 1
        scope.launch {
            pager.animateScrollToPage(tab.ordinal, animationSpec = tween(RabbitMotion.NAV, easing = RabbitMotion.ContentEase))
        }
    }
    val openSettings = { overlay = Overlay.SETTINGS }
    // A tapped reminder opens the Log Event sheet over whatever is showing.
    LaunchedEffect(logRequest) {
        if (logRequest != null) {
            overlay = null
            logOpen = true
        }
    }
    // Bumped by the Home glucose card's arrow: Insights scrolls to Glucose Trends once the pager arrives.
    var glucoseTrendsRequest by remember { mutableIntStateOf(0) }
    val openGlucoseTrends: () -> Unit = {
        selectTab(Tab.INSIGHTS)
        glucoseTrendsRequest++
    }

    // Health Connect permission requests from any screen go through HealthViewModel.
    val permissionLauncher = rememberLauncherForActivityResult(
        PermissionController.createRequestPermissionResultContract()
    ) { granted -> health.onPermissionResult(granted) }
    val permissionRequest = health.permissionRequest
    LaunchedEffect(permissionRequest) {
        if (permissionRequest != null) {
            try {
                permissionLauncher.launch(permissionRequest)
                health.onPermissionRequestLaunched()
            } catch (e: Exception) {
                health.onPermissionLaunchFailed(e)
            }
        }
    }

    // Refresh History and Insights when you land on them (Insights skips it if its figures are under a minute old).
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.distinctUntilChanged().collect { page ->
            when (Tab.entries[page]) {
                Tab.HISTORY -> history.refreshNow()
                Tab.INSIGHTS -> {
                    insights.refreshNow()
                    mealResponses.refresh(insights.state.range.days)
                    sessionExplorer.refresh(insights.state.range.days)
                }
                else -> Unit
            }
        }
    }

    // Glucose refreshes only while Today is what's on screen (pages stay composed, so this is tracked here).
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage == Tab.TODAY.ordinal && overlay == null }
            .distinctUntilChanged()
            .collect { home.setHomeVisible(it) }
    }

    // Back: Data & sync returns to Settings, Settings and Sources close, and the other tabs go to Today.
    // The Log Event sheet and the meal log screen (which steps back first) handle Back themselves.
    BackHandler(enabled = !logOpen && (overlay != null || pager.currentPage != 0)) {
        when (overlay) {
            Overlay.DATA -> overlay = Overlay.SETTINGS
            Overlay.SETTINGS, Overlay.SOURCES, Overlay.MEAL_LOG -> overlay = null
            null -> selectTab(Tab.TODAY)
        }
    }

    LogEventHost(open = logOpen, onClose = { logOpen = false; editingMeal = null }, onAdd = { draft ->
        home.addEvent(draft)
        // Drinks and activity are saved to Health Connect, which needs write access the first time.
        if (draft.type == EventType.WATER || draft.type == EventType.ACTIVITY) health.ensureWriteAccess()
    }, activeIllness = home.state.activeIllness,
        requestedType = logRequest ?: cardLogType, onRequestHandled = { onLogRequestHandled(); cardLogType = null },
        meals = meals, editingMeal = editingMeal,
        // The meal form's "Log from Snacks": Snacks is where ingredients and recipes are chosen and logged.
        onLogFromCatalogue = { logOpen = false; editingMeal = null; openMealLog(MealLogRequest.Draft) },
        recentMedications = home.state.recentMedications) {
        // A logged meal, from History or Recent Events: its recorded nutrition, with Edit and Delete.
        val detail = mealDetailId?.let(meals::meal)
        // Keep the last meal shown while the sheet slides away.
        var lastDetail by remember { mutableStateOf<MealEntry?>(null) }
        SideEffect { if (detail != null) lastDetail = detail }
        RabbitSheet(visible = detail != null && !logOpen, onDismiss = { mealDetailId = null }) {
            (detail ?: lastDetail)?.let { entry ->
                MealDetailSheet(
                    entry,
                    onClose = { mealDetailId = null },
                    // Quick entries are edited in the sheet; meals from foods or a saved meal on the log screen.
                    onEdit = {
                        mealDetailId = null
                        if (entry.method == MealMethod.QUICK) { editingMeal = entry; logOpen = true } else openMealLog(MealLogRequest.Edit(entry))
                    },
                    onDelete = { meals.deleteMeal(entry.id); mealDetailId = null },
                )
            }
        }
        val medication = medicationId?.let(home::medication)
        var lastMedication by remember { mutableStateOf<MedicationEvent?>(null) }
        SideEffect { if (medication != null) lastMedication = medication }
        RabbitSheet(visible = medication != null && !logOpen, onDismiss = { medicationId = null }) {
            (medication ?: lastMedication)?.let { event ->
                MedicationDetailSheet(event, onClose = { medicationId = null },
                    onDelete = { home.deleteMedication(event.id); medicationId = null })
            }
        }
        // Every screen but Sources shows the Connections button, which opens Sources.
        CompositionLocalProvider(LocalFooterHeight provides footerHeight, LocalOpenSources provides { overlay = Overlay.SOURCES }) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(RabbitColors.BackgroundPrimary),
            ) {
                // Every tab stays composed, so switching is instant and each keeps its scroll position.
                HorizontalPager(
                    state = pager,
                    modifier = Modifier.fillMaxSize(),
                    beyondViewportPageCount = Tab.entries.size - 1,
                    userScrollEnabled = overlay == null,
                    key = { it },
                ) { page ->
                    val today = home.state.today
                    CompositionLocalProvider(LocalPageEnterKey provides enterKeys[page]) {
                    when (Tab.entries[page]) {
                        Tab.TODAY -> HomeScreen(
                            state = home.state.copy(pumpEvents = pump.state.events, pumpDataUntil = pump.state.dataUntil),
                            onSelectWindow = home::selectWindow,
                            onConnect = health::syncNow,
                            connecting = health.busy,
                            onOpenGlucose = openGlucoseTrends,
                            onOpenSettings = openSettings,
                            onOpenHistory = { selectTab(Tab.HISTORY) },
                            onLogEvent = { logOpen = true },
                            onResolveIllness = home::resolveIllness,
                            onOpenMeal = openMeal,
                            onDismissIllness = home::dismissIllnessPrompt,
                            onOpenMedication = { medicationId = it },
                        )
                        Tab.HISTORY -> HistoryScreen(
                            history.state.copy(pump = pump.state.events, pumpDataUntil = pump.state.dataUntil),
                            onPreviousDay = history::previousDay,
                            onNextDay = history::nextDay,
                            onSelectDate = history::selectDate,
                            onSelectFilter = history::selectFilter,
                            onOpenMedication = { medicationId = it },
                            onOpenSettings = openSettings,
                            onOpenMeal = openMeal,
                        )
                        Tab.INSIGHTS -> InsightsScreen(
                            insights.state,
                            onSelectRange = { range ->
                                insights.selectRange(range)
                                mealResponses.refresh(range.days)
                                sessionExplorer.refresh(range.days)
                            },
                            mealResponses = mealResponses.state,
                            pump = pump.state,
                            sessionExplorer = sessionExplorer.state,
                            onSelectSession = sessionExplorer::selectSession,
                            onRefreshSessions = { sessionExplorer.refresh(insights.state.range.days, force = true) },
                            onSelectHeartRateWindow = insights::selectHeartRateWindow,
                            onOpenSettings = openSettings,
                            glucoseTrendsRequest = glucoseTrendsRequest,
                            onLogEvent = { type ->
                                cardLogType = type
                                logOpen = true
                            },
                        )
                        Tab.SNACKS -> CatalogueScreen(
                            meals, today, onOpenSettings = openSettings, onLog = openMealLog,
                            active = currentTab == Tab.SNACKS && overlay == null && !logOpen,
                        )
                    }
                    }
                }

                // Settings slides in from the right over the tabs, under the footer.
                AnimatedVisibility(
                    visible = overlay == Overlay.SETTINGS || overlay == Overlay.DATA,
                    enter = slideInHorizontally(PageSpec) { it },
                    exit = slideOutHorizontally(PageSpec) { it },
                ) {
                    // Settings is composed afresh each time it opens, so its content staggers in every time.
                    CompositionLocalProvider(LocalPageEnterKey provides 1) {
                        SettingsScreen(health, server, home.state.today, onOpenSyncDetails = { overlay = Overlay.DATA })
                    }
                }

                // Sources slides in the same way, from the Connections button (which it doesn't show itself).
                AnimatedVisibility(
                    visible = overlay == Overlay.SOURCES,
                    enter = slideInHorizontally(PageSpec) { it },
                    exit = slideOutHorizontally(PageSpec) { it },
                ) {
                    CompositionLocalProvider(LocalPageEnterKey provides 1, LocalOpenSources provides null) {
                        SourcesScreen(
                            today = home.state.today,
                            healthConnected = !home.state.needsHealthConnect,
                            connecting = health.busy,
                            onConnectHealth = health::syncNow,
                            onBack = { overlay = null },
                        )
                    }
                }

                // Logging an ingredient or recipe chosen in Snacks (or editing a meal logged that way). Back returns to it.
                AnimatedVisibility(
                    visible = overlay == Overlay.MEAL_LOG,
                    enter = slideInHorizontally(PageSpec) { it },
                    exit = slideOutHorizontally(PageSpec) { it },
                ) {
                    mealLog?.let { request ->
                        MealLogScreen(
                            meals,
                            home.state.today,
                            request,
                            onBack = { overlay = null },
                            onDone = { overlay = null },
                            active = overlay == Overlay.MEAL_LOG,
                        )
                    }
                }

                RabbitFooter(
                    selected = if (overlay == Overlay.SETTINGS) null else currentTab,
                    onSelect = selectTab,
                    modifier = Modifier.align(Alignment.BottomCenter),
                    onHeightChanged = { footerHeight = it },
                )

                // Data & sync is full screen, over the footer too.
                AnimatedVisibility(
                    visible = overlay == Overlay.DATA,
                    enter = slideInHorizontally(PageSpec) { it },
                    exit = slideOutHorizontally(PageSpec) { it },
                ) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(RabbitColors.BackgroundPrimary),
                    ) { DataScreen(health, onBack = { overlay = Overlay.SETTINGS }) }
                }
            }
        }
    }
}
