package dev.lad.statistics

import java.time.*
import org.junit.Assert.*
import org.junit.Test

class RecapGeneratorTest {
    @Test
    fun briefOpensDoNotInflateUniqueTracksOrPlayCounts() {
        val rows =
            listOf(
                dev.lad.data.Listen("a", 1, "A", "Artist A", "Album", "", "", 1000, 500, false),
                dev.lad.data.Listen("b", 2, "B", "Artist B", "Album", "", "", 2000, 31000, true),
                dev.lad.data.Listen(
                    "b:later",
                    2,
                    "B",
                    "Artist B",
                    "Album",
                    "",
                    "",
                    3000,
                    2000,
                    false,
                ),
            )
        val stats = RecapGenerator.aggregate(rows, TimeWindow(0, 10000, "Test"), ZoneOffset.UTC)
        assertEquals(1, stats.plays)
        assertEquals(1, stats.uniqueTracks)
        assertEquals(1, stats.uniqueArtists)
        assertEquals(1, stats.uniqueAlbums)
        assertEquals(33500L, stats.totalMs)
    }

    @Test
    fun demoWorksWithoutTracksOrRealHistory() {
        val stats = RecapGenerator.demo()
        val slides =
            RecapGenerator.slides(
                stats,
                "2026",
                RecapKind.YEAR,
                dev.lad.i18n.TextProvider { id, _ -> "message:$id" },
            )
        assertEquals(7, slides.size)
        assertEquals(5, stats.tracks.size)
        assertTrue(stats.artists.size >= 5)
        assertTrue(stats.uniqueAlbums > 0)
        assertTrue(slides.all { it.title.isNotBlank() && it.value.isNotBlank() })
        assertEquals(
            listOf(
                RecapSlideType.HERO,
                RecapSlideType.TIME,
                RecapSlideType.TOP_TRACK,
                RecapSlideType.TOP_ARTIST,
                RecapSlideType.ARTIST_MIX,
                RecapSlideType.TOP_ALBUM,
                RecapSlideType.FINALE,
            ),
            slides.map { it.type },
        )
    }

    @Test
    fun currentWindowCoversAllRecordedListeningHistory() {
        val now = ZonedDateTime.of(2026, 12, 2, 18, 0, 0, 0, ZoneOffset.UTC)
        val w = RecapGenerator.current(now)
        assertEquals(0L, w.start)
        assertEquals(now.toInstant().toEpochMilli() + 1, w.end)
        val slides =
            RecapGenerator.slides(
                RecapGenerator.demo(),
                "Now",
                RecapKind.CURRENT,
                dev.lad.i18n.TextProvider { id, _ -> "message:$id" },
            )
        assertEquals(7, slides.size)
        assertEquals(RecapSlideType.HERO, slides.first().type)
    }

    @Test
    fun winterSpansYearBoundary() {
        val w = RecapGenerator.season(Season.WINTER, 2026, ZoneOffset.UTC)
        assertEquals(Instant.parse("2025-12-01T00:00:00Z").toEpochMilli(), w.start)
        assertEquals(Instant.parse("2026-03-01T00:00:00Z").toEpochMilli(), w.end)
    }

    @Test
    fun monthStartsAtLocalMidnight() {
        val now = ZonedDateTime.of(2026, 10, 4, 16, 0, 0, 0, ZoneId.of("Europe/Moscow"))
        val w = RecapGenerator.period(Period.MONTH, now)
        assertEquals(Instant.parse("2026-09-30T21:00:00Z").toEpochMilli(), w.start)
    }

