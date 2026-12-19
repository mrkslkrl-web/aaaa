package app.solco.music.data.remote

import android.util.Base64
import app.solco.music.data.model.LastFmConfig
import app.solco.music.data.model.LastFmProfile
import app.solco.music.data.model.NowPlaying
import app.solco.music.data.model.ReleaseItem
import app.solco.music.data.model.SpotifyConfig
import app.solco.music.domain.ModelEngine
import app.solco.music.domain.TextNormalizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.time.LocalDate

data class ScrobbleItem(
    val uts: Long,
    val artist: String,
    val track: String,
    val album: String
)

data class RecentTracksPage(
    val totalPages: Int,
    val nowPlaying: NowPlaying?,
    val tracks: List<ScrobbleItem>
)

data class MatchedTrackResult(
    val trackId: String,
    val title: String,
    val albumId: String?,
    val albumName: String?,
    val albumType: String,
    val albumTotal: Int?,
    val albumDate: String,
    val albumImg: String?,
    val albumArtists: List<Pair<String, String>>,
    val trackArtists: List<Pair<String, String>>,
    val durMs: Long,
    val isrc: String?,
    val disc: Int,
    val trackNum: Int,
    val source: String // "sp", "dz", "am"
)

data class FullAlbumResult(
    val id: String,
    val name: String,
    val type: String,
    val total: Int,
    val date: String,
    val img: String?,
    val artists: List<Pair<String, String>>,
    val tracks: List<MatchedTrackResult>
)

/**
 * Unified, rate-limit-resilient music metadata client combining:
 * - Last.fm (scrobbles + now playing)
 * - ListenBrainz (scrobbles + playing-now)
 * - Spotify Web API (primary search, catalog, & releases including appears_on)
 * - Deezer API (zero-auth reliable fallback for track matching, albums & artist releases)
 * - Apple Music / iTunes API (secondary fallback with non-truncating batch sizes)
 */
