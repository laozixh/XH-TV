package com.acplus.tv.policy

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.planyourtv.log.TvLog
import com.planyourtv.policy.PolicyRuntime
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Voice-assistant policy loaded from `assets/assistant_packages.tsv`.
 *
 * The TV app cannot disable another package: it is neither privileged nor Device Owner. The PC
 * provisioning script (`tools/policy-assistant.sh`) performs `pm disable-user` / uninstall over
 * ADB. This object is the read-only half: it reports which policy row applies to this device and
 * feeds the always-on package blocklist used by [PolicyRuntime] while the child is on the TV.
 *
 * The TSV is the single source of truth. Do not add package names here or in AGENTS.md; add a
 * verified row to the asset (and evidence in the policy docs) instead.
 */
object PolicyAssistant {
    const val ASSET = "assistant_packages.tsv"
    private const val TAG = "PolicyAssistant"

    enum class Action(val wire: String) {
        DISABLE("disable"),
        UNINSTALL("uninstall"),
        GUARD("guard"),
        KEEP("keep"),
        DETECT("detect"),
    }

    enum class Verified(val wire: String) {
        OWN("own"),
        UPSTREAM("upstream"),
        NO("no"),
    }

    enum class Restore(val wire: String) {
        ENABLE("enable"),
        INSTALL_EXISTING("install-existing"),
        GUARD("guard"),
        MANUAL("manual"),
        NONE("none"),
    }

    data class Row(
        val brandPatterns: List<String>,
        val modelPatterns: List<String>,
        val sdkMin: Int?,
        val sdkMax: Int?,
        val packageName: String,
        val role: String,
        val action: Action,
        val verified: Verified,
        val restore: Restore,
        val post: String,
        val evidence: String,
        val note: String,
        val line: Int,
    )

    data class Match(val row: Row, val specificity: Int)

    data class Policy(
        val brand: String,
        val model: String,
        val sdk: Int,
        val rows: List<Match>,
    )

    @Volatile
    private var cached: Policy? = null

    @Volatile
    private var error: String = ""

    /**
     * Loads the table and publishes the always-on blocklist. Idempotent. A broken asset is
     * reported through [status] and the product logs; it does not crash the desktop.
     */
    fun install(context: Context) {
        try {
            val policy = load(context.applicationContext)
            cached = policy
            error = ""
            val blocked = blockedPackages(policy)
            PolicyRuntime.setProductBlocklist(blocked)
            TvLog.event(
                TAG,
                "assistant.policy",
                "brand" to policy.brand,
                "model" to policy.model,
                "sdk" to policy.sdk,
                "matches" to policy.rows.size,
                "blocked" to blocked.size,
            )
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
            TvLog.e(TAG, "assistant policy load failed", e)
        }
    }

    /** Read-only parent-center status. Never guesses a package or an install state. */
    fun status(context: Context): JSONObject {
        val result = JSONObject().put("asset", ASSET)
        val policy = cached
        if (policy == null) {
            return result.put("error", error.ifBlank { "policy not loaded" })
        }
        result
            .put("brand", policy.brand)
            .put("model", policy.model)
            .put("sdk", policy.sdk)
        if (error.isNotBlank()) result.put("error", error)
        val items = JSONArray()
        policy.rows.forEach { match ->
            val row = match.row
            items.put(
                JSONObject()
                    .put("package", row.packageName)
                    .put("state", packageState(context, row.packageName))
                    .put("action", row.action.wire)
                    .put("role", row.role)
                    .put("verified", row.verified.wire)
                    .put("restore", row.restore.wire)
                    .put("evidence", row.evidence)
                    .put("note", row.note),
            )
        }
        result.put("items", items)
        val blocked = blockedPackages(policy)
        val blockedJson = JSONArray()
        blocked.forEach { blockedJson.put(it) }
        result.put("blocked", blockedJson)
        return result
    }

