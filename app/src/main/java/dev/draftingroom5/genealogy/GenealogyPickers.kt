package dev.draftingroom5.genealogy

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.Locale

internal enum class GedcomDateQualifier(val token: String, val label: String) {
    EXACT("", "Exact"),
    ABOUT("ABT", "About"),
    BEFORE("BEF", "Before"),
    AFTER("AFT", "After"),
}

internal data class StructuredGedcomDate(
    val qualifier: GedcomDateQualifier = GedcomDateQualifier.EXACT,
    val year: Int? = null,
    val month: Int? = null,
    val day: Int? = null,
)

private val GEDCOM_MONTH_LABELS = listOf(
    "JAN", "FEB", "MAR", "APR", "MAY", "JUN",
    "JUL", "AUG", "SEP", "OCT", "NOV", "DEC",
)

internal fun daysInGenealogyMonth(year: Int?, month: Int): Int {
    val safeYear = (year ?: 2000).coerceIn(1, 9999)
    val safeMonth = month.coerceIn(1, 12)
    return YearMonth.of(safeYear, safeMonth).lengthOfMonth()
}

internal fun parseStructuredGedcomDate(raw: String?): StructuredGedcomDate {
    val clean = raw?.trim().orEmpty()
    if (clean.isEmpty()) return StructuredGedcomDate()
    val upper = clean.uppercase(Locale.ROOT)
    val qualifier = when {
        upper.startsWith("ABT") || upper.startsWith("EST") || upper.startsWith("CAL") || upper.startsWith("~") ->
            GedcomDateQualifier.ABOUT
        upper.startsWith("BEF") -> GedcomDateQualifier.BEFORE
        upper.startsWith("AFT") -> GedcomDateQualifier.AFTER
        else -> GedcomDateQualifier.EXACT
    }
    val parsed = parseGedcomDate(clean)
    val month = parsed.month?.takeIf { it in 1..12 }
    val day = if (month != null && parsed.day != null) {
        parsed.day.coerceIn(1, daysInGenealogyMonth(parsed.year, month))
    } else null
    return StructuredGedcomDate(
        qualifier = qualifier,
        year = parsed.year,
        month = month,
        day = day,
    )
}

internal fun formatStructuredGedcomDate(
    qualifier: GedcomDateQualifier,
    year: Int?,
    month: Int?,
    day: Int?,
): String {
    val validYear = year?.takeIf { it in 500..2100 }
    val validMonth = month?.takeIf { it in 1..12 }
    val validDay = if (validMonth != null && day != null) {
        day.coerceIn(1, daysInGenealogyMonth(validYear, validMonth))
    } else null

    val core = when {
        validMonth != null && validDay != null && validYear != null ->
            "$validDay ${GEDCOM_MONTH_LABELS[validMonth - 1]} $validYear"
        validMonth != null && validYear != null ->
            "${GEDCOM_MONTH_LABELS[validMonth - 1]} $validYear"
        validYear != null -> validYear.toString()
        validMonth != null && validDay != null ->
            "$validDay ${GEDCOM_MONTH_LABELS[validMonth - 1]}"
        validMonth != null -> GEDCOM_MONTH_LABELS[validMonth - 1]
        else -> ""
    }
    if (core.isEmpty()) return ""
    return if (qualifier.token.isEmpty()) core else "${qualifier.token} $core"
}

internal data class EventTypePreset(val tag: String, val label: String)

internal val GENEALOGY_EVENT_PRESETS = listOf(
    EventTypePreset("RESI", "Residence"),
    EventTypePreset("CENS", "Census"),
    EventTypePreset("OCCU", "Occupation"),
    EventTypePreset("BURI", "Burial"),
    EventTypePreset("EVEN", "Military Service"),
    EventTypePreset("IMMI", "Immigration"),
    EventTypePreset("EDUC", "Education"),
    EventTypePreset("BAPM", "Baptism"),
    EventTypePreset("BIRT", "Birth"),
    EventTypePreset("DEAT", "Death"),
    EventTypePreset("EVEN", "Other"),
)

