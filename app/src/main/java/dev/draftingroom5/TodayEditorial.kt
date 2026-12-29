package dev.draftingroom5

import android.animation.ValueAnimator
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Grain
import androidx.compose.material.icons.filled.NightsStay
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Thunderstorm
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

private val TodayText = Color(0xFFF7F2FF)
private val TodayMint = Color(0xFF55DFB7)
private val TodayCoral = Color(0xFFFF8F90)
private val TodaySkyBlue = Color(0xFF8FB9FF)
private val TodayCardSurface = Color(0xE61F1938)
private val TodaySpotlightTop = Color(0xFF2B2250)
private val TodaySpotlightBottom = Color(0xFF1A1433)
private val TodaySpotlightRim = Color(0xFF6E5FA8)

@Composable
internal fun TodaySectionHeader(
    title: String,
    accentColor: Color = TodayCopper,
    badge: String? = null,
    badgeColor: Color = accentColor,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.weight(1f),
        ) {
            Text(
                text = title,
                color = TodayLavender,
                style = MaterialTheme.typography.labelMedium,
                letterSpacing = 1.6.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (badge != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(badgeColor))
                    Text(
                        text = badge,
                        color = badgeColor,
                        style = MaterialTheme.typography.labelSmall,
                        letterSpacing = 1.1.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            } else {
                Box(Modifier.width(18.dp).height(2.5.dp).clip(CircleShape).background(accentColor))
            }
        }
        if (actionLabel != null && onAction != null) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .clickable(onClick = onAction)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(actionLabel, color = TodayCopper, style = MaterialTheme.typography.labelSmall)
                Icon(Icons.Default.ChevronRight, contentDescription = null, tint = TodayCopper, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
internal fun TodayWeatherBanner(
    kind: TodayWeatherKind,
    daypart: TodayDaypart,
    scene: Int,
    date: LocalDate,
    weather: TodayWeather?,
    message: String?,
    refreshing: Boolean,
    onRefresh: () -> Unit,
) {
    val locale = LocalConfiguration.current.locales[0]
    val motion = remember { ValueAnimator.areAnimatorsEnabled() }
    val largeText = LocalDensity.current.fontScale >= 1.5f
    val shape = RoundedCornerShape(22.dp)
    val dateLabel = date.format(DateTimeFormatter.ofPattern("EEEE, MMM d", locale)).uppercase(locale)
    val locationLabel = weather?.location?.uppercase(locale)
    val eyebrow = if (locationLabel != null) "$dateLabel  ·  $locationLabel" else dateLabel

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(TodaySurface)
            .border(1.dp, TodayBorder.copy(alpha = 0.9f), shape),
    ) {
        if (motion) {
            Crossfade(scene, animationSpec = tween(900), label = "Today weather scene", modifier = Modifier.matchParentSize()) { selected ->
                Image(painterResource(selected), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        } else {
            Image(painterResource(scene), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
        }
        Box(
            Modifier.matchParentSize().background(
                Brush.horizontalGradient(
                    0f to TodayBackground.copy(alpha = 0.88f),
                    0.55f to TodayBackground.copy(alpha = 0.62f),
                    1f to TodayBackground.copy(alpha = 0.32f),
                ),
            ),
        )
        Box(
            Modifier.matchParentSize().background(
                Brush.verticalGradient(
                    0f to TodayBackground.copy(alpha = 0.25f),
                    0.55f to TodayBackground.copy(alpha = 0.35f),
                    1f to TodayBackground.copy(alpha = 0.88f),
                ),
            ),
        )
        if (motion) Box(Modifier.matchParentSize()) { TodayAmbientMotion(kind, seasonForDate(date)) }

        Column(Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(start = 18.dp, end = 10.dp, top = 12.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = eyebrow,
                        color = TodayLavender,
                        style = MaterialTheme.typography.labelSmall,
                        letterSpacing = 1.3.sp,
                        maxLines = if (largeText) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onRefresh, modifier = Modifier.size(38.dp)) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = if (refreshing) "Refreshing Today" else "Refresh Today",
                            tint = TodayText.copy(alpha = if (refreshing) 0.55f else 0.9f),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = weatherVectorIcon(kind, daypart),
                        contentDescription = weatherConditionLabel(kind),
                        tint = weatherIconTint(kind),
                        modifier = Modifier.size(30.dp),
                    )
                    Text(
                        text = weather?.let { "${it.temperatureF}°" } ?: "—",
                        color = TodayText,
                        style = MaterialTheme.typography.displaySmall,
                    )
                }
                val summaryLine = when {
                    weather != null -> {
                        val range = if (weather.highF != null && weather.lowF != null) "H ${weather.highF}° · L ${weather.lowF}°" else null
                        val outlook = weatherForecastSummary(weather)
                        listOfNotNull(range, outlook).joinToString("  ·  ")
                    }
                    message != null -> message
                    else -> "Loading weather…"
                }
                Text(
                    text = summaryLine,
                    color = TodayText.copy(alpha = 0.88f),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = if (largeText) 3 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (weather != null && weather.hourly.isNotEmpty()) {
                HorizontalDivider(color = TodayBorder.copy(alpha = 0.65f))
                val slots = listOf(Triple("Now", weather.temperatureF, weather.kind)) +
                    weather.hourly.take(3).map { Triple(formatCompactHour(it.hour), it.temperatureF, it.kind) }
                if (largeText) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(TodayBackground.copy(alpha = 0.45f))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        slots.chunked(2).forEach { pair ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                                pair.forEach { (label, temp, slotKind) ->
                                    WeatherHourlySlot(label, temp, slotKind, daypart, Modifier.weight(1f))
                                }
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(TodayBackground.copy(alpha = 0.45f))
                            .padding(horizontal = 8.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        slots.forEachIndexed { index, (label, temp, slotKind) ->
                            WeatherHourlySlot(label, temp, slotKind, daypart, Modifier.weight(1f))
                            if (index < slots.lastIndex) {
                                Box(Modifier.width(1.dp).height(26.dp).background(TodayBorder.copy(alpha = 0.55f)))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WeatherHourlySlot(
    label: String,
    tempF: Int,
    kind: TodayWeatherKind,
    daypart: TodayDaypart,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(label, color = TodayLavender, style = MaterialTheme.typography.labelSmall, maxLines = 1)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(
                imageVector = weatherVectorIcon(kind, daypart),
                contentDescription = null,
                tint = weatherIconTint(kind),
                modifier = Modifier.size(14.dp),
            )
            Text("$tempF°", color = TodayText, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

private fun weatherVectorIcon(kind: TodayWeatherKind, daypart: TodayDaypart): ImageVector = when (kind) {
    TodayWeatherKind.CLEAR -> if (daypart == TodayDaypart.NIGHT) Icons.Default.NightsStay else Icons.Default.WbSunny
    TodayWeatherKind.CLOUDY, TodayWeatherKind.UNKNOWN -> Icons.Default.Cloud
    TodayWeatherKind.RAIN -> Icons.Default.Grain
    TodayWeatherKind.SNOW -> Icons.Default.AcUnit
    TodayWeatherKind.STORM -> Icons.Default.Thunderstorm
}

private fun weatherIconTint(kind: TodayWeatherKind): Color = when (kind) {
    TodayWeatherKind.CLEAR -> TodayCopper
    TodayWeatherKind.RAIN, TodayWeatherKind.SNOW -> TodaySkyBlue
    TodayWeatherKind.STORM -> TodayCoral
    TodayWeatherKind.CLOUDY, TodayWeatherKind.UNKNOWN -> TodayText.copy(alpha = 0.9f)
}

@Composable
internal fun TodayWorkoutSpotlight(
    sessions: List<DashboardSession>,
    week: List<TodayWeekDay>,
    today: LocalDate,
    onStartWorkout: (DashboardSession) -> Unit,
    onOpenFitness: () -> Unit,
) {
    val primary = primaryTodayWorkout(sessions)
    val isPendingOrActive = primary != null && primary.action != SessionAction.DONE
    if (isPendingOrActive) {
        TodayWorkoutHeroCard(primary!!, sessions.size, week, today, onStartWorkout, onOpenFitness)
    } else {
        TodayWorkoutQuietCard(primary, week, today, onOpenFitness)
    }
}

@Composable
private fun TodayWorkoutHeroCard(
    primary: DashboardSession,
    totalTodayCount: Int,
    week: List<TodayWeekDay>,
    today: LocalDate,
    onStartWorkout: (DashboardSession) -> Unit,
    onOpenFitness: () -> Unit,
) {
    val largeText = LocalDensity.current.fontScale >= 1.5f
    val shape = RoundedCornerShape(22.dp)
    val isResume = primary.action == SessionAction.RESUME
    val eyebrowColor = if (isResume) TodayMint else TodayCopper
    val eyebrow = if (isResume) "IN PROGRESS  ·  WORKOUT" else "UP NEXT  ·  WORKOUT"
    val subtitle = primary.progressLabel ?: when (primary.routine.execution) {
        RoutineExecution.GUIDED -> {
            val count = primary.routine.exercises.size
            "Scheduled today  ·  $count ${if (count == 1) "exercise" else "exercises"}"
        }
        RoutineExecution.RUN -> "Scheduled today  ·  Timed run"
        RoutineExecution.LINKED_APP -> "Scheduled today  ·  ${linkedAppDisplayName(primary.routine.appLink?.packageName.orEmpty())}"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Brush.verticalGradient(listOf(TodaySpotlightTop, TodaySpotlightBottom)))
            .border(
                width = 1.5.dp,
                brush = Brush.linearGradient(listOf(TodaySpotlightRim, TodayCopper.copy(alpha = 0.5f), TodayBorder)),
                shape = shape,
            )
            .clickable(onClick = onOpenFitness)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = eyebrow,
                    color = eyebrowColor,
                    style = MaterialTheme.typography.labelSmall,
                    letterSpacing = 1.4.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = primary.routine.name,
                    color = TodayText,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    color = TodayLavender,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = { onStartWorkout(primary) },
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isResume) TodayMint else TodayCopper,
                            contentColor = TodayBackground,
                        ),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                    ) {
                        Text(primary.actionLabel, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                    if (totalTodayCount > 1 && !largeText) {
                        Text(
                            text = "+${totalTodayCount - 1} more",
                            color = TodaySkyBlue,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .clickable(onClick = onOpenFitness)
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                        )
                    }
                }
                if (totalTodayCount > 1 && largeText) {
                    Text(
                        text = "+${totalTodayCount - 1} more in Fitness",
                        color = TodaySkyBlue,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.clickable(onClick = onOpenFitness),
                    )
                }
            }
            if (!largeText) {
                val artworkRes = RoutineArtworkCatalog.resolve(primary.routine.artworkId).pickerAsset
                Box(
                    modifier = Modifier
                        .size(76.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(TodayBackground.copy(alpha = 0.5f))
                        .border(1.dp, TodaySpotlightRim.copy(alpha = 0.55f), RoundedCornerShape(18.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painter = painterResource(artworkRes),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        HorizontalDivider(color = TodayBorder.copy(alpha = 0.6f))
        TodayWeekDotStrip(week, today)
    }
}

@Composable
private fun TodayWorkoutQuietCard(
    primary: DashboardSession?,
    week: List<TodayWeekDay>,
    today: LocalDate,
    onOpenFitness: () -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    val completed = primary?.action == SessionAction.DONE
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(TodayCardSurface)
            .border(1.dp, TodayBorder.copy(alpha = 0.7f), shape)
            .clickable(onClick = onOpenFitness)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (completed) {
                Icon(Icons.Default.CheckCircle, contentDescription = null, tint = TodayMint, modifier = Modifier.size(20.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = if (completed) "Today's workout complete" else "Open training day",
                    color = TodayText,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (completed) primary!!.routine.name else "No sessions scheduled today",
                    color = TodayLavender,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(Icons.Default.ChevronRight, contentDescription = "Open Fitness", tint = TodayCopper, modifier = Modifier.size(20.dp))
        }
        TodayWeekDotStrip(week, today)
    }
}

@Composable
private fun TodayWeekDotStrip(week: List<TodayWeekDay>, today: LocalDate) {
    val done = week.sumOf { it.completed }
    val planned = week.sumOf { it.planned }
    val locale = LocalConfiguration.current.locales[0]
    val largeText = LocalDensity.current.fontScale >= 1.5f
    if (largeText) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("$done / $planned this week", color = TodayLavender, style = MaterialTheme.typography.labelSmall)
            WeekDotsRow(week, today, locale)
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("$done / $planned this week", color = TodayLavender, style = MaterialTheme.typography.labelSmall)
            WeekDotsRow(week, today, locale)
        }
    }
}

@Composable
private fun WeekDotsRow(week: List<TodayWeekDay>, today: LocalDate, locale: Locale) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        week.forEach { day ->
            val isToday = day.date == today
            val isComplete = day.planned > 0 && day.completed >= day.planned
            val isPartial = day.completed > 0 && day.completed < day.planned
            val dotColor = when {
                isComplete -> TodayMint
                isPartial -> TodaySkyBlue
                day.planned > 0 -> TodayBorder
                else -> TodayBorder.copy(alpha = 0.45f)
            }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.semantics {
                    contentDescription = "${day.date.dayOfWeek}, ${day.completed} of ${day.planned} workouts complete"
                },
            ) {
                Box(
                    modifier = Modifier
                        .size(if (isToday) 11.dp else 9.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                        .then(if (isToday) Modifier.border(1.5.dp, TodayCopper, CircleShape) else Modifier),
                )
                Text(
                    text = day.date.dayOfWeek.getDisplayName(TextStyle.NARROW, locale),
                    color = if (isToday) TodayCopper else TodayLavender.copy(alpha = 0.75f),
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 10.sp,
                    fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal,
                )
            }
        }
    }
}

@Composable
internal fun TodayTeamsEditorial(
    teams: List<TodayTeam>,
    snapshots: Map<TodayTeam, TodayTeamSnapshot>,
    loading: Boolean = false,
    now: Instant = Instant.now(),
    onOpen: (TodayTeam) -> Unit,
) {
    val priority = remember(teams, snapshots, now) { prioritizeTodayTeams(teams, snapshots, now) }
    val featured = priority.featured
    val featuredGame = featured?.second?.featuredGame
    val isLive = featuredGame?.state == TodayGameState.LIVE
    val isToday = featuredGame != null && isGameToday(featuredGame, now, ZoneId.systemDefault())
    val headerTitle = if (isLive || isToday) "GAME DAY" else "UPCOMING GAMES"

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TodaySectionHeader(
            title = headerTitle,
            accentColor = if (isLive) TodayMint else TodayCopper,
            badge = if (isLive) "LIVE" else null,
            badgeColor = TodayMint,
        )
        when {
            teams.isEmpty() -> {
                Text("Choose teams in Today settings", color = TodayLavender, style = MaterialTheme.typography.bodySmall)
            }
            featured == null && loading -> {
                Text("Loading schedules…", color = TodayLavender, style = MaterialTheme.typography.bodySmall)
            }
            featured != null -> {
                val shape = RoundedCornerShape(20.dp)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(TodayCardSurface)
                        .border(
                            width = if (isLive) 1.5.dp else 1.dp,
                            color = if (isLive) TodayMint.copy(alpha = 0.65f) else TodayBorder.copy(alpha = 0.8f),
                            shape = shape,
                        ),
                ) {
                    TodayFeaturedGameRow(featured.first, featured.second, now) { onOpen(featured.first) }
                    priority.upcoming.forEach { (team, snap) ->
                        HorizontalDivider(color = TodayBorder.copy(alpha = 0.55f), modifier = Modifier.padding(horizontal = 14.dp))
                        TodayCompactGameRow(team, snap, now) { onOpen(team) }
                    }
                }
            }
            else -> {
                Text("No upcoming games posted right now", color = TodayLavender, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun TodayFeaturedGameRow(
    team: TodayTeam,
    snapshot: TodayTeamSnapshot,
    now: Instant,
    onOpen: () -> Unit,
) {
    val game = snapshot.featuredGame ?: return
    val locale = LocalConfiguration.current.locales[0]
    val zone = ZoneId.systemDefault()
    val localStart = game.startsAt.atZone(zone)
    val today = now.atZone(zone).toLocalDate()
    val isTodayGame = localStart.toLocalDate() == today
    val showScore = (game.state == TodayGameState.LIVE || game.state == TodayGameState.POST) &&
        game.teamScore != null && game.opponentScore != null
    val opponentMark = game.opponentAbbreviation ?: game.opponent.take(3).uppercase(Locale.ROOT)

    val pillText = when (game.state) {
        TodayGameState.LIVE -> "LIVE" + (game.statusDetail?.let { " · ${it.uppercase(locale)}" }.orEmpty())
        TodayGameState.POST -> (game.statusDetail ?: "FINAL").uppercase(locale)
        TodayGameState.PRE -> {
            val dayPart = if (isTodayGame) "TODAY" else localStart.format(DateTimeFormatter.ofPattern("EEE, MMM d", locale)).uppercase(locale)
            val timePart = if (game.timeConfirmed) localStart.format(DateTimeFormatter.ofPattern("h:mm a", locale)) else "TBD"
            "$dayPart · $timePart"
        }
    }
    val pillBg = when {
        game.state == TodayGameState.LIVE -> TodayMint
        isTodayGame && game.state == TodayGameState.PRE -> TodayCopper.copy(alpha = 0.2f)
        else -> TodaySurface
    }
    val pillFg = when {
        game.state == TodayGameState.LIVE -> TodayBackground
        isTodayGame && game.state == TodayGameState.PRE -> TodayCopper
        else -> TodayLavender
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(pillBg)
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (game.state == TodayGameState.LIVE) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(TodayBackground))
            }
            Text(
                text = pillText,
                color = pillFg,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            TodayTeamBadge(team, sizeDp = 44)
            Column(
                modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                if (showScore) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(team.shortMark, color = TodayLavender, style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "${game.teamScore}  —  ${game.opponentScore}",
                            color = TodayText,
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(opponentMark, color = TodayLavender, style = MaterialTheme.typography.titleMedium)
                    }
                } else {
                    Text(
                        text = "${team.shortDisplayName} ${if (game.home) "vs" else "@"} ${game.opponent}",
                        color = TodayText,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                snapshot.record?.let { rec ->
                    Text(
                        text = "${team.displayName} ($rec)",
                        color = TodayLavender,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            TodayOpponentLogo(game.opponentLogo, opponentMark, sizeDp = 44)
        }
    }
}

@Composable
private fun TodayCompactGameRow(
    team: TodayTeam,
    snapshot: TodayTeamSnapshot,
    now: Instant,
    onOpen: () -> Unit,
) {
    val game = snapshot.featuredGame ?: return
    val locale = LocalConfiguration.current.locales[0]
    val zone = ZoneId.systemDefault()
    val localStart = game.startsAt.atZone(zone)
    val today = now.atZone(zone).toLocalDate()
    val largeText = LocalDensity.current.fontScale >= 1.5f
    val opponentMark = game.opponentAbbreviation ?: game.opponent.take(2).uppercase(Locale.ROOT)
    val matchup = "${team.shortDisplayName} ${if (game.home) "vs" else "@"} ${game.opponent}"
    val whenText = when (game.state) {
        TodayGameState.LIVE -> "LIVE ${game.teamScore ?: ""}-${game.opponentScore ?: ""}".trim()
        TodayGameState.POST -> "Final ${game.teamScore ?: ""}-${game.opponentScore ?: ""}".trim()
        TodayGameState.PRE -> {
            val day = if (localStart.toLocalDate() == today) "Today" else localStart.format(DateTimeFormatter.ofPattern("EEE", locale))
            val time = if (game.timeConfirmed) localStart.format(DateTimeFormatter.ofPattern("h:mm a", locale)) else "TBD"
            "$day $time"
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClick = onOpen)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        TodayTeamBadge(team, sizeDp = 26)
        if (largeText) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(matchup, color = TodayText, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(whenText, color = if (game.state == TodayGameState.LIVE) TodayMint else TodayCopper, style = MaterialTheme.typography.labelSmall)
            }
        } else {
            Text(
                text = matchup,
                color = TodayText,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = whenText,
                color = if (game.state == TodayGameState.LIVE) TodayMint else TodayLavender,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
            )
        }
        TodayOpponentLogo(game.opponentLogo, opponentMark, sizeDp = 24)
    }
}

@Composable
internal fun TodayOffseasonPill(
    offseason: List<Pair<TodayTeam, TodayTeamSnapshot>>,
    onOpen: (TodayTeam) -> Unit,
) {
    if (offseason.isEmpty()) return
    var expanded by rememberSaveable { mutableStateOf(false) }
    val count = offseason.size
    val label = if (expanded) "Hide offseason teams"
    else "$count offseason ${if (count == 1) "team" else "teams"} hidden  ·  Show"

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(TodaySurface.copy(alpha = 0.8f))
                .border(1.dp, TodayBorder.copy(alpha = 0.7f), RoundedCornerShape(999.dp))
                .clickable(role = Role.Button) { expanded = !expanded }
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(label, color = TodayLavender, style = MaterialTheme.typography.labelSmall)
        }
        if (expanded) {
            val shape = RoundedCornerShape(16.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(TodayCardSurface.copy(alpha = 0.7f))
                    .border(1.dp, TodayBorder.copy(alpha = 0.5f), shape),
            ) {
                offseason.forEachIndexed { index, (team, snap) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpen(team) }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        TodayTeamBadge(team, sizeDp = 24)
                        Text(team.displayName, color = TodayText, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        Text(snap.record ?: "Offseason", color = TodayLavender.copy(alpha = 0.8f), style = MaterialTheme.typography.labelSmall)
                    }
                    if (index < offseason.lastIndex) {
                        HorizontalDivider(color = TodayBorder.copy(alpha = 0.4f), modifier = Modifier.padding(horizontal = 14.dp))
                    }
                }
            }
        }
    }
}

@Composable
internal fun TodayMarketsEditorial(
    symbols: List<String>,
    quotes: Map<String, TodayMarketQuote>,
    loadLogos: Boolean = false,
    loading: Boolean = false,
    marketOpen: Boolean = isUsMarketOpen(),
    onOpen: (String) -> Unit,
) {
    val largeText = LocalDensity.current.fontScale >= 1.5f
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TodaySectionHeader(
            title = "MARKETS",
            accentColor = if (marketOpen) TodayMint else TodayLavender,
            badge = if (marketOpen) "OPEN" else "CLOSED",
            badgeColor = if (marketOpen) TodayMint else TodayLavender.copy(alpha = 0.75f),
        )
        if (largeText) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                symbols.forEach { symbol ->
                    TodayMarketGridCard(symbol, quotes[symbol], loadLogos, loading, Modifier.fillMaxWidth()) { onOpen(symbol) }
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                symbols.chunked(2).forEach { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        pair.forEach { symbol ->
                            TodayMarketGridCard(symbol, quotes[symbol], loadLogos, loading, Modifier.weight(1f)) { onOpen(symbol) }
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun TodayMarketGridCard(
    symbol: String,
    quote: TodayMarketQuote?,
    loadLogos: Boolean,
    loading: Boolean,
    modifier: Modifier = Modifier,
    onOpen: () -> Unit,
) {
    val locale = LocalConfiguration.current.locales[0]
    val change = quote?.changePercent
    val trendColor = if (change == null || change >= 0.0) TodayMint else TodayCoral
    val shape = RoundedCornerShape(18.dp)
    val label = if (symbol.startsWith("^")) marketDisplayName(symbol, quote) else symbol

    Column(
        modifier = modifier
            .clip(shape)
            .background(TodayCardSurface)
            .border(1.dp, TodayBorder.copy(alpha = 0.75f), shape)
            .clickable(onClick = onOpen)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TodayStockLogo(symbol, loadLogos)
            Text(
                text = label,
                color = TodayLavender,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        Text(
            text = quote?.let { marketPriceText(it, locale) } ?: if (loading) "Loading…" else "—",
            color = TodayText,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = change?.let { String.format(locale, "%+.2f%%", it) } ?: if (loading) "1D" else "Unavailable",
                color = if (change == null) TodayLavender else trendColor,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
            if (quote != null && quote.points.size >= 2) {
                TodayMarketSparkline(quote.points, trendColor, Modifier.weight(1f).height(30.dp))
            }
        }
    }
}

private fun marketPriceText(quote: TodayMarketQuote, locale: Locale): String {
    val decimals = if (quote.symbol.startsWith("^") && quote.price >= 1000.0) 0 else 2
    val value = String.format(locale, "%,.${decimals}f", quote.price)
    return if (quote.symbol.startsWith("^")) value else when (quote.currency) {
        "USD" -> "\$$value"
        "EUR" -> "€$value"
        "GBP" -> "£$value"
        else -> "${quote.currency} $value".trim()
    }
}

@Composable
private fun TodayStockLogo(symbol: String, loadLogos: Boolean) {
    val image by produceState<android.graphics.Bitmap?>(initialValue = null, symbol, loadLogos) {
        value = if (loadLogos) runCatching { TodayMarketLogoSource.fetch(symbol) }.getOrNull() else null
    }
    Box(
        Modifier.size(24.dp).clip(RoundedCornerShape(7.dp)).background(Color.White),
        contentAlignment = Alignment.Center,
    ) {
        when {
            image != null -> Image(image!!.asImageBitmap(), contentDescription = "$symbol logo", modifier = Modifier.size(20.dp))
            symbol == "AAPL" -> Image(painterResource(R.drawable.today_logo_apple), contentDescription = "Apple logo", modifier = Modifier.size(18.dp))
            else -> Text(
                symbol.trimStart('^').take(2),
                color = TodayBackground,
                style = MaterialTheme.typography.labelSmall,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun TodayMarketSparkline(points: List<Double>, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.semantics { contentDescription = "Five day price trend" }) {
        val low = points.minOrNull() ?: return@Canvas
        val high = points.maxOrNull() ?: return@Canvas
        val range = (high - low).takeIf { it > 0.0 } ?: 1.0
        val line = Path()
        val fill = Path()
        points.forEachIndexed { index, value ->
            val x = size.width * index / (points.size - 1)
            val y = size.height * (0.86f - ((value - low) / range).toFloat() * 0.72f)
            if (index == 0) {
                line.moveTo(x, y)
                fill.moveTo(x, size.height)
                fill.lineTo(x, y)
            } else {
                line.lineTo(x, y)
                fill.lineTo(x, y)
            }
        }
        fill.lineTo(size.width, size.height)
        fill.close()
        drawPath(
            path = fill,
            brush = Brush.verticalGradient(listOf(color.copy(alpha = 0.28f), Color.Transparent)),
        )
        drawPath(
            path = line,
            color = color,
            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

@Composable
internal fun TodayAttributionFooter(
    onOpenWeatherSource: () -> Unit,
    onOpenLogosSource: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "Open-Meteo",
            color = TodayLavender.copy(alpha = 0.65f),
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.clickable(onClick = onOpenWeatherSource),
        )
        Text("  ·  ESPN  ·  Yahoo Finance  ·  ", color = TodayLavender.copy(alpha = 0.45f), style = MaterialTheme.typography.labelSmall)
        Text(
            text = "AllInvestView ↗",
            color = TodayLavender.copy(alpha = 0.65f),
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.clickable(onClick = onOpenLogosSource),
        )
    }
}

@Composable
private fun TodayTeamBadge(team: TodayTeam, sizeDp: Int) {
    Box(
        Modifier.size(sizeDp.dp).clip(RoundedCornerShape((sizeDp / 4).dp)).background(Color.White),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painterResource(team.logoResource),
            contentDescription = "${team.displayName} logo",
            modifier = Modifier.size((sizeDp - 4).dp),
        )
    }
}

@Composable
private fun TodayOpponentLogo(url: String?, fallback: String, sizeDp: Int = 27) {
    val bitmap by produceState<android.graphics.Bitmap?>(initialValue = null, url) {
        value = if (url == null) null else runCatching { TodayTeamSource.logo(url) }.getOrNull()
    }
    Box(
        Modifier.size(sizeDp.dp).clip(RoundedCornerShape((sizeDp / 4).dp)).background(Color.White),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(bitmap!!.asImageBitmap(), contentDescription = null, modifier = Modifier.size((sizeDp - 4).dp))
        } else {
            Text(
                fallback.take(3).uppercase(Locale.ROOT),
                color = TodayBackground,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

private val TodayTeam.logoResource: Int get() = when (this) {
    TodayTeam.BREWERS -> R.drawable.today_team_brewers
    TodayTeam.PACKERS -> R.drawable.today_team_packers
    TodayTeam.INDIANA_FOOTBALL, TodayTeam.INDIANA_BASKETBALL -> R.drawable.today_team_indiana
    TodayTeam.WISCONSIN_FOOTBALL, TodayTeam.WISCONSIN_BASKETBALL -> R.drawable.today_team_wisconsin
}

internal val TodayTeam.shortMark: String get() = when (this) {
    TodayTeam.BREWERS -> "MIL"
    TodayTeam.PACKERS -> "GB"
    TodayTeam.INDIANA_FOOTBALL, TodayTeam.INDIANA_BASKETBALL -> "IU"
    TodayTeam.WISCONSIN_FOOTBALL, TodayTeam.WISCONSIN_BASKETBALL -> "WI"
}

@Composable
internal fun TodayOnThisDayCard(
    milestones: List<dev.draftingroom5.genealogy.OnThisDayMilestone>,
    onOpenGenealogy: () -> Unit,
) {
    if (milestones.isEmpty()) return
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(TodayCardSurface.copy(alpha = 0.85f))
            .border(1.dp, TodayBorder.copy(alpha = 0.65f), shape)
            .clickable(onClick = onOpenGenealogy)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(TodayCopper))
                Text(
                    text = "ON THIS DAY IN YOUR TREE",
                    color = TodayLavender,
                    style = MaterialTheme.typography.labelSmall,
                    letterSpacing = 1.3.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Icon(Icons.Default.ChevronRight, contentDescription = "Open Genealogy", tint = TodayCopper, modifier = Modifier.size(18.dp))
        }
        milestones.take(2).forEachIndexed { idx, item ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(item.title, color = TodayText, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(item.subtitle, color = TodayLavender.copy(alpha = 0.85f), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                item.relationshipLabel?.let { rel ->
                    Text(rel, color = TodayCopper, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (idx < milestones.take(2).lastIndex) HorizontalDivider(color = TodayBorder.copy(alpha = 0.4f))
        }
    }
}

private val TodayTeam.shortDisplayName: String get() = when (this) {
    TodayTeam.BREWERS -> "Brewers"
    TodayTeam.PACKERS -> "Packers"
    TodayTeam.INDIANA_FOOTBALL -> "Indiana FB"
    TodayTeam.INDIANA_BASKETBALL -> "Indiana MBB"
    TodayTeam.WISCONSIN_FOOTBALL -> "Wisconsin FB"
    TodayTeam.WISCONSIN_BASKETBALL -> "Wisconsin MBB"
}
