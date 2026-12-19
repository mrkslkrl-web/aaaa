package app.solco.music.data.remote

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

data class AuthSession(
    val uid: String,
    val email: String,
    val idToken: String,
    val refreshToken: String,
    val expiresAtMs: Long
)

class FirebaseAuthException(message: String) : Exception(message)

/**
 * Direct REST client for Firebase Auth and Cloud Firestore on project solco-d8ffb.
 * 100% compatible with existing Solco data stored under users/{uid}/{collection}/{docId}.
 */
class FirebaseRestClient(
    context: Context,
    private val http: OkHttpClient = defaultHttpClient()
) {
    companion object {
        const val PROJECT_ID = "solco-d8ffb"
        private const val API_KEY = "AIzaSyAMzkEsHeKPoNuguP34lE0G7QwyiEukOw4"
        private const val AUTH_BASE = "https://identitytoolkit.googleapis.com/v1"
        private const val TOKEN_URL = "https://securetoken.googleapis.com/v1/token?key=$API_KEY"
        private const val FIRESTORE_BASE =
            "https://firestore.googleapis.com/v1/projects/$PROJECT_ID/databases/(default)/documents"
        private const val PREF_NAME = "solco_firebase_session"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        private val sharedHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(45, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .build()
        }

        fun defaultHttpClient(): OkHttpClient = sharedHttpClient
    }

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    private val tokenMutex = Mutex()
    private val authEpoch = AtomicLong(0L)

    @Volatile
    private var cachedSession: AuthSession? = loadSession()

    fun currentSession(): AuthSession? = cachedSession

    private fun loadSession(): AuthSession? {
        val uid = prefs.getString("uid", null) ?: return null
        val email = prefs.getString("email", null) ?: ""
        val idToken = prefs.getString("idToken", null) ?: return null
        val refreshToken = prefs.getString("refreshToken", null) ?: return null
        val exp = prefs.getLong("expiresAtMs", 0L)
        return AuthSession(uid, email, idToken, refreshToken, exp)
    }

    private fun saveSession(session: AuthSession) {
        cachedSession = session
        prefs.edit()
            .putString("uid", session.uid)
            .putString("email", session.email)
            .putString("idToken", session.idToken)
            .putString("refreshToken", session.refreshToken)
            .putLong("expiresAtMs", session.expiresAtMs)
            .apply()
    }

    fun signOut() {
        authEpoch.incrementAndGet()
        cachedSession = null
        prefs.edit().clear().apply()
    }

    suspend fun signIn(email: String, password: String): AuthSession = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("email", email.trim())
            put("password", password)
            put("returnSecureToken", true)
        }.toString()
        val req = Request.Builder()
            .url("$AUTH_BASE/accounts:signInWithPassword?key=$API_KEY")
            .post(body.toRequestBody(JSON_MEDIA))
            .build()
        val (ok, text) = http.newCall(req).execute().use { res ->
            res.isSuccessful to (res.body?.string().orEmpty())
        }
        if (!ok) throw FirebaseAuthException(mapAuthError(text))
        val obj = json.parseToJsonElement(text) as? JsonObject
            ?: throw FirebaseAuthException("Risposta non valida dal server")
        val expSec = obj["expiresIn"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 3600L
        val uid = obj["localId"]?.jsonPrimitive?.contentOrNull
            ?: throw FirebaseAuthException("Risposta autenticazione incompleta")
        val idToken = obj["idToken"]?.jsonPrimitive?.contentOrNull
            ?: throw FirebaseAuthException("Risposta autenticazione incompleta")
        val refreshToken = obj["refreshToken"]?.jsonPrimitive?.contentOrNull
            ?: throw FirebaseAuthException("Risposta autenticazione incompleta")
        authEpoch.incrementAndGet()
        AuthSession(
            uid = uid,
            email = obj["email"]?.jsonPrimitive?.contentOrNull ?: email.trim(),
            idToken = idToken,
            refreshToken = refreshToken,
            expiresAtMs = System.currentTimeMillis() + expSec * 1000L
        ).also(::saveSession)
    }

    suspend fun signUp(email: String, password: String): AuthSession = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("email", email.trim())
            put("password", password)
            put("returnSecureToken", true)
        }.toString()
        val req = Request.Builder()
            .url("$AUTH_BASE/accounts:signUp?key=$API_KEY")
            .post(body.toRequestBody(JSON_MEDIA))
            .build()
        val (ok, text) = http.newCall(req).execute().use { res ->
            res.isSuccessful to (res.body?.string().orEmpty())
        }
        if (!ok) throw FirebaseAuthException(mapAuthError(text))
        val obj = json.parseToJsonElement(text) as? JsonObject
            ?: throw FirebaseAuthException("Risposta non valida dal server")
        val expSec = obj["expiresIn"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 3600L
        val uid = obj["localId"]?.jsonPrimitive?.contentOrNull
            ?: throw FirebaseAuthException("Risposta registrazione incompleta")
        val idToken = obj["idToken"]?.jsonPrimitive?.contentOrNull
            ?: throw FirebaseAuthException("Risposta registrazione incompleta")
        val refreshToken = obj["refreshToken"]?.jsonPrimitive?.contentOrNull
            ?: throw FirebaseAuthException("Risposta registrazione incompleta")
        authEpoch.incrementAndGet()
        AuthSession(
            uid = uid,
            email = obj["email"]?.jsonPrimitive?.contentOrNull ?: email.trim(),
            idToken = idToken,
            refreshToken = refreshToken,
            expiresAtMs = System.currentTimeMillis() + expSec * 1000L
        ).also(::saveSession)
    }

    suspend fun sendPasswordReset(email: String) = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("requestType", "PASSWORD_RESET")
            put("email", email.trim())
        }.toString()
        val req = Request.Builder()
            .url("$AUTH_BASE/accounts:sendOobCode?key=$API_KEY")
            .post(body.toRequestBody(JSON_MEDIA))
            .build()
        val (ok, text) = http.newCall(req).execute().use { res ->
            res.isSuccessful to (res.body?.string().orEmpty())
        }
        if (!ok) throw FirebaseAuthException(mapAuthError(text))
    }

    suspend fun ensureFreshToken(forceRefresh: Boolean = false): AuthSession = tokenMutex.withLock {
        val startEpoch = authEpoch.get()
        val cur = cachedSession ?: throw FirebaseAuthException("Non sei collegato")
        if (!forceRefresh && cur.expiresAtMs > System.currentTimeMillis() + 60_000L) return@withLock cur
        val body = buildJsonObject {
            put("grant_type", "refresh_token")
            put("refresh_token", cur.refreshToken)
        }.toString()
        val req = Request.Builder()
            .url(TOKEN_URL)
            .post(body.toRequestBody(JSON_MEDIA))
            .build()
        val (ok, text) = withContext(Dispatchers.IO) {
            http.newCall(req).execute().use { res ->
                res.isSuccessful to (res.body?.string().orEmpty())
            }
        }
        if (authEpoch.get() != startEpoch || cachedSession == null) {
            throw FirebaseAuthException("Sessione terminata")
        }
        if (!ok) throw FirebaseAuthException("Sessione scaduta: accedi di nuovo")
        val obj = json.parseToJsonElement(text) as? JsonObject
            ?: throw FirebaseAuthException("Sessione scaduta: accedi di nuovo")
        val expSec = obj["expires_in"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 3600L
        val newIdToken = obj["id_token"]?.jsonPrimitive?.contentOrNull
            ?: throw FirebaseAuthException("Sessione scaduta: accedi di nuovo")
        val updated = cur.copy(
            idToken = newIdToken,
            refreshToken = obj["refresh_token"]?.jsonPrimitive?.contentOrNull ?: cur.refreshToken,
            expiresAtMs = System.currentTimeMillis() + expSec * 1000L
        )
        if (authEpoch.get() != startEpoch || cachedSession == null) {
            throw FirebaseAuthException("Sessione terminata")
        }
        saveSession(updated)
        updated
    }

    /**
     * Executes an authenticated Firestore HTTP request, retrying once with a freshly refreshed token on HTTP 401.
     */
    private suspend fun executeAuthenticated(
        buildReq: (AuthSession) -> Request
    ): Triple<Boolean, Int, String> {
        var session = ensureFreshToken()
        var resTriple = withContext(Dispatchers.IO) {
            http.newCall(buildReq(session)).execute().use { res ->
                Triple(res.isSuccessful, res.code, res.body?.string().orEmpty())
            }
        }
        if (resTriple.second == 401) {
            session = ensureFreshToken(forceRefresh = true)
            resTriple = withContext(Dispatchers.IO) {
                http.newCall(buildReq(session)).execute().use { res ->
                    Triple(res.isSuccessful, res.code, res.body?.string().orEmpty())
                }
            }
        }
        return resTriple
    }

    /**
     * Fetches all documents in users/{uid}/{collection} updated after [sinceMs] using Firestore runQuery,
     * falling back to listDocuments if sinceMs == 0 so documents without index/timestamp are never missed.
     */
    suspend fun fetchCollectionSince(
        collection: String,
        sinceMs: Long
    ): List<Map<String, Any?>> = withContext(Dispatchers.IO) {
        if (sinceMs <= 0L) {
            fetchAllDocumentsPaginated(collection)
        } else {
            fetchStructuredQuerySince(collection, sinceMs)
        }
    }

    private suspend fun fetchAllDocumentsPaginated(
        collection: String
    ): List<Map<String, Any?>> {
        val results = mutableListOf<Map<String, Any?>>()
        var pageToken: String? = null
        while (true) {
            val curPageToken = pageToken
            val (ok, code, text) = executeAuthenticated { session ->
                val url = buildString {
                    append("$FIRESTORE_BASE/users/${session.uid}/$collection?pageSize=300")
                    if (!curPageToken.isNullOrBlank()) {
                        append("&pageToken=")
                        append(URLEncoder.encode(curPageToken, "UTF-8"))
                    }
                }
                Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer ${session.idToken}")
                    .get()
                    .build()
            }
            if (!ok) {
                if (code == 404) break
                throw IllegalStateException("Firestore ($collection): HTTP $code")
            }
            val root = json.parseToJsonElement(text) as? JsonObject ?: break
            val docs = root["documents"] as? JsonArray ?: break
            for (docEl in docs) {
                val docObj = docEl as? JsonObject ?: continue
                parseFirestoreDocument(docObj)?.let { results.add(it) }
            }
            pageToken = root["nextPageToken"]?.jsonPrimitive?.contentOrNull
            if (pageToken.isNullOrBlank()) break
        }
        return results
    }

    private suspend fun fetchStructuredQuerySince(
        collection: String,
        sinceMs: Long
    ): List<Map<String, Any?>> {
        val results = mutableListOf<Map<String, Any?>>()
        val startIso = DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(sinceMs))
        var afterTsIso: String? = null
        var afterDocName: String? = null

        while (true) {
            val curAfterTs = afterTsIso
            val curAfterDoc = afterDocName
            val queryBody = buildJsonObject {
                put("structuredQuery", buildJsonObject {
                    put("from", buildJsonArray {
                        add(buildJsonObject { put("collectionId", collection) })
                    })
                    put("where", buildJsonObject {
                        put("fieldFilter", buildJsonObject {
                            put("field", buildJsonObject { put("fieldPath", "u") })
                            put("op", "GREATER_THAN")
                            put("value", buildJsonObject { put("timestampValue", startIso) })
                        })
                    })
                    put("orderBy", buildJsonArray {
                        add(buildJsonObject {
                            put("field", buildJsonObject { put("fieldPath", "u") })
                            put("direction", "ASCENDING")
                        })
                        add(buildJsonObject {
                            put("field", buildJsonObject { put("fieldPath", "__name__") })
                            put("direction", "ASCENDING")
                        })
                    })
                    if (curAfterTs != null && curAfterDoc != null) {
                        put("startAt", buildJsonObject {
                            put("before", false)
                            put("values", buildJsonArray {
                                add(buildJsonObject { put("timestampValue", curAfterTs) })
                                add(buildJsonObject { put("referenceValue", curAfterDoc) })
                            })
                        })
                    }
                    put("limit", 500)
                })
            }.toString()

            val (ok, code, text) = executeAuthenticated { session ->
                Request.Builder()
                    .url("$FIRESTORE_BASE/users/${session.uid}:runQuery")
                    .header("Authorization", "Bearer ${session.idToken}")
                    .post(queryBody.toRequestBody(JSON_MEDIA))
                    .build()
            }
            if (!ok) {
                throw IllegalStateException("Firestore query ($collection): HTTP $code")
            }
            val arr = json.parseToJsonElement(text) as? JsonArray ?: break
            var batchCount = 0
            var lastRawTs: String? = null
            var lastFullName: String? = null
            for (el in arr) {
                val docObj = (el as? JsonObject)?.get("document") as? JsonObject ?: continue
                val map = parseFirestoreDocument(docObj) ?: continue
                results.add(map)
                batchCount++
                lastFullName = docObj["name"]?.jsonPrimitive?.contentOrNull
                lastRawTs = (docObj["fields"] as? JsonObject)
                    ?.get("u")?.let { it as? JsonObject }
                    ?.get("timestampValue")?.jsonPrimitive?.contentOrNull
            }
            if (batchCount < 500 || lastRawTs == null || lastFullName == null) break
            if (lastRawTs == afterTsIso && lastFullName == afterDocName) break
            afterTsIso = lastRawTs
            afterDocName = lastFullName
        }
        return results
    }

    private fun validateDocId(docId: String): String {
        val clean = docId.trim()
        require(clean.isNotEmpty() && !clean.contains('/')) {
            "Firestore docId non valido: $docId"
        }
        return clean
    }

    /**
     * Writes a document to users/{uid}/{collection}/{docId} with server timestamp on `u`.
     * Uses raw docId in the JSON resource name (Firestore :commit expects unencoded segment IDs).
     */
    suspend fun setDocument(
        collection: String,
        docId: String,
        fields: Map<String, Any?>
    ) = withContext(Dispatchers.IO) {
        val safeDocId = validateDocId(docId)
        val fsFields = buildJsonObject {
            for ((k, v) in fields) {
                if (k == "u") continue
                put(k, toFirestoreValue(v))
            }
        }

        val (ok, code, text) = executeAuthenticated { session ->
            val docPath = "projects/$PROJECT_ID/databases/(default)/documents/users/${session.uid}/$collection/$safeDocId"
            val commitBody = buildJsonObject {
                put("writes", buildJsonArray {
                    add(buildJsonObject {
                        put("update", buildJsonObject {
                            put("name", docPath)
                            put("fields", fsFields)
                        })
                        put("updateTransforms", buildJsonArray {
                            add(buildJsonObject {
                                put("fieldPath", "u")
                                put("setToServerValue", "REQUEST_TIME")
                            })
                        })
                    })
                })
            }.toString()
            Request.Builder()
                .url("https://firestore.googleapis.com/v1/projects/$PROJECT_ID/databases/(default)/documents:commit")
                .header("Authorization", "Bearer ${session.idToken}")
                .post(commitBody.toRequestBody(JSON_MEDIA))
                .build()
        }
        if (!ok) {
            throw IllegalStateException("Firestore write ($collection/$safeDocId): HTTP $code $text")
        }
    }

    suspend fun batchSetDocuments(
        collection: String,
        docs: List<Pair<String, Map<String, Any?>>>
    ) = withContext(Dispatchers.IO) {
        if (docs.isEmpty()) return@withContext
        // Deduplicate by docId (keeping the latest payload) so Firestore :commit never fails HTTP 400
        val deduped = LinkedHashMap<String, Map<String, Any?>>(docs.size)
        for ((docId, fields) in docs) {
            deduped[validateDocId(docId)] = fields
        }
        for (chunk in deduped.entries.toList().chunked(200)) {
            val (ok, code, text) = executeAuthenticated { session ->
                val commitBody = buildJsonObject {
                    put("writes", buildJsonArray {
                        for ((safeDocId, fields) in chunk) {
                            val docPath =
                                "projects/$PROJECT_ID/databases/(default)/documents/users/${session.uid}/$collection/$safeDocId"
                            add(buildJsonObject {
                                put("update", buildJsonObject {
                                    put("name", docPath)
                                    put("fields", buildJsonObject {
                                        for ((k, v) in fields) {
                                            if (k == "u") continue
                                            put(k, toFirestoreValue(v))
                                        }
                                    })
                                })
                                put("updateTransforms", buildJsonArray {
                                    add(buildJsonObject {
                                        put("fieldPath", "u")
                                        put("setToServerValue", "REQUEST_TIME")
                                    })
                                })
                            })
                        }
                    })
                }.toString()
                Request.Builder()
                    .url("https://firestore.googleapis.com/v1/projects/$PROJECT_ID/databases/(default)/documents:commit")
                    .header("Authorization", "Bearer ${session.idToken}")
                    .post(commitBody.toRequestBody(JSON_MEDIA))
                    .build()
            }
            if (!ok) {
                throw IllegalStateException("Firestore batch ($collection): HTTP $code $text")
            }
        }
    }

    private fun parseFirestoreDocument(docObj: JsonObject): Map<String, Any?>? {
        val name = docObj["name"]?.jsonPrimitive?.contentOrNull ?: return null
        val docId = name.substringAfterLast("/")
        val fieldsObj = docObj["fields"] as? JsonObject ?: return null
        val out = mutableMapOf<String, Any?>("_docId" to docId)
        for ((k, v) in fieldsObj) {
            val vObj = v as? JsonObject ?: continue
            out[k] = fromFirestoreValue(vObj)
        }
        return out
    }

    private fun fromFirestoreValue(obj: JsonObject): Any? {
        if (obj.containsKey("nullValue")) return null
        obj["stringValue"]?.jsonPrimitive?.contentOrNull?.let { return it }
        obj["integerValue"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()?.let { return it }
        obj["doubleValue"]?.jsonPrimitive?.doubleOrNull?.let { return it }
        obj["booleanValue"]?.jsonPrimitive?.booleanOrNull?.let { return it }
        obj["timestampValue"]?.jsonPrimitive?.contentOrNull?.let { iso ->
            return runCatching {
                val inst = Instant.parse(iso)
                val ms = inst.toEpochMilli()
                // Advance 1ms if sub-millisecond nanos exist so next sync's GREATER_THAN(ms) won't re-fetch this doc
                if (inst.nano % 1_000_000 != 0) ms + 1L else ms
            }.getOrDefault(0L)
        }
        (obj["arrayValue"] as? JsonObject)?.let { arr ->
            val values = arr["values"] as? JsonArray ?: return emptyList<Any?>()
            return values.mapNotNull { (it as? JsonObject)?.let(::fromFirestoreValue) }
        }
        (obj["mapValue"] as? JsonObject)?.let { map ->
            val fields = map["fields"] as? JsonObject ?: return emptyMap<String, Any?>()
            val mapped = LinkedHashMap<String, Any?>(fields.size)
            for ((k, v) in fields) {
                val vObj = v as? JsonObject ?: continue
                mapped[k] = fromFirestoreValue(vObj)
            }
            return mapped
        }
        return null
    }

    private fun toFirestoreValue(v: Any?): JsonObject = when (v) {
        null -> buildJsonObject { put("nullValue", JsonNull) }
        is String -> buildJsonObject { put("stringValue", v) }
        is Boolean -> buildJsonObject { put("booleanValue", v) }
        is Int -> buildJsonObject { put("integerValue", v.toString()) }
        is Long -> buildJsonObject { put("integerValue", v.toString()) }
        is Double -> buildJsonObject { put("doubleValue", v) }
        is Float -> buildJsonObject { put("doubleValue", v.toDouble()) }
        is List<*> -> buildJsonObject {
            put("arrayValue", buildJsonObject {
                put("values", buildJsonArray {
                    for (item in v) add(toFirestoreValue(item))
                })
            })
        }
        is Map<*, *> -> buildJsonObject {
            put("mapValue", buildJsonObject {
                put("fields", buildJsonObject {
                    for ((mk, mv) in v) {
                        if (mk != null) put(mk.toString(), toFirestoreValue(mv))
                    }
                })
            })
        }
        is JsonElement -> toFirestoreValueFromJson(v)
        else -> buildJsonObject { put("stringValue", v.toString()) }
    }

    private fun toFirestoreValueFromJson(el: JsonElement): JsonObject = when (el) {
        is JsonNull -> buildJsonObject { put("nullValue", JsonNull) }
        is JsonPrimitive -> when {
            el.isString -> buildJsonObject { put("stringValue", el.content) }
            el.booleanOrNull != null -> buildJsonObject { put("booleanValue", el.booleanOrNull!!) }
            el.longOrNull != null -> buildJsonObject { put("integerValue", el.longOrNull!!.toString()) }
            el.doubleOrNull != null -> buildJsonObject { put("doubleValue", el.doubleOrNull!!) }
            else -> buildJsonObject { put("stringValue", el.content) }
        }
        is JsonArray -> buildJsonObject {
            put("arrayValue", buildJsonObject {
                put("values", buildJsonArray { el.forEach { add(toFirestoreValueFromJson(it)) } })
            })
        }
        is JsonObject -> buildJsonObject {
            put("mapValue", buildJsonObject {
                put("fields", buildJsonObject {
                    el.forEach { (k, v) -> put(k, toFirestoreValueFromJson(v)) }
                })
            })
        }
    }

    private fun mapAuthError(raw: String): String {
        val code = runCatching {
            val root = json.parseToJsonElement(raw) as? JsonObject
            val err = root?.get("error") as? JsonObject
            err?.get("message")?.jsonPrimitive?.contentOrNull
        }.getOrNull() ?: raw
        return when {
            code.contains("INVALID_LOGIN_CREDENTIALS") || code.contains("INVALID_PASSWORD") ->
                "Email o password sbagliate"
            code.contains("EMAIL_NOT_FOUND") -> "Nessun account con questa email"
            code.contains("EMAIL_EXISTS") -> "Esiste già un account con questa email: usa \"Entra\""
            code.contains("WEAK_PASSWORD") -> "Password troppo corta (almeno 6 caratteri)"
            code.contains("INVALID_EMAIL") -> "Email non valida"
            code.contains("TOO_MANY_ATTEMPTS") -> "Troppi tentativi, riprova tra poco"
            else -> "Errore autenticazione: $code"
        }
    }
}