@Composable
internal fun GenealogyDateField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showPicker by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(GenSurfaceRaised)
            .border(1.dp, if (value.isNotBlank()) GenGold.copy(alpha = 0.55f) else GenBorder, shape)
            .clickable { showPicker = true }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            text = label,
            color = GenMuted,
            style = MaterialTheme.typography.labelSmall,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Default.CalendarMonth,
                contentDescription = null,
                tint = if (value.isNotBlank()) GenGold else GenMuted,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = value.ifBlank { "Tap to select date" },
                color = if (value.isNotBlank()) GenIvory else GenMuted,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (value.isNotBlank()) {
                IconButton(
                    onClick = { onValueChange("") },
                    modifier = Modifier.size(24.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Clear $label",
                        tint = GenMuted,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
        }
    }

    if (showPicker) {
        GenealogyDatePickerDialog(
            title = label,
            initialValue = value,
            onDismiss = { showPicker = false },
            onConfirm = { formatted ->
                onValueChange(formatted)
                showPicker = false
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GenealogyDatePickerDialog(
    title: String,
    initialValue: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    val parsedInit = remember(initialValue) { parseStructuredGedcomDate(initialValue) }
    var qualifier by remember(initialValue) { mutableStateOf(parsedInit.qualifier) }
    var yearText by remember(initialValue) { mutableStateOf(parsedInit.year?.toString().orEmpty()) }
    var selectedMonth by remember(initialValue) { mutableStateOf(parsedInit.month) }
    var selectedDay by remember(initialValue) { mutableStateOf(parsedInit.day) }
    var showCalendar by remember { mutableStateOf(false) }

    val parsedYear = yearText.toIntOrNull()?.takeIf { it in 500..2100 }
    val maxDay = selectedMonth?.let { daysInGenealogyMonth(parsedYear, it) } ?: 31
    val effectiveDay = selectedDay?.coerceAtMost(maxDay)
    val preview = formatStructuredGedcomDate(qualifier, parsedYear, selectedMonth, effectiveDay)

    if (showCalendar) {
        val initialMillis = remember(parsedYear, selectedMonth, effectiveDay) {
            val y = parsedYear?.coerceIn(1500, 2100) ?: LocalDate.now().year
            val m = selectedMonth ?: 1
            val d = (effectiveDay ?: 1).coerceIn(1, daysInGenealogyMonth(y, m))
            runCatching {
                LocalDate.of(y, m, d).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            }.getOrNull()
        }
        val state = rememberDatePickerState(
            initialSelectedDateMillis = initialMillis,
            yearRange = 1500..2100,
        )
        DatePickerDialog(
            onDismissRequest = { showCalendar = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { millis ->
                        val picked = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
                        yearText = picked.year.toString()
                        selectedMonth = picked.monthValue
                        selectedDay = picked.dayOfMonth
                    }
                    showCalendar = false
                }) { Text("Use date") }
            },
            dismissButton = {
                TextButton(onClick = { showCalendar = false }) { Text("Cancel") }
            },
        ) {
            DatePicker(state = state)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(GenSurfaceRaised)
                        .border(1.dp, GenGold.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = preview.ifBlank { "No date selected" },
                        color = if (preview.isNotBlank()) GenGold else GenMuted,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Qualifier pills
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    GedcomDateQualifier.entries.forEach { q ->
                        val active = qualifier == q
                        val chipShape = RoundedCornerShape(999.dp)
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(chipShape)
                                .background(if (active) GenGold else GenSurfaceRaised)
                                .border(1.dp, if (active) GenGold else GenBorder, chipShape)
                                .clickable { qualifier = q }
                                .padding(vertical = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = q.label,
                                color = if (active) GenBackground else GenIvory,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                maxLines = 1,
                            )
                        }
                    }
                }

                // Year input + steppers + calendar picker shortcut
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    IconButton(
                        onClick = {
                            val current = parsedYear ?: LocalDate.now().year
                            yearText = (current - 1).coerceAtLeast(500).toString()
                        },
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(GenSurfaceRaised)
                            .border(1.dp, GenBorder, RoundedCornerShape(10.dp)),
                    ) {
                        Icon(Icons.Default.Remove, contentDescription = "Previous year", tint = GenIvory, modifier = Modifier.size(16.dp))
                    }
                    OutlinedTextField(
                        value = yearText,
                        onValueChange = { raw ->
                            yearText = raw.filter(Char::isDigit).take(4)
                        },
                        label = { Text("Year") },
                        placeholder = { Text("e.g. 1918") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = {
                            val current = parsedYear ?: LocalDate.now().year
                            yearText = (current + 1).coerceAtMost(2100).toString()
                        },
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(GenSurfaceRaised)
                            .border(1.dp, GenBorder, RoundedCornerShape(10.dp)),
                    ) {
                        Icon(Icons.Default.Add, contentDescription = "Next year", tint = GenIvory, modifier = Modifier.size(16.dp))
                    }
                }

                OutlinedButton(
                    onClick = { showCalendar = true },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(Icons.Default.CalendarMonth, contentDescription = null, tint = GenGold, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Pick from calendar", color = GenGold, style = MaterialTheme.typography.labelMedium)
                }

                // Month 4x3 selector grid
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("MONTH (OPTIONAL)", color = GenMuted, style = MaterialTheme.typography.labelSmall, letterSpacing = 1.sp)
                        if (selectedMonth != null) {
                            Text(
                                text = "Clear month",
                                color = GenGold,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.clickable {
                                    selectedMonth = null
                                    selectedDay = null
                                },
                            )
                        }
                    }
                    for (row in 0 until 3) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            for (col in 0 until 4) {
                                val m = row * 4 + col + 1
                                val active = selectedMonth == m
                                val cellShape = RoundedCornerShape(9.dp)
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(cellShape)
                                        .background(if (active) GenGold else GenSurfaceRaised)
                                        .border(1.dp, if (active) GenGold else GenBorder, cellShape)
                                        .clickable {
                                            if (active) {
                                                selectedMonth = null
                                                selectedDay = null
                                            } else {
                                                selectedMonth = m
                                                val clamp = daysInGenealogyMonth(parsedYear, m)
                                                if (selectedDay != null && selectedDay!! > clamp) {
                                                    selectedDay = clamp
                                                }
                                            }
                                        }
                                        .padding(vertical = 7.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = GEDCOM_MONTH_LABELS[m - 1],
                                        color = if (active) GenBackground else GenIvory,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                    )
                                }
                            }
                        }
                    }
                }

                // Day 7-column selector grid (shown once a month is chosen)
                if (selectedMonth != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("DAY (OPTIONAL)", color = GenMuted, style = MaterialTheme.typography.labelSmall, letterSpacing = 1.sp)
                            if (selectedDay != null) {
                                Text(
                                    text = "Clear day",
                                    color = GenGold,
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.clickable { selectedDay = null },
                                )
                            }
                        }
                        val rows = (maxDay + 6) / 7
                        for (r in 0 until rows) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                for (c in 0 until 7) {
                                    val dayNum = r * 7 + c + 1
                                    if (dayNum <= maxDay) {
                                        val active = effectiveDay == dayNum
                                        val dayShape = RoundedCornerShape(8.dp)
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(dayShape)
                                                .background(if (active) GenGold else GenSurfaceRaised)
                                                .border(1.dp, if (active) GenGold else GenBorder.copy(alpha = 0.7f), dayShape)
                                                .clickable { selectedDay = if (active) null else dayNum }
                                                .padding(vertical = 6.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = dayNum.toString(),
                                                color = if (active) GenBackground else GenIvory,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                                textAlign = TextAlign.Center,
                                            )
                                        }
                                    } else {
                                        Spacer(Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(preview) }) { Text("Set date") }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (preview.isNotBlank() || initialValue.isNotBlank()) {
                    TextButton(onClick = { onConfirm("") }) { Text("Clear", color = GenCoral) }
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}

