package app.solco.music.domain

import java.text.Normalizer

object TextNormalizer {

    private val DIACRITICS_REGEX = Regex("[\\u0300-\\u036f]")
    private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}]+")
    private val FEAT_BRACKET_REGEX =
        Regex("\\s*[(\\[]\\s*(?:feat\\.?|ft\\.?|featuring|with|con)\\s[^)\\]]*[)\\]]", RegexOption.IGNORE_CASE)
    private val FEAT_DASH_REGEX =
        Regex("\\s+[-–—]\\s+(?:feat\\.?|ft\\.?|featuring)\\s.*$", RegexOption.IGNORE_CASE)
    private val FEAT_INLINE_REGEX =
        Regex("\\s+(?:feat\\.|ft\\.|featuring)\\s.*$", RegexOption.IGNORE_CASE)
    private val FEAT_WORD_REGEX =
        Regex("\\s+(?:feat|ft)\\s.*$", RegexOption.IGNORE_CASE)

    private val EDITION_BRACKET_REGEX = Regex(
        "\\s*[(\\[]\\s*(?:deluxe|super deluxe|expanded|complete|collector'?s?|special|anniversary|remaster(?:ed)?|reissue|bonus track(?:s)?|explicit|clean|digital|standard|legacy|platinum|gold|edition|version|intl|international|mono|stereo|live|tour|\\d{4}\\s*remaster(?:ed)?)\\b[^)\\]]*[)\\]]",
        RegexOption.IGNORE_CASE
    )
    private val EDITION_DASH_REGEX = Regex(
        "\\s+[-–—]\\s+(?:deluxe|expanded|remaster(?:ed)?|single|ep|explicit|clean|radio edit|album version|bonus track|live|\\d{4}\\s*remaster(?:ed)?)\\b.*$",
        RegexOption.IGNORE_CASE
    )
    private val SINGLE_EP_SUFFIX_REGEX = Regex("\\s*-\\s*(?:Single|EP)$", RegexOption.IGNORE_CASE)
    private val SPOTIFY_ID_REGEX = Regex("^[A-Za-z0-9]{22}$")

    /**
     * Exact match with Solco's `ot()` normalizer.
     */
    fun norm(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val nfkd = Normalizer.normalize(raw.lowercase(), Normalizer.Form.NFKD)
        val noDiacritics = DIACRITICS_REGEX.replace(nfkd, "")
        val amp = noDiacritics.replace("&", " and ")
        return NON_ALNUM_REGEX.replace(amp, " ").trim()
    }

    /**
     * Strip featuring annotations, matching Solco's `aE()`.
     */
    fun stripFeaturing(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        var s = raw
        s = FEAT_BRACKET_REGEX.replace(s, "")
        s = FEAT_DASH_REGEX.replace(s, "")
        s = FEAT_INLINE_REGEX.replace(s, "")
        s = FEAT_WORD_REGEX.replace(s, "")
        return s.trim()
    }

    /**
     * Clean track title for matching (`Ue()` + edition/remaster stripping).
     */
    fun cleanTrackTitle(raw: String?): String {
        val base = stripFeaturing(raw)
        val noEd = EDITION_DASH_REGEX.replace(EDITION_BRACKET_REGEX.replace(base, ""), "").trim()
        return norm(noEd).ifEmpty { norm(base) }.ifEmpty { norm(raw) }
    }

    /**
     * Clean album title for canonical edition deduplication.
     */
    fun cleanAlbumTitle(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        var s = SINGLE_EP_SUFFIX_REGEX.replace(raw, "")
        s = EDITION_BRACKET_REGEX.replace(s, "")
        s = EDITION_DASH_REGEX.replace(s, "")
        return norm(s).ifEmpty { norm(raw) }
    }

    fun normSongKey(raw: String?): String = norm(stripFeaturing(raw)).ifEmpty { norm(raw) }

    fun nameKey(artist: String, track: String, album: String): String =
        "${norm(artist)} ${norm(track)} ${norm(album)}"

    /**
     * Bit-for-bit compatible implementation of Solco's `xR()` (cyrb53) hash for `names` doc IDs.
     */
    fun nameIdHash(input: String): String {
        var h1 = 0xdeadbeef.toInt()
        var h2 = 0x41c6ce57
        for (i in input.indices) {
            val ch = input[i].code
            h1 = (h1 xor ch) * 2654435761.toInt()
            h2 = (h2 xor ch) * 1597334677
        }
        h1 = ((h1 xor (h1 ushr 16)) * 2246822507.toInt()) xor ((h2 xor (h2 ushr 13)) * 3266489909.toInt())
        h2 = ((h2 xor (h2 ushr 16)) * 2246822507.toInt()) xor ((h1 xor (h1 ushr 13)) * 3266489909.toInt())
        val combined = 4294967296L * (2097151L and h2.toLong()) + (h1.toLong() and 0xffffffffL)
        return "n" + combined.toString(36)
    }

    fun isSpotifyId(id: String?): Boolean = !id.isNullOrBlank() && SPOTIFY_ID_REGEX.matches(id)

    fun extractSpotifyId(input: String?, kind: String): String? {
        val s = input?.trim().orEmpty()
        if (s.isEmpty()) return null
        val regex = Regex("(?:spotify:$kind:|open\\.spotify\\.com/(?:intl-[a-z-]+/)?$kind/)([A-Za-z0-9]{22})")
        regex.find(s)?.groupValues?.getOrNull(1)?.let { return it }
        return if (SPOTIFY_ID_REGEX.matches(s)) s else null
    }

    fun syntheticArtistId(name: String): String = "n:" + norm(name)

    private val PROTECTED_ARTISTS = listOf(
        "Tyler, The Creator",
        "Earth, Wind & Fire",
        "Crosby, Stills, Nash & Young",
        "Crosby, Stills & Nash",
        "Simon & Garfunkel",
        "Florence + The Machine",
        "Nuck & CrashX",
        "Above & Beyond",
        "Hall & Oates",
        "Chase & Status",
        "Tears for Fears",
        "Mumford & Sons",
        "Guns N' Roses",
        "B.o.B",
        "Of Monsters and Men",
        "Belle and Sebastian",
        "Nick Cave & The Bad Seeds",
        "Tom Petty & The Heartbreakers",
        "Kool & The Gang",
        "Sly & The Family Stone",
        "Gladys Knight & The Pips",
        "Huey Lewis & The News",
        "Bob Marley & The Wailers",
        "Echo & The Bunnymen",
        "Ike & Tina Turner",
        "Brooks & Dunn",
        "Dan + Shay",
        "Tegan and Sara",
        "Angus & Julia Stone",
        "Daft Punk",
        "Twenty One Pilots",
        "Black Country, New Road",
        "Peter, Paul and Mary",
        "Emerson, Lake & Palmer",
        "Blood, Sweat & Tears"
    )

    private val FEAT_EXTRACT_BRACKET =
        Regex("[(\\[]\\s*(?:feat\\.?|ft\\.?|featuring|with|con)\\s+([^)\\]]+)[)\\]]", RegexOption.IGNORE_CASE)
    private val FEAT_EXTRACT_INLINE =
        Regex("(?:\\s+|\\s*[-–—]\\s*)(?:feat\\.?|ft\\.?|featuring)\\s+(.+)$", RegexOption.IGNORE_CASE)
    private val TAIL_VERSION_BRACKET =
        Regex("\\s*[(\\[]\\s*(?:remix|acoustic|live|edit|version|radio|bonus|deluxe|remaster|instrumental|prod\\.?|sped up|slowed)[^)\\]]*[)\\]]\\s*$", RegexOption.IGNORE_CASE)
    private val TAIL_VERSION_DASH =
        Regex("\\s+[-–—]\\s+(?:remix|acoustic|edit|version|radio|instrumental|sped up|slowed).*$", RegexOption.IGNORE_CASE)
    private val ARTIST_SPLIT_REGEX = Regex(
        "\\s*(?:,\\s*&\\s+|,\\s+feat\\.?\\s+|,\\s+ft\\.?\\s+|,\\s+featuring\\s+|,\\s+con\\s+|,\\s+with\\s+|,|;|\\s+&\\s+|\\s+feat\\.?\\s+|\\s+ft\\.?\\s+|\\s+featuring\\s+|\\s+con\\s+|\\s+with\\s+|\\s+x\\s+)\\s*",
        RegexOption.IGNORE_CASE
    )

    /**
     * Splits a multi-artist string (e.g. "MACE, Nerissima Serpe, Noyz Narcos, Altea" or "Pitta & Macello")
     * into individual artist names while preserving protected names like "Tyler, The Creator" or "R.E.M.".
     */
    fun splitArtistString(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        var work = raw.trim()
        val placeholders = LinkedHashMap<String, String>()
        PROTECTED_ARTISTS.forEachIndexed { idx, name ->
            val rx = Regex(Regex.escape(name), RegexOption.IGNORE_CASE)
            if (rx.containsMatchIn(work)) {
                val ph = "__SOLCO_ART_${idx}__"
                placeholders[ph] = name
                work = rx.replace(work, ph)
            }
        }
        return ARTIST_SPLIT_REGEX.split(work)
            .map { part ->
                var restored = part.trim()
                for ((ph, orig) in placeholders) {
                    restored = restored.replace(ph, orig)
                }
                restored.trim()
            }
            .filter {
                val lower = it.lowercase()
                it.isNotBlank() && it != "?" && it != "…" && it != "..." &&
                    norm(it).isNotEmpty() &&
                    lower != "<unknown>" && lower != "unknown" && lower != "unknown artist" &&
                    lower != "artista sconosciuto" && lower != "sconosciuto" && lower != "file locale"
            }
            .distinctBy { norm(it) }
    }

    /**
     * Extracts featuring / collaborating artist names from track titles like:
     * "023 + Bonus Verse (feat. IBRAH)", "Calma (con Nerissima Serpe, Noyz Narcos, Altea)",
     * "SINTOMI FEAT TONY BOY", "6itch remix - feat. Nitro".
     */
    fun extractFeaturingArtists(trackTitle: String?): List<String> {
        if (trackTitle.isNullOrBlank()) return emptyList()
        val out = mutableListOf<String>()
        for (m in FEAT_EXTRACT_BRACKET.findAll(trackTitle)) {
            val inner = m.groupValues.getOrNull(1)?.trim().orEmpty()
            if (inner.isNotBlank()) out.addAll(splitArtistString(inner))
        }
        if (out.isEmpty()) {
            val noBrackets = EDITION_BRACKET_REGEX.replace(trackTitle, "")
            FEAT_EXTRACT_INLINE.find(noBrackets)?.groupValues?.getOrNull(1)?.let { tail ->
                // Strip trailing edition / version tags like "- Remix" or "(Acoustic)"
                var cleanTail = EDITION_DASH_REGEX.replace(tail, "").trim()
                cleanTail = TAIL_VERSION_DASH.replace(cleanTail, "").trim()
                cleanTail = TAIL_VERSION_BRACKET.replace(cleanTail, "").trim()
                if (cleanTail.isNotBlank()) out.addAll(splitArtistString(cleanTail))
            }
        }
        return out.distinctBy { norm(it) }
    }
}