    @Test
    fun completedSeasonDetectsEndOfEverySeasonAndYearBoundary() {
        val endOfSummer = RecapGenerator.completedSeason(LocalDate.of(2026, 9, 1), ZoneOffset.UTC)
        assertEquals(Season.SUMMER, endOfSummer.season)
        assertEquals(2026, endOfSummer.year)
        assertEquals("SUMMER:2026", endOfSummer.key)

        val endOfAutumn = RecapGenerator.completedSeason(LocalDate.of(2026, 12, 5), ZoneOffset.UTC)
        assertEquals(Season.AUTUMN, endOfAutumn.season)
        assertEquals(2026, endOfAutumn.year)
        assertEquals("AUTUMN:2026", endOfAutumn.key)

        val januaryStillReferencesCompletedAutumn =
            RecapGenerator.completedSeason(LocalDate.of(2027, 1, 15), ZoneOffset.UTC)
        assertEquals(Season.AUTUMN, januaryStillReferencesCompletedAutumn.season)
        assertEquals(2026, januaryStillReferencesCompletedAutumn.year)
        assertEquals("AUTUMN:2026", januaryStillReferencesCompletedAutumn.key)

        val endOfWinter = RecapGenerator.completedSeason(LocalDate.of(2027, 3, 1), ZoneOffset.UTC)
        assertEquals(Season.WINTER, endOfWinter.season)
        assertEquals(2027, endOfWinter.year)
        assertEquals("WINTER:2027", endOfWinter.key)

        val endOfSpring = RecapGenerator.completedSeason(LocalDate.of(2027, 6, 2), ZoneOffset.UTC)
        assertEquals(Season.SPRING, endOfSpring.season)
        assertEquals(2027, endOfSpring.year)
        assertEquals("SPRING:2027", endOfSpring.key)
    }

    @Test
    fun demoPreservesDistinctAlbumArtistOrderBeforeDuplicates() {
        fun track(id: Long, title: String, artist: String, album: String) =
            dev.lad.data.Track(
                id = id,
                uri = "content://media/$id",
                title = title,
                artist = artist,
                album = album,
                albumId = id,
                durationMs = 180_000L,
            )

        val library =
            listOf(
                track(1, "Track One", "Artist A", "Album One"),
                track(2, "Track Two Duplicate", "Artist A", "Album One"),
                track(3, "Track Three", "Artist A", "Album Two"),
                track(4, "Track Four SameAlbumDiffArtist", "Artist B", "Album One"),
                track(5, "Track Five Duplicate", "Artist A", "Album Two"),
                track(6, "Track Six", "Artist C", "Album Three"),
            )

        val stats = RecapGenerator.demo(library)

        // First 4 slots must be the 4 distinct (album, artist) tracks in exact first-seen order;
        // 5th slot backfills with the first leftover duplicate in original order.
        assertEquals(listOf(1L, 3L, 4L, 6L, 2L), stats.tracks.map { it.trackId })
        assertEquals(
            listOf(
                "Track One",
                "Track Three",
                "Track Four SameAlbumDiffArtist",
                "Track Six",
                "Track Two Duplicate",
            ),
            stats.tracks.map { it.name },
        )
        // Album One by Artist A combines Track 1 and Track 2 into a single grouped album entry.
        assertEquals(4, stats.albums.size)
        assertEquals("Album One", stats.albums.first().name)
        assertEquals("Artist A", stats.albums.first().detail)
        // Artists should keep real artists first and pad to at least 5 entries.
        assertTrue(stats.artists.size >= 5)
        assertTrue(
            stats.artists.take(3).map { it.name }.containsAll(listOf("Artist A", "Artist B", "Artist C"))
        )
    }

    @Test
    fun demoHandlesLargeTrackLibraryQuickly() {
        val largeLibrary =
            List(10_000) { i ->
                val artistIdx = i % 200
                val albumIdx = i % 500
                dev.lad.data.Track(
                    id = i.toLong() + 1L,
                    uri = "content://media/${i + 1}",
                    title = "Song $i",
                    artist = "Artist $artistIdx",
                    album = "Album $albumIdx",
                    albumId = albumIdx.toLong(),
                    durationMs = 200_000L,
                )
            }

        val startNs = System.nanoTime()
        val stats = RecapGenerator.demo(largeLibrary)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), stats.tracks.map { it.trackId })
        assertEquals(10, stats.artists.size)
        assertEquals(5, stats.albums.size)
        assertTrue(
            "RecapGenerator.demo() took ${elapsedMs}ms for 10,000 tracks (expected < 3000ms)",
            elapsedMs < 3_000L,
        )
    }
}