class MusicApiClients(
    private val http: OkHttpClient = FirebaseRestClient.defaultHttpClient()
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val formMedia = "application/x-www-form-urlencoded".toMediaType()

    private val spTokenMutex = Mutex()
    private var spToken: String? = null
    private var spTokenExpMs: Long = 0L
    private var spTokenKey: String = ""

    private val spPaceMutex = Mutex()
    private val dzPaceMutex = Mutex()
    private val amPaceMutex = Mutex()
    private var lastSpCallMs: Long = 0L
    private var lastDzCallMs: Long = 0L
    private var lastAmCallMs: Long = 0L

    private fun JsonElement?.asObj(): JsonObject? = this as? JsonObject
    private fun JsonElement?.asArr(): JsonArray? = this as? JsonArray
    private fun JsonElement?.asStr(): String? = (this as? JsonPrimitive)?.contentOrNull
    private fun JsonElement?.asLong(): Long? = (this as? JsonPrimitive)?.longOrNull
    private fun JsonElement?.asInt(): Int? = (this as? JsonPrimitive)?.intOrNull

    private fun parseObj(text: String): JsonObject? = try {
        json.parseToJsonElement(text) as? JsonObject
    } catch (_: Exception) {
        null
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
    private fun encPath(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    private fun sanitizeQueryTerm(s: String): String =
        s.replace("\"", " ").replace(Regex("\\s+"), " ").trim()

    private suspend fun pace(mutex: Mutex, lastRef: () -> Long, setRef: (Long) -> Unit, minGapMs: Long) {
        mutex.withLock {
            val wait = minGapMs - (System.currentTimeMillis() - lastRef())
            if (wait > 0) delay(wait)
            setRef(System.currentTimeMillis())
        }
    }

    // ==================== LAST.FM ====================

    private suspend fun getLastFmText(url: String): String = withContext(Dispatchers.IO) {
        var lastErr = "Last.fm non risponde (server temporaneamente non raggiungibile)"
        for (attempt in 0 until 3) {
            val resPair = try {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "SolcoAndroid/2.9")
                    .get()
                    .build()
                http.newCall(req).execute().use { res ->
                    res.code to (res.body?.string().orEmpty())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }

            if (resPair != null) {
                val (code, body) = resPair
                val trimmed = body.trimStart()
                if (trimmed.startsWith("{") && trimmed.contains("\"error\"")) {
                    // Check Last.fm JSON error payload EVEN on HTTP 200!
                    // Retry transient errors: 8 ("Operation failed"), 16 ("Temporarily unavailable"), 29 ("Rate limit exceeded")
                    val errCode = parseObj(body)?.get("error")?.asInt()
                    if (errCode != null) {
                        if (errCode != 8 && errCode != 16 && errCode != 29) return@withContext body
                        lastErr = "Last.fm temporaneamente occupato (codice $errCode)"
                    } else if (code in 200..299 && body.isNotBlank()) {
                        return@withContext body
                    }
                } else if (code in 200..299 && body.isNotBlank()) {
                    return@withContext body
                } else {
                    lastErr = "Last.fm HTTP $code (server temporaneamente occupato)"
                }
            }
            if (attempt < 2) delay(1_500L * (attempt + 1))
        }
        throw IllegalStateException(lastErr)
    }

    suspend fun getLastFmProfile(cfg: LastFmConfig): LastFmProfile = withContext(Dispatchers.IO) {
        val url = "https://ws.audioscrobbler.com/2.0/?method=user.getinfo&user=${enc(cfg.user)}&api_key=${enc(cfg.key)}&format=json"
        val body = getLastFmText(url)
        val root = parseObj(body) ?: throw IllegalStateException("Risposta Last.fm non valida")
        root["error"]?.asInt()?.let { code ->
            val msg = root["message"]?.asStr() ?: "errore $code"
            throw IllegalStateException("Last.fm: $msg")
        }
        val u = root["user"]?.asObj() ?: throw IllegalStateException("Utente Last.fm non trovato")
        LastFmProfile(
            name = u["name"]?.asStr() ?: cfg.user,
            playcount = u["playcount"]?.asStr()?.toLongOrNull() ?: 0L,
            registered = u["registered"]?.asObj()?.get("unixtime")?.asStr()?.toLongOrNull() ?: 0L
        )
    }

    suspend fun getLastFmRecentPage(
        cfg: LastFmConfig,
        fromSec: Long,
        toSec: Long,
        page: Int
    ): RecentTracksPage = withContext(Dispatchers.IO) {
        val url = buildString {
            append("https://ws.audioscrobbler.com/2.0/?method=user.getrecenttracks")
            append("&user=").append(enc(cfg.user))
            append("&api_key=").append(enc(cfg.key))
            append("&limit=200&format=json&page=").append(page)
            append("&to=").append(toSec)
            if (fromSec > 0L) append("&from=").append(fromSec)
        }
        val body = getLastFmText(url)
        val root = parseObj(body) ?: throw IllegalStateException("Risposta Last.fm non valida")
        root["error"]?.asInt()?.let { code ->
            val msg = root["message"]?.asStr() ?: "errore $code"
            throw IllegalStateException("Last.fm: $msg")
        }
        val rt = root["recenttracks"]?.asObj() ?: return@withContext RecentTracksPage(1, null, emptyList())
        val totalPages = rt["@attr"]?.asObj()?.get("totalPages")?.asStr()?.toIntOrNull() ?: 1
        val rawTracksEl = rt["track"]
        val trackObjs: List<JsonObject> = when (rawTracksEl) {
            is JsonArray -> rawTracksEl.mapNotNull { it as? JsonObject }
            is JsonObject -> listOf(rawTracksEl)
            else -> emptyList()
        }

        var nowPlaying: NowPlaying? = null
        val scrobbles = mutableListOf<ScrobbleItem>()

        for (t in trackObjs) {
            val isNow = t["@attr"]?.asObj()?.get("nowplaying")?.asStr() == "true"
            val artistObj = t["artist"]?.asObj()
            val artistName = artistObj?.get("#text")?.asStr()
                ?: artistObj?.get("name")?.asStr()
                ?: t["artist"]?.asStr()
                ?: ""
            val trackName = t["name"]?.asStr().orEmpty()
            val albumName = t["album"]?.asObj()?.get("#text")?.asStr().orEmpty()
            val imgs = t["image"]?.asArr()
            val imgUrl = imgs?.mapNotNull { it as? JsonObject }
                ?.let { list ->
                    list.find { it["size"]?.asStr() == "extralarge" } ?: list.lastOrNull()
                }?.get("#text")?.asStr()?.takeIf { it.isNotBlank() }

            if (isNow) {
                nowPlaying = NowPlaying(artistName, trackName, albumName, imgUrl, System.currentTimeMillis())
            } else {
                val uts = t["date"]?.asObj()?.get("uts")?.asStr()?.toLongOrNull() ?: continue
                if (artistName.isNotBlank() && trackName.isNotBlank()) {
                    scrobbles.add(ScrobbleItem(uts, artistName, trackName, albumName))
                }
            }
        }
        RecentTracksPage(totalPages, nowPlaying, scrobbles)
    }

    // ==================== LISTENBRAINZ (100% Free & Open — ideal with Melo!) ====================

    private suspend fun getListenBrainzJson(url: String, token: String = ""): Pair<Int, String> = withContext(Dispatchers.IO) {
        var lastCode = 0
        var lastBody = ""
        for (attempt in 0 until 3) {
            var retryWaitMs = 1_200L * (attempt + 1)
            val res = try {
                val rb = Request.Builder()
                    .url(url)
                    .header("User-Agent", "SolcoAndroid/2.9")
                    .get()
                if (token.isNotBlank()) rb.header("Authorization", "Token ${token.trim()}")
                http.newCall(rb.build()).execute().use { r ->
                    val resetInSec = r.header("X-RateLimit-Reset-In")?.toLongOrNull()
                    if (r.code == 429 && resetInSec != null && resetInSec > 0L) {
                        retryWaitMs = (resetInSec.coerceAtMost(30L) * 1000L) + 200L
                    }
                    r.code to (r.body?.string().orEmpty())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (res != null) {
                lastCode = res.first
                lastBody = res.second
                if (lastCode in 200..299 || lastCode in 400..404) return@withContext res
            }
            if (attempt < 2) delay(retryWaitMs)
        }
        lastCode to lastBody
    }

    suspend fun getListenBrainzProfile(cfg: app.solco.music.data.model.ListenBrainzConfig): app.solco.music.data.model.ListenBrainzProfile =
        withContext(Dispatchers.IO) {
            val user = cfg.user.trim()
            if (user.isBlank()) throw IllegalStateException("Inserisci il tuo username ListenBrainz")
            val url = "https://api.listenbrainz.org/1/user/${encPath(user)}/listen-count"
            val (code, body) = getListenBrainzJson(url, cfg.token)
            if (code == 404) throw IllegalStateException("Utente ListenBrainz \"$user\" non trovato")
            if (code !in 200..299 || body.isBlank()) {
                val errMsg = parseObj(body)?.get("error")?.asStr()
                throw IllegalStateException(errMsg ?: "ListenBrainz HTTP $code")
            }
            val root = parseObj(body) ?: throw IllegalStateException("Risposta ListenBrainz non valida")
            val count = root["payload"]?.asObj()?.get("count")?.asLong() ?: 0L
            app.solco.music.data.model.ListenBrainzProfile(name = user, playcount = count)
        }

    suspend fun getListenBrainzPlayingNow(cfg: app.solco.music.data.model.ListenBrainzConfig): NowPlaying? =
        withContext(Dispatchers.IO) {
            val user = cfg.user.trim()
            if (user.isBlank()) return@withContext null
            val url = "https://api.listenbrainz.org/1/user/${encPath(user)}/playing-now"
            val (code, body) = getListenBrainzJson(url, cfg.token)
            if (code !in 200..299 || body.isBlank()) return@withContext null
            val root = parseObj(body) ?: return@withContext null
            val listens = root["payload"]?.asObj()?.get("listens")?.asArr() ?: return@withContext null
            val first = listens.firstOrNull()?.asObj() ?: return@withContext null
            val meta = first["track_metadata"]?.asObj() ?: return@withContext null
            val track = meta["track_name"]?.asStr()?.trim().orEmpty()
            val artist = meta["artist_name"]?.asStr()?.trim().orEmpty()
            val album = meta["release_name"]?.asStr()?.trim().orEmpty()
            if (track.isBlank() || artist.isBlank()) return@withContext null
            NowPlaying(artist = artist, track = track, album = album, img = null, at = System.currentTimeMillis())
        }

    /**
     * Fetches listens from ListenBrainz newer than `minTs` (exclusive), paginating cleanly up to `maxPages`.
     */
    suspend fun getListenBrainzListens(
        cfg: app.solco.music.data.model.ListenBrainzConfig,
        minTs: Long = 0L,
        maxPages: Int = 10
    ): List<ScrobbleItem> = withContext(Dispatchers.IO) {
        val user = cfg.user.trim()
        if (user.isBlank()) return@withContext emptyList()
        val out = mutableListOf<ScrobbleItem>()
        var maxTsCursor: Long? = null

        for (page in 0 until maxPages) {
            val url = buildString {
                append("https://api.listenbrainz.org/1/user/").append(encPath(user)).append("/listens?count=100")
                if (maxTsCursor != null) {
                    append("&max_ts=").append(maxTsCursor)
                }
            }
            val (code, body) = getListenBrainzJson(url, cfg.token)
            if (code !in 200..299 || body.isBlank()) {
                if (page == 0) throw IllegalStateException("ListenBrainz HTTP $code")
                break
            }
            val root = parseObj(body) ?: break
            val listens = root["payload"]?.asObj()?.get("listens")?.asArr() ?: break
            if (listens.isEmpty()) break

            var oldestInPage = Long.MAX_VALUE
            for (el in listens) {
                val obj = el.asObj() ?: continue
                val ts = obj["listened_at"]?.asLong() ?: continue
                if (ts < oldestInPage) oldestInPage = ts
                // On page 0 we ALWAYS keep all returned listens (even slightly older offline-queued ones from Melo);
                // exact deduplication happens in SolcoRepository via "$ts:$nid".
                if (page > 0 && minTs > 0L && ts <= minTs) continue
                val meta = obj["track_metadata"]?.asObj() ?: continue
                val track = meta["track_name"]?.asStr()?.trim().orEmpty()
                val artist = meta["artist_name"]?.asStr()?.trim().orEmpty()
                val album = meta["release_name"]?.asStr()?.trim().orEmpty()
                if (track.isNotBlank() && artist.isNotBlank()) {
                    out.add(ScrobbleItem(uts = ts, artist = artist, track = track, album = album))
                }
            }
            if (listens.size < 100 || oldestInPage == Long.MAX_VALUE || (minTs > 0L && oldestInPage <= minTs)) {
                break
            }
            if (maxTsCursor != null && oldestInPage >= maxTsCursor) break
            maxTsCursor = oldestInPage
            delay(180L)
        }
        out.sortBy { it.uts }
        out
    }

    // ==================== SPOTIFY ====================

    private suspend fun invalidateSpotifyToken(badToken: String? = null) = spTokenMutex.withLock {
        if (badToken == null || spToken == badToken) {
            spToken = null
            spTokenExpMs = 0L
        }
    }

    private suspend fun getSpotifyToken(cfg: SpotifyConfig): String = spTokenMutex.withLock {
        val key = "${cfg.id}:${cfg.secret}"
        val existing = spToken
        if (existing != null && spTokenKey == key && spTokenExpMs > System.currentTimeMillis() + 60_000L) {
            return@withLock existing
        }
        val basic = Base64.encodeToString(key.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val req = Request.Builder()
            .url("https://accounts.spotify.com/api/token")
            .header("Authorization", "Basic $basic")
            .post("grant_type=client_credentials".toRequestBody(formMedia))
            .build()
        val (ok, code, text) = withContext(Dispatchers.IO) {
            http.newCall(req).execute().use { res ->
                Triple(res.isSuccessful, res.code, res.body?.string().orEmpty())
            }
        }
        if (!ok) {
            throw IllegalStateException("Spotify credenziali non valide (HTTP $code)")
        }
        val obj = parseObj(text) ?: throw IllegalStateException("Risposta Spotify non valida")
        val token = obj["access_token"]?.asStr()
            ?: throw IllegalStateException("Token Spotify mancante nella risposta")
        val exp = obj["expires_in"]?.asLong() ?: 3600L
        spToken = token
        spTokenKey = key
        spTokenExpMs = System.currentTimeMillis() + exp * 1000L
        token
    }

    private suspend fun spotifyGet(cfg: SpotifyConfig, path: String, attempt: Int = 0): JsonObject? {
        pace(spPaceMutex, { lastSpCallMs }, { lastSpCallMs = it }, 180L)
        val token = try {
            getSpotifyToken(cfg)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        val req = Request.Builder()
            .url("https://api.spotify.com/v1$path")
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        val resTriple = try {
            withContext(Dispatchers.IO) {
                http.newCall(req).execute().use { res ->
                    Triple(
                        res.code,
                        res.header("Retry-After")?.toLongOrNull(),
                        res.body?.string().orEmpty()
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (attempt < 1) {
                delay(1_000L)
                return spotifyGet(cfg, path, attempt + 1)
            }
            return null
        }
        val (code, retryAfterSec, text) = resTriple
        if (code == 401 && attempt < 1) {
            invalidateSpotifyToken(token)
            return spotifyGet(cfg, path, attempt + 1)
        }
        if ((code == 429 || code == 502 || code == 503) && attempt < 4) {
            val waitMs = ((retryAfterSec ?: (3L * (attempt + 1))).coerceAtMost(30L)) * 1000L
            delay(waitMs)
            return spotifyGet(cfg, path, attempt + 1)
        }
        if (code == 404 || code !in 200..299) return null
        return parseObj(text)
    }

    suspend fun testSpotify(cfg: SpotifyConfig): String? = try {
        invalidateSpotifyToken()
        getSpotifyToken(cfg)
        val obj = spotifyGet(cfg, "/artists/0TnOYISbd1XYRBk9myaseg/albums?include_groups=single&market=IT&limit=1")
        if (obj == null) "Spotify non ha restituito risultati (verifica Client ID/Secret)" else null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        e.message ?: "Errore Spotify"
    }

    suspend fun findSpotifyArtistId(cfg: SpotifyConfig, artistName: String): String? {
        val target = TextNormalizer.norm(artistName)
        if (target.isEmpty()) return null
        val root = spotifyGet(cfg, "/search?type=artist&market=IT&limit=10&q=${enc(artistName)}") ?: return null
        val items = root["artists"]?.asObj()?.get("items")?.asArr() ?: return null
        val parsed = items.mapNotNull { it.asObj() }
        // 1. Exact normalized match
        parsed.firstOrNull { TextNormalizer.norm(it["name"]?.asStr()) == target }
            ?.get("id")?.asStr()?.let { return it }
        // 2. High-confidence match (handles minor punctuation/prefix differences)
        parsed.firstOrNull {
            val n = TextNormalizer.norm(it["name"]?.asStr())
            n.isNotEmpty() && (n.replace(" ", "") == target.replace(" ", ""))
        }?.get("id")?.asStr()?.let { return it }
        return null
    }

    /**
     * Fetches ALL recent releases for a Spotify artist querying album, single, and appears_on separately
     * with limit=50 so prolific artists never have singles crowded out by albums.
     */
    suspend fun getSpotifyArtistReleases(
        cfg: SpotifyConfig,
        artistId: String,
        artistDisplayName: String,
        sinceDate: String,
        todayStr: String
    ): List<ReleaseItem> {
        val collected = LinkedHashMap<String, ReleaseItem>()
        val groups = listOf("album" to false, "single" to false, "appears_on" to true)
        for ((grp, isFeat) in groups) {
            val root = spotifyGet(cfg, "/artists/${encPath(artistId)}/albums?include_groups=$grp&market=IT&limit=50") ?: continue
            val items = root["items"]?.asArr() ?: continue
            for (el in items) {
                val obj = el.asObj() ?: continue
                val prec = obj["release_date_precision"]?.asStr() ?: continue
                val date = obj["release_date"]?.asStr() ?: continue
                if (prec != "day" || date < sinceDate) continue
                val sid = obj["id"]?.asStr() ?: continue
                val title = obj["name"]?.asStr() ?: continue
                val totalTracks = obj["total_tracks"]?.asInt() ?: 0
                val albumType = obj["album_type"]?.asStr() ?: ""
                if (albumType.equals("compilation", ignoreCase = true) && isFeat) continue
                val artists = (obj["artists"]?.asArr() ?: JsonArray(emptyList()))
                    .mapNotNull { it.asObj()?.get("name")?.asStr() }
                val img = pickBestSpotifyImage(obj["images"]?.asArr())
                val id = "sp:$sid"
                if (!collected.containsKey(id)) {
                    collected[id] = ReleaseItem(
                        id = id,
                        sid = sid,
                        src = "sp",
                        title = title,
                        artists = artists.ifEmpty { listOf(artistDisplayName) },
                        by = listOf(artistDisplayName),
                        img = img,
                        date = date,
                        seen = todayStr,
                        tracks = totalTracks,
                        type = if (totalTracks >= ModelEngine.ALBUM_MIN_TRACKS) "album" else "single",
                        link = "https://open.spotify.com/album/$sid",
                        isFeature = isFeat
                    )
                }
            }
        }
        return collected.values.toList()
    }

    suspend fun searchSpotifyTracks(
        cfg: SpotifyConfig,
        artist: String,
        track: String,
        album: String = ""
    ): List<MatchedTrackResult> {
        val primaryArtist = sanitizeQueryTerm(TextNormalizer.splitArtistString(artist).firstOrNull() ?: artist.trim())
        val cleanTrack = sanitizeQueryTerm(TextNormalizer.stripFeaturing(track))
        val rawTrack = sanitizeQueryTerm(track)
        val queries = buildList {
            if (primaryArtist.isNotBlank() && cleanTrack.isNotBlank()) {
                add("track:\"$cleanTrack\" artist:\"$primaryArtist\"")
                add("$primaryArtist $cleanTrack")
            } else {
                val fallback = "$primaryArtist $rawTrack".trim()
                if (fallback.isNotBlank()) add(fallback)
            }
        }.distinct()

        val targetArtist = TextNormalizer.norm(primaryArtist)
        val targetTrack = TextNormalizer.cleanTrackTitle(track)
        val results = LinkedHashMap<String, MatchedTrackResult>()

        for (q in queries) {
            val root = spotifyGet(cfg, "/search?type=track&market=IT&limit=10&q=${enc(q)}") ?: continue
            val items = root["tracks"]?.asObj()?.get("items")?.asArr() ?: continue
            for (el in items) {
                val obj = el.asObj() ?: continue
                val parsed = parseSpotifyTrackObj(obj) ?: continue
                results.putIfAbsent(parsed.trackId, parsed)
            }
            // Stop early if we found a strong match
            if (results.values.any { isStrongMatch(it, targetArtist, targetTrack) }) break
        }

        return results.values.sortedByDescending { matchScore(it, targetArtist, targetTrack, TextNormalizer.cleanAlbumTitle(album)) }
    }

    suspend fun getSpotifyAlbum(cfg: SpotifyConfig, albumId: String): FullAlbumResult? {
        val obj = spotifyGet(cfg, "/albums/${encPath(albumId)}?market=IT") ?: return null
        val id = obj["id"]?.asStr() ?: return null
        val name = obj["name"]?.asStr() ?: return null
        val type = obj["album_type"]?.asStr().orEmpty()
        val total = obj["total_tracks"]?.asInt() ?: 0
        val date = obj["release_date"]?.asStr().orEmpty()
        val img = pickBestSpotifyImage(obj["images"]?.asArr())
        val artists = parseSpotifyArtists(obj["artists"]?.asArr())

        val tracks = mutableListOf<MatchedTrackResult>()
        val seenTrackIds = HashSet<String>()
        fun appendPage(items: JsonArray?) {
            if (items == null) return
            for (el in items) {
                val t = el.asObj() ?: continue
                val tid = t["id"]?.asStr() ?: continue
                val tName = t["name"]?.asStr() ?: continue
                if (!seenTrackIds.add(tid)) continue
                tracks.add(
                    MatchedTrackResult(
                        trackId = tid,
                        title = tName,
                        albumId = id,
                        albumName = name,
                        albumType = type,
                        albumTotal = total,
                        albumDate = date,
                        albumImg = img,
                        albumArtists = artists,
                        trackArtists = parseSpotifyArtists(t["artists"]?.asArr()),
                        durMs = t["duration_ms"]?.asLong() ?: 0L,
                        isrc = null,
                        disc = t["disc_number"]?.asInt() ?: 1,
                        trackNum = t["track_number"]?.asInt() ?: 0,
                        source = "sp"
                    )
                )
            }
        }

        val tracksObj = obj["tracks"]?.asObj()
        appendPage(tracksObj?.get("items")?.asArr())
        var nextUrl = tracksObj?.get("next")?.asStr()
        var pages = 0
        while (!nextUrl.isNullOrBlank() && pages < 10 && tracks.size < 500) {
            val nextPath = nextUrl.removePrefix("https://api.spotify.com/v1")
            if (!nextPath.startsWith("/")) break
            val nextPageObj = spotifyGet(cfg, nextPath) ?: break
            appendPage(nextPageObj["items"]?.asArr())
            nextUrl = nextPageObj["next"]?.asStr()
            pages++
        }
        return FullAlbumResult(id, name, type, maxOf(total, tracks.size), date, img, artists, tracks)
    }

    suspend fun getSpotifyArtistImage(cfg: SpotifyConfig, artistId: String): Pair<String, String?>? {
        val obj = spotifyGet(cfg, "/artists/${encPath(artistId)}") ?: return null
        val name = obj["name"]?.asStr() ?: return null
        val img = pickBestSpotifyImage(obj["images"]?.asArr())
        return name to img
    }

    /**
     * Fetches up to 50 Spotify tracks in a single API call to resolve "?" / stub tracks quickly.
     */
    suspend fun getSpotifyTracksBatch(cfg: SpotifyConfig, trackIds: List<String>): List<MatchedTrackResult> {
        if (trackIds.isEmpty()) return emptyList()
        val out = mutableListOf<MatchedTrackResult>()
        for (chunk in trackIds.distinct().chunked(50)) {
            val root = spotifyGet(cfg, "/tracks?market=IT&ids=${chunk.joinToString(",")}") ?: continue
            val arr = root["tracks"]?.asArr() ?: continue
            for (el in arr) {
                val obj = el.asObj() ?: continue
                parseSpotifyTrackObj(obj)?.let { out.add(it) }
            }
        }
        return out
    }

    /**
     * Fetches up to 50 Spotify artists in a single API call to refresh profile images across the library.
     */
    suspend fun getSpotifyArtistsBatch(cfg: SpotifyConfig, artistIds: List<String>): Map<String, Pair<String, String?>> {
        if (artistIds.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, Pair<String, String?>>()
        for (chunk in artistIds.distinct().chunked(50)) {
            val root = spotifyGet(cfg, "/artists?ids=${chunk.joinToString(",")}") ?: continue
            val arr = root["artists"]?.asArr() ?: continue
            for (el in arr) {
                val obj = el.asObj() ?: continue
                val id = obj["id"]?.asStr() ?: continue
                val name = obj["name"]?.asStr() ?: continue
                val img = pickBestSpotifyImage(obj["images"]?.asArr())
                out[id] = name to img
            }
        }
        return out
    }

    /**
     * Fetches the live official Spotify artist profile photo via Spotify's public oEmbed endpoint.
     * Works with zero API key and is unaffected by Spotify Web API Development Mode restrictions.
     */
    suspend fun getSpotifyArtistOEmbedImage(artistId: String): Pair<String, String?>? {
        if (!TextNormalizer.isSpotifyId(artistId)) return null
        val url = "https://open.spotify.com/oembed?url=${enc("https://open.spotify.com/artist/$artistId")}"
        val text = getText(url) ?: return null
        val obj = parseObj(text) ?: return null
        val title = obj["title"]?.asStr().orEmpty()
        val thumb = obj["thumbnail_url"]?.asStr()?.takeIf { it.isNotBlank() }
        return if (thumb != null) title to thumb else null
    }

    private fun parseSpotifyTrackObj(obj: JsonObject): MatchedTrackResult? {
        val tid = obj["id"]?.asStr() ?: return null
        val title = obj["name"]?.asStr() ?: return null
        val al = obj["album"]?.asObj()
        val alId = al?.get("id")?.asStr()
        val alName = al?.get("name")?.asStr()
        val alType = al?.get("album_type")?.asStr().orEmpty()
        val alTotal = al?.get("total_tracks")?.asInt()
        val alDate = al?.get("release_date")?.asStr().orEmpty()
        val alImg = pickBestSpotifyImage(al?.get("images")?.asArr())
        val alArtists = parseSpotifyArtists(al?.get("artists")?.asArr())
        val trArtists = parseSpotifyArtists(obj["artists"]?.asArr())
        val isrc = obj["external_ids"]?.asObj()?.get("isrc")?.asStr()
        return MatchedTrackResult(
            trackId = tid,
            title = title,
            albumId = alId,
            albumName = alName,
            albumType = alType,
            albumTotal = alTotal,
            albumDate = alDate,
            albumImg = alImg,
            albumArtists = alArtists,
            trackArtists = trArtists,
            durMs = obj["duration_ms"]?.asLong() ?: 0L,
            isrc = isrc,
            disc = obj["disc_number"]?.asInt() ?: 1,
            trackNum = obj["track_number"]?.asInt() ?: 0,
            source = "sp"
        )
    }

    private fun parseSpotifyArtists(arr: JsonArray?): List<Pair<String, String>> =
        arr?.mapNotNull { el ->
            val o = el.asObj() ?: return@mapNotNull null
            val id = o["id"]?.asStr() ?: return@mapNotNull null
            val name = o["name"]?.asStr() ?: return@mapNotNull null
            id to name
        }.orEmpty()

    private fun pickBestSpotifyImage(arr: JsonArray?): String? =
        arr?.mapNotNull { it.asObj() }
            ?.maxByOrNull { it["width"]?.asInt() ?: 0 }
            ?.get("url")?.asStr()

    // ==================== DEEZER (Zero-auth fast fallback) ====================

    private suspend fun deezerGet(path: String, attempt: Int = 0): JsonObject? {
        pace(dzPaceMutex, { lastDzCallMs }, { lastDzCallMs = it }, 110L)
        val text = getText("https://api.deezer.com$path") ?: return null
        val obj = parseObj(text) ?: return null
        val errCode = obj["error"]?.asObj()?.get("code")?.asInt()
        if (errCode == 4 && attempt < 3) {
            delay(3500L)
            return deezerGet(path, attempt + 1)
        }
        if (errCode != null) return null
        return obj
    }

    suspend fun searchDeezerTracks(
        artist: String,
        track: String,
        album: String = ""
    ): List<MatchedTrackResult> {
        val primaryArtist = sanitizeQueryTerm(TextNormalizer.splitArtistString(artist).firstOrNull() ?: artist.trim())
        val cleanTrack = sanitizeQueryTerm(TextNormalizer.stripFeaturing(track))
        val safeAlbum = sanitizeQueryTerm(album)
        val cleanAlbum = TextNormalizer.cleanAlbumTitle(album)
        val queries = listOfNotNull(
            if (primaryArtist.isNotBlank() && cleanAlbum.isNotBlank() && cleanTrack.isNotBlank())
                "artist:\"$primaryArtist\" album:\"$safeAlbum\" track:\"$cleanTrack\"" else null,
            if (primaryArtist.isNotBlank() && cleanTrack.isNotBlank()) "artist:\"$primaryArtist\" track:\"$cleanTrack\"" else null,
            "$primaryArtist $cleanTrack".trim().takeIf { it.isNotBlank() }
        ).distinct()

        val targetArtist = TextNormalizer.norm(primaryArtist)
        val targetTrack = TextNormalizer.cleanTrackTitle(track)
        val results = LinkedHashMap<String, MatchedTrackResult>()

        for (q in queries) {
            val root = deezerGet("/search/track?limit=12&q=${enc(q)}") ?: continue
            val data = root["data"]?.asArr() ?: continue
            for (el in data) {
                val o = el.asObj() ?: continue
                val idNum = o["id"]?.asLong() ?: continue
                val title = o["title"]?.asStr() ?: continue
                val artObj = o["artist"]?.asObj()
                val artId = artObj?.get("id")?.asLong()?.let { "dz:$it" } ?: continue
                val artName = artObj["name"]?.asStr() ?: primaryArtist
                val alObj = o["album"]?.asObj()
                val alId = alObj?.get("id")?.asLong()?.let { "dz:$it" }
                val alTitle = alObj?.get("title")?.asStr()
                val alImg = alObj?.get("cover_big")?.asStr()
                    ?: alObj?.get("cover_medium")?.asStr()
                val durMs = (o["duration"]?.asLong() ?: 0L) * 1000L
                val tid = "dz:$idNum"
                results.putIfAbsent(
                    tid,
                    MatchedTrackResult(
                        trackId = tid,
                        title = title,
                        albumId = alId,
                        albumName = alTitle,
                        albumType = "album",
                        albumTotal = null,
                        albumDate = "",
                        albumImg = alImg,
                        albumArtists = listOf(artId to artName),
                        trackArtists = listOf(artId to artName),
                        durMs = durMs,
                        isrc = null,
                        disc = 1,
                        trackNum = 0,
                        source = "dz"
                    )
                )
            }
            val hasAlbumExactHit = cleanAlbum.isNotEmpty() && results.values.any {
                isStrongMatch(it, targetArtist, targetTrack) &&
                    TextNormalizer.cleanAlbumTitle(it.albumName) == cleanAlbum
            }
            if (hasAlbumExactHit || (cleanAlbum.isEmpty() && results.values.any { isStrongMatch(it, targetArtist, targetTrack) })) {
                break
            }
        }
        return results.values.sortedByDescending { matchScore(it, targetArtist, targetTrack, cleanAlbum) }
    }

    /**
     * Searches Deezer directly for an album by (artist, albumName) and returns the best matching `dz:{id}` album ID.
     * Used for ultra-fast album-first resolution of imported Spotify Extended Streaming History tracks.
     */
    suspend fun searchDeezerAlbumId(artist: String, albumName: String): String? {
        val primaryArtist = sanitizeQueryTerm(TextNormalizer.splitArtistString(artist).firstOrNull() ?: artist.trim())
        val safeAlbum = sanitizeQueryTerm(albumName)
        val targetAl = TextNormalizer.cleanAlbumTitle(albumName)
        val targetArt = TextNormalizer.norm(primaryArtist)
        if (targetAl.isEmpty()) return null

        val queries = listOfNotNull(
            if (primaryArtist.isNotBlank() && safeAlbum.isNotBlank()) "artist:\"$primaryArtist\" album:\"$safeAlbum\"" else null,
            "$primaryArtist $safeAlbum".trim().takeIf { it.isNotBlank() }
        ).distinct()

        var bestId: String? = null
        var bestScore = 0

        for (q in queries) {
            val root = deezerGet("/search/album?limit=8&q=${enc(q)}") ?: continue
            val data = root["data"]?.asArr() ?: continue
            for (el in data) {
                val o = el.asObj() ?: continue
                val idNum = o["id"]?.asLong() ?: continue
                val title = o["title"]?.asStr() ?: continue
                val nbTracks = o["nb_tracks"]?.asInt() ?: 0
                val candArt = TextNormalizer.norm(o["artist"]?.asObj()?.get("name")?.asStr())
                val candAl = TextNormalizer.cleanAlbumTitle(title)

                val alExact = candAl == targetAl
                val alClose = !alExact && candAl.length >= 4 && targetAl.length >= 4 &&
                    (candAl.startsWith(targetAl) || targetAl.startsWith(candAl))
                if (!alExact && !alClose) continue

                val artMatch = targetArt.isEmpty() ||
                    candArt == targetArt ||
                    (candArt.length >= 3 && targetArt.length >= 3 && (candArt.contains(targetArt) || targetArt.contains(candArt)))
                if (!artMatch) continue

                var score = if (alExact) 100 else 65
                if (candArt == targetArt) score += 50 else score += 25
                if (nbTracks >= ModelEngine.ALBUM_MIN_TRACKS) score += 20
                if (score > bestScore) {
                    bestScore = score
                    bestId = "dz:$idNum"
                }
            }
            if (bestScore >= 160) break
        }
        return bestId
    }

    suspend fun getDeezerAlbum(dzAlbumId: String): FullAlbumResult? {
        val rawId = dzAlbumId.removePrefix("dz:")
        val obj = deezerGet("/album/${encPath(rawId)}") ?: return null
        val name = obj["title"]?.asStr() ?: return null
        val date = obj["release_date"]?.asStr().orEmpty()
        val total = obj["nb_tracks"]?.asInt() ?: 0
        val recordType = obj["record_type"]?.asStr().orEmpty()
        val img = obj["cover_xl"]?.asStr()
            ?: obj["cover_big"]?.asStr()
            ?: obj["cover_medium"]?.asStr()
        val artObj = obj["artist"]?.asObj()
        val mainArt = artObj?.let {
            val aid = it["id"]?.asLong()?.let { id -> "dz:$id" }
            val an = it["name"]?.asStr()
            if (aid != null && an != null) listOf(aid to an) else emptyList()
        }.orEmpty()
        val trackArr = obj["tracks"]?.asObj()?.get("data")?.asArr() ?: JsonArray(emptyList())
        val tracks = trackArr.mapIndexedNotNull { idx, el ->
            val t = el.asObj() ?: return@mapIndexedNotNull null
            val tidNum = t["id"]?.asLong() ?: return@mapIndexedNotNull null
            val tName = t["title"]?.asStr() ?: return@mapIndexedNotNull null
            val tArtObj = t["artist"]?.asObj()
            val tArt = tArtObj?.let {
                val aid = it["id"]?.asLong()?.let { id -> "dz:$id" }
                val an = it["name"]?.asStr()
                if (aid != null && an != null) listOf(aid to an) else mainArt
            } ?: mainArt
            MatchedTrackResult(
                trackId = "dz:$tidNum",
                title = tName,
                albumId = "dz:$rawId",
                albumName = name,
                albumType = recordType,
                albumTotal = total,
                albumDate = date,
                albumImg = img,
                albumArtists = mainArt,
                trackArtists = tArt,
                durMs = (t["duration"]?.asLong() ?: 0L) * 1000L,
                isrc = t["isrc"]?.asStr(),
                disc = t["disk_number"]?.asInt() ?: 1,
                trackNum = t["track_position"]?.asInt() ?: (idx + 1),
                source = "dz"
            )
        }
        return FullAlbumResult("dz:$rawId", name, recordType, maxOf(total, tracks.size), date, img, mainArt, tracks)
    }

    suspend fun findDeezerArtistId(artistName: String): String? =
        findDeezerArtistProfile(artistName)?.first

    /**
     * Returns Pair(dzNumericId, highResPictureUrl) for the most popular matching Deezer artist,
     * rejecting empty placeholder URLs (`/artist//`).
     */
    suspend fun findDeezerArtistProfile(artistName: String): Pair<String, String?>? {
        val target = TextNormalizer.norm(artistName)
        if (target.isEmpty()) return null
        val root = deezerGet("/search/artist?limit=10&q=${enc(artistName)}") ?: return null
        val data = root["data"]?.asArr() ?: return null
        val candidates = data.mapNotNull { it.asObj() }
        val exact = candidates.filter {
            TextNormalizer.norm(it["name"]?.asStr()) == target
        }
        val pool = exact.ifEmpty {
            candidates.filter {
                val n = TextNormalizer.norm(it["name"]?.asStr())
                n.isNotEmpty() && n.replace(" ", "") == target.replace(" ", "")
            }
        }
        val hit = pool.maxByOrNull { it["nb_fan"]?.asLong() ?: 0L } ?: return null
        val id = hit["id"]?.asLong() ?: return null
        val rawPic = hit["picture_xl"]?.asStr()
            ?: hit["picture_big"]?.asStr()
            ?: hit["picture_medium"]?.asStr()
        val validPic = rawPic?.takeIf { it.isNotBlank() && !it.contains("/artist//") }
        return id.toString() to validPic
    }

    suspend fun getDeezerTrack(dzTrackId: String): MatchedTrackResult? {
        val rawId = dzTrackId.removePrefix("dz:")
        val o = deezerGet("/track/${encPath(rawId)}") ?: return null
        val idNum = o["id"]?.asLong() ?: return null
        val title = o["title"]?.asStr() ?: return null
        val artObj = o["artist"]?.asObj()
        val artId = artObj?.get("id")?.asLong()?.let { "dz:$it" } ?: return null
        val artName = artObj["name"]?.asStr() ?: return null

        // Parse ALL contributors (main + every featuring artist!) returned by Deezer /track/{id}
        val contributors = mutableListOf<Pair<String, String>>()
        val seenIds = HashSet<String>()
        if (seenIds.add(artId)) contributors.add(artId to artName)
        o["contributors"]?.asArr()?.forEach { cel ->
            val co = cel.asObj() ?: return@forEach
            val cid = co["id"]?.asLong()?.let { "dz:$it" } ?: return@forEach
            val cname = co["name"]?.asStr()?.trim().orEmpty()
            if (cname.isNotBlank() && seenIds.add(cid)) {
                contributors.add(cid to cname)
            }
        }

        val alObj = o["album"]?.asObj()
        val alId = alObj?.get("id")?.asLong()?.let { "dz:$it" }
        val alTitle = alObj?.get("title")?.asStr()
        val alImg = alObj?.get("cover_xl")?.asStr()
            ?: alObj?.get("cover_big")?.asStr()
            ?: alObj?.get("cover_medium")?.asStr()
        val durMs = (o["duration"]?.asLong() ?: 0L) * 1000L
        return MatchedTrackResult(
            trackId = "dz:$idNum",
            title = title,
            albumId = alId,
            albumName = alTitle,
            albumType = "album",
            albumTotal = null,
            albumDate = o["release_date"]?.asStr().orEmpty(),
            albumImg = alImg,
            albumArtists = listOf(artId to artName),
            trackArtists = contributors,
            durMs = durMs,
            isrc = o["isrc"]?.asStr(),
            disc = o["disk_number"]?.asInt() ?: 1,
            trackNum = o["track_position"]?.asInt() ?: 0,
            source = "dz"
        )
    }

    suspend fun getDeezerArtistReleases(
        dzNumericArtistId: String,
        artistDisplayName: String,
        sinceDate: String,
        todayStr: String
    ): List<ReleaseItem> {
        val root = deezerGet("/artist/${encPath(dzNumericArtistId)}/albums?limit=30") ?: return emptyList()
        val data = root["data"]?.asArr() ?: return emptyList()
        val out = mutableListOf<ReleaseItem>()
        for (el in data) {
            val o = el.asObj() ?: continue
            val date = o["release_date"]?.asStr().orEmpty()
            if (date.length < 10 || date < sinceDate) continue
            val alId = o["id"]?.asLong() ?: continue
            val title = o["title"]?.asStr() ?: continue
            val img = o["cover_big"]?.asStr()
                ?: o["cover_medium"]?.asStr()
            val rType = o["record_type"]?.asStr().orEmpty()
            out.add(
                ReleaseItem(
                    id = "dz:$alId",
                    sid = "dz:$alId",
                    src = "dz",
                    title = title,
                    artists = listOf(artistDisplayName),
                    by = listOf(artistDisplayName),
                    img = img,
                    date = date.take(10),
                    seen = todayStr,
                    tracks = if (rType.equals("album", ignoreCase = true)) 10 else 1,
                    type = if (rType.equals("album", ignoreCase = true)) "album" else "single",
                    link = "https://www.deezer.com/album/$alId"
                )
            )
        }
        return out
    }

    // ==================== APPLE MUSIC / iTUNES (Non-truncating fallback) ====================

    private suspend fun itunesGet(path: String, attempt: Int = 0): JsonObject? {
        pace(amPaceMutex, { lastAmCallMs }, { lastAmCallMs = it }, 260L)
        val (code, text) = getTextWithCode("https://itunes.apple.com$path")
        if ((code == 429 || code == 502 || code == 503) && attempt < 2) {
            delay(2_500L * (attempt + 1))
            return itunesGet(path, attempt + 1)
        }
        if (code !in 200..299 || text.isNullOrBlank()) return null
        return parseObj(text)
    }

    suspend fun findAppleArtistId(artistName: String): Long? {
        val target = TextNormalizer.norm(artistName)
        if (target.isEmpty()) return null
        val root = itunesGet("/search?entity=musicArtist&limit=8&country=IT&term=${enc(artistName)}") ?: return null
        val arr = root["results"]?.asArr() ?: return null
        return arr.mapNotNull { it.asObj() }
            .firstOrNull { TextNormalizer.norm(it["artistName"]?.asStr()) == target }
            ?.get("artistId")?.asLong()
    }

    /**
     * Looks up recent releases in small batches of 15 artists (instead of 80!) so iTunes never truncates results.
     */
    suspend fun getAppleReleasesBatch(
        artistIdToName: Map<Long, String>,
        sinceDate: String,
        todayStr: String
    ): List<ReleaseItem> {
        if (artistIdToName.isEmpty()) return emptyList()
        val ids = artistIdToName.keys.joinToString(",")
        val root = itunesGet("/lookup?entity=album&sort=recent&limit=10&country=IT&id=$ids") ?: return emptyList()
        val arr = root["results"]?.asArr() ?: return emptyList()
        val out = mutableListOf<ReleaseItem>()
        var currentArtistName: String? = null
        for (el in arr) {
            val o = el.asObj() ?: continue
            val wrapper = o["wrapperType"]?.asStr()
            if (wrapper == "artist") {
                val aid = o["artistId"]?.asLong()
                currentArtistName = artistIdToName[aid] ?: o["artistName"]?.asStr()
                continue
            }
            if (wrapper != "collection") continue
            val relDate = o["releaseDate"]?.asStr()?.take(10).orEmpty()
            if (relDate.length < 10 || relDate < sinceDate) continue
            val cid = o["collectionId"]?.asLong() ?: continue
            val rawName = o["collectionName"]?.asStr() ?: continue
            val cleanTitle = rawName.replace(Regex(" - (Single|EP)$", RegexOption.IGNORE_CASE), "")
            val colArtistId = o["artistId"]?.asLong()
            val mappedOwner = colArtistId?.let { artistIdToName[it] } ?: currentArtistName
            val artistName = o["artistName"]?.asStr() ?: mappedOwner.orEmpty()
            val trackCount = o["trackCount"]?.asInt() ?: 0
            val img = o["artworkUrl100"]?.asStr()?.replace("100x100bb", "600x600bb")
            val link = o["collectionViewUrl"]?.asStr()
            val isAlbum = trackCount >= ModelEngine.ALBUM_MIN_TRACKS && !rawName.endsWith(" - Single", ignoreCase = true)
            out.add(
                ReleaseItem(
                    id = "am:$cid",
                    sid = "am:$cid",
                    src = "am",
                    title = cleanTitle,
                    artists = listOf(artistName),
                    by = listOfNotNull(mappedOwner ?: artistName.takeIf { it.isNotBlank() }),
                    img = img,
                    date = relDate,
                    seen = todayStr,
                    tracks = trackCount,
                    type = if (isAlbum) "album" else "single",
                    link = link
                )
            )
        }
        return out
    }

    // ==================== MATCH SCORING HELPERS ====================

    fun isStrongMatch(item: MatchedTrackResult, targetArtistNorm: String, targetTrackClean: String): Boolean {
        val candTrack = TextNormalizer.cleanTrackTitle(item.title)
        if (candTrack.isEmpty() || targetTrackClean.isEmpty()) return false
        val candArtists = item.trackArtists.map { TextNormalizer.norm(it.second) }.filter { it.isNotEmpty() }
        val trackMatch = candTrack == targetTrackClean ||
            (candTrack.length >= 4 && targetTrackClean.length >= 4 &&
                (candTrack.startsWith(targetTrackClean) || targetTrackClean.startsWith(candTrack)))
        val artistMatch = targetArtistNorm.isEmpty() || candArtists.any { cand ->
            cand == targetArtistNorm ||
                (cand.length >= 3 && targetArtistNorm.length >= 3 &&
                    (cand.contains(targetArtistNorm) || targetArtistNorm.contains(cand)))
        }
        return trackMatch && artistMatch
    }

    fun matchScore(
        item: MatchedTrackResult,
        targetArtistNorm: String,
        targetTrackClean: String,
        targetAlbumClean: String
    ): Int {
        var score = 0
        val candTrack = TextNormalizer.cleanTrackTitle(item.title)
        val candArtists = item.trackArtists.map { TextNormalizer.norm(it.second) }.filter { it.isNotEmpty() }
        val candAlbum = TextNormalizer.cleanAlbumTitle(item.albumName)

        if (candTrack.isNotEmpty() && targetTrackClean.isNotEmpty()) {
            if (candTrack == targetTrackClean) score += 60
            else if (candTrack.length >= 4 && targetTrackClean.length >= 4 &&
                (candTrack.contains(targetTrackClean) || targetTrackClean.contains(candTrack))
            ) score += 35
        }

        if (targetArtistNorm.isNotEmpty()) {
            if (candArtists.any { it == targetArtistNorm }) score += 45
            else if (candArtists.any { cand ->
                    cand.length >= 3 && targetArtistNorm.length >= 3 &&
                        (cand.contains(targetArtistNorm) || targetArtistNorm.contains(cand))
                }) score += 25
        }

        if (targetAlbumClean.isNotEmpty() && candAlbum.isNotEmpty()) {
            if (candAlbum == targetAlbumClean) score += 50
            else if (candAlbum.length >= 4 && targetAlbumClean.length >= 4 &&
                (candAlbum.contains(targetAlbumClean) || targetAlbumClean.contains(candAlbum))
            ) score += 30
        }
        if (item.source == "sp") score += 10
        if (item.albumImg != null) score += 3
        return score
    }

    private suspend fun getTextWithCode(url: String): Pair<Int, String?> = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "SolcoAndroid/2.9")
                .get()
                .build()
            http.newCall(req).execute().use { res ->
                res.code to res.body?.string()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            0 to null
        }
    }

    private suspend fun getText(url: String): String? {
        val (code, body) = getTextWithCode(url)
        return if (code in 200..299) body else null
    }

    companion object {
        fun daysAgoDate(days: Long): String = LocalDate.now().minusDays(days).toString()
        fun todayDate(): String = LocalDate.now().toString()
    }
}
