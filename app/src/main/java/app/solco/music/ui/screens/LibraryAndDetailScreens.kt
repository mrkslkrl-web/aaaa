package app.solco.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.RateReview
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.solco.music.data.model.Mood
import app.solco.music.data.model.NoteRecord
import app.solco.music.data.model.ResolvedSong
import app.solco.music.data.model.ReviewRecord
import app.solco.music.data.repository.SolcoUiSnapshot
import app.solco.music.domain.ModelEngine
import app.solco.music.domain.RatingEngine
import app.solco.music.domain.TextNormalizer
import app.solco.music.ui.SolcoViewModel
import app.solco.music.ui.components.AlbumTrackForReview
import app.solco.music.ui.components.CoverArt
import app.solco.music.ui.components.EmptyPlaceholder
import app.solco.music.ui.components.GlassCard
import app.solco.music.ui.components.MonthlyBarChart
import app.solco.music.ui.components.PeriodChipRow
import app.solco.music.ui.components.ReviewEditorSheet
import app.solco.music.ui.components.ScoreBadge
import app.solco.music.ui.components.formatDateIt
import app.solco.music.ui.components.formatDurationShort
import app.solco.music.ui.components.formatInt
import app.solco.music.ui.components.formatTrackMs
import app.solco.music.ui.theme.SolcoColors

private fun findCanonicalReview(
    reviews: Map<String, ReviewRecord>,
    et: String,
    canonId: String,
    aliasIds: Collection<String> = emptyList()
): ReviewRecord? {
    var best = reviews["$et:$canonId"]?.takeIf { it.del == 0 }
    var bestTs = best?.let { maxOf(it.u, it.created) } ?: Long.MIN_VALUE
    for (aid in aliasIds) {
        if (aid == canonId) continue
        val cand = reviews["$et:$aid"]?.takeIf { it.del == 0 } ?: continue
        val ts = maxOf(cand.u, cand.created)
        if (best == null || ts > bestTs) {
            best = cand
            bestTs = ts
        }
    }
    return best
}

private fun findCanonicalNote(
    notes: Map<String, NoteRecord>,
    et: String,
    canonId: String,
    aliasIds: Collection<String> = emptyList()
): NoteRecord? {
    var best = notes["$et:$canonId"]?.takeIf { it.del == 0 && it.text.isNotBlank() }
    var bestTs = best?.u ?: Long.MIN_VALUE
    for (aid in aliasIds) {
        if (aid == canonId) continue
        val cand = notes["$et:$aid"]?.takeIf { it.del == 0 && it.text.isNotBlank() } ?: continue
        if (best == null || cand.u > bestTs) {
            best = cand
            bestTs = cand.u
        }
    }
    return best
}

private data class LibraryRowItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val img: String?,
    val round: Boolean,
    val plays: Int,
    val ms: Long,
    val extraBadge: String?,
    val lastTs: Long,
    val sortScore: Double,
    val displayScore: Double?,
    val displayMood: Mood?
)

