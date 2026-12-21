package app.solco.music.domain

import app.solco.music.data.model.AlbumRecord
import app.solco.music.data.model.AlbumStat
import app.solco.music.data.model.ArtistRecord
import app.solco.music.data.model.ArtistStat
import app.solco.music.data.model.ChunkRecord
import app.solco.music.data.model.GoalProgress
import app.solco.music.data.model.GoalsConfig
import app.solco.music.data.model.KvRecord
import app.solco.music.data.model.MergeConfig
import app.solco.music.data.model.NameRecord
import app.solco.music.data.model.PeriodStats
import app.solco.music.data.model.PlayEvent
import app.solco.music.data.model.ResolvedAlbum
import app.solco.music.data.model.ResolvedArtist
import app.solco.music.data.model.ResolvedSong
import app.solco.music.data.model.ResolvedTrack
import app.solco.music.data.model.ReviewRecord
import app.solco.music.data.model.SolcoModel
import app.solco.music.data.model.SongStat
import app.solco.music.data.model.TrackHint
import app.solco.music.data.model.TrackRecord
import app.solco.music.data.model.UnresolvedEntry
import app.solco.music.data.model.UwuTournament
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.random.Random

data class RawStoreSnapshot(
    val kv: Map<String, KvRecord> = emptyMap(),
    val chunks: Map<String, ChunkRecord> = emptyMap(),
    val names: Map<String, NameRecord> = emptyMap(),
    val tracks: Map<String, TrackRecord> = emptyMap(),
    val albums: Map<String, AlbumRecord> = emptyMap(),
    val artists: Map<String, ArtistRecord> = emptyMap(),
    val reviews: Map<String, ReviewRecord> = emptyMap()
)

data class MonthlyBucket(
    val year: Int,
    val month: Int, // 1..12
    val label: String,
    val plays: Int
)

data class UwuBracketState(
    val done: Boolean,
    val champion: String? = null,
    val a: String? = null,
    val b: String? = null,
    val roundIndex: Int = 0,
    val roundSize: Int = 0,
    val matchNo: Int = 0,
    val matchesInRound: Int = 0,
    val picksUsed: Int = 0,
    val eliminatedAtSize: Map<String, Int> = emptyMap()
)

/**
 * Core computational engine for Solco:
 * - Unified Canonical Artist Deduplication (merges Spotify, Deezer `dz:`, and synthetic `n:` IDs automatically!)
 * - Enhanced Canonical Album Edition Deduplication (Standard, Deluxe, Expanded, Remastered, cross-source)
 * - Fast play-count & listening-time stats per period
 * - Goals progress & UwuFufu bracket engine
 */
object ModelEngine {

    const val VARIOUS_ARTISTS_ID = "0LyfQWJT6nXafLPZqxe9Of"
    const val ALBUM_MIN_TRACKS = 4
    const val MIN_PLAY_MS = 30_000L
    const val CUTOFF_GRACE_SEC = 10L

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val monthShorts = arrayOf("Gen", "Feb", "Mar", "Apr", "Mag", "Giu", "Lug", "Ago", "Set", "Ott", "Nov", "Dic")

    val TOP_TIERS = listOf(1, 3, 5, 10, 20, 50)
    val TOP_CAPS = mapOf(1 to 1, 3 to 2, 5 to 2, 10 to 5, 20 to 10, 50 to 30)

    private fun artistIdPriority(id: String): Int = when {
        TextNormalizer.isSpotifyId(id) -> 3
        id.startsWith("dz:") -> 2
        id.startsWith("am:") -> 1
        id.startsWith("n:") -> 0
        else -> 2
    }

    fun parseArtistsList(artistsJson: String): List<Pair<String?, String>> {
        if (artistsJson.isBlank() || artistsJson == "[]") return emptyList()
        return runCatching {
            val arr = json.parseToJsonElement(artistsJson).jsonArray
            arr.mapNotNull { el ->
                val pair = el as? JsonArray ?: return@mapNotNull null
                val id = pair.getOrNull(0)?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
                val name = pair.getOrNull(1)?.jsonPrimitive?.contentOrNull.orEmpty()
                if (id == null && name.isBlank()) null else id to name
            }
        }.getOrDefault(emptyList())
    }

