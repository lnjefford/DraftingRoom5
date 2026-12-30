package dev.draftingroom5

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.supervisorScope
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

internal val TodayBackground = Color(0xFF130F27)
internal val TodaySurface = Color(0xFF201A38)
internal val TodayBorder = Color(0xFF41365F)
internal val TodayCopper = Color(0xFFFFB778)
internal val TodayLavender = Color(0xFFCAB5FF)

@Composable
internal fun TodayTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MaterialTheme.colorScheme.copy(
            primary = TodayCopper,
            onPrimary = TodayBackground,
            secondary = TodayLavender,
            background = TodayBackground,
            onBackground = Color(0xFFF7F2FF),
            surface = TodaySurface,
            onSurface = Color(0xFFF7F2FF),
            surfaceVariant = TodaySurface,
            outlineVariant = TodayBorder,
        ),
        shapes = AppShapes,
        typography = AppTypography,
        content = content,
    )
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun TodayWorkspaceScreen(
    document: AppDocument,
    onSwitchWorkspace: (AppWorkspace) -> Unit,
    onStartWorkout: (DashboardSession) -> Unit = { onSwitchWorkspace(AppWorkspace.FITNESS) },
    onOpenGenealogyStories: () -> Unit = { onSwitchWorkspace(AppWorkspace.GENEALOGY) },
    backupStatus: AutomaticBackupStatus = AutomaticBackupStatus(),
    backupActionMessage: String? = null,
    onAutomaticBackupChange: (Boolean) -> Unit = {},
    onBackUpNow: () -> Unit = {},
    onRestoreLatest: () -> Unit = {},
    onOpenBackupSettings: () -> Unit = {},
    updatePresentation: UpdateSettingsPresentation = updateSettingsPresentation(AppUpdateStatus(), false, null, BuildConfig.VERSION_NAME),
    onUpdate: () -> Unit = {},
    previewWeather: TodayWeather? = null,
    previewMarketQuotes: Map<String, TodayMarketQuote> = emptyMap(),
    previewTeamSnapshots: Map<TodayTeam, TodayTeamSnapshot> = emptyMap(),
    previewDate: LocalDate? = null,
    previewNow: Instant? = null,
    previewMarketOpen: Boolean? = null,
    previewSettings: Boolean = false,
    previewScrollOffset: Int = 0,
    previewSettingsScrollOffset: Int = 0,
) {
    val context = LocalContext.current
    val locationPreferences = remember { TodayLocationPreferences(context) }
    val todayPreferences = remember { TodayPreferences(context) }
    val cache = remember { TodayCache(context) }
    var symbols by remember { mutableStateOf(todayPreferences.symbols()) }
    var teams by remember { mutableStateOf(todayPreferences.teams()) }
    var selectedCity by remember { mutableStateOf(locationPreferences.selectedCity()) }
    var weather by remember { mutableStateOf(previewWeather ?: if (previewDate == null) cache.loadWeather() else null) }
    var weatherMessage by remember { mutableStateOf<String?>(null) }
    var refreshSerial by remember { mutableIntStateOf(0) }
    var isRefreshing by remember { mutableStateOf(false) }
    var locationEditorOpen by rememberSaveable { mutableStateOf(false) }
    var settingsOpen by rememberSaveable { mutableStateOf(previewSettings) }
    var symbolsDraft by rememberSaveable { mutableStateOf(if (previewSettings) symbols.joinToString(", ") else "") }
    var symbolsError by remember { mutableStateOf<String?>(null) }
    var teamsDraft by remember { mutableStateOf(TodayTeam.entries.toList()) }
    var cityQuery by rememberSaveable { mutableStateOf("") }
    var cityError by remember { mutableStateOf<String?>(null) }
    var cityBusy by remember { mutableStateOf(false) }
    val locationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        refreshSerial++
    }
    val hasLocationPermission = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED || ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED

    var today by remember { mutableStateOf(previewDate ?: LocalDate.now()) }
    var now by remember { mutableStateOf(previewNow ?: Instant.now()) }
    LaunchedEffect(previewDate, previewNow) {
        if (previewDate == null && previewNow == null) {
            while (true) {
                today = LocalDate.now()
                now = Instant.now()
                delay(60_000)
            }
        }
    }
    var dailyFamilyStory by remember { mutableStateOf<dev.draftingroom5.genealogy.DailyFamilyStory?>(null) }
    LaunchedEffect(today, previewDate) {
        if (previewDate == null) {
            val gdb = dev.draftingroom5.genealogy.GenealogyDatabase.get(context)
            val existing = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    if (gdb.hasData()) gdb.getStoryForDate(today.toString()) else null
                }.getOrNull()
            }
            if (existing != null) {
                dailyFamilyStory = existing
            } else {
                val generated = runCatching {
                    val hasTree = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { gdb.hasData() }
                    if (hasTree) dev.draftingroom5.genealogy.GenealogyAiResearchEngine.generateDailyStory(context, gdb, today) else null
                }.getOrNull()
                if (generated != null) dailyFamilyStory = generated
            }
        }
    }

    var marketQuotes by remember {
        mutableStateOf(if (previewDate != null) previewMarketQuotes else cache.loadQuotes(symbols))
    }
    var marketLoading by remember { mutableStateOf(previewDate == null && marketQuotes.isEmpty()) }
    var teamSnapshots by remember {
        mutableStateOf(if (previewDate != null) previewTeamSnapshots else cache.loadTeams(teams))
    }
    var teamLoading by remember { mutableStateOf(previewDate == null && teamSnapshots.isEmpty()) }

    LaunchedEffect(selectedCity, symbols, teams, refreshSerial, hasLocationPermission, previewDate) {
        if (previewDate != null) return@LaunchedEffect
        while (true) {
            isRefreshing = true
            val fetchNow = Instant.now()
            val fetchDate = LocalDate.now()
            supervisorScope {
                val weatherJob = async {
                    val location = if (selectedCity == null) TodayWeatherSource.currentLocation(context) else null
                    val target = selectedCity ?: location?.let { TodayCity("Current location", it.latitude, it.longitude) }
                    if (target == null) {
                        weatherMessage = if (hasLocationPermission) "Location unavailable. Choose a city." else "Allow location or choose a city."
                    } else {
                        runCatching { TodayWeatherSource.fetch(target.latitude, target.longitude, target.name) }
                            .onSuccess {
                                weather = it
                                weatherMessage = null
                                cache.saveWeather(it)
                            }
                            .onFailure { weatherMessage = "Weather could not refresh." }
                    }
                }
                val marketJob = async {
                    val fetched = symbols.map { symbol ->
                        async { symbol to runCatching { TodayMarketSource.fetch(symbol) }.getOrNull() }
                    }.awaitAll()
                    val updated = marketQuotes.filterKeys { it in symbols }.toMutableMap()
                    fetched.forEach { (symbol, quote) -> if (quote != null) updated[symbol] = quote }
                    marketQuotes = updated
                    marketLoading = false
                    if (updated.isNotEmpty()) cache.saveQuotes(updated)
                }
                val teamsJob = async {
                    val fetched = teams.map { team ->
                        async { team to runCatching { TodayTeamSource.fetch(team, fetchDate, fetchNow) }.getOrNull() }
                    }.awaitAll()
                    val updated = teamSnapshots.filterKeys { it in teams }.toMutableMap()
                    fetched.forEach { (team, snap) -> if (snap != null) updated[team] = snap }
                    teamSnapshots = updated
                    teamLoading = false
                    if (updated.isNotEmpty()) cache.saveTeams(updated)
                }
                weatherJob.await()
                marketJob.await()
                teamsJob.await()
            }
            now = Instant.now()
            isRefreshing = false
            delay(15 * 60 * 1000L)
        }
    }

    LaunchedEffect(Unit) {
        if (previewDate != null) return@LaunchedEffect
        if (selectedCity == null && !hasLocationPermission && locationPreferences.shouldPromptForLocation()) {
            locationPreferences.markLocationPrompted()
            locationPermission.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
    }

    val workouts = remember(document, today) { dashboardSessions(document, today) }
    val week = remember(document, today) { todayWeek(document, today) }
    val primaryWorkout = remember(workouts) { primaryTodayWorkout(workouts) }
    val teamPriority = remember(teams, teamSnapshots, now) { prioritizeTodayTeams(teams, teamSnapshots, now) }
    val featuredGame = teamPriority.featured?.second?.featuredGame
    val hasLiveGame = featuredGame?.state == TodayGameState.LIVE
    val hasTodayGame = featuredGame != null && isGameToday(featuredGame, now, ZoneId.systemDefault())
    val marketOpen = previewMarketOpen ?: isUsMarketOpen(now)
    val orderedSections = remember(primaryWorkout, hasLiveGame, hasTodayGame, marketOpen) {
        prioritizeTodaySections(primaryWorkout, hasLiveGame, hasTodayGame, marketOpen)
    }

    val localHour = weather?.localHour ?: LocalDateTime.now().hour
    val daypart = daypartForHour(localHour)
    val kind = weather?.kind ?: TodayWeatherKind.UNKNOWN
    val scene = todaySceneResource(kind, daypart)

    BackHandler(settingsOpen || locationEditorOpen) {
        if (locationEditorOpen) { locationEditorOpen = false; cityError = null }
        else settingsOpen = false
    }
    LaunchedEffect(cityBusy) {
        if (cityBusy) {
            runCatching { TodayWeatherSource.findCity(cityQuery) }
                .onSuccess { city ->
                    if (city == null) cityError = "City not found. Try a more specific name."
                    else {
                        locationPreferences.setSelectedCity(city)
                        selectedCity = city
                        locationEditorOpen = false
                        cityQuery = ""
                    }
                }
                .onFailure { cityError = "City search unavailable. Try again later." }
            cityBusy = false
        }
    }

    WorkspaceDrawer(
        active = AppWorkspace.TODAY,
        onSelect = onSwitchWorkspace,
        updatePresentation = updatePresentation,
        onUpdate = onUpdate,
        backupStatus = backupStatus,
        backupActionMessage = backupActionMessage,
        onAutomaticBackupChange = onAutomaticBackupChange,
        onBackUpNow = onBackUpNow,
        onRestoreLatest = onRestoreLatest,
        onOpenBackupSettings = onOpenBackupSettings,
    ) { openDrawer ->
        Scaffold(
            modifier = Modifier.fillMaxSize().background(TodayBackground),
            containerColor = TodayBackground,
            topBar = {
                TopAppBar(
                    title = {
                        if (settingsOpen || locationEditorOpen) Text(if (locationEditorOpen) "Weather location" else "Today settings")
                        else BrandTitle("DraftingRoom5", onLogoClick = openDrawer, activeWorkspace = AppWorkspace.TODAY)
                    },
                    navigationIcon = {
                        if (settingsOpen || locationEditorOpen) IconButton(onClick = {
                            if (locationEditorOpen) { locationEditorOpen = false; cityError = null }
                            else settingsOpen = false
                        }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TodayLavender) }
                    },
                    actions = {
                        if (!settingsOpen && !locationEditorOpen) IconButton(onClick = {
                            symbolsDraft = symbols.joinToString(", ")
                            teamsDraft = teams
                            symbolsError = null
                            settingsOpen = true
                        }) {
                            Icon(Icons.Default.Settings, contentDescription = "Today settings", tint = TodayLavender)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = TodayBackground),
                )
            },
        ) { padding ->
            if (locationEditorOpen) Column(
                Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                Text("Choose the place shown in Today's weather scene.", color = TodayLavender)
                TodaySettingLabel("CURRENT SOURCE")
                Text(selectedCity?.name ?: "Current location", style = MaterialTheme.typography.headlineSmall)
                TextButton(onClick = {
                    locationPreferences.setSelectedCity(null)
                    selectedCity = null
                    locationEditorOpen = false
                    if (!hasLocationPermission) locationPermission.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
                    else refreshSerial++
                }) { Text("Use current location") }
                HorizontalDivider(color = TodayBorder)
                TodaySettingLabel("CHOOSE A CITY")
                TextField(value = cityQuery, onValueChange = { cityQuery = it }, label = { Text("City") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                cityError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Button(enabled = cityQuery.isNotBlank() && !cityBusy, onClick = {
                    cityBusy = true
                    cityError = null
                }) { Text(if (cityBusy) "Searching…" else "Save city") }
            } else if (settingsOpen) Column(
                Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState(initial = previewSettingsScrollOffset)).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(22.dp),
            ) {
                Text("Make this briefing yours", style = MaterialTheme.typography.headlineMedium)
                Text("Choose what appears when you open DraftingRoom5.", color = TodayLavender)
                TodaySettingLabel("WEATHER")
                Row(Modifier.fillMaxWidth().clickable { locationEditorOpen = true },
                    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column {
                        Text("Location", style = MaterialTheme.typography.titleMedium)
                        Text(selectedCity?.name ?: "Current location", color = TodayLavender)
                    }
                    Icon(Icons.Default.ChevronRight, contentDescription = "Change weather location", tint = TodayCopper)
                }
                HorizontalDivider(color = TodayBorder)
                TodaySettingLabel("STOCKS TO FOLLOW")
                TextField(value = symbolsDraft, onValueChange = { symbolsDraft = it },
                    label = { Text("Symbols, separated by commas") }, modifier = Modifier.fillMaxWidth())
                symbolsError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                val orderedSymbols = remember(symbolsDraft) { runCatching { parseSymbols(symbolsDraft) }.getOrNull() }
                if (orderedSymbols != null) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Drag the handle to set priority order", color = TodayLavender,
                        style = MaterialTheme.typography.bodySmall)
                    orderedSymbols.forEachIndexed { index, symbol ->
                        key(symbol) {
                            TodayReorderRow(symbol, index, orderedSymbols.size, onMove = { delta ->
                                val current = runCatching { parseSymbols(symbolsDraft) }.getOrNull() ?: return@TodayReorderRow false
                                val from = current.indexOf(symbol)
                                if (from !in current.indices || from + delta !in current.indices) false
                                else {
                                    symbolsDraft = moveTodayItem(current, from, delta).joinToString(", ")
                                    true
                                }
                            })
                        }
                    }
                }
                HorizontalDivider(color = TodayBorder)
                TodaySettingLabel("TEAMS TO FOLLOW")
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Drag the handle to set tie-breaker order", color = TodayLavender,
                        style = MaterialTheme.typography.bodySmall)
                    teamsDraft.forEachIndexed { index, team ->
                        key(team) {
                            TodayReorderRow(team.displayName, index, teamsDraft.size, onMove = { delta ->
                                val from = teamsDraft.indexOf(team)
                                if (from !in teamsDraft.indices || from + delta !in teamsDraft.indices) false
                                else {
                                    teamsDraft = moveTodayItem(teamsDraft, from, delta)
                                    true
                                }
                            }) {
                                Switch(checked = true, onCheckedChange = { teamsDraft = teamsDraft - team })
                            }
                        }
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TodayTeam.entries.filter { it !in teamsDraft }.forEach { team ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(team.displayName, modifier = Modifier.weight(1f).padding(end = 16.dp))
                            Switch(checked = false, onCheckedChange = { teamsDraft = teamsDraft + team })
                        }
                    }
                }
                Button(onClick = {
                    val parsed = runCatching { parseSymbols(symbolsDraft) }
                    if (parsed.isFailure) symbolsError = parsed.exceptionOrNull()?.message
                    else {
                        symbols = parsed.getOrThrow()
                        teams = teamsDraft
                        todayPreferences.setSymbols(symbols)
                        todayPreferences.setTeams(teams)
                        settingsOpen = false
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text("Save Today settings") }
                Spacer(Modifier.height(24.dp))
            } else PullToRefreshBox(
                isRefreshing = isRefreshing,
                onRefresh = { refreshSerial++ },
                modifier = Modifier.fillMaxSize().padding(padding).background(TodayBackground),
            ) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val compact = maxWidth < 360.dp || LocalDensity.current.fontScale >= 1.5f
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState(initial = previewScrollOffset))
                            .padding(horizontal = if (compact) 14.dp else 18.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                    ) {
                        TodayWeatherBanner(
                            kind = kind,
                            daypart = daypart,
                            scene = scene,
                            date = today,
                            weather = weather,
                            message = weatherMessage,
                            refreshing = isRefreshing,
                            onRefresh = { refreshSerial++ },
                        )
                        orderedSections.forEach { section ->
                            when (section) {
                                TodaySection.WORKOUT -> TodayWorkoutSpotlight(
                                    sessions = workouts,
                                    week = week,
                                    today = today,
                                    onStartWorkout = onStartWorkout,
                                    onOpenFitness = { onSwitchWorkspace(AppWorkspace.FITNESS) },
                                )
                                TodaySection.GAMES -> TodayTeamsEditorial(
                                    teams = teams,
                                    snapshots = teamSnapshots,
                                    loading = teamLoading,
                                    now = now,
                                    onOpen = { team -> context.openTodayLink(team.scheduleUrl) },
                                )
                                TodaySection.MARKETS -> TodayMarketsEditorial(
                                    symbols = symbols,
                                    quotes = marketQuotes,
                                    loadLogos = previewDate == null,
                                    loading = marketLoading,
                                    marketOpen = marketOpen,
                                    onOpen = { symbol -> context.openTodayLink(marketUrl(symbol)) },
                                )
                            }
                        }
                        TodayFamilyStoryCard(
                            story = dailyFamilyStory,
                            onOpenStories = onOpenGenealogyStories,
                        )
                        TodayOffseasonPill(
                            offseason = teamPriority.offseason,
                            onOpen = { team -> context.openTodayLink(team.scheduleUrl) },
                        )
                        TodayAttributionFooter(
                            onOpenWeatherSource = { context.openTodayLink("https://open-meteo.com/") },
                            onOpenLogosSource = { context.openTodayLink("https://www.allinvestview.com/tools/ticker-logos/") },
                        )
                        Spacer(Modifier.height(12.dp))
                    }
                }
            }
        }
    }
}

private fun android.content.Context.openTodayLink(url: String) {
    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}

@Composable
private fun TodaySettingLabel(text: String) {
    Text(text, color = TodayCopper, style = MaterialTheme.typography.labelLarge, letterSpacing = 2.sp)
}