@Composable
fun LibraryScreen(
    kind: String, // "artist", "album", "track"
    state: SolcoUiSnapshot,
    vm: SolcoViewModel,
    onNavigate: (String) -> Unit
) {
    var period by rememberSaveable(kind) { mutableStateOf("all") }
    var sortBy by rememberSaveable(kind) { mutableStateOf("plays") }
    var albumFilter by rememberSaveable(kind) { mutableStateOf("all") } // "all", "no_album", "in_album"
    var minMinutes by rememberSaveable(kind) { mutableStateOf(0) } // 0 = no lower bound
    var maxMinutes by rememberSaveable(kind) { mutableStateOf<Int?>(null) } // null = no upper bound
    var showCustomMinDialog by remember(kind) { mutableStateOf(false) }
    var query by rememberSaveable(kind) { mutableStateOf("") }
    val listState = rememberLazyListState()

    // Scroll back to #1 only when filters/sort/query actually change (preserve scroll position on Back!)
    var prevScrollKey by remember { mutableStateOf<List<Any?>?>(null) }
    LaunchedEffect(kind, period, sortBy, albumFilter, minMinutes, maxMinutes, query) {
        val key = listOf<Any?>(kind, period, sortBy, albumFilter, minMinutes, maxMinutes, query)
        if (prevScrollKey != null && prevScrollKey != key) {
            listState.scrollToItem(0)
        }
        prevScrollKey = key
    }

    val stats = remember(state.model, period) { vm.statsForPeriod(period) }
    val showCalc = state.showCalculatedAlbumScore

    val trackFilterCounts = remember(state.model, stats, kind) {
        if (kind != "track") Triple(0, 0, 0)
        else {
            var all = 0; var noAl = 0; var inAl = 0
            for (sid in stats.song.keys) {
                val s = state.model.songs[sid] ?: continue
                if (s.title == "?" || s.title == "…") continue
                all++
                if (s.inAlbum) inAl++ else noAl++
            }
            Triple(all, noAl, inAl)
        }
    }

    val rows = remember(state.model, stats, state.reviews, kind, sortBy, albumFilter, minMinutes, maxMinutes, query, showCalc) {
        val qNorm = TextNormalizer.norm(query)
        val model = state.model
        val minMs = minMinutes.toLong() * 60_000L
        val maxMs = maxMinutes?.let { it.toLong() * 60_000L }

        fun passesTimeFilter(ms: Long): Boolean {
            if (minMs > 0L && ms < minMs) return false
            if (maxMs != null && ms > maxMs) return false
            return true
        }

        val list: List<LibraryRowItem> = when (kind) {
            "artist" -> stats.artist.entries.mapNotNull { (aid, st) ->
                if (!passesTimeFilter(st.ms)) return@mapNotNull null
                val art = model.artists[aid] ?: return@mapNotNull null
                if (art.name.isBlank() || art.name == "?" || art.name == "…") return@mapNotNull null
                if (qNorm.isNotEmpty() && !TextNormalizer.norm(art.name).contains(qNorm)) return@mapNotNull null
                val rev = findCanonicalReview(state.reviews, "artist", aid, art.aliases)
                val (ds, dm) = rev?.let { RatingEngine.displayScore(it, showCalc) } ?: (null to null)
                LibraryRowItem(
                    id = aid,
                    title = art.name,
                    subtitle = "${formatInt(st.songs)} brani · ${formatDurationShort(st.ms)}",
                    img = art.img,
                    round = true,
                    plays = st.plays,
                    ms = st.ms,
                    extraBadge = null,
                    lastTs = st.lastTs,
                    sortScore = rev?.let { RatingEngine.sortScore(it) } ?: -1.0,
                    displayScore = ds,
                    displayMood = dm
                )
            }
            "album" -> stats.album.entries.mapNotNull { (alId, st) ->
                if (!passesTimeFilter(st.ms)) return@mapNotNull null
                val al = model.albums[alId] ?: return@mapNotNull null
                if (al.aliasOf != null || al.total < ModelEngine.ALBUM_MIN_TRACKS) return@mapNotNull null
                val artistLabel = al.artists.joinToString(", ") { it.second }.ifBlank { "Artista" }
                if (qNorm.isNotEmpty() &&
                    !TextNormalizer.norm(al.name).contains(qNorm) &&
                    !TextNormalizer.norm(artistLabel).contains(qNorm)
                ) return@mapNotNull null
                val rev = findCanonicalReview(state.reviews, "album", alId, al.editions)
                val (ds, dm) = rev?.let { RatingEngine.displayScore(it, showCalc) } ?: (null to null)
                val badgeParts = listOfNotNull(
                    if (st.ms > 0L) formatDurationShort(st.ms) else null,
                    if (st.fullPlays > 0) "${st.fullPlays}x completo" else null
                ).joinToString(" · ").takeIf { it.isNotBlank() }
                LibraryRowItem(
                    id = alId,
                    title = al.name,
                    subtitle = artistLabel,
                    img = al.img,
                    round = false,
                    plays = st.totalPlays,
                    ms = st.ms,
                    extraBadge = badgeParts,
                    lastTs = st.lastTs,
                    sortScore = rev?.let { RatingEngine.sortScore(it) } ?: -1.0,
                    displayScore = ds,
                    displayMood = dm
                )
            }
            else -> stats.song.entries.mapNotNull { (sid, st) ->
                if (!passesTimeFilter(st.ms)) return@mapNotNull null
                val s = model.songs[sid] ?: return@mapNotNull null
                if (s.title == "?" || s.title == "…") return@mapNotNull null
                if (albumFilter == "no_album" && s.inAlbum) return@mapNotNull null
                if (albumFilter == "in_album" && !s.inAlbum) return@mapNotNull null
                val artistLabel = s.artists.joinToString(", ") { it.second }
                if (qNorm.isNotEmpty() &&
                    !TextNormalizer.norm(s.title).contains(qNorm) &&
                    !TextNormalizer.norm(artistLabel).contains(qNorm)
                ) return@mapNotNull null
                val rev = findCanonicalReview(state.reviews, "track", sid, s.versions)
                val (ds, dm) = rev?.let { RatingEngine.displayScore(it, showCalc) } ?: (null to null)
                val tag = if (s.inAlbum) "In album" else "Fuori album"
                val totalTimePart = if (st.ms > 0L) " · ${formatDurationShort(st.ms)}" else ""
                val durPart = if (s.dur > 0) " · ${formatTrackMs(s.dur)}" else ""
                LibraryRowItem(
                    id = sid,
                    title = s.title,
                    subtitle = artistLabel,
                    img = s.img,
                    round = false,
                    plays = st.plays,
                    ms = st.ms,
                    extraBadge = "$tag$totalTimePart$durPart",
                    lastTs = st.lastTs,
                    sortScore = rev?.let { RatingEngine.sortScore(it) } ?: -1.0,
                    displayScore = ds,
                    displayMood = dm
                )
            }
        }

        when (sortBy) {
            "time" -> list.sortedWith(compareByDescending<LibraryRowItem> { it.ms }.thenByDescending { it.plays })
            "rating" -> list.sortedWith(compareByDescending<LibraryRowItem> { it.sortScore }.thenByDescending { it.plays })
            "recent" -> list.sortedByDescending { it.lastTs }
            "alpha" -> list.sortedBy { it.title.lowercase() }
            else -> list.sortedByDescending { it.plays }
        }
    }

    val maxPlays = remember(rows) { (rows.maxOfOrNull { it.plays } ?: 1).coerceAtLeast(1) }
    val maxMsVal = remember(rows) { (rows.maxOfOrNull { it.ms } ?: 1L).coerceAtLeast(1L) }
    val hasMinFilter = minMinutes > 0 || maxMinutes != null
    val hasAnyFilter = hasMinFilter || query.isNotBlank() || (kind == "track" && albumFilter != "all")
    val headerPlays = remember(rows, stats, hasAnyFilter, kind) {
        if (hasAnyFilter || kind == "album") rows.sumOf { it.plays } else stats.totalPlays
    }
    val headerMs = remember(rows, stats, hasAnyFilter, kind) {
        if (hasAnyFilter || kind == "album") rows.sumOf { it.ms } else stats.totalMs
    }
    // Show Top-3 podium ONLY when unfiltered (so when filtering by minutes or searching, ALL results including #1-#3 appear cleanly in the filtered list!)
    val showArtistPodium = kind == "artist" && (sortBy == "plays" || sortBy == "time") && !hasAnyFilter && rows.size >= 3
    val listRows = if (showArtistPodium) rows.drop(3) else rows
    val rankOffset = if (showArtistPodium) 3 else 0

    val title = when (kind) {
        "artist" -> "Artisti"
        "album" -> "Album"
        else -> "Singoli & Brani"
    }

    val minFilterChipLabel = when {
        minMinutes > 0 && maxMinutes != null -> "${minMinutes}m–${maxMinutes}m"
        maxMinutes != null -> "≤ ${maxMinutes}m"
        minMinutes >= 60 && minMinutes % 60 == 0 -> "≥ ${minMinutes / 60}h"
        minMinutes > 0 -> "≥ ${minMinutes}m"
        else -> "Minuti"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
    ) {
        // Header with prominent total plays summary + manual action button
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(title, style = MaterialTheme.typography.headlineMedium)
                Text(
                    "${formatInt(rows.size)} elementi · ${formatInt(headerPlays)} ascolti · ${formatDurationShort(headerMs)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = SolcoColors.AccentCyan
                )
            }
            if (kind == "artist") {
                OutlinedButton(
                    onClick = { vm.refreshArtistImagesNow() },
                    enabled = !state.refreshingPhotos,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    if (state.refreshingPhotos) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = SolcoColors.AccentCyan)
                        Spacer(Modifier.width(6.dp))
                        Text(state.photoProgress, fontSize = 11.sp)
                    } else {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(15.dp), tint = SolcoColors.AccentCyan)
                        Spacer(Modifier.width(5.dp))
                        Text("Aggiorna foto", fontSize = 11.sp, color = SolcoColors.AccentCyan)
                    }
                }
            } else if (kind == "album") {
                OutlinedButton(
                    onClick = { vm.runMatcherNow() },
                    enabled = !state.matching,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    if (state.matching) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = SolcoColors.AccentPink)
                        Spacer(Modifier.width(6.dp))
                        Text(state.matchProgress.ifBlank { "Aggiorno…" }, fontSize = 11.sp, color = SolcoColors.AccentPink)
                    } else {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(15.dp), tint = SolcoColors.AccentPink)
                        Spacer(Modifier.width(5.dp))
                        Text("Collega album", fontSize = 11.sp, color = SolcoColors.AccentPink)
                    }
                }
            }
        }

        // Compact Search bar
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("Cerca $title…", fontSize = 14.sp) },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = SolcoColors.AccentViolet, modifier = Modifier.size(20.dp)) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { query = "" }) {
                        Icon(Icons.Rounded.Close, contentDescription = "Pulisci", tint = SolcoColors.TextMuted)
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = SolcoColors.AccentViolet,
                unfocusedBorderColor = SolcoColors.Border,
                focusedContainerColor = SolcoColors.CardBg,
                unfocusedContainerColor = SolcoColors.CardBg
            )
        )

        Spacer(Modifier.height(6.dp))
        PeriodChipRow(selectedPeriod = period, years = state.model.years, onSelect = { period = it })

        // Clean single row: Sort chips + compact Minutes filter trigger chip!
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilterChip(
                selected = hasMinFilter,
                onClick = { showCustomMinDialog = true },
                leadingIcon = {
                    Icon(
                        Icons.Rounded.Schedule,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = if (hasMinFilter) SolcoColors.AccentMint else SolcoColors.AccentCyan
                    )
                },
                label = {
                    Text(
                        minFilterChipLabel,
                        fontSize = 12.sp,
                        fontWeight = if (hasMinFilter) FontWeight.Bold else FontWeight.Medium
                    )
                },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = SolcoColors.AccentMint.copy(alpha = 0.22f),
                    selectedLabelColor = SolcoColors.AccentMint
                )
            )
            listOf(
                "plays" to "Più ascoltati",
                "time" to "Più minuti",
                "rating" to "Voto",
                "recent" to "Recenti",
                "alpha" to "A–Z"
            ).forEach { (k, lbl) ->
                val sel = sortBy == k
                FilterChip(
                    selected = sel,
                    onClick = { sortBy = k },
                    label = { Text(lbl, fontSize = 12.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = SolcoColors.AccentPink.copy(alpha = 0.24f),
                        selectedLabelColor = SolcoColors.TextPrimary
                    )
                )
            }
        }

        if (kind == "track") {
            val (cAll, cNoAl, cInAl) = trackFilterCounts
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(
                    Triple("all", "Tutti (${formatInt(cAll)})", SolcoColors.AccentViolet),
                    Triple("no_album", "Fuori album (${formatInt(cNoAl)})", SolcoColors.AccentMint),
                    Triple("in_album", "In album (${formatInt(cInAl)})", SolcoColors.AccentCyan)
                ).forEach { (k, lbl, accent) ->
                    val sel = albumFilter == k
                    FilterChip(
                        selected = sel,
                        onClick = { albumFilter = k },
                        label = { Text(lbl, fontSize = 12.sp, fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = accent.copy(alpha = 0.24f),
                            selectedLabelColor = SolcoColors.TextPrimary,
                            containerColor = SolcoColors.CardBg,
                            labelColor = SolcoColors.TextSecondary
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = sel,
                            borderColor = SolcoColors.Border,
                            selectedBorderColor = accent
                        )
                    )
                }
            }
        }

        if (rows.isEmpty()) {
            EmptyPlaceholder(
                icon = when (kind) {
                    "artist" -> Icons.Rounded.Person
                    "album" -> Icons.Rounded.Album
                    else -> Icons.Rounded.MusicNote
                },
                title = "Nessun risultato",
                subtitle = if (hasMinFilter)
                    "Nessun elemento rientra nel filtro minuti selezionato."
                else
                    "Prova a cambiare periodo, ricerca o sincronizza gli ascolti."
            )
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 98.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Top-3 Artist Podium Hero (unfiltered only, displays minutes when sorted by time!)
                if (showArtistPodium) {
                    item(key = "artist_podium") {
                        ArtistPodiumHero(
                            first = rows[0],
                            second = rows[1],
                            third = rows[2],
                            sortByTime = sortBy == "time",
                            onClick = { onNavigate("artist/$it") }
                        )
                    }
                }

                itemsIndexed(listRows, key = { _, item -> item.id }) { idx, item ->
                    val rank = idx + 1 + rankOffset
                    val ratio = if (sortBy == "time") {
                        (item.ms.toFloat() / maxMsVal.toFloat()).coerceIn(0.04f, 1f)
                    } else {
                        (item.plays.toFloat() / maxPlays.toFloat()).coerceIn(0.04f, 1f)
                    }
                    val artSize = if (kind == "artist") 70.dp else 60.dp

                    GlassCard(
                        onClick = { onNavigate("$kind/${item.id}") },
                        glowBorder = rank <= 3,
                        accentColor = when (rank) {
                            1 -> SolcoColors.AccentGold
                            2 -> Color(0xFFD0D9E6)
                            3 -> Color(0xFFE09F67)
                            else -> SolcoColors.AccentViolet
                        },
                        contentPadding = PaddingValues(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            // Rank pill
                            Box(
                                modifier = Modifier
                                    .width(28.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "#$rank",
                                    color = when (rank) {
                                        1 -> SolcoColors.AccentGold
                                        2 -> Color(0xFFD0D9E6)
                                        3 -> Color(0xFFE09F67)
                                        else -> SolcoColors.TextMuted
                                    },
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = if (rank <= 3) 14.sp else 12.sp
                                )
                            }

                            CoverArt(url = item.img, name = item.title, size = artSize, round = item.round)

                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(
                                    text = item.title,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = if (kind == "artist") 16.sp else 15.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = item.subtitle,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                // Proportional listening intensity bar
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(5.dp)
                                        .clip(RoundedCornerShape(50))
                                        .background(SolcoColors.Border.copy(alpha = 0.6f))
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(ratio)
                                            .height(5.dp)
                                            .clip(RoundedCornerShape(50))
                                            .background(
                                                if (kind == "artist") SolcoColors.CyanVioletGradient
                                                else SolcoColors.PrimaryGradient
                                            )
                                    )
                                }
                                item.extraBadge?.let {
                                    Text(it, style = MaterialTheme.typography.labelSmall, color = SolcoColors.AccentMint)
                                }
                            }

                            // Big, ultra-readable metric (plays or minutes when sorting by time) + optional score badge
                            Column(
                                horizontalAlignment = Alignment.End,
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                if (sortBy == "time") {
                                    Text(
                                        text = formatDurationShort(item.ms),
                                        fontSize = if (kind == "artist") 17.sp else 15.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = SolcoColors.AccentMint
                                    )
                                    Text(
                                        text = "${formatInt(item.plays)} ascolti",
                                        fontSize = 10.sp,
                                        color = SolcoColors.TextMuted,
                                        fontWeight = FontWeight.Medium
                                    )
                                } else {
                                    Text(
                                        text = formatInt(item.plays),
                                        fontSize = if (kind == "artist") 19.sp else 17.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = SolcoColors.AccentCyan
                                    )
                                    Text(
                                        text = "ascolti",
                                        fontSize = 10.sp,
                                        color = SolcoColors.TextMuted,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                                if (item.displayScore != null || item.displayMood != null) {
                                    ScoreBadge(score = item.displayScore, mood = item.displayMood)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCustomMinDialog) {
        val presets = remember(kind) {
            if (kind == "track") listOf(0 to "Tutti", 5 to "≥ 5m", 15 to "≥ 15m", 30 to "≥ 30m", 60 to "≥ 1h", 180 to "≥ 3h")
            else listOf(0 to "Tutti", 10 to "≥ 10m", 30 to "≥ 30m", 60 to "≥ 1h", 180 to "≥ 3h", 300 to "≥ 5h", 600 to "≥ 10h")
        }
        var minInput by remember(minMinutes) { mutableStateOf(if (minMinutes > 0) minMinutes.toString() else "") }
        var maxInput by remember(maxMinutes) { mutableStateOf(maxMinutes?.toString().orEmpty()) }
        AlertDialog(
            onDismissRequest = { showCustomMinDialog = false },
            title = { Text("Filtra per minuti ascoltati") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        presets.forEach { (mins, lbl) ->
                            val sel = maxInput.isBlank() && (minInput.toIntOrNull() ?: 0) == mins
                            FilterChip(
                                selected = sel,
                                onClick = {
                                    minInput = if (mins > 0) mins.toString() else ""
                                    maxInput = ""
                                },
                                label = { Text(lbl, fontSize = 11.sp) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = minInput,
                        onValueChange = { minInput = it.filter(Char::isDigit) },
                        label = { Text("Minuti minimi (es. 30)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = maxInput,
                        onValueChange = { maxInput = it.filter(Char::isDigit) },
                        label = { Text("Minuti massimi (opzionale)") },
                        placeholder = { Text("Vuoto = nessun limite") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val rawMin = minInput.toIntOrNull()?.coerceAtLeast(0) ?: 0
                    val rawMax = maxInput.toIntOrNull()?.takeIf { it > 0 }
                    if (rawMax != null && rawMin > rawMax) {
                        minMinutes = rawMax
                        maxMinutes = rawMin
                    } else {
                        minMinutes = rawMin
                        maxMinutes = rawMax
                    }
                    showCustomMinDialog = false
                }) { Text("Applica", color = SolcoColors.AccentMint, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = {
                    minMinutes = 0
                    maxMinutes = null
                    showCustomMinDialog = false
                }) { Text("Reset") }
            }
        )
    }
}

@Composable
private fun ArtistPodiumHero(
    first: LibraryRowItem,
    second: LibraryRowItem,
    third: LibraryRowItem,
    sortByTime: Boolean,
    onClick: (String) -> Unit
) {
    GlassCard(
        glowBorder = true,
        accentColor = SolcoColors.AccentGold,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PodiumSlot(
                modifier = Modifier.weight(1f),
                item = second,
                rank = 2,
                avatarSize = 72.dp,
                ringColor = Color(0xFFD0D9E6),
                sortByTime = sortByTime,
                onClick = { onClick(second.id) }
            )
            PodiumSlot(
                modifier = Modifier.weight(1.18f),
                item = first,
                rank = 1,
                avatarSize = 94.dp,
                ringColor = SolcoColors.AccentGold,
                sortByTime = sortByTime,
                onClick = { onClick(first.id) }
            )
            PodiumSlot(
                modifier = Modifier.weight(1f),
                item = third,
                rank = 3,
                avatarSize = 68.dp,
                ringColor = Color(0xFFE09F67),
                sortByTime = sortByTime,
                onClick = { onClick(third.id) }
            )
        }
    }
}

@Composable
private fun PodiumSlot(
    modifier: Modifier,
    item: LibraryRowItem,
    rank: Int,
    avatarSize: androidx.compose.ui.unit.Dp,
    ringColor: Color,
    sortByTime: Boolean,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(contentAlignment = Alignment.BottomCenter) {
            Box(
                modifier = Modifier
                    .padding(bottom = 8.dp)
                    .border(2.5.dp, ringColor, CircleShape)
                    .padding(3.dp)
            ) {
                CoverArt(url = item.img, name = item.title, size = avatarSize, round = true, glow = rank == 1)
            }
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(ringColor)
                    .padding(horizontal = 8.dp, vertical = 2.dp)
            ) {
                Text("#$rank", color = Color(0xFF07070D), fontWeight = FontWeight.ExtraBold, fontSize = 11.sp)
            }
        }
        Text(
            text = item.title,
            fontWeight = FontWeight.Bold,
            fontSize = if (rank == 1) 14.sp else 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(ringColor.copy(alpha = 0.16f))
                .padding(horizontal = 9.dp, vertical = 3.dp)
        ) {
            Text(
                text = if (sortByTime) formatDurationShort(item.ms) else "${formatInt(item.plays)} ascolti",
                color = ringColor,
                fontWeight = FontWeight.ExtraBold,
                fontSize = if (rank == 1) 12.sp else 11.sp,
                maxLines = 1
            )
        }
        Text(
            text = if (sortByTime) "${formatInt(item.plays)} ascolti" else formatDurationShort(item.ms),
            color = SolcoColors.TextMuted,
            fontSize = 10.sp,
            maxLines = 1
        )
    }
}

@Composable
fun ArtistDetailScreen(
    artistId: String,
    state: SolcoUiSnapshot,
    vm: SolcoViewModel,
    onBack: () -> Unit,
    onNavigate: (String) -> Unit
) {
    val canonId = state.model.artistCanon[artistId] ?: artistId
    val artist = state.model.artists[canonId]
    val stat = state.statsAll.artist[canonId]
    val review = remember(state.reviews, canonId, artist) {
        findCanonicalReview(state.reviews, "artist", canonId, artist?.aliases.orEmpty())
    }
    val note = remember(state.notes, canonId, artist) {
        findCanonicalNote(state.notes, "artist", canonId, artist?.aliases.orEmpty())?.text.orEmpty()
    }
    var showReviewSheet by remember { mutableStateOf(false) }
    var noteDraft by remember(note) { mutableStateOf(note) }
    var editingNote by remember { mutableStateOf(false) }

    val artistAlbums = remember(state.model, state.statsAll, canonId) {
        state.model.albums.values
            .filter { it.aliasOf == null && it.total >= ModelEngine.ALBUM_MIN_TRACKS && it.artists.any { (aid, _) -> aid == canonId } }
            .sortedByDescending { state.statsAll.album[it.id]?.totalPlays ?: 0 }
    }

    val artistSongs = remember(state.model, state.statsAll, canonId) {
        state.model.songs.values
            .filter { s -> s.artists.any { it.first == canonId } }
            .sortedByDescending { state.statsAll.song[it.id]?.plays ?: 0 }
    }

    val monthly = remember(state.model, artistSongs) {
        val tids = artistSongs.flatMap { it.versions }.toSet()
        ModelEngine.monthlyActivity(state.model, tids, 12)
    }

    if (artist == null) {
        Box(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
            EmptyPlaceholder(Icons.Rounded.Person, "Artista non trovato", "Potrebbe essere stato unificato o rimosso.", "Torna indietro", onBack)
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Indietro", tint = SolcoColors.TextPrimary)
            }
        }

        // Hero card
        item {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CoverArt(url = artist.img, name = artist.name, size = 120.dp, round = true, glow = true)
                Text(artist.name, style = MaterialTheme.typography.headlineMedium)
                Text(
                    text = "${formatInt(stat?.plays ?: 0)} ascolti · ${formatDurationShort(stat?.ms ?: 0L)} · ${formatInt(stat?.songs ?: 0)} brani",
                    style = MaterialTheme.typography.bodyMedium,
                    color = SolcoColors.AccentCyan
                )
                if (artist.aliases.isNotEmpty()) {
                    Text(
                        text = "${artist.aliases.size + 1} profili duplicati unificati automaticamente",
                        style = MaterialTheme.typography.labelSmall,
                        color = SolcoColors.AccentMint
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { showReviewSheet = true },
                        colors = ButtonDefaults.buttonColors(containerColor = SolcoColors.AccentViolet)
                    ) {
                        Icon(Icons.Rounded.RateReview, contentDescription = null, tint = Color(0xFF07070D), modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (review != null) "Modifica recensione" else "Recensisci", color = Color(0xFF07070D), fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(onClick = { editingNote = !editingNote }) {
                        Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Nota")
                    }
                }
            }
        }

        if (review != null) {
            item {
                val (ds, dm) = RatingEngine.displayScore(review, true)
                GlassCard(glowBorder = true, accentColor = SolcoColors.AccentViolet) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("La tua recensione · ${formatDateIt(review.day)}", style = MaterialTheme.typography.labelMedium, color = SolcoColors.AccentViolet)
                        ScoreBadge(score = ds, mood = dm, large = true)
                    }
                    if (review.text.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(review.text, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }

        if (editingNote || note.isNotBlank()) {
            item {
                GlassCard {
                    Text("Nota personale", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    if (editingNote) {
                        OutlinedTextField(
                            value = noteDraft,
                            onValueChange = { noteDraft = it },
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 2
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = { vm.saveNote("artist", canonId, noteDraft); editingNote = false }) {
                            Icon(Icons.Rounded.Check, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Salva nota")
                        }
                    } else {
                        Text(note, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }

        item {
            GlassCard {
                Text("Ascolti ultimi 12 mesi", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(10.dp))
                MonthlyBarChart(buckets = monthly)
            }
        }

        if (artistAlbums.isNotEmpty()) {
            item { Text("Album (${artistAlbums.size})", style = MaterialTheme.typography.titleLarge) }
            itemsIndexed(artistAlbums, key = { _, a -> "al:${a.id}" }) { _, al ->
                val aSt = state.statsAll.album[al.id]
                val aRev = findCanonicalReview(state.reviews, "album", al.id, al.editions)
                val (ds, dm) = aRev?.let { RatingEngine.displayScore(it, state.showCalculatedAlbumScore) } ?: (null to null)
                GlassCard(onClick = { onNavigate("album/${al.id}") }, contentPadding = PaddingValues(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CoverArt(url = al.img, name = al.name, size = 52.dp)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(al.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "${al.date.take(4)} · ${formatInt(aSt?.totalPlays ?: 0)} ascolti",
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                        if (ds != null || dm != null) ScoreBadge(score = ds, mood = dm)
                    }
                }
            }
        }

        if (artistSongs.isNotEmpty()) {
            item { Text("Brani più ascoltati (${artistSongs.size})", style = MaterialTheme.typography.titleLarge) }
            itemsIndexed(artistSongs.take(40), key = { _, s -> "sg:${s.id}" }) { idx, s ->
                val sSt = state.statsAll.song[s.id]
                GlassCard(onClick = { onNavigate("track/${s.id}") }, contentPadding = PaddingValues(11.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("${idx + 1}", color = SolcoColors.TextMuted, fontSize = 12.sp, modifier = Modifier.width(24.dp))
                        CoverArt(url = s.img, name = s.title, size = 42.dp)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(s.title, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${formatInt(sSt?.plays ?: 0)} ascolti", style = MaterialTheme.typography.labelSmall, color = SolcoColors.AccentCyan)
                        }
                    }
                }
            }
        }
    }

    if (showReviewSheet) {
        ReviewEditorSheet(
            title = artist.name,
            entityType = "artist",
            existing = review,
            onDismiss = { showReviewSheet = false },
            onDelete = review?.let { r -> { vm.deleteReview(r.id); showReviewSheet = false } },
            onSave = { r, m, t, d, tr ->
                vm.saveReview("artist", canonId, r, m, t, d, tr)
                showReviewSheet = false
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumDetailScreen(
    albumId: String,
    state: SolcoUiSnapshot,
    vm: SolcoViewModel,
    onBack: () -> Unit,
    onNavigate: (String) -> Unit
) {
    val canonId = state.model.albumCanon[albumId] ?: albumId
    val album = state.model.albums[canonId]
    val stat = state.statsAll.album[canonId]
    val review = remember(state.reviews, canonId, album) {
        findCanonicalReview(state.reviews, "album", canonId, album?.editions.orEmpty())
    }
    val trackReviewMap = remember(review, state.model.songOf) {
        val raw = RatingEngine.parseTrackReviews(review?.tracksJson)
        val canonicalized = LinkedHashMap<String, app.solco.music.data.model.TrackReviewEntry>(raw.size)
        for ((k, v) in raw) {
            val sid = state.model.songOf[k] ?: k
            val prev = canonicalized[sid]
            if (prev == null || (prev.mood == null && v.mood != null) || (prev.text.isNullOrBlank() && !v.text.isNullOrBlank())) {
                canonicalized[sid] = v
            }
        }
        canonicalized
    }
    val calcScore = remember(trackReviewMap) { RatingEngine.computeFromTracks(trackReviewMap) }

    var showReviewSheet by remember { mutableStateOf(false) }
    var showBatchManualSheet by remember { mutableStateOf(false) }
    var pendingConfirmTracks by remember { mutableStateOf<List<Pair<String, Int>>?>(null) }

    LaunchedEffect(canonId) {
        vm.ensureAlbumLoaded(canonId)
    }

    if (album == null) {
        Box(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
            EmptyPlaceholder(Icons.Rounded.Album, "Album non trovato", "Impossibile trovare questo album.", "Indietro", onBack)
        }
        return
    }

    val tracks = remember(state.model, state.statsAll, album) {
        val seen = LinkedHashSet<String>()
        album.tracks.mapNotNull { tid ->
            val tr = state.model.tracks[tid] ?: return@mapNotNull null
            val sid = state.model.songOf[tid] ?: tid
            if (!seen.add(sid)) return@mapNotNull null
            Triple(sid, tr, state.statsAll.song[sid]?.plays ?: 0)
        }
    }

    val discs = remember(tracks) { tracks.map { it.second.disc }.distinct().sorted() }
    val offDiscs = state.model.discOff[canonId].orEmpty().toSet()

    LazyColumn(
        modifier = Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Indietro", tint = SolcoColors.TextPrimary)
                }
                if (tracks.isNotEmpty()) {
                    IconButton(onClick = { showBatchManualSheet = true }) {
                        Icon(
                            Icons.AutoMirrored.Rounded.PlaylistAdd,
                            contentDescription = "Segna ascolti manuali",
                            tint = SolcoColors.TextSecondary
                        )
                    }
                }
            }
        }

        item {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CoverArt(url = album.img, name = album.name, size = 164.dp, glow = true)
                Text(album.name, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    album.artists.forEach { (aid, aname) ->
                        Text(
                            text = aname,
                            color = SolcoColors.AccentCyan,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clickable { onNavigate("artist/$aid") }
                        )
                    }
                }
                Text(
                    text = buildString {
                        if (album.date.isNotBlank()) append("${formatDateIt(album.date)} · ")
                        append("${formatInt(stat?.totalPlays ?: 0)} ascolti")
                        if ((stat?.ms ?: 0L) > 0L) append(" · ${formatDurationShort(stat?.ms ?: 0L)}")
                        if ((stat?.fullPlays ?: 0) > 0) append(" · ${stat?.fullPlays}x completo")
                    },
                    style = MaterialTheme.typography.bodyMedium
                )
                if (album.editions.size > 1) {
                    Text(
                        "${album.editions.size} edizioni unificate",
                        style = MaterialTheme.typography.labelSmall,
                        color = SolcoColors.AccentMint
                    )
                }

                // Calculated or manual score display
                val (ds, dm) = review?.let { RatingEngine.displayScore(it, state.showCalculatedAlbumScore) } ?: (null to null)
                if (ds != null || dm != null) {
                    ScoreBadge(score = ds, mood = dm, large = true)
                } else if (calcScore != null && !state.showCalculatedAlbumScore) {
                    Text(
                        "Voto calcolato nascosto (${calcScore.ratedCount}/${tracks.size} brani votati)",
                        style = MaterialTheme.typography.labelSmall,
                        color = SolcoColors.TextMuted
                    )
                }

                Button(
                    onClick = { showReviewSheet = true },
                    colors = ButtonDefaults.buttonColors(containerColor = SolcoColors.AccentViolet)
                ) {
                    Icon(Icons.Rounded.RateReview, contentDescription = null, tint = Color(0xFF07070D), modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (review != null) "Modifica recensione & voti brani" else "Recensisci album", color = Color(0xFF07070D), fontWeight = FontWeight.Bold)
                }
            }
        }

        if (review != null && review.text.isNotBlank()) {
            item {
                GlassCard(glowBorder = true, accentColor = SolcoColors.AccentViolet) {
                    Text("Recensione · ${formatDateIt(review.day)}", style = MaterialTheme.typography.labelMedium, color = SolcoColors.AccentViolet)
                    Spacer(Modifier.height(6.dp))
                    Text(review.text, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }

        if (discs.size > 1) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    discs.forEach { d ->
                        val active = d !in offDiscs
                        FilterChip(
                            selected = active,
                            onClick = { vm.toggleDiscOff(canonId, d) },
                            label = { Text("Disco $d") }
                        )
                    }
                }
            }
        }

        item { Text("Tracce (${tracks.size})", style = MaterialTheme.typography.titleLarge) }

        itemsIndexed(tracks, key = { _, t -> t.first }) { idx, (sid, tr, plays) ->
            val tEntry = trackReviewMap[sid]
            val tMood = Mood.fromValue(tEntry?.mood)
            val dimmed = tr.disc in offDiscs
            GlassCard(
                onClick = { onNavigate("track/$sid") },
                glowBorder = tMood != null,
                accentColor = tMood?.let { Color(it.colorHex) } ?: SolcoColors.Border,
                contentPadding = PaddingValues(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = if (tr.num > 0) tr.num.toString() else "${idx + 1}",
                        color = if (dimmed) SolcoColors.TextMuted.copy(alpha = 0.4f) else SolcoColors.TextMuted,
                        fontSize = 12.sp,
                        modifier = Modifier.width(22.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            tr.name,
                            fontWeight = FontWeight.SemiBold,
                            color = if (dimmed) SolcoColors.TextMuted else SolcoColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "${formatInt(plays)} ascolti ${if (tr.dur > 0) "· ${formatTrackMs(tr.dur)}" else ""}",
                            style = MaterialTheme.typography.labelSmall,
                            color = SolcoColors.TextSecondary
                        )
                        if (!tEntry?.text.isNullOrBlank()) {
                            Text(tEntry!!.text!!, style = MaterialTheme.typography.bodyMedium, color = SolcoColors.AccentCyan)
                        }
                    }
                    if (tMood != null) {
                        ScoreBadge(score = null, mood = tMood)
                    }
                }
            }
        }
    }

    // Dedicated multi-track manual play selector sheet (zero accidental taps while scrolling!)
    if (showBatchManualSheet) {
        val selectedCounts = remember(canonId, showBatchManualSheet) { mutableStateMapOf<String, Int>() }
        val totalSelectedPlays = selectedCounts.values.sum()
        val totalSelectedTracks = selectedCounts.count { it.value > 0 }
        val allActiveIds = remember(tracks, offDiscs) {
            tracks.filter { it.second.disc !in offDiscs }.map { it.second.id }
        }
        val allSelected = allActiveIds.isNotEmpty() && allActiveIds.all { (selectedCounts[it] ?: 0) > 0 }

        ModalBottomSheet(
            onDismissRequest = { showBatchManualSheet = false },
            containerColor = SolcoColors.BgSurface
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Segna ascolti manuali", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "Seleziona i brani ascoltati (es. da una reaction)",
                            style = MaterialTheme.typography.bodySmall,
                            color = SolcoColors.TextSecondary
                        )
                    }
                    TextButton(onClick = {
                        if (allSelected) {
                            selectedCounts.clear()
                        } else {
                            allActiveIds.forEach { tid ->
                                if ((selectedCounts[tid] ?: 0) == 0) selectedCounts[tid] = 1
                            }
                        }
                    }) {
                        Text(
                            if (allSelected) "Deseleziona" else "Tutti",
                            color = SolcoColors.AccentCyan,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                LazyColumn(
                    modifier = Modifier.height(320.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    itemsIndexed(tracks, key = { _, t -> t.first }) { idx, (_, tr, plays) ->
                        val cnt = selectedCounts[tr.id] ?: 0
                        val checked = cnt > 0
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (checked) SolcoColors.AccentMint.copy(alpha = 0.10f) else SolcoColors.CardBg)
                                .clickable {
                                    if (checked) selectedCounts.remove(tr.id) else selectedCounts[tr.id] = 1
                                }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { on ->
                                    if (on) selectedCounts[tr.id] = 1 else selectedCounts.remove(tr.id)
                                }
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "${if (tr.num > 0) tr.num else idx + 1}. ${tr.name}",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    "${formatInt(plays)} ascolti attuali",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = SolcoColors.TextMuted
                                )
                            }
                            if (checked) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(
                                        onClick = {
                                            if (cnt <= 1) selectedCounts.remove(tr.id)
                                            else selectedCounts[tr.id] = cnt - 1
                                        },
                                        modifier = Modifier.size(30.dp)
                                    ) {
                                        Icon(Icons.Rounded.Remove, contentDescription = "-1", tint = SolcoColors.TextSecondary, modifier = Modifier.size(16.dp))
                                    }
                                    Text(
                                        "+$cnt",
                                        color = SolcoColors.AccentMint,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 13.sp,
                                        modifier = Modifier.padding(horizontal = 4.dp)
                                    )
                                    IconButton(
                                        onClick = { if (cnt < 20) selectedCounts[tr.id] = cnt + 1 },
                                        modifier = Modifier.size(30.dp)
                                    ) {
                                        Icon(Icons.Rounded.Add, contentDescription = "+1", tint = SolcoColors.AccentMint, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                    }
                }

                Button(
                    onClick = {
                        val picked = tracks.mapNotNull { (_, tr, _) ->
                            val c = selectedCounts[tr.id] ?: 0
                            if (c > 0) tr.id to c else null
                        }
                        if (picked.isNotEmpty()) {
                            pendingConfirmTracks = picked
                            showBatchManualSheet = false
                        }
                    },
                    enabled = totalSelectedPlays > 0,
                    colors = ButtonDefaults.buttonColors(containerColor = SolcoColors.AccentMint),
                    modifier = Modifier.fillMaxWidth().height(48.dp)
                ) {
                    Text(
                        if (totalSelectedPlays > 0) "Continua (+$totalSelectedPlays su $totalSelectedTracks brani)"
                        else "Seleziona almeno un brano",
                        color = Color(0xFF07070D),
                        fontWeight = FontWeight.ExtraBold
                    )
                }
                Spacer(Modifier.height(14.dp))
            }
        }
    }

    // Explicit final confirmation dialog before committing manual album plays
    pendingConfirmTracks?.let { picked ->
        val totalPlays = picked.sumOf { it.second }
        val trackCount = picked.size
        AlertDialog(
            onDismissRequest = { pendingConfirmTracks = null },
            title = { Text("Conferma ascolti manuali") },
            text = {
                Text(
                    "Vuoi aggiungere +$totalPlays ${if (totalPlays == 1) "ascolto" else "ascolti"} su $trackCount ${if (trackCount == 1) "brano" else "brani"} di \"${album.name}\"?\nVerranno contati anche minuti, album e tutti gli artisti/feat."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val flatIds = picked.flatMap { (tid, cnt) -> List(cnt) { tid } }
                    vm.addManualAlbumPlays(album.name, flatIds)
                    pendingConfirmTracks = null
                }) { Text("Conferma", color = SolcoColors.AccentMint, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { pendingConfirmTracks = null }) { Text("Annulla") }
            }
        )
    }

    if (showReviewSheet) {
        ReviewEditorSheet(
            title = album.name,
            entityType = "album",
            existing = review?.copy(tracksJson = RatingEngine.encodeTrackReviews(trackReviewMap)),
            albumTracks = tracks.mapIndexed { i, (sid, tr, _) ->
                AlbumTrackForReview(sid, if (tr.num > 0) tr.num else i + 1, tr.name)
            },
            showCalculatedScore = state.showCalculatedAlbumScore,
            onDismiss = { showReviewSheet = false },
            onDelete = review?.let { r -> { vm.deleteReview(r.id); showReviewSheet = false } },
            onSave = { r, m, t, d, trMap ->
                vm.saveReview("album", canonId, r, m, t, d, trMap)
                showReviewSheet = false
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackDetailScreen(
    songId: String,
    state: SolcoUiSnapshot,
    vm: SolcoViewModel,
    onBack: () -> Unit,
    onNavigate: (String) -> Unit
) {
    val canonSongId = state.model.songOf[songId] ?: songId
    val song = state.model.songs[canonSongId]
    val stat = state.statsAll.song[canonSongId]
    val review = remember(state.reviews, canonSongId, song) {
        findCanonicalReview(state.reviews, "track", canonSongId, song?.versions.orEmpty())
    }
    var showReviewSheet by remember { mutableStateOf(false) }
    var showEditLocalSheet by remember { mutableStateOf(false) }
    var showManualDialog by remember { mutableStateOf(false) }
    var showLinkSongSheet by remember { mutableStateOf(false) }
    var pendingMergeTarget by remember { mutableStateOf<ResolvedSong?>(null) }

    if (song == null) {
        Box(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
            EmptyPlaceholder(Icons.Rounded.MusicNote, "Brano non trovato", "Questo brano non è più presente.", "Indietro", onBack)
        }
        return
    }

    val localTrackId = remember(song, state.model.absorbedTracks) {
        song.versions.firstOrNull { it.startsWith("loc_tr:") && it !in state.model.absorbedTracks }
    }
    val primaryTrackId = remember(song, canonSongId, state.model.absorbedTracks) {
        song.versions.firstOrNull { it !in state.model.absorbedTracks } ?: song.versions.firstOrNull() ?: canonSongId
    }
    val linkedIntoThis = remember(state.mergeConfig, song, state.model.tracks) {
        val verSet = song.versions.toSet()
        state.mergeConfig.join.mapNotNull { pair ->
            if (pair.size < 2) null
            else if (pair[0] in verSet) {
                val srcTrack = state.model.tracks[pair[1]]
                Triple(pair[0], pair[1], srcTrack?.name ?: pair[1])
            } else null
        }
    }
    val manualCount = remember(state.model, canonSongId) { vm.manualPlayCount(canonSongId) }
    val monthly = remember(state.model, song) {
        ModelEngine.monthlyActivity(state.model, song.versions.toSet(), 12)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Indietro", tint = SolcoColors.TextPrimary)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { showLinkSongSheet = true }) {
                        Icon(
                            Icons.Rounded.Link,
                            contentDescription = "Collega a un altro brano",
                            tint = SolcoColors.TextSecondary
                        )
                    }
                    IconButton(onClick = { showManualDialog = true }) {
                        Icon(
                            Icons.AutoMirrored.Rounded.PlaylistAdd,
                            contentDescription = "Ascolti manuali",
                            tint = SolcoColors.TextSecondary
                        )
                    }
                }
            }
        }

        item {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CoverArt(url = song.img, name = song.title, size = 148.dp, glow = true)
                if (localTrackId != null) {
                    Text(
                        "FILE LOCALE / INEDITO",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = SolcoColors.AccentMint,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(SolcoColors.AccentMint.copy(alpha = 0.14f))
                            .border(1.dp, SolcoColors.AccentMint.copy(alpha = 0.35f), RoundedCornerShape(999.dp))
                            .padding(horizontal = 10.dp, vertical = 3.dp)
                    )
                }
                Text(song.title, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    song.artists.forEach { (aid, aname) ->
                        Text(
                            text = aname,
                            color = SolcoColors.AccentCyan,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clickable { onNavigate("artist/$aid") }
                        )
                    }
                }
                Text(
                    "${formatInt(stat?.plays ?: 0)} ascolti · ${formatDurationShort(stat?.ms ?: 0L)} ${if (song.dur > 0) "· ${formatTrackMs(song.dur)}" else ""}",
                    style = MaterialTheme.typography.bodyMedium
                )
                if (manualCount > 0) {
                    Text(
                        "Di cui $manualCount aggiunti manualmente",
                        style = MaterialTheme.typography.labelSmall,
                        color = SolcoColors.AccentMint
                    )
                }
                review?.let {
                    val (ds, dm) = RatingEngine.displayScore(it, true)
                    ScoreBadge(score = ds, mood = dm, large = true)
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { showReviewSheet = true },
                        colors = ButtonDefaults.buttonColors(containerColor = SolcoColors.AccentPink)
                    ) {
                        Icon(Icons.Rounded.RateReview, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (review != null) "Modifica recensione" else "Recensisci brano", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                    if (localTrackId != null) {
                        OutlinedButton(onClick = { showEditLocalSheet = true }) {
                            Icon(Icons.Rounded.Edit, contentDescription = null, tint = SolcoColors.AccentMint, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Modifica", color = SolcoColors.AccentMint, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }

        if (review != null && review.text.isNotBlank()) {
            item {
                GlassCard(glowBorder = true, accentColor = SolcoColors.AccentPink) {
                    Text("Recensione · ${formatDateIt(review.day)}", style = MaterialTheme.typography.labelMedium, color = SolcoColors.AccentPink)
                    Spacer(Modifier.height(6.dp))
                    Text(review.text, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }

        if (linkedIntoThis.isNotEmpty()) {
            item {
                GlassCard(accentColor = SolcoColors.AccentCyan) {
                    Text("Brani collegati a questo", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        linkedIntoThis.forEach { (tgtId, srcId, srcLabel) ->
                            val srcTrack = state.model.tracks[srcId]
                            val srcArtists = srcTrack?.artists?.joinToString(", ") { it.second }.orEmpty()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color.White.copy(alpha = 0.04f))
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(srcLabel, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (srcArtists.isNotBlank()) {
                                        Text(srcArtists, style = MaterialTheme.typography.labelSmall, color = SolcoColors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                TextButton(
                                    onClick = { vm.unlinkMergedTrack(tgtId, srcId, srcLabel) },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    Text("Scollega", color = SolcoColors.AccentCoral, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            GlassCard {
                Text("Ascolti ultimi 12 mesi", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(10.dp))
                MonthlyBarChart(buckets = monthly)
            }
        }

        if (song.albums.isNotEmpty()) {
            item { Text("Presente in", style = MaterialTheme.typography.titleLarge) }
            itemsIndexed(song.albums, key = { _, aid -> aid }) { _, aid ->
                val al = state.model.albums[aid] ?: return@itemsIndexed
                GlassCard(onClick = { onNavigate("album/$aid") }, contentPadding = PaddingValues(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CoverArt(url = al.img, name = al.name, size = 48.dp)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(al.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(al.date.take(4), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }

    // Link this already-linked song into another already-linked song in the library
    if (showLinkSongSheet) {
        ModalBottomSheet(
            onDismissRequest = { showLinkSongSheet = false },
            containerColor = SolcoColors.BgSurface
        ) {
            Column(
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .imePadding(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Collega \"${song.title}\"", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Scegli un altro brano già collegato in cui unire i ${formatInt(stat?.plays ?: 0)} ascolti di questo brano.",
                    style = MaterialTheme.typography.bodySmall,
                    color = SolcoColors.TextSecondary
                )
                ExistingSongPicker(
                    state = state,
                    excludeSongIds = setOf(canonSongId),
                    hintTitle = song.title,
                    hintArtist = song.artists.firstOrNull()?.second.orEmpty(),
                    onSelect = { targetSong ->
                        pendingMergeTarget = targetSong
                    }
                )
                Spacer(Modifier.height(14.dp))
            }
        }
    }

    pendingMergeTarget?.let { targetSong ->
        val srcPlays = stat?.plays ?: 0
        val tgtPlays = state.statsAll.song[targetSong.id]?.plays ?: 0
        val tgtArtists = targetSong.artists.joinToString(", ") { it.second }.ifBlank { "Artista sconosciuto" }
        AlertDialog(
            onDismissRequest = { pendingMergeTarget = null },
            title = { Text("Unire questi due brani?") },
            text = {
                Text(
                    "Tutti gli ascolti di \"${song.title}\" (${formatInt(srcPlays)} ascolti) verranno uniti a \"${targetSong.title}\" — $tgtArtists (${formatInt(tgtPlays)} ascolti).\n\nPotrai scollegarli in qualsiasi momento."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.linkExistingSongToSong(canonSongId, song.title, targetSong.id, targetSong.title)
                    pendingMergeTarget = null
                    showLinkSongSheet = false
                }) {
                    Text("Collega", color = SolcoColors.AccentPink, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingMergeTarget = null }) { Text("Annulla") }
            }
        )
    }

    // Discreet manual plays dialog with explicit confirmation + undo option
    if (showManualDialog) {
        var countInput by remember { mutableStateOf("1") }
        AlertDialog(
            onDismissRequest = { showManualDialog = false },
            title = { Text("Ascolti manuali") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Quanti ascolti vuoi aggiungere a \"${song.title}\"?",
                        style = MaterialTheme.typography.bodySmall,
                        color = SolcoColors.TextSecondary
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(1, 2, 3, 5).forEach { n ->
                            FilterChip(
                                selected = countInput == n.toString(),
                                onClick = { countInput = n.toString() },
                                label = { Text("+$n", fontSize = 12.sp) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = countInput,
                        onValueChange = { countInput = it.filter(Char::isDigit) },
                        label = { Text("Numero ascolti (1–50)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (manualCount > 0) {
                        TextButton(
                            onClick = {
                                vm.removeLastManualPlay(canonSongId, song.title)
                                showManualDialog = false
                            },
                            contentPadding = PaddingValues(0.dp)
                        ) {
                            Text(
                                "Rimuovi ultimo ascolto manuale (-1 · hai $manualCount manuali)",
                                color = SolcoColors.AccentCoral,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val n = (countInput.toIntOrNull() ?: 1).coerceIn(1, 50)
                    vm.addManualPlay(primaryTrackId, song.title, n)
                    showManualDialog = false
                }) { Text("Conferma (+${(countInput.toIntOrNull() ?: 1).coerceIn(1, 50)})", color = SolcoColors.AccentMint, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showManualDialog = false }) { Text("Annulla") }
            }
        )
    }

    if (showEditLocalSheet && localTrackId != null) {
        val currentAlbumName = song.albums.firstOrNull()?.let { state.model.albums[it]?.name }.orEmpty()
        ModalBottomSheet(
            onDismissRequest = { showEditLocalSheet = false },
            containerColor = SolcoColors.BgSurface
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Modifica brano locale", style = MaterialTheme.typography.titleLarge)
                LocalTrackEditorForm(
                    state = state,
                    initialTitle = song.title,
                    initialArtists = song.artists.joinToString(", ") { it.second },
                    initialAlbum = currentAlbumName,
                    initialDurationMs = if (song.dur > 0L) song.dur else 180_000L,
                    confirmLabel = "Aggiorna brano locale",
                    onConfirm = { newTitle, newArtists, newAlbum, newDurMs ->
                        vm.updateLocalTrack(localTrackId, newTitle, newArtists, newAlbum, newDurMs)
                        showEditLocalSheet = false
                    }
                )
                Spacer(Modifier.height(18.dp))
            }
        }
    }

    if (showReviewSheet) {
        ReviewEditorSheet(
            title = song.title,
            entityType = "track",
            existing = review,
            onDismiss = { showReviewSheet = false },
            onDelete = review?.let { r -> { vm.deleteReview(r.id); showReviewSheet = false } },
            onSave = { r, m, t, d, tr ->
                vm.saveReview("track", canonSongId, r, m, t, d, tr)
                showReviewSheet = false
            }
        )
    }
}