    private fun parseStringList(jsonStr: String): List<String> {
        if (jsonStr.isBlank() || jsonStr == "[]") return emptyList()
        return runCatching {
            json.parseToJsonElement(jsonStr).jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull }
        }.getOrDefault(emptyList())
    }

    private fun parseTrackHint(hintJson: String?): TrackHint? {
        if (hintJson.isNullOrBlank() || hintJson == "null") return null
        return runCatching { json.decodeFromString<TrackHint>(hintJson) }.getOrNull()
    }

    fun buildModel(raw: RawStoreSnapshot): SolcoModel {
        val mergeCfg = raw.kv["merge"]?.vJson?.let {
            runCatching { json.decodeFromString<MergeConfig>(it) }.getOrNull()
        } ?: MergeConfig()
        val discOff: Map<String, List<Int>> = raw.kv["albums.discOff"]?.vJson?.let {
            runCatching { json.decodeFromString<Map<String, List<Int>>>(it) }.getOrNull()
        } ?: emptyMap()

        // 1. Collect all raw artist candidates (from artists table, tracks, and albums)
        data class RawArtistCand(val id: String, var name: String, var img: String?, val real: Boolean)
        val rawArtists = LinkedHashMap<String, RawArtistCand>()

        fun registerArtist(id: String?, name: String?, img: String?, real: Boolean) {
            val cleanName = name?.trim().orEmpty()
            val keyId = id?.takeIf { it.isNotBlank() } ?: if (TextNormalizer.norm(cleanName).isNotEmpty()) {
                TextNormalizer.syntheticArtistId(cleanName)
            } else return
            val existing = rawArtists[keyId]
            if (existing == null) {
                rawArtists[keyId] = RawArtistCand(
                    id = keyId,
                    name = cleanName.ifEmpty { "…" },
                    img = img?.takeIf { it.isNotBlank() },
                    real = real && !keyId.startsWith("n:")
                )
            } else {
                if ((existing.name == "…" || existing.name == "?") && cleanName.isNotEmpty()) {
                    existing.name = cleanName
                }
                if (existing.img == null && !img.isNullOrBlank()) {
                    existing.img = img
                }
            }
        }

        for (a in raw.artists.values) {
            registerArtist(a.id, a.name, a.img, true)
        }
        for (t in raw.tracks.values) {
            for ((aid, aname) in parseArtistsList(t.artistsJson)) {
                if (aid == null) {
                    TextNormalizer.splitArtistString(aname).forEach { registerArtist(null, it, null, false) }
                } else {
                    registerArtist(aid, aname, null, true)
                }
            }
            parseTrackHint(t.hintJson)?.an?.let { rawAn ->
                TextNormalizer.splitArtistString(rawAn).forEach { registerArtist(null, it, null, false) }
            }
            TextNormalizer.extractFeaturingArtists(t.name).forEach { registerArtist(null, it, null, false) }
        }
        for (nr in raw.names.values) {
            if (nr.st != "ign" && !nr.tid.isNullOrBlank()) {
                TextNormalizer.splitArtistString(nr.artist).forEach { registerArtist(null, it, null, false) }
                TextNormalizer.extractFeaturingArtists(nr.track).forEach { registerArtist(null, it, null, false) }
            }
        }
        for (al in raw.albums.values) {
            for ((aid, aname) in parseArtistsList(al.artistsJson)) {
                if (aid == null) {
                    TextNormalizer.splitArtistString(aname).forEach { registerArtist(null, it, null, false) }
                } else {
                    registerArtist(aid, aname, null, true)
                }
            }
        }

        // 2. Canonical Artist Deduplication: group by normalized artist name!
        // Fixes duplicate artists across Spotify, Deezer (dz:), Apple Music (am:), and synthetic (n:) IDs.
        val byNormName = LinkedHashMap<String, MutableList<RawArtistCand>>()
        for (cand in rawArtists.values) {
            val nk = TextNormalizer.norm(cand.name)
            if (nk.isNotEmpty() && cand.name != "…" && cand.name != "?") {
                byNormName.getOrPut(nk) { mutableListOf() }.add(cand)
            }
        }

        val artistCanon = HashMap<String, String>()
        val artistsMap = LinkedHashMap<String, ResolvedArtist>()

        for ((_, group) in byNormName) {
            // Sort: Spotify ID first, then has image, then Deezer, then synthetic, then lexicographical
            group.sortWith(
                compareByDescending<RawArtistCand> { artistIdPriority(it.id) }
                    .thenByDescending { it.img != null }
                    .thenBy { it.id }
            )
            val primary = group.first()
            val bestImg = group.firstNotNullOfOrNull { it.img }
            val bestName = group.firstOrNull { it.name.isNotBlank() && it.name != "…" }?.name ?: primary.name
            val aliasIds = group.drop(1).map { it.id }
            for (c in group) artistCanon[c.id] = primary.id
            artistsMap[primary.id] = ResolvedArtist(
                id = primary.id,
                name = bestName,
                img = bestImg,
                real = group.any { it.real },
                aliases = aliasIds
            )
        }
        // Keep any nameless artists
        for (cand in rawArtists.values) {
            if (!artistCanon.containsKey(cand.id)) {
                artistCanon[cand.id] = cand.id
                artistsMap[cand.id] = ResolvedArtist(cand.id, cand.name, cand.img, cand.real)
            }
        }

        fun resolveArtistPair(pair: Pair<String?, String>): Pair<String, String> {
            val rawId = pair.first?.takeIf { it.isNotBlank() }
            val name = pair.second.trim()
            val normName = TextNormalizer.norm(name)
            val canonId = when {
                rawId != null && artistCanon.containsKey(rawId) -> artistCanon[rawId]!!
                normName.isNotEmpty() -> {
                    val syn = TextNormalizer.syntheticArtistId(name)
                    artistCanon[syn] ?: run {
                        val existingByName = byNormName[normName]?.firstOrNull()?.id
                        existingByName ?: syn.also {
                            artistCanon[it] = it
                            artistsMap[it] = ResolvedArtist(it, name, null, false)
                        }
                    }
                }
                else -> {
                    val q = "n:"
                    artistsMap.putIfAbsent(q, ResolvedArtist(q, "?", null, false))
                    q
                }
            }
            val displayName = artistsMap[canonId]?.name?.takeIf { it != "…" } ?: name.ifEmpty { "?" }
            return canonId to displayName
        }

        // 3. Build resolved albums & tracks using canonical artist IDs
        val albumsMap = LinkedHashMap<String, ResolvedAlbum>()
        for (al in raw.albums.values) {
            val trackIds = parseStringList(al.tracksJson)
            val resolvedArtists = parseArtistsList(al.artistsJson).map(::resolveArtistPair)
                .distinctBy { it.first }
            albumsMap[al.id] = ResolvedAlbum(
                id = al.id,
                name = al.name.ifBlank { "…" },
                type = al.type,
                total = al.total ?: trackIds.size,
                date = al.date,
                img = al.img?.takeIf { it.isNotBlank() },
                artists = resolvedArtists,
                tracks = trackIds,
                st = al.st
            )
        }

        // Index ALL non-ignored NameRecords by resolved tid so stub/nameless tracks never display "?" AND keep every featuring artist!
        val namesByTid = HashMap<String, MutableList<NameRecord>>()
        for (nr in raw.names.values) {
            if (nr.st == "ign") continue
            val tid = nr.tid
            if (!tid.isNullOrBlank() && (nr.track.isNotBlank() || nr.artist.isNotBlank())) {
                namesByTid.getOrPut(tid) { mutableListOf() }.add(nr)
            }
        }

        val tracksMap = LinkedHashMap<String, ResolvedTrack>()
        fun addTrack(t: TrackRecord) {
            val linkedNames = namesByTid[t.id].orEmpty()
            val fallbackName = linkedNames.firstOrNull { it.track.isNotBlank() } ?: linkedNames.firstOrNull()
            val rawPairs = mutableListOf<Pair<String?, String>>()
            for ((aid, aname) in parseArtistsList(t.artistsJson)) {
                if (aid == null) {
                    TextNormalizer.splitArtistString(aname).forEach { rawPairs.add(null to it) }
                } else {
                    rawPairs.add(aid to aname)
                }
            }
            val hint = parseTrackHint(t.hintJson)
            val bestTitle = when {
                t.name.isNotBlank() && t.name != "?" && t.name != "…" -> t.name
                !fallbackName?.track.isNullOrBlank() -> fallbackName!!.track
                else -> t.name.ifBlank { "Brano sconosciuto" }
            }

            // Enrich with ALL featuring & collaborating artists from hint, linked NameRecords (Spotishit/ListenBrainz/Last.fm),
            // and "(feat. ...)" / "(con ...)" annotations in track titles!
            // For user-curated custom local tracks (`loc_tr:`), trust their curated `artistsJson` + title feats cleanly.
            val extraArtistNames = LinkedHashSet<String>()
            hint?.an?.let { extraArtistNames.addAll(TextNormalizer.splitArtistString(it)) }
            if (!t.id.startsWith("loc_tr:")) {
                for (nr in linkedNames) {
                    extraArtistNames.addAll(TextNormalizer.splitArtistString(nr.artist))
                    extraArtistNames.addAll(TextNormalizer.extractFeaturingArtists(nr.track))
                }
            }
            extraArtistNames.addAll(TextNormalizer.extractFeaturingArtists(bestTitle))
            for (extra in extraArtistNames) {
                rawPairs.add(null to extra)
            }

            val resolvedArtists = rawPairs
                .filter { it.first != null || (it.second.isNotBlank() && it.second != "?" && it.second != "…") }
                .map(::resolveArtistPair)
                .distinctBy { it.first }
            tracksMap[t.id] = ResolvedTrack(
                id = t.id,
                name = bestTitle,
                albumId = t.album?.takeIf { it.isNotBlank() },
                albumHint = hint?.al ?: fallbackName?.album?.takeIf { it.isNotBlank() },
                dur = t.dur,
                isrc = t.isrc?.takeIf { it.isNotBlank() },
                artists = resolvedArtists,
                st = t.st,
                disc = t.disc.coerceAtLeast(1),
                num = t.num
            )
        }
        for (t in raw.tracks.values) addTrack(t)
        // Ensure stub tracks referenced by resolved NameRecords exist BEFORE Section 3b album linking
        for (tid in namesByTid.keys) {
            if (!tracksMap.containsKey(tid)) {
                addTrack(TrackRecord(id = tid, name = "…", st = "stub"))
            }
        }

        // 3b. Instant album linking for imported Spotify stub tracks (using hint.al + canonical artist)
        // and backfill al.tracks for partial/missing albums so newly imported plays count immediately in Album rankings!
        val existingAlbumByKey = HashMap<String, String>()
        val albumsByCleanTitle = HashMap<String, MutableList<String>>()
        for (al in albumsMap.values.sortedWith(
            compareByDescending<ResolvedAlbum> { it.st == "ok" }
                .thenByDescending { TextNormalizer.isSpotifyId(it.id) }
                .thenByDescending { it.tracks.size }
        )) {
            val cleanAl = TextNormalizer.cleanAlbumTitle(al.name)
            if (cleanAl.isEmpty()) continue
            albumsByCleanTitle.getOrPut(cleanAl) { mutableListOf() }.add(al.id)
            for ((aid, _) in al.artists) {
                if (aid.isNotEmpty() && aid != "n:") {
                    existingAlbumByKey.putIfAbsent("$cleanAl|$aid", al.id)
                }
            }
        }
        val uniqueAlbumByCleanTitle = HashMap<String, String>()
        for ((cleanAl, ids) in albumsByCleanTitle) {
            if (cleanAl.length >= 5 && ids.size == 1) {
                uniqueAlbumByCleanTitle[cleanAl] = ids.first()
            }
        }

        // If any track points to an albumId that is completely missing from albumsMap, synthesize it
        // from all tracks sharing that albumId so those plays are NEVER lost!
        val missingAlbumTracks = LinkedHashMap<String, MutableList<ResolvedTrack>>()
        for (t in tracksMap.values) {
            val aid = t.albumId ?: continue
            if (!albumsMap.containsKey(aid)) {
                missingAlbumTracks.getOrPut(aid) { mutableListOf() }.add(t)
            }
        }
        for ((missingAlId, trs) in missingAlbumTracks) {
            val first = trs.first()
            val alName = trs.firstNotNullOfOrNull { it.albumHint?.takeIf { h -> h.isNotBlank() } } ?: first.name
            val alArtists = trs.flatMap { it.artists }.distinctBy { it.first }.take(2)
            val tids = trs.map { it.id }.distinct()
            val newAl = ResolvedAlbum(
                id = missingAlId,
                name = alName,
                type = if (tids.size >= ALBUM_MIN_TRACKS) "album" else "",
                total = tids.size,
                date = "",
                img = null,
                artists = alArtists,
                tracks = tids,
                st = "part"
            )
            albumsMap[missingAlId] = newAl
            val cleanAl = TextNormalizer.cleanAlbumTitle(alName)
            if (cleanAl.isNotEmpty()) {
                for ((aid, _) in alArtists) {
                    if (aid.isNotEmpty() && aid != "n:") existingAlbumByKey.putIfAbsent("$cleanAl|$aid", missingAlId)
                }
            }
        }

        val orphanStubsByAlbumKey = LinkedHashMap<String, MutableList<ResolvedTrack>>()
        for (tid in tracksMap.keys.toList()) {
            val t = tracksMap[tid] ?: continue
            if (t.albumId != null) continue
            val hintAl = t.albumHint?.trim().orEmpty()
            if (hintAl.isBlank()) continue
            val cleanHintAl = TextNormalizer.cleanAlbumTitle(hintAl)
            if (cleanHintAl.isBlank()) continue

            val validTrackArtists = t.artists.map { it.first }.filter { it.isNotEmpty() && it != "n:" }
            var existingAlId: String? = null
            for (aid in validTrackArtists) {
                existingAlId = existingAlbumByKey["$cleanHintAl|$aid"]
                if (existingAlId != null) break
            }
            // Only fall back to title-only unique album match when the track has no known artist OR the album is Various Artists/unattributed
            if (existingAlId == null) {
                val candAlId = uniqueAlbumByCleanTitle[cleanHintAl]
                val candAl = candAlId?.let { albumsMap[it] }
                val candIsCompilationOrUnattributed = candAl != null && (
                    candAl.artists.isEmpty() ||
                        candAl.artists.any { it.first == VARIOUS_ARTISTS_ID || it.first == "n:" }
                    )
                if (candAlId != null && (validTrackArtists.isEmpty() || candIsCompilationOrUnattributed)) {
                    existingAlId = candAlId
                }
            }

            if (existingAlId != null) {
                tracksMap[tid] = t.copy(albumId = existingAlId)
            } else {
                val firstArtist = t.artists.firstOrNull()?.takeIf { it.first != "n:" } ?: continue
                orphanStubsByAlbumKey.getOrPut("$cleanHintAl|${firstArtist.first}") { mutableListOf() }.add(t)
            }
        }

        // For brand-new albums with >= ALBUM_MIN_TRACKS distinct stub tracks, synthesize a temporary album
        // so it appears in "Album più ascoltati" immediately even before Deezer/Spotify finishes fetching cover art!
        for ((key, stubList) in orphanStubsByAlbumKey) {
            val distinctTitles = stubList.map { TextNormalizer.cleanTrackTitle(it.name) }.filter { it.isNotBlank() }.distinct()
            if (distinctTitles.size < ALBUM_MIN_TRACKS) continue
            val first = stubList.first()
            val synthAlId = "hint:${TextNormalizer.nameIdHash(key)}"
            val synthName = first.albumHint?.trim().orEmpty().ifBlank { "Album" }
            val synthArtists = listOfNotNull(first.artists.firstOrNull())
            val trackIds = stubList.map { it.id }.distinct()
            albumsMap[synthAlId] = ResolvedAlbum(
                id = synthAlId,
                name = synthName,
                type = "album",
                total = trackIds.size,
                date = "",
                img = null,
                artists = synthArtists,
                tracks = trackIds,
                st = "part"
            )
            for (stTrack in stubList) {
                tracksMap[stTrack.id] = stTrack.copy(albumId = synthAlId)
            }
        }

        // Backfill album.tracks from all tracksMap entries pointing to each albumId (fixes partial 'part' albums)
        val tracksByAlbumId = HashMap<String, MutableList<String>>()
        for (t in tracksMap.values) {
            val aid = t.albumId ?: continue
            tracksByAlbumId.getOrPut(aid) { mutableListOf() }.add(t.id)
        }
        for (alId in albumsMap.keys.toList()) {
            val al = albumsMap[alId] ?: continue
            val linked = tracksByAlbumId[alId] ?: continue
            val curSet = al.tracks.toHashSet()
            val missing = linked.filter { it !in curSet }
            if (missing.isNotEmpty()) {
                val merged = al.tracks + missing
                albumsMap[alId] = al.copy(
                    tracks = merged,
                    total = maxOf(al.total, merged.size)
                )
            }
        }

        // 4. Enhanced Canonical Album Edition Deduplication
        // Collapses Standard / Deluxe / Expanded / Remastered / cross-source duplicates
        // while NEVER merging a Single (<4 tracks) with a Full Album (>=4 tracks) and preferring Standard over Deluxe!
        val albumCanon = HashMap<String, String>()
        val albumGroups = LinkedHashMap<String, MutableList<ResolvedAlbum>>()
        for (al in albumsMap.values) {
            albumCanon[al.id] = al.id
            val primaryArtist = al.artists.firstOrNull()?.first.orEmpty()
            val cleanName = TextNormalizer.cleanAlbumTitle(al.name)
            if (cleanName.isNotEmpty() && primaryArtist.isNotEmpty()) {
                albumGroups.getOrPut("$cleanName|$primaryArtist") { mutableListOf() }.add(al)
            }
        }

        fun isFullAlbum(al: ResolvedAlbum): Boolean =
            al.total >= ALBUM_MIN_TRACKS || al.tracks.size >= ALBUM_MIN_TRACKS

        fun isSingleAlbum(al: ResolvedAlbum): Boolean =
            !isFullAlbum(al) && (al.total > 0 || al.tracks.isNotEmpty())

        fun isDeluxeVariant(name: String): Boolean {
            val rawNorm = TextNormalizer.norm(name)
            val cleaned = TextNormalizer.cleanAlbumTitle(name)
            return rawNorm.isNotEmpty() && cleaned.isNotEmpty() && rawNorm != cleaned
        }

        fun albumTrackKeys(al: ResolvedAlbum): Set<String> =
            al.tracks.mapNotNull { tid ->
                val trName = tracksMap[tid]?.name
                if (trName.isNullOrBlank() || trName == "?" || trName == "…" || trName == "Brano sconosciuto") null
                else TextNormalizer.cleanTrackTitle(trName).takeIf { it.isNotEmpty() }
            }.toSet()

        for ((_, group) in albumGroups) {
            if (group.size < 2) continue
            // Prefer Full Album over Single, status ok, Standard over Deluxe, Spotify ID, more tracks, has image, earlier release date
            group.sortWith(
                compareByDescending<ResolvedAlbum> { isFullAlbum(it) }
                    .thenByDescending { it.st == "ok" }
                    .thenBy { isDeluxeVariant(it.name) }
                    .thenByDescending { TextNormalizer.isSpotifyId(it.id) }
                    .thenByDescending { it.tracks.size }
                    .thenByDescending { it.img != null }
                    .thenBy { it.date.ifBlank { "9999" } }
                    .thenBy { it.id }
            )
            data class CanonicalHolder(var album: ResolvedAlbum, val editions: MutableList<String>, val keys: MutableSet<String>)
            val holders = mutableListOf<CanonicalHolder>()

            for (cand in group) {
                val candKeys = albumTrackKeys(cand)
                val match = holders.find { h ->
                    val hFull = isFullAlbum(h.album)
                    val cFull = isFullAlbum(cand)
                    val hSingle = isSingleAlbum(h.album)
                    val cSingle = isSingleAlbum(cand)
                    // NEVER collapse a 1-track Single into a multi-track Album (or vice versa)!
                    if ((hFull && cSingle) || (cFull && hSingle)) {
                        false
                    } else if (candKeys.isEmpty() || h.keys.isEmpty()) {
                        // Same cleaned album title & artist, and one side is an unhydrated stub with no tracks
                        true
                    } else {
                        val overlap = candKeys.count { it in h.keys }
                        val ratio = overlap.toDouble() / minOf(candKeys.size, h.keys.size).coerceAtLeast(1)
                        ratio >= 0.70
                    }
                }
                if (match != null) {
                    match.editions.add(cand.id)
                    match.keys.addAll(candKeys)
                    albumCanon[cand.id] = match.album.id
                    albumsMap[cand.id] = cand.copy(aliasOf = match.album.id)
                    val bestImg = match.album.img ?: cand.img
                    val bestDate = listOf(match.album.date, cand.date)
                        .filter { it.isNotBlank() }
                        .minOrNull().orEmpty()
                    val adoptedTracks = match.album.tracks.isEmpty() && cand.tracks.isNotEmpty()
                    val mergedTracks = if (adoptedTracks) cand.tracks else match.album.tracks
                    val mergedTotal = if (adoptedTracks) {
                        maxOf(match.album.total, cand.total, cand.tracks.size)
                    } else {
                        match.album.total
                    }
                    match.album = match.album.copy(
                        img = bestImg,
                        date = bestDate,
                        tracks = mergedTracks,
                        total = mergedTotal,
                        editions = match.editions.toList()
                    )
                    albumsMap[match.album.id] = match.album
                } else {
                    val h = CanonicalHolder(cand.copy(editions = listOf(cand.id)), mutableListOf(cand.id), candKeys.toMutableSet())
                    holders.add(h)
                    albumsMap[cand.id] = h.album
                }
            }
        }

        // 5. Parse play chunks (Spotify + Manual 'man' + Last.fm + ListenBrainz 'lb' + Direct Android MediaSession 'loc') & unresolved names
        val spChunks = mutableListOf<ChunkRecord>()
        val manChunks = mutableListOf<ChunkRecord>()
        val lfmChunks = mutableListOf<ChunkRecord>()
        val lbChunks = mutableListOf<ChunkRecord>()
        val locChunks = mutableListOf<ChunkRecord>()
        for (c in raw.chunks.values) {
            when {
                c.src == "sp" || c.id.startsWith("sp:") -> spChunks.add(c)
                c.src == "man" || c.id.startsWith("man:") -> manChunks.add(c)
                c.src == "lb" || c.id.startsWith("lb:") -> lbChunks.add(c)
                c.src == "loc" || c.id.startsWith("loc:") -> locChunks.add(c)
                else -> lfmChunks.add(c)
            }
        }

        var spCutoff = 0L
        val spRawRows = mutableListOf<Triple<Long, Long, String>>()
        for (chunk in spChunks) {
            runCatching {
                val arr = json.parseToJsonElement(chunk.dataJson).jsonArray
                for (el in arr) {
                    val row = el as? JsonArray ?: continue
                    val ts = row.getOrNull(0)?.jsonPrimitive?.longOrNull ?: continue
                    val ms = row.getOrNull(1)?.jsonPrimitive?.longOrNull ?: 0L
                    val ref = row.getOrNull(2)?.jsonPrimitive?.contentOrNull ?: continue
                    spRawRows.add(Triple(ts, ms, ref))
                }
            }
        }

        val plays = mutableListOf<PlayEvent>()
        val manualPlays = mutableListOf<PlayEvent>()
        data class UnresAcc(var count: Int, var first: Long, var last: Long)
        val unresMap = HashMap<String, UnresAcc>()

        fun resolveName(nameId: String): Pair<Boolean, String?> {
            // Pair(isIgnored, trackIdOrNull)
            val nr = raw.names[nameId] ?: return false to null
            return when (nr.st) {
                "ign" -> true to null
                "ok" -> if (!nr.tid.isNullOrBlank()) false to nr.tid else false to null
                else -> false to null
            }
        }

        fun addUnresolved(nameId: String, ts: Long) {
            val acc = unresMap[nameId]
            if (acc == null) {
                unresMap[nameId] = UnresAcc(1, ts, ts)
            } else {
                acc.count++
                if (ts < acc.first) acc.first = ts
                if (ts > acc.last) acc.last = ts
            }
        }

        var spCount = 0
        var lfmCount = 0

        val spSeenKeys = HashSet<String>()
        for ((ts, ms, ref) in spRawRows) {
            if (ms < MIN_PLAY_MS) continue
            if (ts > spCutoff) spCutoff = ts
            if (!spSeenKeys.add("$ts|$ms|$ref")) continue
            val playTs = ts - (ms / 1000.0).roundToLong()
            if (ref.startsWith("#")) {
                val nid = ref.substring(1)
                val (ignored, tid) = resolveName(nid)
                if (ignored) continue
                if (tid == null) {
                    addUnresolved(nid, playTs)
                    continue
                }
                plays.add(PlayEvent(playTs, tid, ms, nid, false))
                spCount++
            } else {
                plays.add(PlayEvent(playTs, ref, ms, null, false))
                spCount++
            }
        }

        // Manual plays (`man:YYYY-MM`): collected separately and appended AFTER cross-source dedup
        // so manual plays are ALWAYS counted AND never cancel a real ListenBrainz/direct play!
        for (chunk in manChunks) {
            runCatching {
                val arr = json.parseToJsonElement(chunk.dataJson).jsonArray
                for (el in arr) {
                    val row = el as? JsonArray ?: continue
                    val ts = row.getOrNull(0)?.jsonPrimitive?.longOrNull ?: continue
                    val ms = row.getOrNull(1)?.jsonPrimitive?.longOrNull ?: 0L
                    val tid = row.getOrNull(2)?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: continue
                    manualPlays.add(PlayEvent(ts, tid, ms, null, false))
                }
            }
        }

        val lfmSeen = HashSet<String>()
        for (chunk in lfmChunks) {
            runCatching {
                val arr = json.parseToJsonElement(chunk.dataJson).jsonArray
                for (el in arr) {
                    val row = el as? JsonArray ?: continue
                    val ts = row.getOrNull(0)?.jsonPrimitive?.longOrNull ?: continue
                    val nid = row.getOrNull(1)?.jsonPrimitive?.contentOrNull ?: continue
                    if (!lfmSeen.add("$ts:$nid")) continue
                    if (spCutoff > 0L && ts < spCutoff - CUTOFF_GRACE_SEC) continue
                    val (ignored, tid) = resolveName(nid)
                    if (ignored) continue
                    if (tid == null) {
                        addUnresolved(nid, ts)
                        continue
                    }
                    plays.add(PlayEvent(ts, tid, 0L, nid, true))
                    lfmCount++
                }
            }
        }

        // Collect ListenBrainz ('lb:') and direct Android MediaSession ('loc:') separately so:
        // - Cross-source duplicates (Spotify/Last.fm vs LB vs Direct) are cleanly removed 1:1
        // - Back-to-back repeats of short songs (<5 min) within the SAME source are NEVER dropped!
        // - Unresolved plays captured by BOTH LB and Direct are not double-counted.
        val lbCandidatePlays = mutableListOf<PlayEvent>()
        val locCandidatePlays = mutableListOf<PlayEvent>()
        if (lbChunks.isNotEmpty() || locChunks.isNotEmpty()) {
            val baseByNid = HashMap<String, MutableList<Long>>()
            for (p in plays) {
                p.nameId?.let { baseByNid.getOrPut(it) { mutableListOf() }.add(p.ts) }
            }
            val lbUnresByNid = HashMap<String, MutableList<Long>>()
            fun collectSource(chunks: List<ChunkRecord>, target: MutableList<PlayEvent>, isLoc: Boolean) {
                val seen = HashSet<String>()
                for (chunk in chunks) {
                    runCatching {
                        val arr = json.parseToJsonElement(chunk.dataJson).jsonArray
                        for (el in arr) {
                            val row = el as? JsonArray ?: continue
                            val ts = row.getOrNull(0)?.jsonPrimitive?.longOrNull ?: continue
                            val nid = row.getOrNull(1)?.jsonPrimitive?.contentOrNull ?: continue
                            if (!seen.add("$ts:$nid")) continue
                            val (ignored, tid) = resolveName(nid)
                            if (ignored) continue
                            if (baseByNid[nid]?.any { abs(it - ts) <= 300L } == true) continue
                            if (tid == null) {
                                if (isLoc && lbUnresByNid[nid]?.any { abs(it - ts) <= 180L } == true) continue
                                if (!isLoc) lbUnresByNid.getOrPut(nid) { mutableListOf() }.add(ts)
                                addUnresolved(nid, ts)
                                continue
                            }
                            target.add(PlayEvent(ts, tid, 0L, nid, true))
                        }
                    }
                }
            }
            collectSource(lbChunks, lbCandidatePlays, isLoc = false)
            collectSource(locChunks, locCandidatePlays, isLoc = true)
            lbCandidatePlays.sortBy { it.ts }
            locCandidatePlays.sortBy { it.ts }
        }

        // Ensure stub track exists for every played trackId (including manual, lb, and loc candidates)
        for (p in plays) {
            if (!tracksMap.containsKey(p.trackId)) {
                addTrack(TrackRecord(id = p.trackId, name = "…", st = "stub"))
            }
        }
        for (p in manualPlays) {
            if (!tracksMap.containsKey(p.trackId)) {
                addTrack(TrackRecord(id = p.trackId, name = "…", st = "stub"))
            }
        }
        for (p in lbCandidatePlays) {
            if (!tracksMap.containsKey(p.trackId)) {
                addTrack(TrackRecord(id = p.trackId, name = "…", st = "stub"))
            }
        }
        for (p in locCandidatePlays) {
            if (!tracksMap.containsKey(p.trackId)) {
                addTrack(TrackRecord(id = p.trackId, name = "…", st = "stub"))
            }
        }

        // 6. Union-Find to collapse song versions (same cleaned title + canonical artist OR same ISRC OR manual merge)
        val splitSet = mergeCfg.split.toSet()
        val parent = HashMap<String, String>()
        fun find(x: String): String {
            var cur = x
            while (parent[cur] != null && parent[cur] != cur) cur = parent[cur]!!
            var node = x
            while (node != cur) {
                val next = parent[node] ?: break
                parent[node] = cur
                node = next
            }
            return cur
        }

        fun union(a: String, b: String) {
            val ra = find(a)
            val rb = find(b)
            if (ra != rb) {
                // Prefer Spotify ID as canonical root if one is Spotify and the other is Deezer
                val keepA = when {
                    TextNormalizer.isSpotifyId(ra) && !TextNormalizer.isSpotifyId(rb) -> true
                    !TextNormalizer.isSpotifyId(ra) && TextNormalizer.isSpotifyId(rb) -> false
                    else -> ra < rb
                }
                if (keepA) parent[rb] = ra else parent[ra] = rb
            }
        }

        fun isSingleTrack(t: ResolvedTrack): Boolean {
            val al = t.albumId?.let { albumsMap[it] } ?: return false
            return al.st == "ok" && al.total < ALBUM_MIN_TRACKS
        }

        // Bucket by (cleanTitle | artistId) across up to first 2 track artists so swapped collab order still links cleanly
        val bySongKey = HashMap<String, MutableList<ResolvedTrack>>()
        for (t in tracksMap.values) {
            if (t.st == "err") continue
            val cleanT = TextNormalizer.cleanTrackTitle(t.name)
            if (cleanT.isBlank() || t.name == "?" || t.name == "…" || t.name == "Brano sconosciuto") continue
            val candidateArtists = t.artists.map { it.first }
                .filter { it.isNotEmpty() && it != "n:" && it != VARIOUS_ARTISTS_ID }
                .distinct()
                .take(2)
            for (aid in candidateArtists) {
                bySongKey.getOrPut("$cleanT|$aid") { mutableListOf() }.add(t)
            }
        }
        for (group in bySongKey.values) {
            if (group.size < 2) continue
            for (i in 0 until group.size) {
                for (j in i + 1 until group.size) {
                    val a = group[i]
                    val b = group[j]
                    if (a.id == b.id || a.id in splitSet || b.id in splitSet) continue
                    val sameCanonAlbum = a.albumId != null && b.albumId != null &&
                        (albumCanon[a.albumId] ?: a.albumId) == (albumCanon[b.albumId] ?: b.albumId)
                    if (sameCanonAlbum && a.albumId == b.albumId && a.st != "stub" && b.st != "stub") continue
                    val aIsrc = a.isrc?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }
                    val bIsrc = b.isrc?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }
                    val sameIsrc = aIsrc != null && aIsrc == bIsrc
                    val bothHaveDur = a.dur > 0 && b.dur > 0
                    val closeDur = bothHaveDur && abs(a.dur - b.dur) <= 6_000L
                    val compatibleDur = !bothHaveDur || abs(a.dur - b.dur) <= 25_000L
                    val samePrimaryArtist = a.artists.firstOrNull()?.first == b.artists.firstOrNull()?.first
                    val stubMerge = samePrimaryArtist && (a.st == "stub" || b.st == "stub") &&
                        (sameCanonAlbum || a.albumId == null || b.albumId == null)
                    val singleOrAlbumMatch = samePrimaryArtist && compatibleDur &&
                        (isSingleTrack(a) || isSingleTrack(b) || sameCanonAlbum)
                    if (sameIsrc || closeDur || singleOrAlbumMatch || stubMerge) {
                        union(a.id, b.id)
                    }
                }
            }
        }

        // Case-insensitive ISRC dedup across all tracks
        val byIsrc = HashMap<String, String>()
        for (t in tracksMap.values) {
            val isrc = t.isrc?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: continue
            if (t.id in splitSet) continue
            val prev = byIsrc[isrc]
            if (prev != null) union(prev, t.id) else byIsrc[isrc] = t.id
        }

        // Manual user joins: pair = [targetTrackId, sourceTrackId]
        // Directed union guarantees target stays canonical root & preserves its metadata/reviews/albums
        // while absorbing all plays from source (and any pre-merged versions of source).
        val absorbedTracks = HashSet<String>()
        if (mergeCfg.join.isNotEmpty()) {
            val preBuckets = HashMap<String, MutableList<String>>()
            for (tid in tracksMap.keys) {
                preBuckets.getOrPut(find(tid)) { mutableListOf() }.add(tid)
            }
            for (pair in mergeCfg.join) {
                if (pair.size < 2) continue
                val targetId = pair[0]
                val sourceId = pair[1]
                if (targetId == sourceId) continue
                if (!tracksMap.containsKey(targetId) || !tracksMap.containsKey(sourceId)) continue
                val rTarget = find(targetId)
                val rSource = find(sourceId)
                if (rTarget != rSource) {
                    val srcMembers = preBuckets.remove(rSource).orEmpty()
                    absorbedTracks.addAll(srcMembers)
                    absorbedTracks.add(sourceId)
                    parent[rSource] = rTarget
                    preBuckets.getOrPut(rTarget) { mutableListOf() }.addAll(srcMembers)
                } else {
                    absorbedTracks.add(sourceId)
                }
            }
        }

        // 7. Build ResolvedSongs
        val songOf = HashMap<String, String>()
        val versionBuckets = LinkedHashMap<String, MutableList<String>>()
        for (t in tracksMap.values) {
            val root = find(t.id)
            songOf[t.id] = root
            versionBuckets.getOrPut(root) { mutableListOf() }.add(t.id)
        }

        // Cross-source deduplication on CANONICAL songId with 1:1 timestamp consumption:
        // 1. Base (`sp:` / `lfm:`) suppresses `lb:` and `loc:` within +/-300s (each base play consumes at most 1 duplicate)
        // 2. Same-source repeats (`lb:` vs `lb:`, `loc:` vs `loc:`) ONLY dedup exact/near double-commits (<=25s),
        //    so replaying any song (<5 min) back-to-back ALWAYS counts every play!
        // 3. `lb:` suppresses duplicate `loc:` within +/-180s (1:1) so Melo+ListenBrainz + Direct listener never double-count.
        fun consumeClosestWithin(list: MutableList<Long>?, targetTs: Long, windowSec: Long): Boolean {
            if (list.isNullOrEmpty()) return false
            var bestIdx = -1
            var bestDiff = Long.MAX_VALUE
            for (idx in list.indices) {
                val diff = abs(list[idx] - targetTs)
                if (diff <= windowSec && diff < bestDiff) {
                    bestDiff = diff
                    bestIdx = idx
                }
            }
            if (bestIdx >= 0) {
                list.removeAt(bestIdx)
                return true
            }
            return false
        }

        if (lbCandidatePlays.isNotEmpty() || locCandidatePlays.isNotEmpty()) {
            val baseForLb = HashMap<String, MutableList<Long>>()
            val baseForLoc = HashMap<String, MutableList<Long>>()
            for (p in plays) {
                val sid = songOf[p.trackId] ?: p.trackId
                baseForLb.getOrPut(sid) { mutableListOf() }.add(p.ts)
                baseForLoc.getOrPut(sid) { mutableListOf() }.add(p.ts)
            }
            val lbByCanonSong = HashMap<String, MutableList<Long>>()
            val lbForLoc = HashMap<String, MutableList<Long>>()
            for (lp in lbCandidatePlays) {
                val sid = songOf[lp.trackId] ?: lp.trackId
                if (consumeClosestWithin(baseForLb[sid], lp.ts, 300L)) continue
                if (lbByCanonSong[sid]?.any { abs(it - lp.ts) <= 25L } == true) continue
                plays.add(lp)
                lbByCanonSong.getOrPut(sid) { mutableListOf() }.add(lp.ts)
                lbForLoc.getOrPut(sid) { mutableListOf() }.add(lp.ts)
                lfmCount++
            }
            val locByCanonSong = HashMap<String, MutableList<Long>>()
            for (lp in locCandidatePlays) {
                val sid = songOf[lp.trackId] ?: lp.trackId
                if (consumeClosestWithin(baseForLoc[sid], lp.ts, 300L)) continue
                if (consumeClosestWithin(lbForLoc[sid], lp.ts, 180L)) continue
                if (locByCanonSong[sid]?.any { abs(it - lp.ts) <= 25L } == true) continue
                plays.add(lp)
                locByCanonSong.getOrPut(sid) { mutableListOf() }.add(lp.ts)
                lfmCount++
            }
        }

        // Count manual plays per canonical songId for instant O(1) lookup in TrackDetailScreen
        val manualPlayCounts = HashMap<String, Int>()
        for (mp in manualPlays) {
            val canonSid = songOf[mp.trackId] ?: mp.trackId
            manualPlayCounts[canonSid] = (manualPlayCounts[canonSid] ?: 0) + 1
        }

        // Append all manual plays AFTER cross-source dedup so they ALWAYS count and NEVER suppress real scrobbles!
        plays.addAll(manualPlays)
        plays.sortBy { it.ts }

        val songsMap = LinkedHashMap<String, ResolvedSong>()
        for ((rootId, verIds) in versionBuckets) {
            val vers = verIds.mapNotNull { tracksMap[it] }.sortedWith(
                compareBy<ResolvedTrack> { if (it.id in absorbedTracks) 1 else 0 }
                    .thenByDescending { it.st == "ok" || it.st == "part" }
                    .thenBy { if (it.id.startsWith("loc_tr:")) 1 else 0 }
                    .thenBy { if (isSingleTrack(it)) 0 else 1 }
                    .thenBy { if (TextNormalizer.isSpotifyId(it.id)) 0 else 1 }
                    .thenBy { it.albumId?.let { aid -> albumsMap[aid]?.date }?.ifBlank { "9999" } ?: "9999" }
            )
            if (vers.isEmpty()) continue
            val metaVers = vers.filter { it.id !in absorbedTracks }.ifEmpty { vers }
            val primary = metaVers.first()
            val primaryAl = primary.albumId?.let { albumsMap[it] }
            val img = primaryAl?.img ?: metaVers.firstNotNullOfOrNull { it.albumId?.let { aid -> albumsMap[aid]?.img } }
            val date = metaVers.mapNotNull { it.albumId?.let { aid -> albumsMap[aid]?.date }?.takeIf { d -> d.isNotBlank() } }
                .minOrNull().orEmpty()
            val bestDur = primary.dur.takeIf { it > 0L }
                ?: metaVers.firstNotNullOfOrNull { it.dur.takeIf { d -> d > 0L } }
                ?: vers.firstNotNullOfOrNull { it.dur.takeIf { d -> d > 0L } }
                ?: 0L

            val mainArtistIds = LinkedHashSet<String>()
            val allArtistMap = LinkedHashMap<String, String>()
            for (v in metaVers) {
                val al = v.albumId?.let { albumsMap[it] }
                val alArtistIds = al?.artists?.map { it.first }?.filter { it != VARIOUS_ARTISTS_ID }?.toSet().orEmpty()
                val mainForTrack = v.artists.filter { it.first in alArtistIds }.ifEmpty { listOfNotNull(v.artists.firstOrNull()) }
                mainForTrack.forEach { mainArtistIds.add(it.first) }
                for ((aid, aname) in v.artists) {
                    allArtistMap.putIfAbsent(aid, artistsMap[aid]?.name ?: aname)
                }
            }
            val orderedArtists = allArtistMap.entries
                .map { it.key to it.value }
                .sortedByDescending { it.first in mainArtistIds }

            val canonAlbums = metaVers.mapNotNull { v ->
                v.albumId?.let { albumCanon[it] ?: it }
            }.distinct()

            val inAlbum = metaVers.any { v ->
                val al = v.albumId?.let { albumsMap[it] }
                al != null && al.st == "ok" && al.total >= ALBUM_MIN_TRACKS &&
                    al.artists.any { it.first in mainArtistIds }
            }

            songsMap[rootId] = ResolvedSong(
                id = rootId,
                title = primary.name,
                versions = vers.map { it.id },
                dur = bestDur,
                img = img,
                date = date,
                artists = orderedArtists,
                mainArtists = mainArtistIds,
                albums = canonAlbums,
                isSingle = metaVers.any { isSingleTrack(it) },
                inAlbum = inAlbum,
                resolved = vers.any { it.st == "ok" || it.st == "part" }
            )
        }

        // 8. Unresolved map & years
        val unresolved = LinkedHashMap<String, UnresolvedEntry>()
        for ((nid, acc) in unresMap) {
            val nr = raw.names[nid]
            unresolved[nid] = UnresolvedEntry(
                nameId = nid,
                artist = nr?.artist ?: "?",
                track = nr?.track ?: "?",
                album = nr?.album.orEmpty(),
                count = acc.count,
                firstTs = acc.first,
                lastTs = acc.last,
                tries = nr?.tries ?: 0
            )
        }

        val zone = ZoneId.systemDefault()
        val years = plays.map { Instant.ofEpochSecond(it.ts).atZone(zone).year }.distinct().sortedDescending()

        return SolcoModel(
            artists = artistsMap,
            artistCanon = artistCanon,
            albums = albumsMap,
            albumCanon = albumCanon,
            tracks = tracksMap,
            songs = songsMap,
            songOf = songOf,
            discOff = discOff,
            plays = plays,
            unresolved = unresolved,
            cutoff = spCutoff,
            spCount = spCount,
            lfmCount = lfmCount,
            years = years,
            firstPlay = plays.firstOrNull()?.ts ?: 0L,
            manualPlayCounts = manualPlayCounts,
            absorbedTracks = absorbedTracks
        )
    }

    fun periodBoundsSec(periodKey: String, nowSec: Long = System.currentTimeMillis() / 1000L): Pair<Long, Long>? {
        return when {
            periodKey.isBlank() || periodKey == "all" -> null
            periodKey == "d7" -> (nowSec - 7 * 86400L) to Long.MAX_VALUE
            periodKey == "d30" -> (nowSec - 30 * 86400L) to Long.MAX_VALUE
            periodKey == "d90" -> (nowSec - 90 * 86400L) to Long.MAX_VALUE
            periodKey == "y1" -> (nowSec - 365 * 86400L) to Long.MAX_VALUE
            periodKey.startsWith("year:") -> {
                val yr = periodKey.removePrefix("year:").toIntOrNull() ?: return null
                val zone = ZoneId.systemDefault()
                val start = LocalDate.of(yr, 1, 1).atStartOfDay(zone).toEpochSecond()
                val end = LocalDate.of(yr + 1, 1, 1).atStartOfDay(zone).toEpochSecond()
                start to end
            }
            else -> null
        }
    }

    private fun albumSkipAllowance(trackCount: Int): Int = when {
        trackCount >= 21 -> 4
        trackCount >= 15 -> 3
        trackCount >= 10 -> 2
        trackCount >= 6 -> 1
        else -> 0
    }

    private fun fnvHash(s: String): UInt {
        var h = 2166136261u
        for (ch in s) {
            h = (h xor ch.code.toUInt()) * 16777619u
        }
        return h
    }

    fun computeStats(model: SolcoModel, periodKey: String = "all"): PeriodStats {
        val bounds = periodBoundsSec(periodKey)
        data class MutableSongStat(var n: Int = 0, var ms: Long = 0L, var first: Long = Long.MAX_VALUE, var last: Long = 0L)
        val songStats = HashMap<String, MutableSongStat>()
        val verPlays = HashMap<String, Int>()
        var total = 0
        var totalMs = 0L

        for (p in model.plays) {
            if (bounds != null && (p.ts < bounds.first || p.ts >= bounds.second)) continue
            val sid = model.songOf[p.trackId] ?: p.trackId
            val durMs = when {
                p.ms > 0L -> p.ms
                (model.tracks[p.trackId]?.dur ?: 0L) > 0L -> model.tracks[p.trackId]!!.dur
                (model.songs[sid]?.dur ?: 0L) > 0L -> model.songs[sid]!!.dur
                else -> 0L
            }
            val st = songStats.getOrPut(sid) { MutableSongStat(first = p.ts, last = p.ts) }
            st.n++
            st.ms += durMs
            if (p.ts < st.first) st.first = p.ts
            if (p.ts > st.last) st.last = p.ts
            verPlays[p.trackId] = (verPlays[p.trackId] ?: 0) + 1
            total++
            totalMs += durMs
        }

        val finalSongs = songStats.mapValues { (_, v) -> SongStat(v.n, v.ms, v.first, v.last) }

        fun isAbsorbedElsewhere(tid: String, albumId: String): Boolean {
            if (tid !in model.absorbedTracks) return false
            val sid = model.songOf[tid] ?: tid
            val song = model.songs[sid] ?: return true
            return albumId !in song.albums
        }

        val finalAlbums = HashMap<String, AlbumStat>()
        for (al in model.albums.values) {
            if (al.aliasOf != null) continue
            var sumPlays = 0
            var sumMs = 0L
            var directPlays = 0
            var lastTs = 0L

            val seenDirectTids = HashSet<String>()
            for (edId in al.editions) {
                val ed = model.albums[edId] ?: continue
                for (tid in ed.tracks) {
                    if (isAbsorbedElsewhere(tid, al.id)) continue
                    if (seenDirectTids.add(tid)) {
                        directPlays += verPlays[tid] ?: 0
                    }
                }
            }

            val seenSongs = LinkedHashSet<String>()
            val offDiscs = al.editions.flatMap { model.discOff[it].orEmpty() }.toSet()
            val trackPlayPairs = mutableListOf<Pair<Int, String>>()
            var skippedByDiscOff = 0

            for (tid in al.tracks) {
                val disc = model.tracks[tid]?.disc ?: 1
                if (disc in offDiscs) {
                    skippedByDiscOff++
                    continue
                }
                if (isAbsorbedElsewhere(tid, al.id)) continue
                val sid = model.songOf[tid] ?: tid
                if (!seenSongs.add(sid)) continue
                val st = finalSongs[sid]
                val n = st?.plays ?: 0
                trackPlayPairs.add(n to sid)
                sumPlays += n
                sumMs += st?.ms ?: 0L
                if (st != null && st.lastTs > lastTs) lastTs = st.lastTs
            }

            // Pad missing tracks with 0 plays if album tracklist is still partial (e.g. only 2 of 14 tracks loaded),
            // so partial albums NEVER falsely report "10x completo"!
            val expectedTrackCount = maxOf(trackPlayPairs.size, (al.total - skippedByDiscOff).coerceAtLeast(trackPlayPairs.size))
            if (trackPlayPairs.size < expectedTrackCount) {
                val missingCount = (expectedTrackCount - trackPlayPairs.size).coerceAtMost(500)
                for (mIdx in 0 until missingCount) {
                    trackPlayPairs.add(0 to "__missing_${al.id}_$mIdx")
                }
            }

            // Also count played tracks from alternate/merged editions (e.g. Deluxe/Deezer editions)
            // without adding unheard bonus tracks into fullPlays calculation
            for (edId in al.editions) {
                if (edId == al.id) continue
                val ed = model.albums[edId] ?: continue
                for (tid in ed.tracks) {
                    val disc = model.tracks[tid]?.disc ?: 1
                    if (disc in offDiscs) continue
                    if (isAbsorbedElsewhere(tid, al.id)) continue
                    val sid = model.songOf[tid] ?: tid
                    if (!seenSongs.add(sid)) continue
                    val st = finalSongs[sid] ?: continue
                    if (st.plays <= 0) continue
                    sumPlays += st.plays
                    sumMs += st.ms
                    if (st.lastTs > lastTs) lastTs = st.lastTs
                }
            }

            trackPlayPairs.sortWith(compareBy<Pair<Int, String>> { it.first }.thenBy { fnvHash(it.second) })
            val skip = albumSkipAllowance(trackPlayPairs.size)
            val fullPlays = if (trackPlayPairs.isNotEmpty()) trackPlayPairs[skip.coerceAtMost(trackPlayPairs.lastIndex)].first else 0
            val skippedSet = trackPlayPairs.take(skip)
                .map { it.second }
                .filter { !it.startsWith("__missing_") }
                .toSet()

            if (directPlays > 0 || sumPlays > 0) {
                finalAlbums[al.id] = AlbumStat(
                    fullPlays = fullPlays,
                    totalPlays = sumPlays,
                    directPlays = directPlays,
                    ms = sumMs,
                    lastTs = lastTs,
                    songCount = seenSongs.size,
                    skippedCount = skip,
                    skippedSongIds = skippedSet,
                    minSongPlays = trackPlayPairs.firstOrNull()?.first ?: 0
                )
            }
        }

        // Artist aggregation — ALWAYS using canonical artist IDs so play counts stay 100% unified & updated!
        data class MutableArtistStat(var n: Int = 0, var ms: Long = 0L, var songs: Int = 0, var first: Long = Long.MAX_VALUE, var last: Long = 0L)
        val artistAcc = HashMap<String, MutableArtistStat>()
        for ((sid, st) in finalSongs) {
            val song = model.songs[sid] ?: continue
            val countedForSong = HashSet<String>()
            for ((aid, _) in song.artists) {
                val canonAid = model.artistCanon[aid] ?: aid
                val artName = model.artists[canonAid]?.name?.trim().orEmpty()
                if (canonAid == "n:" || artName.isEmpty() || artName == "?" || artName == "…") continue
                if (!countedForSong.add(canonAid)) continue
                val acc = artistAcc.getOrPut(canonAid) { MutableArtistStat(first = st.firstTs, last = st.lastTs) }
                acc.n += st.plays
                acc.ms += st.ms
                acc.songs++
                if (st.firstTs < acc.first) acc.first = st.firstTs
                if (st.lastTs > acc.last) acc.last = st.lastTs
            }
        }
        val finalArtists = artistAcc.mapValues { (_, v) -> ArtistStat(v.n, v.ms, v.songs, v.first, v.last) }

        return PeriodStats(
            periodKey = periodKey,
            song = finalSongs,
            version = verPlays,
            album = finalAlbums,
            artist = finalArtists,
            totalPlays = total,
            totalMs = totalMs
        )
    }

    fun monthlyTotalActivity(
        model: SolcoModel,
        months: Int = 12
    ): List<MonthlyBucket> {
        val now = LocalDate.now()
        val keys = (months - 1 downTo 0).map { offset ->
            val d = now.minusMonths(offset.toLong())
            d.year to d.monthValue
        }
        val counts = keys.associateWith { 0 }.toMutableMap()
        val startEpoch = now.minusMonths((months - 1).toLong()).withDayOfMonth(1)
            .atStartOfDay(ZoneId.systemDefault()).toEpochSecond()
        val zone = ZoneId.systemDefault()

        for (i in model.plays.lastIndex downTo 0) {
            val p = model.plays[i]
            if (p.ts < startEpoch) break
            val d = Instant.ofEpochSecond(p.ts).atZone(zone)
            val k = d.year to d.monthValue
            if (k in counts) counts[k] = (counts[k] ?: 0) + 1
        }
        return keys.map { (y, m) ->
            MonthlyBucket(y, m, monthShorts[(m - 1).coerceIn(0, 11)], counts[y to m] ?: 0)
        }
    }

    fun monthlyActivity(
        model: SolcoModel,
        trackIds: Set<String>,
        months: Int = 12
    ): List<MonthlyBucket> {
        val now = LocalDate.now()
        val keys = (months - 1 downTo 0).map { offset ->
            val d = now.minusMonths(offset.toLong())
            d.year to d.monthValue
        }
        val counts = keys.associateWith { 0 }.toMutableMap()
        val startEpoch = now.minusMonths((months - 1).toLong()).withDayOfMonth(1)
            .atStartOfDay(ZoneId.systemDefault()).toEpochSecond()
        val zone = ZoneId.systemDefault()

        for (i in model.plays.lastIndex downTo 0) {
            val p = model.plays[i]
            if (p.ts < startEpoch) break
            if (p.trackId !in trackIds) continue
            val d = Instant.ofEpochSecond(p.ts).atZone(zone)
            val k = d.year to d.monthValue
            if (k in counts) counts[k] = (counts[k] ?: 0) + 1
        }
        return keys.map { (y, m) ->
            MonthlyBucket(y, m, monthShorts[(m - 1).coerceIn(0, 11)], counts[y to m] ?: 0)
        }
    }

    fun computeGoalProgress(
        reviews: Collection<ReviewRecord>,
        entityType: String,
        goals: GoalsConfig,
        today: LocalDate = LocalDate.now()
    ): GoalProgress {
        val rule = if (entityType == "album") goals.album else goals.track
        val todayStr = today.toString()
        val minAllowedStart = LocalDate.of(2000, 1, 1)
        val parsedStart = runCatching { LocalDate.parse(rule.start.trim()) }.getOrDefault(today)
        val startDate = if (parsedStart.isBefore(minAllowedStart)) minAllowedStart else parsedStart
        val startStr = startDate.toString()
        val per = rule.per.coerceAtLeast(1)
        val zone = ZoneId.systemDefault()

        data class PauseWindow(val fromMs: Long, val toMs: Long, val d1: LocalDate, val d2: LocalDate)
        val pauses = goals.pauses.map { p ->
            val d1 = Instant.ofEpochMilli(p.from).atZone(zone).toLocalDate()
            val d2 = if (p.to != null) Instant.ofEpochMilli(p.to).atZone(zone).toLocalDate() else today
            PauseWindow(p.from, p.to ?: Long.MAX_VALUE, d1, d2)
        }

        fun isCreatedPaused(createdMs: Long) = pauses.any { createdMs >= it.fromMs && createdMs < it.toMs }

        var count = 0
        var todayCount = 0
        for (r in reviews) {
            if (r.del != 0 || r.et != entityType) continue
            if (isCreatedPaused(r.created)) continue
            if (r.day >= startStr && r.day <= todayStr) count++
            if (r.day == todayStr) todayCount++
        }

        // O(P log P) analytical elapsed active-days calculation over [startDate, today)
        val totalDays = ChronoUnit.DAYS.between(startDate, today).coerceAtLeast(0L)
        var pausedDays = 0L
        if (totalDays > 0L && pauses.isNotEmpty()) {
            val clipped = pauses.mapNotNull { pw ->
                val cStart = if (pw.d1.isBefore(startDate)) startDate else pw.d1
                val cEnd = if (pw.d2.isAfter(today)) today else pw.d2
                if (cStart.isBefore(cEnd)) cStart to cEnd else null
            }.sortedBy { it.first }
            var curStart: LocalDate? = null
            var curEnd: LocalDate? = null
            for ((s, e) in clipped) {
                if (curStart == null) {
                    curStart = s
                    curEnd = e
                } else if (!s.isAfter(curEnd!!)) {
                    if (e.isAfter(curEnd)) curEnd = e
                } else {
                    pausedDays += ChronoUnit.DAYS.between(curStart, curEnd)
                    curStart = s
                    curEnd = e
                }
            }
            if (curStart != null && curEnd != null) {
                pausedDays += ChronoUnit.DAYS.between(curStart, curEnd)
            }
        }
        val elapsed = (totalDays - pausedDays).coerceAtLeast(0L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val pausedNow = pauses.any { it.toMs == Long.MAX_VALUE }
        return GoalProgress(
            balance = count - elapsed * per,
            count = count,
            todayCount = todayCount,
            elapsed = elapsed,
            paused = pausedNow
        )
    }

    // --- UwuFufu Tournament Bracket Engine ---

    fun buildBracketSeed(ids: List<String>, shuffle: Boolean = true, rng: Random = Random.Default): List<String?> {
        if (ids.size < 2) return ids
        val ordered = if (shuffle) ids.shuffled(rng) else ids
        var size = 2
        while (size < ordered.size) size *= 2
        val byes = size - ordered.size
        val pairs = mutableListOf<Pair<String?, String?>>()
        var idx = 0
        for (i in 0 until size / 2) {
            if (i < byes) {
                pairs.add(ordered[idx++] to null)
            } else {
                pairs.add(ordered[idx++] to ordered[idx++])
            }
        }
        if (shuffle) pairs.shuffle(rng)
        return pairs.flatMap { listOf(it.first, it.second) }
    }

    fun evaluateBracket(tournament: UwuTournament): UwuBracketState {
        var round = tournament.seed
        if (round.isEmpty()) return UwuBracketState(done = true, champion = null)
        val elim = LinkedHashMap<String, Int>()
        var pickIdx = 0
        var roundNo = 0
        while (round.size > 1) {
            val next = mutableListOf<String?>()
            for (i in round.indices step 2) {
                val a = round[i]
                val b = round.getOrNull(i + 1)
                if (a == null || b == null) {
                    next.add(a ?: b)
                    continue
                }
                if (pickIdx >= tournament.picks.size) {
                    val activeMatches = mutableListOf<Int>()
                    for (j in round.indices step 2) {
                        if (round[j] != null && round.getOrNull(j + 1) != null) activeMatches.add(j)
                    }
                    return UwuBracketState(
                        done = false,
                        a = a,
                        b = b,
                        roundIndex = roundNo,
                        roundSize = round.size,
                        matchNo = activeMatches.indexOf(i) + 1,
                        matchesInRound = activeMatches.size,
                        picksUsed = pickIdx,
                        eliminatedAtSize = elim
                    )
                }
                val winner = if (tournament.picks[pickIdx++] == 0) a else b
                val loser = if (winner == a) b else a
                elim[loser] = round.size
                next.add(winner)
            }
            round = next
            roundNo++
        }
        return UwuBracketState(
            done = true,
            champion = round.firstOrNull(),
            picksUsed = pickIdx,
            eliminatedAtSize = elim
        )
    }

    fun roundLabel(size: Int): String = when (size) {
        2 -> "Finale"
        4 -> "Semifinali"
        8 -> "Quarti di finale"
        16 -> "Ottavi di finale"
        32 -> "Sedicesimi"
        64 -> "Trentaduesimi"
        else -> "Turno da $size"
    }
}