    /**
     * Packages that must stay out of the child launcher and be pulled back when they surface.
     * Only rows whose ADB action is a real suppression and whose evidence is verified are
     * eligible; `detect`/`keep` rows are deliberately ignored.
     */
    internal fun blockedPackages(policy: Policy): Set<String> =
        policy.rows.asSequence()
            .map { it.row }
            .filter { it.verified != Verified.NO }
            .filter {
                it.action == Action.DISABLE ||
                    it.action == Action.UNINSTALL ||
                    it.action == Action.GUARD
            }
            .map { it.packageName }
            .toSet()

    private fun load(context: Context): Policy {
        val text = context.assets.open(ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }
        val rows = parseTable(text)
        return match(
            rows = rows,
            brand = Build.BRAND.orEmpty(),
            model = Build.MODEL.orEmpty(),
            sdk = Build.VERSION.SDK_INT,
        )
    }

    internal fun parseTable(text: String): List<Row> {
        val rows = ArrayList<Row>()
        val seen = HashSet<String>()
        text.lineSequence().forEachIndexed { index, raw ->
            val line = raw.trimEnd('\r')
            if (line.isBlank() || line.trimStart().startsWith("#")) return@forEachIndexed
            val fields = line.split('\t')
            val lineNumber = index + 1
            require(fields.size == 12) {
                "line $lineNumber: expected 12 columns, got ${fields.size}"
            }
            require(fields[0].isNotBlank() && fields[1].isNotBlank()) {
                "line $lineNumber: brand/models is empty"
            }
            require(PACKAGE_RE.matches(fields[4])) {
                "line $lineNumber: invalid package '${fields[4]}'"
            }
            require(fields[5] in ROLES) { "line $lineNumber: invalid role '${fields[5]}'" }
            require(fields[10].isNotBlank()) { "line $lineNumber: evidence is empty" }
            require(fields[11].isNotBlank()) { "line $lineNumber: note is empty" }

            val action = actionOf(fields[6], lineNumber)
            val verified = verifiedOf(fields[7], lineNumber)
            val restore = restoreOf(fields[8], lineNumber)
            require(!(verified == Verified.NO && action != Action.DETECT && action != Action.KEEP)) {
                "line $lineNumber: verified=no may only use detect/keep"
            }
            val sdkMin = sdkBound(fields[2], lineNumber, "sdk_min")
            val sdkMax = sdkBound(fields[3], lineNumber, "sdk_max")
            require(sdkMin == null || sdkMax == null || sdkMin <= sdkMax) {
                "line $lineNumber: sdk_min must not exceed sdk_max"
            }
            // A verified write action must name the tested model. A bare "*" row is how a
            // brand-wide guess would look, so reject it instead of silently applying it to
            // every firmware of that brand.
            if (verified != Verified.NO && action != Action.DETECT && action != Action.KEEP) {
                require(fields[1].any { it != '*' && it != '|' && !it.isWhitespace() }) {
                    "line $lineNumber: verified writes need a concrete model pattern"
                }
            }
            when (action) {
                Action.KEEP -> require(restore == Restore.NONE) {
                    "line $lineNumber: keep requires restore=none"
                }
                Action.GUARD -> require(restore == Restore.GUARD) {
                    "line $lineNumber: guard requires restore=guard"
                }
                Action.DISABLE -> require(restore == Restore.ENABLE || restore == Restore.MANUAL) {
                    "line $lineNumber: disable requires restore=enable/manual"
                }
                Action.UNINSTALL -> require(
                    restore == Restore.INSTALL_EXISTING || restore == Restore.MANUAL,
                ) { "line $lineNumber: uninstall requires restore=install-existing/manual" }
                Action.DETECT -> require(restore == Restore.MANUAL || restore == Restore.NONE) {
                    "line $lineNumber: detect requires restore=manual/none"
                }
            }

            val key = listOf(fields[0], fields[1], fields[2], fields[3], fields[4])
                .joinToString(" ")
            require(seen.add(key)) { "line $lineNumber: duplicate row for ${fields[4]}" }

            rows.add(
                Row(
                    brandPatterns = patterns(fields[0], lineNumber, "brand"),
                    modelPatterns = patterns(fields[1], lineNumber, "model"),
                    sdkMin = sdkMin,
                    sdkMax = sdkMax,
                    packageName = fields[4],
                    role = fields[5],
                    action = action,
                    verified = verified,
                    restore = restore,
                    post = fields[9],
                    evidence = fields[10],
                    note = fields[11],
                    line = lineNumber,
                ),
            )
        }
        require(rows.isNotEmpty()) { "policy table has no data rows" }
        return rows
    }