@Composable
internal fun GenealogyPlaceField(
    label: String,
    value: String,
    db: GenealogyDatabase,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showPicker by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(GenSurfaceRaised)
            .border(1.dp, if (value.isNotBlank()) GenGold.copy(alpha = 0.55f) else GenBorder, shape)
            .clickable { showPicker = true }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            text = label,
            color = GenMuted,
            style = MaterialTheme.typography.labelSmall,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Default.LocationOn,
                contentDescription = null,
                tint = if (value.isNotBlank()) GenGold else GenMuted,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = value.ifBlank { "Tap to select location" },
                color = if (value.isNotBlank()) GenIvory else GenMuted,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (value.isNotBlank()) {
                IconButton(
                    onClick = { onValueChange("") },
                    modifier = Modifier.size(24.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Clear $label",
                        tint = GenMuted,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
        }
    }

    if (showPicker) {
        GenealogyPlacePickerDialog(
            title = label,
            initialValue = value,
            db = db,
            onDismiss = { showPicker = false },
            onConfirm = { picked ->
                onValueChange(picked)
                showPicker = false
            },
        )
    }
}

@Composable
internal fun GenealogyPlacePickerDialog(
    title: String,
    initialValue: String,
    db: GenealogyDatabase,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var query by remember(initialValue) { mutableStateOf(initialValue) }
    var treeMatches by remember { mutableStateOf<List<String>>(emptyList()) }
    var onlineMatches by remember { mutableStateOf<List<String>>(emptyList()) }
    var searchingOnline by remember { mutableStateOf(false) }

    // Instant local suggestions from the user's family tree
    LaunchedEffect(query) {
        delay(if (query.isBlank()) 0L else 140L)
        treeMatches = withContext(Dispatchers.IO) {
            runCatching { db.suggestPlaces(query, limit = 8) }.getOrDefault(emptyList())
        }
    }

    // Debounced online standardized location search
    LaunchedEffect(query) {
        val clean = query.trim()
        if (clean.length < 3) {
            onlineMatches = emptyList()
            searchingOnline = false
            return@LaunchedEffect
        }
        searchingOnline = true
        delay(380L)
        val fetched = runCatching {
            GenealogyExternalArchives.searchPlacesOnline(clean, limit = 8)
        }.getOrDefault(emptyList())
        onlineMatches = fetched
        searchingOnline = false
    }

    val cleanedQuery = remember(query) { GenealogyGraph.cleanPlaceText(query) }
    val dedupedOnline = remember(treeMatches, onlineMatches) {
        val treeLower = treeMatches.map { it.lowercase(Locale.ROOT) }.toSet()
        onlineMatches.filter { it.lowercase(Locale.ROOT) !in treeLower }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search city, county, church, or cemetery") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = GenGold, modifier = Modifier.size(18.dp)) },
                    trailingIcon = {
                        if (searchingOnline) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = GenGold)
                        } else if (query.isNotBlank()) {
                            IconButton(onClick = { query = "" }, modifier = Modifier.size(28.dp)) {
                                Icon(Icons.Default.Close, contentDescription = "Clear search", tint = GenMuted, modifier = Modifier.size(16.dp))
                            }
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 310.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (treeMatches.isNotEmpty()) {
                        Text(
                            text = if (query.isBlank()) "COMMON PLACES IN YOUR TREE" else "IN YOUR TREE",
                            color = GenGold,
                            style = MaterialTheme.typography.labelSmall,
                            letterSpacing = 1.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        treeMatches.forEach { place ->
                            PlaceSuggestionRow(
                                place = place,
                                fromTree = true,
                                selected = place.equals(initialValue.trim(), ignoreCase = true),
                                onClick = { onConfirm(place) },
                            )
                        }
                    }

                    if (dedupedOnline.isNotEmpty()) {
                        if (treeMatches.isNotEmpty()) Spacer(Modifier.height(4.dp))
                        Text(
                            text = "STANDARDIZED LOCATIONS",
                            color = GenMint,
                            style = MaterialTheme.typography.labelSmall,
                            letterSpacing = 1.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        dedupedOnline.forEach { place ->
                            PlaceSuggestionRow(
                                place = place,
                                fromTree = false,
                                selected = place.equals(initialValue.trim(), ignoreCase = true),
                                onClick = { onConfirm(place) },
                            )
                        }
                    } else if (query.trim().length >= 3 && !searchingOnline && treeMatches.isEmpty()) {
                        Text(
                            text = "No matching standardized places found yet.",
                            color = GenMuted,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }

                    if (cleanedQuery.isNotBlank()) {
                        val exactInSuggestions = (treeMatches + dedupedOnline).any { it.equals(cleanedQuery, ignoreCase = true) }
                        if (!exactInSuggestions) {
                            Spacer(Modifier.height(4.dp))
                            HorizontalDivider(color = GenBorder.copy(alpha = 0.5f))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(GenSurfaceRaised)
                                    .border(1.dp, GenBorder, RoundedCornerShape(10.dp))
                                    .clickable { onConfirm(cleanedQuery) }
                                    .padding(horizontal = 10.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(Icons.Default.LocationOn, contentDescription = null, tint = GenMuted, modifier = Modifier.size(16.dp))
                                Column(Modifier.weight(1f)) {
                                    Text("Use custom location", color = GenMuted, style = MaterialTheme.typography.labelSmall)
                                    Text(cleanedQuery, color = GenIvory, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
        dismissButton = {
            if (initialValue.isNotBlank()) {
                TextButton(onClick = { onConfirm("") }) { Text("Clear", color = GenCoral) }
            }
        },
    )
}

@Composable
private fun PlaceSuggestionRow(
    place: String,
    fromTree: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) GenGold.copy(alpha = 0.16f) else GenSurfaceRaised)
            .border(1.dp, if (selected) GenGold else GenBorder.copy(alpha = 0.7f), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = if (fromTree) Icons.Default.AccountTree else Icons.Default.Public,
            contentDescription = null,
            tint = if (fromTree) GenGold else GenMint,
            modifier = Modifier.size(15.dp),
        )
        Text(
            text = place,
            color = GenIvory,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Icon(Icons.Default.Check, contentDescription = null, tint = GenGold, modifier = Modifier.size(15.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EventTypePicker(
    selectedTag: String,
    selectedLabel: String,
    lockVitalType: Boolean,
    onSelect: (tag: String, label: String, isCustom: Boolean) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("EVENT TYPE", color = GenMuted, style = MaterialTheme.typography.labelSmall, letterSpacing = 1.sp)
        if (lockVitalType) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(GenGold.copy(alpha = 0.18f))
                    .border(1.dp, GenGold, RoundedCornerShape(999.dp))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(selectedLabel, color = GenGold, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
            }
        } else {
            val knownLabels = remember { GENEALOGY_EVENT_PRESETS.filter { it.label != "Other" }.map { it.label.lowercase(Locale.ROOT) }.toSet() }
            val isOtherSelected = selectedLabel.lowercase(Locale.ROOT) !in knownLabels
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                GENEALOGY_EVENT_PRESETS.forEach { preset ->
                    val active = if (preset.label == "Other") {
                        isOtherSelected
                    } else {
                        selectedLabel.equals(preset.label, ignoreCase = true) ||
                            (preset.tag != "EVEN" && selectedTag == preset.tag)
                    }
                    val pillShape = RoundedCornerShape(999.dp)
                    Box(
                        modifier = Modifier
                            .clip(pillShape)
                            .background(if (active) GenGold else GenSurfaceRaised)
                            .border(1.dp, if (active) GenGold else GenBorder, pillShape)
                            .clickable {
                                if (preset.label == "Other") {
                                    onSelect("EVEN", if (isOtherSelected) selectedLabel else "", true)
                                } else {
                                    onSelect(preset.tag, preset.label, false)
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Text(
                            text = preset.label,
                            color = if (active) GenBackground else GenIvory,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                        )
                    }
                }
            }
        }
    }
}

private val ATTRIBUTION_PRESETS = listOf(
    "Family Bible",
    "Birth Certificate",
    "Death Certificate",
    "Marriage Certificate",
    "US Census",
    "Obituary",
    "Find A Grave",
)

@Composable
internal fun GenealogyAttributionField(
    value: ManualAttribution,
    db: GenealogyDatabase,
    personId: String? = null,
    onValueChange: (ManualAttribution) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showPicker by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    val display = value.displayLabel
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(GenSurfaceRaised)
            .border(1.dp, GenGold.copy(alpha = 0.55f), shape)
            .clickable { showPicker = true }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            text = "Attributed to",
            color = GenMuted,
            style = MaterialTheme.typography.labelSmall,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = if (value.isSelf) Icons.Default.Person else Icons.AutoMirrored.Filled.MenuBook,
                contentDescription = null,
                tint = GenGold,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = display,
                color = GenIvory,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "Change",
                color = GenGold,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }

    if (showPicker) {
        GenealogyAttributionPickerDialog(
            initialValue = value,
            db = db,
            personId = personId,
            onDismiss = { showPicker = false },
            onConfirm = { picked ->
                onValueChange(picked)
                showPicker = false
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GenealogyAttributionPickerDialog(
    initialValue: ManualAttribution,
    db: GenealogyDatabase,
    personId: String?,
    onDismiss: () -> Unit,
    onConfirm: (ManualAttribution) -> Unit,
) {
    var sourceName by remember(initialValue) {
        mutableStateOf(if (initialValue.isSelf) "" else initialValue.label)
    }
    var detail by remember(initialValue) { mutableStateOf(initialValue.detail) }
    var url by remember(initialValue) { mutableStateOf(initialValue.url) }
    var homeName by remember { mutableStateOf<String?>(null) }
    var recentSources by remember { mutableStateOf<List<GenealogySourceRecord>>(emptyList()) }
    var matchingPeople by remember { mutableStateOf<List<GenealogyPerson>>(emptyList()) }

    LaunchedEffect(personId) {
        withContext(Dispatchers.IO) {
            homeName = runCatching { db.getHomePersonDisplayName() }.getOrNull()
            recentSources = runCatching { db.getRecentSources(personId = personId, limit = 14) }
                .getOrDefault(emptyList())
                .filterNot { it.id == ManualAttribution.SELF_SOURCE_ID }
        }
    }

    LaunchedEffect(sourceName) {
        val clean = sourceName.trim()
        if (clean.length < 2) {
            matchingPeople = emptyList()
            return@LaunchedEffect
        }
        delay(160L)
        matchingPeople = withContext(Dispatchers.IO) {
            runCatching { db.searchPeople(clean, limit = 4) }.getOrDefault(emptyList())
        }
    }

    val filteredSources = remember(recentSources, sourceName) {
        val q = sourceName.trim()
        if (q.isBlank()) recentSources.take(8)
        else recentSources.filter {
            it.title.contains(q, ignoreCase = true) ||
                it.publication.contains(q, ignoreCase = true) ||
                it.author.contains(q, ignoreCase = true)
        }.take(8)
    }
    val defaultRootName = homeName?.takeIf { it.isNotBlank() } ?: ManualAttribution.DEFAULT_LABEL

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Attribute this entry") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Default root/Home person one-tap card
                val selfSelected = initialValue.isSelf && sourceName.isBlank()
                val selfShape = RoundedCornerShape(12.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(selfShape)
                        .background(if (selfSelected) GenGold.copy(alpha = 0.16f) else GenSurfaceRaised)
                        .border(1.dp, if (selfSelected) GenGold else GenBorder, selfShape)
                        .clickable {
                            onConfirm(ManualAttribution.selfFor(homeName, detail = detail.trim()))
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(Icons.Default.Person, contentDescription = null, tint = GenGold, modifier = Modifier.size(18.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = defaultRootName,
                            color = GenIvory,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = if (!homeName.isNullOrBlank()) "Root person · Personal knowledge (default)" else "Personal knowledge (default)",
                            color = GenMuted,
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    if (selfSelected) {
                        Icon(Icons.Default.Check, contentDescription = null, tint = GenGold, modifier = Modifier.size(16.dp))
                    }
                }

                // Custom source / family member / document input
                OutlinedTextField(
                    value = sourceName,
                    onValueChange = { sourceName = it },
                    label = { Text("Person, document, or source") },
                    placeholder = { Text("e.g. Aunt Beth, Family Bible, 1950 Census") },
                    singleLine = true,
                    trailingIcon = {
                        if (sourceName.isNotBlank()) {
                            IconButton(onClick = { sourceName = "" }, modifier = Modifier.size(28.dp)) {
                                Icon(Icons.Default.Close, contentDescription = "Clear source", tint = GenMuted, modifier = Modifier.size(16.dp))
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = detail,
                    onValueChange = { detail = it },
                    label = { Text("Citation note (optional)") },
                    placeholder = { Text("e.g. Phone call, Page 14, Headstone photo") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                if (sourceName.isNotBlank()) {
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        label = { Text("Source link / URL (optional)") },
                        placeholder = { Text("https://...") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                // Matching relatives from tree (to attribute to a family member cleanly)
                if (matchingPeople.isNotEmpty()) {
                    Text(
                        text = "FAMILY MEMBERS IN TREE",
                        color = GenGold,
                        style = MaterialTheme.typography.labelSmall,
                        letterSpacing = 1.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    matchingPeople.forEach { rel ->
                        val rowShape = RoundedCornerShape(10.dp)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(rowShape)
                                .background(GenSurfaceRaised)
                                .border(1.dp, GenBorder.copy(alpha = 0.7f), rowShape)
                                .clickable {
                                    onConfirm(
                                        ManualAttribution(
                                            label = rel.fullName,
                                            detail = detail.trim(),
                                        ),
                                    )
                                }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(Icons.Default.AccountTree, contentDescription = null, tint = GenGold, modifier = Modifier.size(15.dp))
                            Column(Modifier.weight(1f)) {
                                Text(rel.fullName, color = GenIvory, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(rel.lifespanLabel, color = GenMuted, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }

                // Existing sources for one-tap reuse
                if (filteredSources.isNotEmpty()) {
                    Text(
                        text = "EXISTING SOURCES",
                        color = GenMint,
                        style = MaterialTheme.typography.labelSmall,
                        letterSpacing = 1.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    filteredSources.forEach { src ->
                        val isPicked = initialValue.sourceId == src.id
                        val rowShape = RoundedCornerShape(10.dp)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(rowShape)
                                .background(if (isPicked) GenGold.copy(alpha = 0.16f) else GenSurfaceRaised)
                                .border(1.dp, if (isPicked) GenGold else GenBorder.copy(alpha = 0.7f), rowShape)
                                .clickable {
                                    onConfirm(
                                        ManualAttribution(
                                            label = src.title,
                                            sourceId = src.id,
                                            detail = detail.trim(),
                                            url = src.url,
                                        ),
                                    )
                                }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null, tint = GenMint, modifier = Modifier.size(15.dp))
                            Column(Modifier.weight(1f)) {
                                Text(src.title, color = GenIvory, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val sub = src.publication.ifBlank { src.url }
                                if (sub.isNotBlank()) {
                                    Text(sub, color = GenMuted, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            if (isPicked) {
                                Icon(Icons.Default.Check, contentDescription = null, tint = GenGold, modifier = Modifier.size(15.dp))
                            }
                        }
                    }
                }

                // Quick document presets when search is blank
                if (sourceName.isBlank()) {
                    Text(
                        text = "COMMON SOURCES",
                        color = GenMuted,
                        style = MaterialTheme.typography.labelSmall,
                        letterSpacing = 1.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ATTRIBUTION_PRESETS.forEach { preset ->
                            val chipShape = RoundedCornerShape(999.dp)
                            Box(
                                modifier = Modifier
                                    .clip(chipShape)
                                    .background(GenSurfaceRaised)
                                    .border(1.dp, GenBorder, chipShape)
                                    .clickable { sourceName = preset }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                Text(preset, color = GenIvory, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val trimmedLabel = sourceName.trim()
                    if (trimmedLabel.isBlank()) {
                        onConfirm(ManualAttribution.selfFor(homeName, detail = detail.trim()))
                    } else {
                        onConfirm(
                            ManualAttribution(
                                label = trimmedLabel,
                                detail = detail.trim(),
                                url = url.trim(),
                            ),
                        )
                    }
                },
            ) {
                Text(if (sourceName.isBlank()) "Use $defaultRootName" else "Set attribution")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
