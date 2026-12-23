@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lad.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.lad.R
import dev.lad.data.*
import dev.lad.domain.ArtistCredits
import dev.lad.i18n.rememberText
import dev.lad.statistics.*
import dev.lad.statistics.Period
import java.time.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun RankingRow(
    rank: Ranking,
    index: Int,
    artistTracks: List<Track> = emptyList(),
    shape: Shape = LadShapes.card,
) {
    val strings = rememberText()
    val isArtist = rank.detail == "Artist"
    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "${index + 1}",
                style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.Black,
                color =
                    if (index == 0) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(24.dp),
            )
            if (isArtist) {
                ArtistPortrait(
                    name = rank.name,
                    tracks = artistTracks,
                    modifier = Modifier.size(48.dp),
                    round = 12,
                    fallbackArtwork = rank.artwork.ifBlank { null },
                )
            } else {
                Artwork(rank.artwork, rank.name, Modifier.size(48.dp), 12)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    rank.name,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    strings.label(rank.detail),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                strings.format(R.string.statistics_screens_min, rank.listenedMs / 60_000),
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

internal fun tracksForArtist(
    name: String,
    tracks: List<Track>,
    mergeArtists: Boolean,
): List<Track> {
    if (tracks.isEmpty()) return emptyList()
    val grouped =
        ArtistCredits(tracks.map { it.artist }, mergeArtists)
            .groups(tracks) { it.artist }
            .firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?.items
    return grouped ?: tracks.filter { it.artist.contains(name, ignoreCase = true) }
}

private data class PersonalRecords(
    val bestDay: Pair<LocalDate, Long>? = null,
    val mostPlayed: Pair<String, Int>? = null,
    val longestRunMs: Long? = null,
)

@Composable
internal fun SeasonRecapPromptCard(
    history: List<Listen>,
    settings: Settings,
    onOpen: (MusicStats, String, String) -> Unit,
    onDismiss: (String) -> Unit,
) {
    val strings = rememberText()
    val prompt by
        produceState<Pair<CompletedSeason, MusicStats>?>(
            null,
            history,
            settings.statistics,
            settings.seenSeasonRecap,
            settings.mergeArtists,
        ) {
            value =
                if (!settings.statistics || history.isEmpty()) null
                else
                    withContext(Dispatchers.Default) {
                        val completed = RecapGenerator.completedSeason()
                        if (settings.seenSeasonRecap == completed.key) null
                        else {
                            val stats =
                                RecapGenerator.aggregate(
                                    history,
                                    completed.window,
                                    mergeArtists = settings.mergeArtists,
                                )
                            if (stats.plays > 0) completed to stats else null
                        }
                    }
        }
    val ready = prompt ?: return
    val (completed, stats) = ready
    val seasonName = strings.label(completed.season.label)
    val seasonLabel = "$seasonName ${completed.year}"
    val seasonIcon =
        when (completed.season) {
            Season.WINTER -> Icons.Default.AcUnit
            Season.SPRING -> Icons.Default.LocalFlorist
            Season.SUMMER -> Icons.Default.WbSunny
            Season.AUTUMN -> Icons.Default.Spa
        }
    BitsReveal(key = completed.key) {
        Surface(
            onClick = { onOpen(stats, seasonLabel, completed.key) },
            shape = LadShapes.hero,
            color = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        ) {
            Row(
                Modifier.fillMaxWidth()
                    .padding(start = 20.dp, top = 18.dp, bottom = 18.dp, end = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Surface(
                    shape = FlowerShape,
                    color = MaterialTheme.colorScheme.tertiary,
                    contentColor = MaterialTheme.colorScheme.onTertiary,
                    modifier = Modifier.size(52.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(seasonIcon, null, Modifier.size(24.dp))
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        strings[R.string.season_recap_ready_eyebrow],
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        strings.format(R.string.season_recap_ready_title, seasonName, completed.year),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        strings[R.string.season_recap_ready_subtitle],
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.82f),
                    )
                }
                IconButton(onClick = { onDismiss(completed.key) }) {
                    Icon(Icons.Default.Close, strings[R.string.close])
                }
            }
        }
    }
}

@Composable
fun StatisticsScreen(
    history: List<Listen>,
    tracks: List<Track>,
    onRecap: (MusicStats, String, Boolean) -> Unit,
    runs: List<PlaybackRun> = emptyList(),
    onMarkSeasonSeen: (String) -> Unit = {},
) {
    val strings = rememberText()
    val scope = rememberCoroutineScope()
    val settings = LocalLadSettings.current
    val mergeArtists = settings.mergeArtists
    val dateFormat = settings.dateFormat
    var period by rememberSaveable { mutableIntStateOf(0) }
    var year by rememberSaveable { mutableIntStateOf(LocalDate.now().year) }
    val stats by
        produceState(MusicStats(), history, period, mergeArtists) {
            value =
                withContext(Dispatchers.Default) {
                    RecapGenerator.aggregate(
                        history,
                        RecapGenerator.period(Period.entries[period]),
                        mergeArtists = mergeArtists,
                    )
                }
        }
    val records by
        produceState(PersonalRecords(), history, runs) {
            value =
                withContext(Dispatchers.Default) {
                    val mostPlayed =
                        history
                            .filter { it.counted }
                            .groupBy { it.trackId }
                            .values
                            .maxByOrNull { it.size }
                            ?.let { it.first().title to it.size }
                    val zone = ZoneId.systemDefault()
                    val bestDay =
                        history
                            .groupBy { Instant.ofEpochMilli(it.startedAt).atZone(zone).toLocalDate() }
                            .mapValues { (_, rows) -> rows.sumOf { it.listenedMs } }
                            .maxByOrNull { it.value }
                            ?.let { it.key to it.value }
                    val longestRunMs = runs.maxByOrNull { it.listenedMs }?.listenedMs
                    PersonalRecords(bestDay, mostPlayed, longestRunMs)
                }
        }
    LazyColumn(
        contentPadding = PaddingValues(LadSpacing.page),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item("season-recap-banner") {
            SeasonRecapPromptCard(
                history = history,
                settings = settings,
                onOpen = { seasonStats, seasonLabel, key ->
                    onMarkSeasonSeen(key)
                    onRecap(seasonStats, seasonLabel, false)
                },
                onDismiss = onMarkSeasonSeen,
            )
        }
        item {
            ChoiceChips(
                period.toString(),
                Period.entries.map { it.ordinal.toString() to strings.label(it.label) },
            ) {
                period = it.toInt()
            }
        }
        item {
            Text(
                strings[R.string.your_listening_time],
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Metric(
                    "${stats.totalMs / 3_600_000}",
                    strings.plural(R.plurals.statistics_screens_hours, stats.totalMs / 3_600_000),
                    Modifier.weight(1f),
                )
                Metric(
                    "${stats.totalMs / 60_000}",
                    strings.plural(R.plurals.statistics_screens_minutes, stats.totalMs / 60_000),
                    Modifier.weight(1f),
                )
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Metric(
                    "${stats.plays}",
                    strings.plural(R.plurals.plays, stats.plays),
                    Modifier.weight(1f),
                )
                Metric(
                    "${stats.uniqueTracks}",
                    strings.plural(R.plurals.different_tracks, stats.uniqueTracks),
                    Modifier.weight(1f),
                )
            }
        }
        if (stats.totalMs == 0L)
            item {
                Text(
                    strings[R.string.it_starts_with_the_first_track],
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        item {
            SectionTitle(
                strings[R.string.personal_records],
                strings[R.string.statistics_screens_all_time],
            )
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                InfoTile(
                    strings[R.string.your_most_musical_day],
                    records.bestDay?.let { (day, listenedMs) ->
                        strings.format(
                            R.string.statistics_screens_min_478,
                            AppDates.format(day, dateFormat),
                            listenedMs / 60000,
                        )
                    } ?: strings[R.string.more_to_come],
                    shape = segmentedItemShape(0, 3),
                )
                InfoTile(
                    strings[R.string.longest_session],
                    records.longestRunMs?.let {
                        strings.format(R.string.of_music, duration(it))
                    } ?: strings[R.string.start_listening_to_set_a_record],
                    shape = segmentedItemShape(1, 3),
                )
                InfoTile(
                    strings[R.string.most_repeated],
                    records.mostPlayed?.let { (title, count) ->
                        strings.plural(R.plurals.statistics_screens_plays, count, title, count)
                    } ?: strings[R.string.more_to_come],
                    shape = segmentedItemShape(2, 3),
                )
            }
        }
        item { SectionTitle(strings[R.string.your_music_recaps]) }
        item {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    FilledTonalIconButton(
                        onClick = { if (year > 1970) year-- },
                        enabled = year > 1970,
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(Icons.Default.ChevronLeft, strings[R.string.previous_year])
                    }
                    Text(
                        year.toString(),
                        style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.Bold,
                    )
                    FilledTonalIconButton(
                        onClick = { if (year < LocalDate.now().year) year++ },
                        enabled = year < LocalDate.now().year,
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(Icons.Default.ChevronRight, strings[R.string.next_year])
                    }
                }
            }
        }
        item {
            Card(
                onClick = {
                    val selectedYear = year
                    scope.launch {
                        val aggregated =
                            withContext(Dispatchers.Default) {
                                RecapGenerator.aggregate(
                                    history,
                                    RecapGenerator.year(selectedYear),
                                    mergeArtists = mergeArtists,
                                )
                            }
                        onRecap(aggregated, strings.format(R.string.your, selectedYear), true)
                    }
                },
                shape = LadShapes.hero,
                colors =
                    CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    ),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Surface(
                        shape = CloverShape,
                        color = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.AutoAwesome, null, Modifier.size(24.dp))
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            strings[R.string.statistics_screens_your_year_in_music],
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(strings.format(R.string.text_10_stories_about_you, year))
                    }
                    Icon(Icons.Default.ChevronRight, null)
                }
            }
        }
        if (stats.tracks.isNotEmpty()) {
            val topTracks = stats.tracks.take(5)
            item { SectionTitle(strings[R.string.favourite_tracks]) }
            item("top-tracks-group") {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    topTracks.forEachIndexed { i, r ->
                        RankingRow(r, i, shape = segmentedItemShape(i, topTracks.size))
                    }
                }
            }
            val topArtists = stats.artists.take(5)
            item { SectionTitle(strings[R.string.statistics_screens_artists]) }
            item("top-artists-group") {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    topArtists.forEachIndexed { i, r ->
                        val artistTrackList =
                            remember(r.name, tracks, mergeArtists) {
                                tracksForArtist(r.name, tracks, mergeArtists)
                            }
                        RankingRow(
                            r,
                            i,
                            artistTrackList,
                            shape = segmentedItemShape(i, topArtists.size),
                        )
                    }
                }
            }
            val topAlbums = stats.albums.take(5)
            item {
                SectionTitle(strings[R.string.most_played_album], stats.albums.firstOrNull()?.name)
            }
            item("top-albums-group") {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    topAlbums.forEachIndexed { i, r ->
                        RankingRow(r, i, shape = segmentedItemShape(i, topAlbums.size))
                    }
                }
            }
            item {
                SectionTitle(
                    strings[R.string.time_for_music],
                    strings.format(R.string.most_often_around, stats.favoriteHour),
                )
            }
            item("hours-card") {
                val max = stats.hours.maxOrNull()?.coerceAtLeast(1) ?: 1
                Surface(
                    shape = LadShapes.artwork,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        Modifier.fillMaxWidth().padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().height(88.dp),
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            stats.hours.forEachIndexed { idx, h ->
                                Box(
                                    Modifier.weight(1f)
                                        .fillMaxHeight((h.toFloat() / max).coerceAtLeast(0.06f))
                                        .clip(CircleShape)
                                        .background(
                                            if (idx == stats.favoriteHour)
                                                MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.primaryContainer
                                        )
                                )
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                "00:00",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                "12:00",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                "23:00",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            item {
                val bestMinutes = (stats.days[stats.bestDay] ?: 0) / 60_000
                Text(
                    strings.plural(
                        R.plurals.your_most_musical_day_minutes,
                        bestMinutes,
                        stats.bestDay?.let { AppDates.format(it, dateFormat) },
                        bestMinutes,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