    internal fun match(rows: List<Row>, brand: String, model: String, sdk: Int): Policy {
        val brandLower = brand.lowercase(Locale.ROOT)
        val modelLower = model.lowercase(Locale.ROOT)
        val matches = ArrayList<Match>()
        rows.forEach { row ->
            if (row.brandPatterns.none { globMatches(it, brandLower) }) return@forEach
            var specificity = -1
            row.modelPatterns.forEach { pattern ->
                if (globMatches(pattern, modelLower)) {
                    specificity = maxOf(specificity, pattern.count { it != '*' })
                }
            }
            if (specificity < 0) return@forEach
            if (row.sdkMin != null && sdk < row.sdkMin) return@forEach
            if (row.sdkMax != null && sdk > row.sdkMax) return@forEach
            matches.add(Match(row, specificity))
        }
        matches.sortWith(
            compareBy<Match> { it.row.packageName }.thenByDescending { it.specificity },
        )
        // One row per package: the most specific model pattern wins over a wildcard row.
        return Policy(brand, model, sdk, matches.distinctBy { it.row.packageName })
    }

    private fun patterns(value: String, line: Int, name: String): List<String> {
        val result = value.split('|')
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
        require(result.isNotEmpty()) { "line $line: $name pattern is empty" }
        return result
    }

    private fun sdkBound(value: String, line: Int, name: String): Int? {
        if (value == "*") return null
        val number = value.toIntOrNull()
        require(number != null && number >= 0) {
            "line $line: $name must be * or a non-negative integer"
        }
        return number
    }

    private fun actionOf(value: String, line: Int): Action =
        Action.values().firstOrNull { it.wire == value }
            ?: throw IllegalArgumentException("line $line: unknown action '$value'")

    private fun verifiedOf(value: String, line: Int): Verified =
        Verified.values().firstOrNull { it.wire == value }
            ?: throw IllegalArgumentException("line $line: unknown verified '$value'")

    private fun restoreOf(value: String, line: Int): Restore =
        Restore.values().firstOrNull { it.wire == value }
            ?: throw IllegalArgumentException("line $line: unknown restore '$value'")

    private val globCache = HashMap<String, Regex>()

    private fun globMatches(pattern: String, value: String): Boolean {
        val regex = synchronized(globCache) {
            globCache.getOrPut(pattern) {
                Regex(
                    "^" + pattern.split("*").joinToString(".*") { Regex.escape(it) } + "$",
                    RegexOption.IGNORE_CASE,
                )
            }
        }
        return regex.matches(value)
    }

    private fun packageState(context: Context, packageName: String): String {
        val pm = context.packageManager
        val installed = runCatching { pm.getApplicationInfo(packageName, 0) }.getOrNull()
        if (installed != null) return if (installed.enabled) "enabled" else "disabled"
        @Suppress("DEPRECATION")
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            PackageManager.MATCH_UNINSTALLED_PACKAGES
        } else {
            PackageManager.GET_UNINSTALLED_PACKAGES
        }
        val any = runCatching { pm.getApplicationInfo(packageName, flags) }.getOrNull()
        return if (any != null) "uninstalled" else "absent"
    }

    private val PACKAGE_RE = Regex("^[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

    private val ROLES = setOf("assistant", "voice_ui", "speech_core", "wake", "shared_uid", "system")
}