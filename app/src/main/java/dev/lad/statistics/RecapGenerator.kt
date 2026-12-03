package dev.lad.statistics

import dev.lad.R
import dev.lad.data.Listen
import dev.lad.data.Track
import dev.lad.domain.ArtistCredits
import java.time.*

enum class Period(val label: String) {
    MONTH("Month"),
    THREE("3 months"),
    SIX("6 months"),
    YEAR("Year"),
    ALL("All time"),
}

enum class Season(val label: String) {
    WINTER("Winter"),
    SPRING("Spring"),
    SUMMER("Summer"),
    AUTUMN("Autumn"),
}

enum class RecapKind {
    SEASON,
    YEAR,
    CURRENT,
}

enum class RecapSlideType {
    HERO,
    TIME,
    TOP_TRACK,
    TOP_ARTIST,
    ARTIST_MIX,
    TOP_ALBUM,
    FINALE,
}

enum class RecapThemeShape {
    FLOWER,
    CLOVER,
    COOKIE,
    SUNNY,
    CIRCLE,
}

data class TimeWindow(val start: Long, val end: Long, val label: String)

data class CompletedSeason(
    val season: Season,
    val year: Int,
    val window: TimeWindow,
    val key: String = "${season.name}:$year",
)

data class Ranking(
    val name: String,
    val detail: String,
    val listenedMs: Long,
    val plays: Int,
    val artwork: String = "",
    val trackId: Long? = null,
)

data class MusicStats(
    val totalMs: Long = 0,
    val plays: Int = 0,
    val uniqueTracks: Int = 0,
    val uniqueArtists: Int = 0,
    val tracks: List<Ranking> = emptyList(),
    val artists: List<Ranking> = emptyList(),
    val albums: List<Ranking> = emptyList(),
    val genres: List<Ranking> = emptyList(),
    val days: Map<LocalDate, Long> = emptyMap(),
    val hours: List<Long> = List(24) { 0L },
    val uniqueAlbums: Int = albums.size,
) {
    val favoriteHour
        get() = hours.indices.maxByOrNull { hours[it] } ?: 0

    val bestDay
        get() = days.maxByOrNull { it.value }?.key
}

data class RecapSlide(
    val eyebrow: String,
    val title: String,
    val value: String,
    val caption: String,
    val ranking: List<Ranking> = emptyList(),
    val teaser: String = "",
    val shape: RecapThemeShape = RecapThemeShape.FLOWER,
    val countTarget: Long? = null,
    val hours: List<Long> = emptyList(),
    val type: RecapSlideType = RecapSlideType.HERO,
)

object RecapGenerator {
    fun period(period: Period, now: ZonedDateTime = ZonedDateTime.now()): TimeWindow {
        val start =
            when (period) {
                Period.MONTH -> now.toLocalDate().withDayOfMonth(1)
                Period.THREE -> now.toLocalDate().minusMonths(3)
                Period.SIX -> now.toLocalDate().minusMonths(6)
                Period.YEAR -> LocalDate.of(now.year, 1, 1)
                Period.ALL -> LocalDate.of(1970, 1, 1)
            }.atStartOfDay(now.zone)
        return TimeWindow(
            start.toInstant().toEpochMilli(),
            now.toInstant().toEpochMilli() + 1,
            period.label,
        )
    }

    /** Live all-time recap up to [now], independent of season or calendar year. */
    fun current(now: ZonedDateTime = ZonedDateTime.now()): TimeWindow =
        period(Period.ALL, now).copy(label = "Current")

    fun season(season: Season, year: Int, zone: ZoneId = ZoneId.systemDefault()): TimeWindow {
        val date =
            when (season) {
                Season.WINTER -> LocalDate.of(year - 1, 12, 1)
                Season.SPRING -> LocalDate.of(year, 3, 1)
                Season.SUMMER -> LocalDate.of(year, 6, 1)
                Season.AUTUMN -> LocalDate.of(year, 9, 1)
            }
        return TimeWindow(
            date.atStartOfDay(zone).toInstant().toEpochMilli(),
            date.plusMonths(3).atStartOfDay(zone).toInstant().toEpochMilli(),
            "${season.label} $year",
        )
    }

