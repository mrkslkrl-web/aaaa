package app.solco.music

import app.solco.music.data.model.AlbumRecord
import app.solco.music.data.model.ArtistRecord
import app.solco.music.data.model.ChunkRecord
import app.solco.music.data.model.GoalRule
import app.solco.music.data.model.GoalsConfig
import app.solco.music.data.model.KvRecord
import app.solco.music.data.model.Mood
import app.solco.music.data.model.NameRecord
import app.solco.music.data.model.ReviewRecord
import app.solco.music.data.model.TrackRecord
import app.solco.music.data.model.TrackReviewEntry
import app.solco.music.data.model.UwuTournament
import app.solco.music.domain.ModelEngine
import app.solco.music.domain.RatingEngine
import app.solco.music.domain.RawStoreSnapshot
import app.solco.music.domain.TextNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class SolcoCoreEnginesTest {

    @Test
    fun bayesianAlbumRating_shortAllGoodAlbumIsSlightlyLowerThanLongAllGoodAlbum() {
        val shortAlbum = (1..4).associate { "t$it" to TrackReviewEntry(mood = Mood.GOOD.value) }
        val mediumAlbum = (1..10).associate { "t$it" to TrackReviewEntry(mood = Mood.GOOD.value) }
        val longAlbum = (1..18).associate { "t$it" to TrackReviewEntry(mood = Mood.GOOD.value) }

        val shortScore = RatingEngine.computeFromTracks(shortAlbum)!!.score
        val mediumScore = RatingEngine.computeFromTracks(mediumAlbum)!!.score
        val longScore = RatingEngine.computeFromTracks(longAlbum)!!.score

        assertTrue("Short ($shortScore) should be < medium ($mediumScore)", shortScore < mediumScore)
        assertTrue("Medium ($mediumScore) should be < long ($longScore)", mediumScore < longScore)
        assertTrue("All Bello scores should stay in 7.0..8.3 range", shortScore in 7.0..8.0 && longScore in 7.9..8.3)
    }

    @Test
    fun reviewSorting_keepsHighToLowOrderEvenWhenCalculatedScoreIsHidden() {
        val highTracks = RatingEngine.encodeTrackReviews(
            (1..10).associate { "h$it" to TrackReviewEntry(mood = Mood.AMAZING.value) }
        )
        val midTracks = RatingEngine.encodeTrackReviews(
            (1..10).associate { "m$it" to TrackReviewEntry(mood = Mood.GOOD.value) }
        )
        val lowTracks = RatingEngine.encodeTrackReviews(
            (1..10).associate { "l$it" to TrackReviewEntry(mood = Mood.DISLIKE.value) }
        )

        val rLow = ReviewRecord("album:low", "album", "low", rating = null, mood = null, day = "2026-01-03", tracksJson = lowTracks)
        val rHigh = ReviewRecord("album:high", "album", "high", rating = null, mood = null, day = "2026-01-01", tracksJson = highTracks)
        val rMid = ReviewRecord("album:mid", "album", "mid", rating = null, mood = null, day = "2026-01-02", tracksJson = midTracks)

        // When hidden, displayScore returns (null, null) for track-only reviews...
        val (hiddenScore, hiddenMood) = RatingEngine.displayScore(rHigh, showCalculatedScore = false)
        assertNull(hiddenScore)
        assertNull(hiddenMood)

        // ...yet sorting STILL ranks high -> mid -> low!
        val sorted = listOf(rLow, rHigh, rMid).sortedByDescending { RatingEngine.sortScore(it) }
        assertEquals(listOf("album:high", "album:mid", "album:low"), sorted.map { it.id })
    }

    @Test
    fun artistDeduplication_unifiesSpotifyDeezerAndSyntheticAndSumsAllPlays() {
        val spArtistId = "0OdUWJ0sBjDrqHygGUXeCF"
        val dzArtistId = "dz:12345"
        val synArtistId = "n:band of horses"

        val raw = RawStoreSnapshot(
            artists = mapOf(
                spArtistId to ArtistRecord(spArtistId, "Band of Horses", "https://img/sp.jpg", "ok"),
                dzArtistId to ArtistRecord(dzArtistId, "Band Of Horses", null, "ok"),
                synArtistId to ArtistRecord(synArtistId, "band of horses", null, "stub")
            ),
            tracks = mapOf(
                "spTrack1" to TrackRecord("spTrack1", "The Funeral", "al1", 320_000L, null, """[["$spArtistId","Band of Horses"]]""", null, "ok"),
                "dz:999" to TrackRecord("dz:999", "Is There a Ghost", "dz:al2", 180_000L, null, """[["$dzArtistId","Band Of Horses"]]""", null, "ok"),
                "synTrack" to TrackRecord("synTrack", "No One's Gonna Love You", null, 210_000L, null, """[[null,"Band of Horses"]]""", null, "part")
            ),
            names = mapOf(
                "n1" to NameRecord("n1", "k1", "Band of Horses", "Is There a Ghost", "", "dz:999", "ok"),
                "n2" to NameRecord("n2", "k2", "Band of Horses", "No One's Gonna Love You", "", "synTrack", "ok")
            ),
            chunks = mapOf(
                "sp:2026-01" to ChunkRecord("sp:2026-01", "sp", """[[1700000100,320000,"spTrack1"],[1700000500,320000,"spTrack1"]]""", 2),
                "lfm:2026-01" to ChunkRecord("lfm:2026-01", "lfm", """[[1700001000,"n1"],[1700002000,"n2"]]""", 2)
            )
        )

        val model = ModelEngine.buildModel(raw)
        val stats = ModelEngine.computeStats(model, "all")

        // All 3 duplicate artist IDs must map to the single Spotify canonical ID
        assertEquals(spArtistId, model.artistCanon[spArtistId])
        assertEquals(spArtistId, model.artistCanon[dzArtistId])
        assertEquals(spArtistId, model.artistCanon[synArtistId])
        assertEquals(1, stats.artist.size)

        // All 4 plays (2 Spotify + 1 Deezer + 1 Synthetic) must be summed on the canonical artist!
        val artStat = stats.artist[spArtistId]
        assertNotNull(artStat)
        assertEquals(4, artStat!!.plays)
        assertEquals(3, artStat.songs)
    }

    @Test
    fun albumEditionDeduplication_collapsesStandardAndDeluxeIntoOneCanonicalAlbum() {
        val artId = "1234567890123456789012"
        val stdId = "aaaaaaaaaaaaaaaaaaaaaa"
        val dlxId = "bbbbbbbbbbbbbbbbbbbbbb"

        val raw = RawStoreSnapshot(
            artists = mapOf(artId to ArtistRecord(artId, "Test Artist", null, "ok")),
            tracks = mapOf(
                "t1" to TrackRecord("t1", "Song One", stdId, 200_000L, null, """[["$artId","Test Artist"]]""", null, "ok", 1, 1),
                "t2" to TrackRecord("t2", "Song Two", stdId, 210_000L, null, """[["$artId","Test Artist"]]""", null, "ok", 1, 2),
                "t3" to TrackRecord("t3", "Song Three", stdId, 220_000L, null, """[["$artId","Test Artist"]]""", null, "ok", 1, 3),
                "t4" to TrackRecord("t4", "Song Four", stdId, 230_000L, null, """[["$artId","Test Artist"]]""", null, "ok", 1, 4),
                "d1" to TrackRecord("d1", "Song One (Remastered)", dlxId, 200_500L, null, """[["$artId","Test Artist"]]""", null, "ok", 1, 1),
                "d2" to TrackRecord("d2", "Song Two", dlxId, 210_000L, null, """[["$artId","Test Artist"]]""", null, "ok", 1, 2),
                "d3" to TrackRecord("d3", "Song Three", dlxId, 220_000L, null, """[["$artId","Test Artist"]]""", null, "ok", 1, 3),
                "d4" to TrackRecord("d4", "Song Four", dlxId, 230_000L, null, """[["$artId","Test Artist"]]""", null, "ok", 1, 4),
                "d5" to TrackRecord("d5", "Bonus Track", dlxId, 190_000L, null, """[["$artId","Test Artist"]]""", null, "ok", 1, 5)
            ),
            albums = mapOf(
                stdId to AlbumRecord(stdId, "Midnight Sun", "album", 4, "2024-05-01", "https://img/std.jpg", """[["$artId","Test Artist"]]""", """["t1","t2","t3","t4"]""", "ok"),
                dlxId to AlbumRecord(dlxId, "Midnight Sun (Deluxe Edition)", "album", 5, "2024-11-01", "https://img/dlx.jpg", """[["$artId","Test Artist"]]""", """["d1","d2","d3","d4","d5"]""", "ok")
            )
        )

        val model = ModelEngine.buildModel(raw)
        val canonStd = model.albumCanon[stdId]
        val canonDlx = model.albumCanon[dlxId]
        assertEquals(canonStd, canonDlx)
        val canonicalAlbums = model.albums.values.filter { it.aliasOf == null }
        assertEquals(1, canonicalAlbums.size)
        assertEquals(2, canonicalAlbums.first().editions.size)
    }

    @Test
    fun textNormalizer_stripsFeaturingAndEditionsAndHashesDeterministically() {
        assertEquals("blinding lights", TextNormalizer.cleanTrackTitle("Blinding Lights (feat. Rosalía) - 2020 Remastered"))
        assertEquals("midnight sun", TextNormalizer.cleanAlbumTitle("Midnight Sun (Super Deluxe Edition)"))
        val h1 = TextNormalizer.nameIdHash(TextNormalizer.nameKey("Daft Punk", "One More Time", "Discovery"))
        val h2 = TextNormalizer.nameIdHash(TextNormalizer.nameKey("Daft Punk", "One More Time", "Discovery"))
        assertTrue(h1.startsWith("n"))
        assertEquals(h1, h2)
    }

    @Test
    fun uwuFufuBracket_advancesToChampion() {
        val seed = ModelEngine.buildBracketSeed(listOf("A", "B", "C", "D"), shuffle = false)
        var t = UwuTournament("id1", "Test", "artist", seed = seed, picks = emptyList())
        val s1 = ModelEngine.evaluateBracket(t)
        assertFalse(s1.done)
        assertEquals("A", s1.a)
        assertEquals("B", s1.b)

        t = t.copy(picks = listOf(0, 1, 0)) // A beats B, D beats C, A beats D
        val finalState = ModelEngine.evaluateBracket(t)
        assertTrue(finalState.done)
        assertEquals("A", finalState.champion)
    }

    @Test
    fun goalsProgress_computesBalanceAccurately() {
        val today = LocalDate.of(2026, 5, 10)
        val goals = GoalsConfig(album = GoalRule(start = "2026-05-05", per = 1))
        val reviews = listOf(
            ReviewRecord("album:1", "album", "1", day = "2026-05-05", created = 1000L),
            ReviewRecord("album:2", "album", "2", day = "2026-05-06", created = 2000L),
            ReviewRecord("album:3", "album", "3", day = "2026-05-10", created = 3000L)
        )
        val prog = ModelEngine.computeGoalProgress(reviews, "album", goals, today = today)
        // Elapsed full days before May 10 = 5 (May 5..9), 3 reviews done -> balance = 3 - 5 = -2, todayCount = 1
        assertEquals(5, prog.elapsed)
        assertEquals(3, prog.count)
        assertEquals(1, prog.todayCount)
        assertEquals(-2, prog.balance)
    }

    @Test
    fun stubTrackFallback_usesNameRecordAndNeverCreatesQuestionMarkArtist() {
        val raw = RawStoreSnapshot(
            tracks = mapOf(
                "stub1" to TrackRecord("stub1", "?", null, 0L, null, "[]", null, "stub"),
                "orphan1" to TrackRecord("orphan1", "?", null, 0L, null, """[[null,"?"]]""", null, "stub")
            ),
            names = mapOf(
                "n1" to NameRecord("n1", "k1", "Måneskin", "Zitti e buoni", "Teatro d'ira", "stub1", "ok")
            ),
            chunks = mapOf(
                "sp:2026-01" to ChunkRecord("sp:2026-01", "sp", """[[1700002000,180000,"orphan1"]]""", 1),
                "lfm:2026-01" to ChunkRecord("lfm:2026-01", "lfm", """[[1700003000,"n1"]]""", 1)
            )
        )
        val model = ModelEngine.buildModel(raw)
        val stats = ModelEngine.computeStats(model, "all")

        assertEquals("Zitti e buoni", model.tracks["stub1"]?.name)
        assertTrue(stats.artist.keys.none { model.artists[it]?.name == "?" || it == "n:" })
        assertEquals(1, stats.artist.size)
        assertEquals("Måneskin", model.artists[stats.artist.keys.first()]?.name)
    }

    @Test
    fun directLocalScrobbles_countedAndDeduplicatedAgainstLastFm() {
        val artId = "1234567890123456789012"
        val raw = RawStoreSnapshot(
            artists = mapOf(artId to ArtistRecord(artId, "Geolier", null, "ok")),
            tracks = mapOf(
                "t1" to TrackRecord("t1", "I P' ME, TU P' TE", null, 190_000L, null, """[["$artId","Geolier"]]""", null, "ok")
            ),
            names = mapOf(
                "n1" to NameRecord("n1", "k1", "Geolier", "I P' ME, TU P' TE", "", "t1", "ok")
            ),
            chunks = mapOf(
                // 1 play from Last.fm at t=1000
                "lfm:2026-11" to ChunkRecord("lfm:2026-11", "lfm", """[[1700001000,"n1"]]""", 1),
                // Direct local scrobble at t=1030 (duplicate within 120s -> ignored!) + new play at t=2000 (counted!)
                "loc:2026-11" to ChunkRecord("loc:2026-11", "loc", """[[1700001030,"n1"],[1700002000,"n1"]]""", 2)
            )
        )
        val model = ModelEngine.buildModel(raw)
        val stats = ModelEngine.computeStats(model, "all")

        assertEquals(2, stats.totalPlays)
        assertEquals(2, stats.artist[artId]?.plays)
    }

    @Test
    fun spotifyReimport_deduplicatesLocAcrossDifferentTrackVersionsAndKeepsExactSpotifyHours() {
        val spArtId = "1234567890123456789012"
        val dzArtId = "dz:555"
        val spTrackId = "aaaaaaaaaaaaaaaaaaaaaa"
        val dzTrackId = "dz:999888"

        val raw = RawStoreSnapshot(
            artists = mapOf(
                spArtId to ArtistRecord(spArtId, "Lazza", null, "ok"),
                dzArtId to ArtistRecord(dzArtId, "Lazza", null, "ok")
            ),
            tracks = mapOf(
                spTrackId to TrackRecord(spTrackId, "Cenere", "al1", 208_000L, "IT123", """[["$spArtId","Lazza"]]""", null, "ok"),
                dzTrackId to TrackRecord(dzTrackId, "Cenere", "dz:al2", 208_000L, "IT123", """[["$dzArtId","Lazza"]]""", null, "ok")
            ),
            names = mapOf(
                "n_cenere" to NameRecord("n_cenere", "k1", "Lazza", "Cenere", "", dzTrackId, "ok"),
                "n_extra" to NameRecord("n_extra", "k2", "Lazza", "Cenere", "", dzTrackId, "ok")
            ),
            chunks = mapOf(
                // Spotify ZIP has play ending at t=1700001208 with exact 180_000ms played -> playTs = 1700001028
                // Plus a duplicate identical row in another chunk to test exact sp dedup
                "sp:2026-11" to ChunkRecord("sp:2026-11", "sp", """[[1700001208,180000,"$spTrackId"],[1700001208,180000,"$spTrackId"]]""", 2),
                // Direct scrobbler recorded the SAME listen on Spotishit at start t=1700001000 (resolved to Deezer dzTrackId!)
                // PLUS an earlier play at t=1700000100 that Spotify ZIP missed (should be KEPT!)
                "loc:2026-11" to ChunkRecord("loc:2026-11", "loc", """[[1700000100,"n_extra"],[1700001000,"n_cenere"]]""", 2)
            )
        )

        val model = ModelEngine.buildModel(raw)
        val stats = ModelEngine.computeStats(model, "all")

        // 1 play from Spotify ZIP (exact 180_000ms) + 1 earlier loc play missing from ZIP (track dur 208_000ms) = 2 plays total!
        // The overlapping loc play at t=1700001000 (even though it had dzTrackId!) MUST be deduplicated!
        assertEquals(2, stats.totalPlays)
        assertEquals(180_000L + 208_000L, stats.totalMs)
        assertEquals(2, stats.artist[spArtId]?.plays)
    }

    @Test
    fun scrobbleTracker_ignoresPausedEventsFromOtherApps() {
        val tracker = app.solco.music.service.ScrobbleSessionTracker()

        // Spotishit starts playing track at t=10_000ms
        val r1 = tracker.onMediaUpdate(
            pkg = "com.spotishit.app", artist = "Marracash", track = "Crudelia", album = "Persona",
            durationMs = 200_000L, artUri = null,
            isPlaying = true, isBuffering = false, isPausedOrStopped = false,
            positionMs = 0L, nowRt = 10_000L, nowSec = 1700000000L
        )
        assertNull(r1.committedScrobble)
        assertTrue(r1.isPlayingNow)

        // 10s later, YouTube emits a PAUSED update — MUST NOT touch Spotishit's active session!
        val r2 = tracker.onMediaUpdate(
            pkg = "com.google.android.youtube", artist = "Some Channel", track = "Some Video", album = "",
            durationMs = 600_000L, artUri = null,
            isPlaying = false, isBuffering = false, isPausedOrStopped = true,
            positionMs = 50_000L, nowRt = 20_000L, nowSec = 1700000010L
        )
        assertNull(r2.committedScrobble)
        assertEquals("com.spotishit.app", tracker.currentSession?.pkg)
        assertTrue(r2.isPlayingNow)

        // 21s later (31s total on Spotishit), heartbeat tick fires -> MUST commit scrobble!
        val committed = tracker.onTick(nowRt = 41_000L)
        assertNotNull(committed)
        assertEquals("Crudelia", committed?.track)
        assertEquals("Marracash", committed?.artist)
    }

    @Test
    fun scrobbleTracker_handlesSeekbarTicksBufferingAndScreenOffSwitch() {
        val tracker = app.solco.music.service.ScrobbleSessionTracker()

        // Song 1 starts at rt=0
        tracker.onMediaUpdate(
            pkg = "com.spotishit.app", artist = "Sfera Ebbasta", track = "Visiera a Becco", album = "",
            durationMs = 180_000L, artUri = null,
            isPlaying = true, isBuffering = false, isPausedOrStopped = false,
            positionMs = 0L, nowRt = 0L, nowSec = 1700000000L
        )

        // Player sends seekbar tick every 5s up to 20s
        for (sec in listOf(5L, 10L, 15L, 20L)) {
            val r = tracker.onMediaUpdate(
                pkg = "com.spotishit.app", artist = "Sfera Ebbasta", track = "Visiera a Becco", album = "",
                durationMs = 180_000L, artUri = null,
                isPlaying = true, isBuffering = false, isPausedOrStopped = false,
                positionMs = sec * 1000L, nowRt = sec * 1000L, nowSec = 1700000000L + sec
            )
            assertNull(r.committedScrobble)
        }

        // Brief buffering for 4s (rt=20s..24s) -> must NOT count buffering time and must NOT clear session
        val rBuf = tracker.onMediaUpdate(
            pkg = "com.spotishit.app", artist = "Sfera Ebbasta", track = "Visiera a Becco", album = "",
            durationMs = 180_000L, artUri = null,
            isPlaying = false, isBuffering = true, isPausedOrStopped = false,
            positionMs = 20_000L, nowRt = 20_000L, nowSec = 1700000020L
        )
        assertFalse(rBuf.clearNowPlaying)

        // Resumes playing at rt=24s (still 20s accumulated)
        tracker.onMediaUpdate(
            pkg = "com.spotishit.app", artist = "Sfera Ebbasta", track = "Visiera a Becco", album = "",
            durationMs = 180_000L, artUri = null,
            isPlaying = true, isBuffering = false, isPausedOrStopped = false,
            positionMs = 20_000L, nowRt = 24_000L, nowSec = 1700000024L
        )

        // Screen off -> no timer fires, then Song 2 starts at rt=45s (20s + 21s = 41s played on Song 1!)
        val rSwitch = tracker.onMediaUpdate(
            pkg = "com.spotishit.app", artist = "Sfera Ebbasta", track = "Tran Tran", album = "",
            durationMs = 200_000L, artUri = null,
            isPlaying = true, isBuffering = false, isPausedOrStopped = false,
            positionMs = 0L, nowRt = 45_000L, nowSec = 1700000045L
        )
        assertNotNull(rSwitch.committedScrobble)
        assertEquals("Visiera a Becco", rSwitch.committedScrobble?.track)
        assertEquals("Tran Tran", tracker.currentSession?.track)
    }

    @Test
    fun scrobbleTracker_detectsTrackRepeatAfterScrobble() {
        val tracker = app.solco.music.service.ScrobbleSessionTracker()

        tracker.onMediaUpdate(
            pkg = "com.spotishit.app", artist = "Tedua", track = "Hoe", album = "La Divina Commedia",
            durationMs = 190_000L, artUri = null,
            isPlaying = true, isBuffering = false, isPausedOrStopped = false,
            positionMs = 0L, nowRt = 0L, nowSec = 1700000000L
        )
        val first = tracker.onTick(nowRt = 35_000L)
        assertNotNull(first)

        // User replays the exact same song from position 1000ms at rt=180s
        val repeat = tracker.onMediaUpdate(
            pkg = "com.spotishit.app", artist = "Tedua", track = "Hoe", album = "La Divina Commedia",
            durationMs = 190_000L, artUri = null,
            isPlaying = true, isBuffering = false, isPausedOrStopped = false,
            positionMs = 1_000L, nowRt = 180_000L, nowSec = 1700000180L
        )
        assertFalse(repeat.activeSession?.scrobbled ?: true)

        val second = tracker.onTick(nowRt = 215_000L)
        assertNotNull(second)
        assertEquals(1700000180L, second?.uts)
    }

    @Test
    fun spotifyStubImport_countsImmediatelyInLast7DaysAlbumRankings() {
        val nowSec = System.currentTimeMillis() / 1000L
        val twoDaysAgoEnd = nowSec - 2L * 86400L + 180L
        val artId = "1234567890123456789012"
        val existingAlbumId = "al_existing_locura"
        val existingTrackId = "dz:1001"
        val spStubExistingAlbum = "1111111111111111111111"
        val spStubNew1 = "2222222222222222222221"
        val spStubNew2 = "2222222222222222222222"
        val spStubNew3 = "2222222222222222222223"
        val spStubNew4 = "2222222222222222222224"

        val raw = RawStoreSnapshot(
            artists = mapOf(artId to ArtistRecord(artId, "Lazza", null, "ok")),
            albums = mapOf(
                existingAlbumId to AlbumRecord(
                    id = existingAlbumId,
                    name = "Locura",
                    type = "album",
                    total = 18,
                    date = "2024-09-20",
                    img = "https://img/locura.jpg",
                    artistsJson = """[["$artId","Lazza"]]""",
                    tracksJson = """["$existingTrackId"]""",
                    st = "ok"
                )
            ),
            tracks = mapOf(
                existingTrackId to TrackRecord(existingTrackId, "100 Messaggi", existingAlbumId, 200_000L, null, """[["$artId","Lazza"]]""", null, "ok"),
                // Newly imported Spotify stub matching existing album + existing song!
                spStubExistingAlbum to TrackRecord(
                    id = spStubExistingAlbum, name = "100 Messaggi", album = null, dur = 0L, isrc = null,
                    artistsJson = "[]", hintJson = """{"an":"Lazza","al":"Locura"}""", st = "stub"
                ),
                // 4 newly imported Spotify stubs from a brand-new album not yet in albumsMap
                spStubNew1 to TrackRecord(spStubNew1, "Intro", null, 0L, null, "[]", """{"an":"Lazza","al":"Nuovo Disco"}""", "stub"),
                spStubNew2 to TrackRecord(spStubNew2, "Track Due", null, 0L, null, "[]", """{"an":"Lazza","al":"Nuovo Disco"}""", "stub"),
                spStubNew3 to TrackRecord(spStubNew3, "Track Tre", null, 0L, null, "[]", """{"an":"Lazza","al":"Nuovo Disco"}""", "stub"),
                spStubNew4 to TrackRecord(spStubNew4, "Track Quattro", null, 0L, null, "[]", """{"an":"Lazza","al":"Nuovo Disco"}""", "stub")
            ),
            chunks = mapOf(
                "sp:2026-11" to ChunkRecord(
                    "sp:2026-11",
                    "sp",
                    """[
                        [$twoDaysAgoEnd,180000,"$spStubExistingAlbum"],
                        [${twoDaysAgoEnd + 300},180000,"$spStubExistingAlbum"],
                        [${twoDaysAgoEnd + 600},180000,"$spStubNew1"],
                        [${twoDaysAgoEnd + 900},180000,"$spStubNew2"],
                        [${twoDaysAgoEnd + 1200},180000,"$spStubNew3"],
                        [${twoDaysAgoEnd + 1500},180000,"$spStubNew4"]
                    ]""",
                    6
                )
            )
        )

        val model = ModelEngine.buildModel(raw)
        val stats7d = ModelEngine.computeStats(model, "d7")

        // 1. Existing album 'Locura' MUST immediately show the 2 newly imported stub plays in d7!
        assertEquals(2, stats7d.album[existingAlbumId]?.totalPlays)
        // 2. Brand-new album 'Nuovo Disco' (4 stub tracks) MUST immediately appear in d7 album rankings!
        val newAlbumEntry = stats7d.album.entries.firstOrNull { model.albums[it.key]?.name == "Nuovo Disco" }
        assertNotNull(newAlbumEntry)
        assertEquals(4, newAlbumEntry?.value?.totalPlays)
        assertTrue((model.albums[newAlbumEntry!!.key]?.total ?: 0) >= ModelEngine.ALBUM_MIN_TRACKS)
    }

    @Test
    fun listenBrainzChunks_countedAndDeduplicatedAgainstSpotifyAndDirect() {
        val artId = "1234567890123456789012"
        val raw = RawStoreSnapshot(
            artists = mapOf(artId to ArtistRecord(artId, "18K", null, "ok")),
            tracks = mapOf(
                "dz:777" to TrackRecord("dz:777", "Cuore", "dz:al1", 180_000L, null, """[["$artId","18K"]]""", null, "ok")
            ),
            names = mapOf(
                "n_cuore" to NameRecord("n_cuore", "k1", "18K", "Cuore", "", "dz:777", "ok")
            ),
            chunks = mapOf(
                // Play 1 from ListenBrainz at t=1700001000
                "lb:2026-12" to ChunkRecord("lb:2026-12", "lb", """[[1700001000,"n_cuore"],[1700002000,"n_cuore"]]""", 2),
                // Duplicate from Direct Tracking at t=1700001015 (within 300s -> MUST be deduplicated!)
                "loc:2026-12" to ChunkRecord("loc:2026-12", "loc", """[[1700001015,"n_cuore"]]""", 1)
            )
        )
        val model = ModelEngine.buildModel(raw)
        val stats = ModelEngine.computeStats(model, "all")
        assertEquals(2, stats.totalPlays)
        assertEquals(2, stats.artist[artId]?.plays)
    }

    @Test
    fun featuringArtists_extractedCanonicalizedAndCountedForEveryArtist() {
        // Verify protected artist names stay intact while multi-artist & (feat./con) strings split cleanly
        assertEquals(listOf("Tyler, The Creator"), TextNormalizer.splitArtistString("Tyler, The Creator"))
        assertEquals(
            listOf("Real Talk", "Nuck & CrashX", "IBRAH"),
            TextNormalizer.splitArtistString("Real Talk, Nuck & CrashX, IBRAH")
        )
        assertEquals(
            listOf("Nerissima Serpe", "Noyz Narcos", "Altea"),
            TextNormalizer.extractFeaturingArtists("Calma (con Nerissima Serpe, Noyz Narcos, Altea)")
        )
        assertEquals(
            listOf("TONY BOY"),
            TextNormalizer.extractFeaturingArtists("SINTOMI FEAT TONY BOY")
        )

        val maceSp = "1111111111111111111111"
        val noyzSp = "2222222222222222222222"
        val nerissimaSp = "3333333333333333333333"
        val raw = RawStoreSnapshot(
            artists = mapOf(
                maceSp to ArtistRecord(maceSp, "MACE", "https://img/mace.jpg", "ok"),
                noyzSp to ArtistRecord(noyzSp, "Noyz Narcos", "https://img/noyz.jpg", "ok"),
                nerissimaSp to ArtistRecord(nerissimaSp, "Nerissima Serpe", "https://img/ns.jpg", "ok")
            ),
            // Deezer track ONLY stored single main artist "MACE", while linked NameRecord has ALL feats!
            tracks = mapOf(
                "dz:555" to TrackRecord("dz:555", "Calma", "dz:al1", 210_000L, null, """[["dz:10","MACE"]]""", null, "ok")
            ),
            names = mapOf(
                "n_calma" to NameRecord("n_calma", "k1", "MACE, Nerissima Serpe, Noyz Narcos, Altea", "Calma", "", "dz:555", "ok")
            ),
            chunks = mapOf(
                "sp:2026-12" to ChunkRecord("sp:2026-12", "sp", """[[1700001000,210000,"#n_calma"],[1700002000,210000,"#n_calma"]]""", 2)
            )
        )

        val model = ModelEngine.buildModel(raw)
        val stats = ModelEngine.computeStats(model, "all")

        // All 4 artists MUST get 2 plays AND map onto their canonical Spotify IDs with ZERO duplicates!
        assertEquals(2, stats.artist[maceSp]?.plays)
        assertEquals(2, stats.artist[noyzSp]?.plays)
        assertEquals(2, stats.artist[nerissimaSp]?.plays)
        assertTrue(stats.artist.keys.any { model.artists[it]?.name == "Altea" && stats.artist[it]?.plays == 2 })
        assertEquals(4, stats.artist.size)
    }

    @Test
    fun localCustomTrack_linksToCanonicalArtistsWithFeatsAndCountsHours() {
        val maceSp = "1111111111111111111111"
        val ibrahSp = "4444444444444444444444"
        // Ensure placeholder local artist tags are stripped cleanly by splitArtistString
        assertEquals(emptyList<String>(), TextNormalizer.splitArtistString("File locale"))
        assertEquals(emptyList<String>(), TextNormalizer.splitArtistString("<unknown>"))

        val raw = RawStoreSnapshot(
            artists = mapOf(
                maceSp to ArtistRecord(maceSp, "MACE", "https://img/mace.jpg", "ok"),
                ibrahSp to ArtistRecord(ibrahSp, "IBRAH", "https://img/ibrah.jpg", "ok")
            ),
            tracks = mapOf(
                "loc_tr:unrel1" to TrackRecord(
                    id = "loc_tr:unrel1",
                    name = "Inedito Studio 2026",
                    album = null,
                    dur = 195_000L, // 3:15
                    isrc = null,
                    artistsJson = """[["$maceSp","MACE"],["$ibrahSp","IBRAH"]]""",
                    hintJson = null,
                    st = "ok"
                )
            ),
            // Raw local scrobble originally had untagged artist "File locale" and raw .mp3 title,
            // now linked to the curated `loc_tr:unrel1` track!
            names = mapOf(
                "n_loc1" to NameRecord("n_loc1", "k_loc", "File locale", "inedito_studio.mp3", "", "loc_tr:unrel1", "ok")
            ),
            chunks = mapOf(
                "loc:2026-12" to ChunkRecord("loc:2026-12", "loc", """[[1700010000,"n_loc1"],[1700020000,"n_loc1"],[1700030000,"n_loc1"]]""", 3)
            )
        )

        val model = ModelEngine.buildModel(raw)
        val stats = ModelEngine.computeStats(model, "all")

        assertEquals(3, stats.totalPlays)
        assertEquals(3L * 195_000L, stats.totalMs)
        // Both canonical artists get all 3 plays + exact listening duration, and "File locale" NEVER appears!
        assertEquals(3, stats.artist[maceSp]?.plays)
        assertEquals(3L * 195_000L, stats.artist[maceSp]?.ms)
        assertEquals(3, stats.artist[ibrahSp]?.plays)
        assertEquals(2, stats.artist.size)
        assertTrue(model.unresolved.isEmpty())
    }

    @Test
    fun manualPlaysChunk_countedForTracksAlbumsAndAllFeaturingArtistsWithoutDedup() {
        val art1 = "1111111111111111111111"
        val art2 = "2222222222222222222222"
        val al1 = "aaaaaaaaaaaaaaaaaaaaaa"
        val t1 = "ttttttttttttttttttttt1"
        val raw = RawStoreSnapshot(
            artists = mapOf(
                art1 to ArtistRecord(art1, "MACE", null, "ok"),
                art2 to ArtistRecord(art2, "Noyz Narcos", null, "ok")
            ),
            albums = mapOf(
                al1 to AlbumRecord(al1, "OBE", "album", 1, "2021-02-05", null, """[["$art1","MACE"]]""", """["$t1"]""", "ok")
            ),
            tracks = mapOf(
                t1 to TrackRecord(t1, "Calma", al1, 210_000L, null, """[["$art1","MACE"],["$art2","Noyz Narcos"]]""", null, "ok")
            ),
            chunks = mapOf(
                // 1 Spotify play + 2 manual plays at nearly the same timestamp -> ALL 3 MUST count!
                "sp:2026-12" to ChunkRecord("sp:2026-12", "sp", """[[1700050210,210000,"$t1"]]""", 1),
                "man:2026-12" to ChunkRecord("man:2026-12", "man", """[[1700050005,210000,"$t1"],[1700050010,210000,"$t1"]]""", 2)
            )
        )
        val model = ModelEngine.buildModel(raw)
        val stats = ModelEngine.computeStats(model, "all")

        assertEquals(3, stats.totalPlays)
        assertEquals(3L * 210_000L, stats.totalMs)
        assertEquals(3, stats.artist[art1]?.plays)
        assertEquals(3, stats.artist[art2]?.plays)
        assertEquals(3, stats.album[al1]?.totalPlays)
        assertEquals(3L * 210_000L, stats.album[al1]?.ms)
    }

    @Test
    fun uwuFufuBracket_supportsArbitraryNonPowerOfTwoAndLargeCounts() {
        for (count in listOf(5, 13, 47, 150)) {
            val ids = (1..count).map { "item_$it" }
            val seed = ModelEngine.buildBracketSeed(ids, shuffle = false)
            var t = UwuTournament(id = "t_$count", name = "Test $count", kind = "artist", seed = seed, picks = emptyList())
            var steps = 0
            while (true) {
                val st = ModelEngine.evaluateBracket(t)
                if (st.done) {
                    assertNotNull(st.champion)
                    // Every N-entrant single-elimination bracket takes EXACTLY N - 1 matches!
                    assertEquals(count - 1, steps)
                    assertEquals(count - 1, st.eliminatedAtSize.size)
                    // Exactly 1 runner-up eliminated at the final (round size 2)
                    assertEquals(1, st.eliminatedAtSize.values.count { it == 2 })
                    break
                }
                assertNotNull(st.a)
                assertNotNull(st.b)
                t = t.copy(picks = t.picks + 0)
                steps++
            }
        }
    }

    @Test
    fun listenBrainzBackToBackRepeats_shortSongUnder5MinNeverDroppedAndManualNeverCancelsLb() {
        val art = "1111111111111111111111"
        val tr = "dz:999"
        val raw = RawStoreSnapshot(
            artists = mapOf(art to ArtistRecord(art, "MACE", null, "ok")),
            tracks = mapOf(tr to TrackRecord(tr, "Short Banger", null, 135_000L, null, """[["$art","MACE"]]""", null, "ok")),
            names = mapOf("n1" to NameRecord("n1", "k1", "MACE", "Short Banger", "", tr, "ok")),
            chunks = mapOf(
                // 3 back-to-back plays of a 2:15 (135s) song on ListenBrainz + 1 manual play 30s after the 3rd!
                "lb:2026-12" to ChunkRecord("lb:2026-12", "lb", """[[1700000000,"n1"],[1700000135,"n1"],[1700000270,"n1"]]""", 3),
                "man:2026-12" to ChunkRecord("man:2026-12", "man", """[[1700000300,135000,"$tr"]]""", 1)
            )
        )
        val model = ModelEngine.buildModel(raw)
        val stats = ModelEngine.computeStats(model, "all")

        // ALL 3 back-to-back ListenBrainz repeats + 1 manual play = 4 plays MUST count!
        assertEquals(4, stats.totalPlays)
        assertEquals(4, stats.artist[art]?.plays)
        assertEquals(4L * 135_000L, stats.totalMs)
    }

    @Test
    fun computeStats_fallsBackToCanonicalSongDurationWhenTrackVersionDurIsZero() {
        val art = "1111111111111111111111"
        val spTrack = "111111111111111111111a"
        val dzStub = "dz:777"
        val raw = RawStoreSnapshot(
            artists = mapOf(art to ArtistRecord(art, "MACE", null, "ok")),
            tracks = mapOf(
                spTrack to TrackRecord(spTrack, "Calma", null, 240_000L, "ISRC123", """[["$art","MACE"]]""", null, "ok"),
                dzStub to TrackRecord(dzStub, "Calma", null, 0L, "ISRC123", """[["$art","MACE"]]""", null, "ok")
            ),
            names = mapOf("n_dz" to NameRecord("n_dz", "k_dz", "MACE", "Calma", "", dzStub, "ok")),
            chunks = mapOf(
                "lb:2026-12" to ChunkRecord("lb:2026-12", "lb", """[[1700010000,"n_dz"],[1700010300,"n_dz"]]""", 2)
            )
        )
        val model = ModelEngine.buildModel(raw)
        val stats = ModelEngine.computeStats(model, "all")

        assertEquals(2, stats.totalPlays)
        // Even though dzStub had dur=0, computeStats MUST inherit canonical song duration (240s * 2 = 480s)
        assertEquals(480_000L, stats.totalMs)
        assertEquals(480_000L, stats.artist[art]?.ms)
    }

    @Test
    fun singleVsAlbumDedup_singleNeverSwallowsFullAlbumAndStandardBeatsDeluxe() {
        val artId = "1234567890123456789012"
        val spSingleId = "ssssssssssssssssssssss"
        val dzAlbumId = "dz:9001"
        val stdSpId = "aaaaaaaaaaaaaaaaaaaaaa"
        val dlxSpId = "bbbbbbbbbbbbbbbbbbbbbb"

        val albumTracks = (1..10).associate { i ->
            "dz:t$i" to TrackRecord("dz:t$i", "Track $i", dzAlbumId, 200_000L, null, """[["$artId","Lazza"]]""", null, "ok", 1, i)
        }
        val stdTracks = (1..4).associate { i ->
            "st$i" to TrackRecord("st$i", "Hit $i", stdSpId, 190_000L, null, """[["$artId","Lazza"]]""", null, "ok", 1, i)
        }
        val dlxTracks = (1..5).associate { i ->
            "dx$i" to TrackRecord("dx$i", "Hit $i", dlxSpId, 190_000L, null, """[["$artId","Lazza"]]""", null, "ok", 1, i)
        }

        val raw = RawStoreSnapshot(
            artists = mapOf(artId to ArtistRecord(artId, "Lazza", null, "ok")),
            tracks = albumTracks + stdTracks + dlxTracks + mapOf(
                "spSingleTr" to TrackRecord("spSingleTr", "Locura", spSingleId, 210_000L, null, """[["$artId","Lazza"]]""", null, "ok", 1, 1)
            ),
            albums = mapOf(
                spSingleId to AlbumRecord(spSingleId, "Locura", "single", 1, "2024-09-01", null, """[["$artId","Lazza"]]""", """["spSingleTr"]""", "ok"),
                dzAlbumId to AlbumRecord(dzAlbumId, "Locura", "album", 10, "2024-09-20", null, """[["$artId","Lazza"]]""", albumTracks.keys.joinToString(",", "[", "]") { "\"$it\"" }, "ok"),
                dlxSpId to AlbumRecord(dlxSpId, "Sirio (Deluxe)", "album", 5, "2023-01-01", null, """[["$artId","Lazza"]]""", dlxTracks.keys.joinToString(",", "[", "]") { "\"$it\"" }, "ok"),
                stdSpId to AlbumRecord(stdSpId, "Sirio", "album", 4, "2022-04-08", null, """[["$artId","Lazza"]]""", stdTracks.keys.joinToString(",", "[", "]") { "\"$it\"" }, "ok")
            )
        )

        val model = ModelEngine.buildModel(raw)

        // 1-track Spotify single MUST NOT swallow the 10-track Deezer album of the same title
        assertEquals(dzAlbumId, model.albumCanon[dzAlbumId])
        assertNull(model.albums[dzAlbumId]?.aliasOf)
        assertTrue(model.albumCanon[spSingleId] != dzAlbumId)

        // Standard Edition MUST beat Deluxe Edition as canonical album ID
        assertEquals(stdSpId, model.albumCanon[stdSpId])
        assertEquals(stdSpId, model.albumCanon[dlxSpId])
        assertNull(model.albums[stdSpId]?.aliasOf)
    }

    @Test
    fun partialAlbum_neverReportsFalseFullPlaysWhenTracksNotAllLoaded() {
        val artId = "1234567890123456789012"
        val alId = "aaaaaaaaaaaaaaaaaaaaaa"
        val raw = RawStoreSnapshot(
            artists = mapOf(artId to ArtistRecord(artId, "Marracash", null, "ok")),
            albums = mapOf(
                alId to AlbumRecord(alId, "Persona", "album", 14, "2019-10-31", null, """[["$artId","Marracash"]]""", """["t1","t2"]""", "part")
            ),
            tracks = mapOf(
                "t1" to TrackRecord("t1", "Body Parts", alId, 200_000L, null, """[["$artId","Marracash"]]""", null, "ok", 1, 1),
                "t2" to TrackRecord("t2", "Qualcosa in cui credere", alId, 210_000L, null, """[["$artId","Marracash"]]""", null, "ok", 1, 2)
            ),
            chunks = mapOf(
                "sp:2026-12" to ChunkRecord(
                    "sp:2026-12",
                    "sp",
                    """[[1700001000,200000,"t1"],[1700001300,200000,"t1"],[1700001600,210000,"t2"],[1700001900,210000,"t2"]]""",
                    4
                )
            )
        )
        val model = ModelEngine.buildModel(raw)
        val stats = ModelEngine.computeStats(model, "all")
        val alStat = stats.album[alId]
        assertNotNull(alStat)
        assertEquals(4, alStat!!.totalPlays)
        assertEquals(0, alStat.fullPlays)
    }

    @Test
    fun textNormalizer_handlesOxfordCommaInitialismsWordBoundariesAndInlineFeat() {
        assertEquals(listOf("A", "B", "C"), TextNormalizer.splitArtistString("A, B, & C"))
        assertEquals(listOf("MACE", "Noyz Narcos"), TextNormalizer.splitArtistString("MACE, feat. Noyz Narcos"))
        assertEquals(listOf("R.E.M."), TextNormalizer.splitArtistString("R.E.M."))
        assertEquals("goldfinger", TextNormalizer.cleanTrackTitle("Goldfinger"))
        assertEquals("track goldfinger", TextNormalizer.cleanTrackTitle("Track (Goldfinger)"))
        assertEquals("track", TextNormalizer.cleanTrackTitle("Track (Deluxe Edition)"))
        assertEquals(emptyList<String>(), TextNormalizer.extractFeaturingArtists("Featuring You"))
        assertEquals(listOf("Sfera Ebbasta"), TextNormalizer.extractFeaturingArtists("Mamma Mia feat. Sfera Ebbasta - Remix"))
    }

    @Test
    fun scrobbleTracker_staticPositionZeroNeverTriggersFalseRepeat() {
        val tracker = app.solco.music.service.ScrobbleSessionTracker()
        tracker.onMediaUpdate(
            pkg = "com.melo.player", artist = "Tony Boy", track = "Respiro", album = "",
            durationMs = 180_000L, artUri = null,
            isPlaying = true, isBuffering = false, isPausedOrStopped = false,
            positionMs = 0L, nowRt = 0L, nowSec = 1700000000L
        )
        assertNotNull(tracker.onTick(nowRt = 35_000L))

        // Player emits repeated updates with static positionMs = 0 (broken player pos reporting)
        val staticTick = tracker.onMediaUpdate(
            pkg = "com.melo.player", artist = "Tony Boy", track = "Respiro", album = "",
            durationMs = 180_000L, artUri = null,
            isPlaying = true, isBuffering = false, isPausedOrStopped = false,
            positionMs = 0L, nowRt = 90_000L, nowSec = 1700000090L
        )
        assertTrue("Static pos=0 must NOT reset scrobbled flag", staticTick.activeSession?.scrobbled == true)
        assertNull(tracker.onTick(nowRt = 130_000L))

        // Genuine progression past 15s followed by wrap to 1s DOES trigger a real repeat
        tracker.onMediaUpdate(
            pkg = "com.melo.player", artist = "Tony Boy", track = "Respiro", album = "",
            durationMs = 180_000L, artUri = null,
            isPlaying = true, isBuffering = false, isPausedOrStopped = false,
            positionMs = 120_000L, nowRt = 135_000L, nowSec = 1700000135L
        )
        val realRepeat = tracker.onMediaUpdate(
            pkg = "com.melo.player", artist = "Tony Boy", track = "Respiro", album = "",
            durationMs = 180_000L, artUri = null,
            isPlaying = true, isBuffering = false, isPausedOrStopped = false,
            positionMs = 1_000L, nowRt = 185_000L, nowSec = 1700000185L
        )
        assertFalse("Real progression + wrap to 1s MUST start new repeat session", realRepeat.activeSession?.scrobbled ?: true)
    }

    @Test
    fun ratingEngine_rawBayesianBreaksTiesAndAlignsExplicitRatingPrecedence() {
        val tracks14 = RatingEngine.encodeTrackReviews((1..14).associate { "t$it" to TrackReviewEntry(mood = Mood.GOOD.value) })
        val tracks20 = RatingEngine.encodeTrackReviews((1..20).associate { "t$it" to TrackReviewEntry(mood = Mood.GOOD.value) })
        val r14 = ReviewRecord("album:14", "album", "14", tracksJson = tracks14)
        val r20 = ReviewRecord("album:20", "album", "20", tracksJson = tracks20)
        assertTrue(
            "20-track all-Bello (${RatingEngine.sortScore(r20)}) should sort strictly above 14-track (${RatingEngine.sortScore(r14)})",
            RatingEngine.sortScore(r20) > RatingEngine.sortScore(r14)
        )

        val both = ReviewRecord("artist:1", "artist", "1", rating = 9.0, mood = Mood.OK.value)
        assertEquals(9.0, RatingEngine.sortScore(both), 1e-6)
        assertEquals(9.0, RatingEngine.displayScore(both, true).first!!, 1e-6)
    }

    @Test
    fun modelEngine_manualPlayCountsTrackedPerCanonicalSong() {
        val art = "1111111111111111111111"
        val t1 = "ttttttttttttttttttttt1"
        val t2 = "ttttttttttttttttttttt2"
        val raw = RawStoreSnapshot(
            artists = mapOf(art to ArtistRecord(art, "Kid Yugi", null, "ok")),
            tracks = mapOf(
                t1 to TrackRecord(t1, "Eva", null, 180_000L, "IT999", """[["$art","Kid Yugi"]]""", null, "ok"),
                t2 to TrackRecord(t2, "Eva", null, 180_000L, "it999", """[["$art","Kid Yugi"]]""", null, "ok")
            ),
            chunks = mapOf(
                "man:2026-12" to ChunkRecord("man:2026-12", "man", """[[1700001000,180000,"$t1"],[1700001001,180000,"$t2"]]""", 2)
            )
        )
        val model = ModelEngine.buildModel(raw)
        val canonSong = model.songOf[t1]!!
        assertEquals(canonSong, model.songOf[t2])
        assertEquals(2, model.manualPlayCounts[canonSong])
    }

    @Test
    fun manualDirectedSongMerge_preservesTargetMetadataCombinesPlaysAndIsolatesOldAlbum() {
        val realArt = "1111111111111111111111"
        val featArt = "2222222222222222222222"
        val wrongArt = "3333333333333333333333"
        val targetAlbum = "aaaaaaaaaaaaaaaaaaaaa1"
        val oldLocalAlbum = "loc_al:nold12345"
        val targetTrack = "ttttttttttttttttttttt1"
        val sourceTrack = "loc_tr:nsrc12345"

        val baseRaw = RawStoreSnapshot(
            artists = mapOf(
                realArt to ArtistRecord(realArt, "Tedua", null, "ok"),
                featArt to ArtistRecord(featArt, "Sfera Ebbasta", null, "ok"),
                wrongArt to ArtistRecord(wrongArt, "Artista Sbagliato", null, "ok")
            ),
            albums = mapOf(
                targetAlbum to AlbumRecord(
                    id = targetAlbum, name = "La Divina Commedia", type = "album", total = 1, date = "2023-06-02",
                    img = "https://img/real.jpg", artistsJson = """[["$realArt","Tedua"]]""",
                    tracksJson = """["$targetTrack"]""", st = "ok"
                ),
                oldLocalAlbum to AlbumRecord(
                    id = oldLocalAlbum, name = "Rip Locale", type = "single", total = 1, date = "",
                    img = null, artistsJson = """[["$wrongArt","Artista Sbagliato"]]""",
                    tracksJson = """["$sourceTrack"]""", st = "ok"
                )
            ),
            tracks = mapOf(
                targetTrack to TrackRecord(
                    targetTrack, "Hoe", targetAlbum, 190_000L, null,
                    """[["$realArt","Tedua"],["$featArt","Sfera Ebbasta"]]""", null, "ok"
                ),
                sourceTrack to TrackRecord(
                    sourceTrack, "Hoe (Demo Rip)", oldLocalAlbum, 185_000L, null,
                    """[["$wrongArt","Artista Sbagliato"]]""", null, "ok"
                )
            ),
            chunks = mapOf(
                "sp:2026-12" to ChunkRecord(
                    "sp:2026-12", "sp",
                    """[[1700001000,190000,"$targetTrack"],[1700002000,190000,"$targetTrack"]]""", 2
                ),
                "man:2026-12" to ChunkRecord(
                    "man:2026-12", "man",
                    """[[1700003000,185000,"$sourceTrack"],[1700004000,185000,"$sourceTrack"],[1700005000,185000,"$sourceTrack"]]""", 3
                )
            )
        )

        val mergedRaw = baseRaw.copy(
            kv = mapOf("merge" to KvRecord("merge", """{"join":[["$targetTrack","$sourceTrack"]],"split":[]}"""))
        )
        val mergedModel = ModelEngine.buildModel(mergedRaw)
        val mergedStats = ModelEngine.computeStats(mergedModel, "all")

        assertEquals(targetTrack, mergedModel.songOf[targetTrack])
        assertEquals(targetTrack, mergedModel.songOf[sourceTrack])
        assertTrue(sourceTrack in mergedModel.absorbedTracks)

        val song = mergedModel.songs[targetTrack]!!
        assertEquals("Hoe", song.title)
        assertEquals("https://img/real.jpg", song.img)
        assertEquals(listOf(realArt, featArt), song.artists.map { it.first })
        assertEquals(listOf(targetAlbum), song.albums)

        assertEquals(5, mergedStats.song[targetTrack]?.plays)
        assertEquals(5, mergedStats.album[targetAlbum]?.totalPlays)
        assertEquals(5, mergedStats.artist[realArt]?.plays)
        assertEquals(5, mergedStats.artist[featArt]?.plays)
        assertNull("Absorbed source's wrong artist must NOT gain target plays", mergedStats.artist[wrongArt])
        assertNull("Absorbed source's old album must NOT inherit target plays", mergedStats.album[oldLocalAlbum])

        // Unlinking restores original separate songs cleanly
        val unlinkedModel = ModelEngine.buildModel(baseRaw)
        val unlinkedStats = ModelEngine.computeStats(unlinkedModel, "all")
        assertEquals(2, unlinkedStats.song[unlinkedModel.songOf[targetTrack]!!]?.plays)
        assertEquals(3, unlinkedStats.song[unlinkedModel.songOf[sourceTrack]!!]?.plays)
    }

    @Test
    fun unresolvedLinkedToExistingSong_countsPlaysImmediatelyOnTargetAndArtists() {
        val art1 = "1111111111111111111111"
        val art2 = "2222222222222222222222"
        val targetTrack = "ttttttttttttttttttttt9"
        val nid = "n99887766"

        val beforeRaw = RawStoreSnapshot(
            artists = mapOf(
                art1 to ArtistRecord(art1, "Guè", null, "ok"),
                art2 to ArtistRecord(art2, "Marracash", null, "ok")
            ),
            tracks = mapOf(
                targetTrack to TrackRecord(
                    targetTrack, "Brivido", null, 210_000L, null,
                    """[["$art1","Guè"],["$art2","Marracash"]]""", null, "ok"
                )
            ),
            names = mapOf(
                nid to NameRecord(nid, "file locale brivido_rip", "File locale", "brivido_rip.mp3", "", null, "new")
            ),
            chunks = mapOf(
                "sp:2026-12" to ChunkRecord("sp:2026-12", "sp", """[[1700001000,210000,"$targetTrack"]]""", 1),
                "loc:2026-12" to ChunkRecord("loc:2026-12", "loc", """[[1700005000,"$nid"],[1700009000,"$nid"]]""", 2)
            )
        )

        val beforeModel = ModelEngine.buildModel(beforeRaw)
        assertEquals(1, beforeModel.unresolved.size)
        assertEquals(2, beforeModel.unresolved[nid]?.count)

        val afterRaw = beforeRaw.copy(
            names = mapOf(
                nid to beforeRaw.names[nid]!!.copy(tid = targetTrack, st = "ok")
            )
        )
        val afterModel = ModelEngine.buildModel(afterRaw)
        val afterStats = ModelEngine.computeStats(afterModel, "all")
        assertTrue(afterModel.unresolved.isEmpty())
        assertEquals(3, afterStats.song[afterModel.songOf[targetTrack]!!]?.plays)
        assertEquals(3, afterStats.artist[art1]?.plays)
        assertEquals(3, afterStats.artist[art2]?.plays)
    }
}