    /**
     * Returns the most recently completed calendar season relative to [today].
     * E.g. starting Sept 1 -> Summer of [today.year] just ended; starting Dec 1 -> Autumn ended;
     * starting Mar 1 -> Winter ended; starting Jun 1 -> Spring ended.
     */
    fun completedSeason(
        today: LocalDate = LocalDate.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): CompletedSeason {
        val (completedSeason, seasonYear) =
            when (today.monthValue) {
                in 3..5 -> Season.WINTER to today.year
                in 6..8 -> Season.SPRING to today.year
                in 9..11 -> Season.SUMMER to today.year
                12 -> Season.AUTUMN to today.year
                else -> Season.AUTUMN to (today.year - 1)
            }
        return CompletedSeason(
            season = completedSeason,
            year = seasonYear,
            window = season(completedSeason, seasonYear, zone),
        )
    }

    fun year(year: Int, zone: ZoneId = ZoneId.systemDefault()) =
        TimeWindow(
            LocalDate.of(year, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli(),
            LocalDate.of(year + 1, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli(),
            year.toString(),
        )

    fun aggregate(
        history: List<Listen>,
        window: TimeWindow,
        zone: ZoneId = ZoneId.systemDefault(),
        mergeArtists: Boolean = true,
    ): MusicStats {
        val rows =
            history.filter {
                it.startedAt >= window.start && it.startedAt < window.end && it.listenedMs > 0
            }
        val credits = ArtistCredits(history.map { it.artist }, mergeArtists)
        val artistRanks =
            credits
                .groups(rows) { it.artist }
                .map { group ->
                    Ranking(
                        group.name,
                        "Artist",
                        group.items.sumOf { it.listenedMs },
                        group.items.count { it.counted },
                        group.items.first().artwork,
                    )
                }
                .sortedWith(
                    compareByDescending<Ranking> { it.listenedMs }
                        .thenByDescending { it.plays }
                        .thenBy { it.name }
                )
        fun rank(
            key: (Listen) -> String,
            detail: (Listen) -> String,
            track: Boolean = false,
            displayName: ((Listen, String) -> String)? = null,
        ): List<Ranking> =
            rows
                .groupBy(key)
                .map { (name, group) ->
                    val first = group.first()
                    Ranking(
                        when {
                            displayName != null -> displayName(first, name)
                            track -> first.title
                            else -> name
                        },
                        detail(first),
                        group.sumOf { it.listenedMs },
                        group.count { it.counted },
                        first.artwork,
                        if (track) first.trackId else null,
                    )
                }
                .sortedWith(
                    compareByDescending<Ranking> { it.listenedMs }
                        .thenByDescending { it.plays }
                        .thenBy { it.name }
                )
        val albumRanks =
            rank(
                key = { "${it.album} • ${credits.artists(it.artist).first().name}" },
                detail = { credits.artists(it.artist).first().name },
                displayName = { first, fallback -> first.album.ifBlank { fallback } },
            )
        val countedAlbums =
            rows
                .filter { it.counted }
                .map { "${it.album.ifBlank { it.title }}::${credits.artists(it.artist).first().key}" }
                .distinct()
                .size
        val days =
            rows
                .groupBy { Instant.ofEpochMilli(it.startedAt).atZone(zone).toLocalDate() }
                .mapValues { (_, v) -> v.sumOf { it.listenedMs } }
        val byHour =
            rows
                .groupBy { Instant.ofEpochMilli(it.startedAt).atZone(zone).hour }
                .mapValues { (_, v) -> v.sumOf { it.listenedMs } }
        return MusicStats(
            totalMs = rows.sumOf { it.listenedMs },
            plays = rows.count { it.counted },
            uniqueTracks = rows.filter { it.counted }.map { it.trackId }.distinct().size,
            uniqueArtists =
                rows
                    .filter { it.counted }
                    .flatMap { credits.artists(it.artist) }
                    .distinctBy { it.key }
                    .size,
            tracks = rank({ it.trackId.toString() }, { it.artist }, true),
            artists = artistRanks,
            albums = albumRanks,
            genres = rank({ it.genre.ifBlank { "Not specified" } }, { "Genre" }),
            days = days,
            hours = List(24) { byHour[it] ?: 0 },
            uniqueAlbums = countedAlbums,
        )
    }

    fun demo(tracks: List<Track> = emptyList()): MusicStats {
        val titles =
            listOf(
                "Light Within",
                "On the Same Wavelength",
                "Warm Breeze",
                "After the Rain",
                "Before Dawn",
            )
        val artists =
            listOf(
                "Moon",
                "Sea",
                "North",
                "Quiet City",
                "Orbit",
                "Velvet",
                "Echo",
                "Horizon",
                "Solstice",
                "Drift",
            )
        val distinctTracks =
            tracks.distinctBy { it.album to it.artist } +
                tracks.filterNot { candidate ->
                    tracks.distinctBy { it.album to it.artist }.any { it.id == candidate.id }
                }
        val ranks =
            (0..4).map { i ->
                val t = distinctTracks.getOrNull(i)
                Ranking(
                    t?.title ?: titles[i],
                    t?.artist ?: artists[i],
                    (250 - i * 32) * 60_000L,
                    80 - i * 12,
                    t?.artwork ?: "",
                    t?.id,
                )
            }
        val credits =
            if (tracks.isNotEmpty()) ArtistCredits(tracks.map { it.artist }, true) else null
        val realArtists =
            distinctTracks
                .mapIndexed { i, t ->
                    val artistName = credits?.artists(t.artist)?.firstOrNull()?.name ?: t.artist
                    Ranking(
                        name = artistName,
                        detail = "Artist",
                        listenedMs = (780 - (i * 55).coerceAtMost(600)) * 60_000L,
                        plays = (180 - (i * 14).coerceAtMost(140)).coerceAtLeast(12),
                        artwork = t.artwork,
                    )
                }
                .groupBy { it.name.lowercase() }
                .values
                .map { group ->
                    group.first().copy(
                        listenedMs = group.sumOf { it.listenedMs },
                        plays = group.sumOf { it.plays },
                    )
                }
                .sortedByDescending { it.listenedMs }
                .take(10)
        val demoArtists =
            if (realArtists.size >= 5) realArtists
            else {
                val existing = realArtists.map { it.name.lowercase() }.toSet()
                realArtists +
                    artists
                        .filterNot { it.lowercase() in existing }
                        .take(10 - realArtists.size)
                        .mapIndexed { idx, fallback ->
                            val i = realArtists.size + idx
                            Ranking(
                                name = fallback,
                                detail = "Artist",
                                listenedMs = (540 - i * 42).coerceAtLeast(90) * 60_000L,
                                plays = (120 - i * 10).coerceAtLeast(15),
                                artwork = "",
                            )
                        }
            }
        val demoAlbums =
            ranks
                .mapIndexed { i, r ->
                    r.copy(
                        name = distinctTracks.getOrNull(i)?.album?.ifBlank { "Chapter ${i + 1}" }
                            ?: "Chapter ${i + 1}",
                        detail = r.detail,
                        listenedMs = (320 - i * 45) * 60_000L,
                        plays = 64 - i * 10,
                    )
                }
                .groupBy { it.name to it.detail }
                .values
                .map { rows ->
                    rows.first().copy(
                        listenedMs = rows.sumOf { it.listenedMs },
                        plays = rows.sumOf { it.plays },
                    )
                }
                .sortedByDescending { it.listenedMs }
        return MusicStats(
            totalMs = 13_407 * 60_000L,
            plays = 2_184,
            uniqueTracks = 312,
            uniqueArtists = demoArtists.size.coerceAtLeast(64),
            tracks = ranks,
            artists = demoArtists,
            albums = demoAlbums,
            genres = listOf(Ranking("Indie", "Genre", 4_000 * 60_000L, 900)),
            days = mapOf(LocalDate.now().minusDays(7) to 240 * 60_000L),
            hours =
                List(24) { h ->
                    when (h) {
                        in 19..23 -> (h - 15) * 90_000L
                        in 8..11 -> 120_000L
                        in 13..18 -> 180_000L
                        else -> 35_000L
                    }
                },
            uniqueAlbums = 48,
        )
    }

    fun slides(
        stats: MusicStats,
        label: String,
        year: Boolean,
        strings: dev.lad.i18n.TextProvider,
    ): List<RecapSlide> =
        slides(stats, label, if (year) RecapKind.YEAR else RecapKind.SEASON, strings)

    fun slides(
        stats: MusicStats,
        label: String,
        kind: RecapKind,
        strings: dev.lad.i18n.TextProvider,
    ): List<RecapSlide> {
        val minutes = stats.totalMs / 60_000
        val topTrack = stats.tracks.firstOrNull()
        val topArtist = stats.artists.firstOrNull()
        val topAlbum = stats.albums.firstOrNull()
        val heroSticker =
            when (kind) {
                RecapKind.YEAR -> strings[R.string.recap_sticker_pressed_play]
                RecapKind.SEASON -> strings[R.string.recap_sticker_pressed_play_season]
                RecapKind.CURRENT -> strings[R.string.recap_sticker_pressed_play_now]
            }
        val heroValue =
            when (kind) {
                RecapKind.CURRENT -> strings[R.string.current_recap_hero_title]
                else -> label
            }
        return listOf(
            RecapSlide(
                eyebrow = strings[R.string.lad_recap],
                title = heroSticker,
                value = heroValue,
                caption =
                    strings.format(
                        R.string.plays_tracks_artists,
                        strings.plural(R.plurals.play_count, stats.plays, stats.plays),
                        strings.plural(R.plurals.artist_count, stats.uniqueArtists, stats.uniqueArtists),
                        strings.plural(R.plurals.album_count, stats.uniqueAlbums, stats.uniqueAlbums),
                    ),
                ranking = stats.tracks.take(3),
                shape = RecapThemeShape.COOKIE,
                type = RecapSlideType.HERO,
            ),
            RecapSlide(
                eyebrow = strings[R.string.every_minute],
                title = strings[R.string.recap_sticker_time],
                value = "%,d".format(minutes),
                caption = strings.plural(R.plurals.minutes_listening_label, minutes),
                shape = RecapThemeShape.CIRCLE,
                countTarget = minutes,
                hours = stats.hours,
                type = RecapSlideType.TIME,
            ),
            RecapSlide(
                eyebrow = strings[R.string.recap_generator_on_repeat],
                title = strings[R.string.recap_sticker_top_track],
                value = topTrack?.name ?: strings[R.string.more_to_come],
                caption = topTrack?.detail ?: strings[R.string.listen_to_music_to_see_it],
                ranking = stats.tracks.take(4),
                shape = RecapThemeShape.COOKIE,
                type = RecapSlideType.TOP_TRACK,
            ),
            RecapSlide(
                eyebrow = strings[R.string.your_voice],
                title = strings[R.string.recap_sticker_top_artist],
                value = topArtist?.name ?: strings[R.string.new_discoveries],
                caption =
                    strings.plural(
                        R.plurals.artists_in_your_history,
                        stats.uniqueArtists,
                        stats.uniqueArtists,
                    ),
                ranking = stats.artists.take(5),
                shape = RecapThemeShape.FLOWER,
                type = RecapSlideType.TOP_ARTIST,
            ),
            RecapSlide(
                eyebrow = strings[R.string.close_to_your_heart],
                title = strings[R.string.recap_sticker_artist_mix],
                value =
                    strings.plural(
                        R.plurals.artist_count,
                        stats.uniqueArtists,
                        stats.uniqueArtists,
                    ),
                caption =
                    strings.plural(R.plurals.song_count, stats.uniqueTracks, stats.uniqueTracks),
                ranking = stats.artists.take(12),
                shape = RecapThemeShape.CLOVER,
                countTarget = stats.uniqueArtists.toLong(),
                type = RecapSlideType.ARTIST_MIX,
            ),
            RecapSlide(
                eyebrow = strings[R.string.the_whole_story],
                title = strings[R.string.recap_sticker_top_album],
                value = topAlbum?.name ?: strings[R.string.the_first_chapter],
                caption = topAlbum?.detail ?: strings[R.string.listen_to_music_to_see_it],
                ranking = stats.albums.take(5),
                shape = RecapThemeShape.SUNNY,
                type = RecapSlideType.TOP_ALBUM,
            ),
            RecapSlide(
                eyebrow = strings[R.string.keep_the_feeling],
                title = strings[R.string.recap_sticker_summary],
                value = label,
                caption = strings.plural(R.plurals.hours, minutes / 60, minutes / 60),
                ranking = stats.tracks.take(3),
                shape = RecapThemeShape.FLOWER,
                hours = stats.hours,
                type = RecapSlideType.FINALE,
            ),
        )
    }
}
