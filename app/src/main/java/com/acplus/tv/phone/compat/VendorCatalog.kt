package com.acplus.tv.phone.compat

import android.content.res.AssetManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * The shipped vendor table read from `assets/phone-vendors.json`.
 *
 * This table is the only place vendor routes and flags are added; a new brand should not need a
 * Kotlin class. Parsing is strict on purpose: a typo that silently turned a route into "no
 * route" would be exactly the kind of quiet degradation the project forbids.
 */
class VendorCatalog private constructor(private val profiles: List<VendorProfile>) {
    val vendors: List<PhoneVendor> get() = profiles.map { it.vendor }

    /**
     * The profile owning this device, or GENERIC. Only entries with a non-empty match can win;
     * an unknown manufacturer/brand is never mapped to a nearby vendor.
     */
    fun profileFor(manufacturer: String?, brand: String?): VendorProfile =
        profiles.firstOrNull {
            it.vendor != PhoneVendor.GENERIC && it.match.matches(manufacturer, brand)
        } ?: generic

    fun profileFor(vendor: PhoneVendor): VendorProfile =
        profiles.firstOrNull { it.vendor == vendor }
            ?: throw IllegalArgumentException("Vendor ${vendor.id} is missing from the catalog")

    val generic: VendorProfile get() = profiles.first { it.vendor == PhoneVendor.GENERIC }

    companion object {
        const val ASSET_PATH = "phone-vendors.json"

        private val PROFILE_KEYS = setOf("id", "match", "routes", "flags", "manual", "powerSave")
        private val MATCH_KEYS = setOf("manufacturer", "brand")
        private val ROUTE_KEYS = setOf("action", "package", "component", "category")
        private val ROUTE_IDS = RouteKey.entries.map { it.id }.toSet()
        private val FLAG_KEYS = setOf("resetsAccessibilityOnBoot", "requiresBackgroundPopup")
        private val POWER_SAVE_KEYS = setOf(
            "support",
            "packages",
            "verifiedOn",
            "models",
            "reason",
            "manual",
        )

        fun load(assets: AssetManager, path: String = ASSET_PATH): VendorCatalog {
            val text = assets.open(path).bufferedReader(Charsets.UTF_8).use { it.readText() }
            return parse(text)
        }

        /** Parses and validates the catalog. Any inconsistency throws; nothing is defaulted. */
        fun parse(json: String): VendorCatalog {
            val root = runCatching { JSONObject(json) }.getOrElse { cause ->
                throw IllegalArgumentException(
                    "phone-vendors.json is not valid JSON: ${cause.message}",
                    cause,
                )
            }
            root.rejectUnknownKeys("vendor catalog", setOf("vendors"))
            val array = root.optJSONArray("vendors")
                ?: throw IllegalArgumentException("phone-vendors.json has no vendors array")
            val profiles = ArrayList<VendorProfile>(array.length())
            val seen = HashSet<PhoneVendor>()
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index)
                    ?: throw IllegalArgumentException("vendors[$index] is not an object")
                val profile = parseProfile(item, index)
                if (!seen.add(profile.vendor)) {
                    throw IllegalArgumentException(
                        "vendors[$index] duplicates vendor ${profile.vendor.id}",
                    )
                }
                profiles.add(profile)
            }
            if (PhoneVendor.GENERIC !in seen) {
                throw IllegalArgumentException("phone-vendors.json must contain the generic profile")
            }
            return VendorCatalog(profiles)
        }

        private fun parseProfile(item: JSONObject, index: Int): VendorProfile {
            item.rejectUnknownKeys("vendors[$index]", PROFILE_KEYS)
            val id = item.optString("id", "").trim()
            val vendor = PhoneVendor.fromId(id)
                ?: throw IllegalArgumentException("vendors[$index] has unknown id '$id'")
            val matchJson = item.optJSONObject("match")
                ?: throw IllegalArgumentException("vendors[$index] has no match object")
            matchJson.rejectUnknownKeys("vendors[$index].match", MATCH_KEYS)
            val manufacturers = matchJson.requireStringSet("manufacturer", "vendors[$index].match")
            val brands = matchJson.requireStringSet("brand", "vendors[$index].match")
            if (vendor == PhoneVendor.GENERIC && (manufacturers.isNotEmpty() || brands.isNotEmpty())) {
                throw IllegalArgumentException("the generic profile must not match any device")
            }
            return VendorProfile(
                vendor = vendor,
                match = VendorMatch(manufacturers, brands),
                routes = parseRoutes(item.optJSONObject("routes"), index),
                flags = parseFlags(item.optJSONObject("flags"), index),
                manualSteps = parseManual(item.optJSONArray("manual"), index),
                powerSave = parsePowerSave(item.optJSONObject("powerSave"), index),
            )
        }

        private fun parseRoutes(json: JSONObject?, index: Int): Map<RouteKey, VendorRoute> {
            if (json == null) return emptyMap()
            json.rejectUnknownKeys("vendors[$index].routes", ROUTE_IDS)
            val routes = LinkedHashMap<RouteKey, VendorRoute>()
            val keys = json.keys()
            while (keys.hasNext()) {
                val keyText = keys.next()
                val key = RouteKey.fromId(keyText)
                    ?: throw IllegalArgumentException(
                        "vendors[$index].routes has unknown key '$keyText'",
                    )
                val routeJson = json.optJSONObject(keyText)
                    ?: throw IllegalArgumentException(
                        "vendors[$index].routes.$keyText is not an object",
                    )
                routeJson.rejectUnknownKeys("vendors[$index].routes.$keyText", ROUTE_KEYS)
                val action = routeJson.optString("action", "").trim()
                val component = routeJson.optString("component", "").trim()
                if (action.isEmpty() && component.isEmpty()) {
                    throw IllegalArgumentException(
                        "vendors[$index].routes.$keyText needs action or component",
                    )
                }
                if (component.isNotEmpty()) {
                    if (routeJson.has("package")) {
                        throw IllegalArgumentException(
                            "vendors[$index].routes.$keyText.package is not valid with component",
                        )
                    }
                    // Pure string validation: the catalog also parses in local unit tests, where
                    // framework methods are stubs. The probe re-parses at runtime with
                    // ComponentName and reports the route unavailable if it fails there.
                    val slash = component.indexOf('/')
                    if (slash <= 0 || slash == component.length - 1 ||
                        component.indexOf('/', slash + 1) >= 0
                    ) {
                        throw IllegalArgumentException(
                            "vendors[$index].routes.$keyText.component is not package/class",
                        )
                    }
                }
                val packageName = if (routeJson.has("package")) {
                    val raw = routeJson.opt("package")
                    if (raw !is String || raw.trim().isEmpty()) {
                        throw IllegalArgumentException(
                            "vendors[$index].routes.$keyText.package must be a non-empty string",
                        )
                    }
                    raw.trim()
                } else {
                    null
                }
                val category = routeJson.optionalNonEmptyString(
                    "category",
                    "vendors[$index].routes.$keyText",
                )
                if (category != null && action.isEmpty()) {
                    throw IllegalArgumentException(
                        "vendors[$index].routes.$keyText.category is only valid with action",
                    )
                }
                routes[key] = VendorRoute(
                    action = action.ifEmpty { null },
                    packageName = packageName,
                    component = component.ifEmpty { null },
                    category = category,
                )
            }
            return routes
        }

        private fun parseFlags(json: JSONObject?, index: Int): VendorFlags {
            if (json == null) return VendorFlags()
            json.rejectUnknownKeys("vendors[$index].flags", FLAG_KEYS)
            var resetsAccessibilityOnBoot: Boolean? = null
            var requiresBackgroundPopup: Boolean? = null
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val raw = json.opt(key)
                if (raw !is Boolean) {
                    throw IllegalArgumentException(
                        "vendors[$index].flags.$key must be true or false",
                    )
                }
                when (key) {
                    "resetsAccessibilityOnBoot" -> resetsAccessibilityOnBoot = raw
                    "requiresBackgroundPopup" -> requiresBackgroundPopup = raw
                    else -> throw IllegalArgumentException(
                        "vendors[$index].flags has unknown key '$key'",
                    )
                }
            }
            return VendorFlags(resetsAccessibilityOnBoot, requiresBackgroundPopup)
        }

        private fun parsePowerSave(json: JSONObject?, index: Int): VendorPowerSave {
            val context = "vendors[$index].powerSave"
            val item = json ?: throw IllegalArgumentException("$context must be an object")
            item.rejectUnknownKeys(context, POWER_SAVE_KEYS)
            val supportText = item.requireNonEmptyString("support", context)
            val support = PowerSaveSupport.fromId(supportText)
                ?: throw IllegalArgumentException(
                    "$context.support has unknown value '$supportText'",
                )
            val packages = item.requireStringList("packages", context)
            val verifiedOn = item.requireStringList("verifiedOn", context)
            val models = parseStringList(item.optJSONArray("models"), "$context.models")
            val reason = item.optionalNonEmptyString("reason", context)
            val manual = parseStringList(item.optJSONArray("manual"), "$context.manual")

            when (support) {
                PowerSaveSupport.UNSUPPORTED -> {
                    if (packages.isNotEmpty()) {
                        throw IllegalArgumentException(
                            "$context.packages must be empty for unsupported",
                        )
                    }
                    if (verifiedOn.isNotEmpty()) {
                        throw IllegalArgumentException(
                            "$context.verifiedOn must be empty for unsupported",
                        )
                    }
                    if (models.isNotEmpty()) {
                        throw IllegalArgumentException(
                            "$context.models must be empty for unsupported",
                        )
                    }
                    if (reason == null) {
                        throw IllegalArgumentException(
                            "$context.reason is required for unsupported",
                        )
                    }
                }
                PowerSaveSupport.CANDIDATE -> {
                    if (packages.isEmpty()) {
                        throw IllegalArgumentException(
                            "$context.packages is required for candidate",
                        )
                    }
                    if (models.isNotEmpty()) {
                        throw IllegalArgumentException(
                            "$context.models must be empty for candidate",
                        )
                    }
                    if (reason == null) {
                        throw IllegalArgumentException(
                            "$context.reason is required for candidate",
                        )
                    }
                }
                PowerSaveSupport.VERIFIED -> {
                    if (packages.isEmpty()) {
                        throw IllegalArgumentException(
                            "$context.packages is required for verified",
                        )
                    }
                    if (verifiedOn.isEmpty()) {
                        throw IllegalArgumentException(
                            "$context.verifiedOn is required for verified",
                        )
                    }
                    if (models.isEmpty()) {
                        throw IllegalArgumentException(
                            "$context.models is required for verified",
                        )
                    }
                }
            }
            return VendorPowerSave(
                support = support,
                packages = packages,
                verifiedOn = verifiedOn,
                models = models,
                reason = reason,
                manualSteps = manual,
            )
        }

        private fun parseManual(json: JSONArray?, index: Int): List<String> =
            parseStringList(json, "vendors[$index].manual")

        private fun parseStringList(json: JSONArray?, context: String): List<String> {
            if (json == null) return emptyList()
            val values = ArrayList<String>(json.length())
            val seen = HashSet<String>()
            for (index in 0 until json.length()) {
                val raw = json.opt(index)
                if (raw !is String || raw.trim().isEmpty()) {
                    throw IllegalArgumentException(
                        "$context[$index] must be a non-empty string",
                    )
                }
                val value = raw.trim()
                if (!seen.add(value)) {
                    throw IllegalArgumentException("$context repeats '$value'")
                }
                values.add(value)
            }
            return values
        }

        private fun JSONObject.requireStringList(key: String, context: String): List<String> {
            val array = optJSONArray(key)
                ?: throw IllegalArgumentException("$context.$key must be an array")
            return parseStringList(array, "$context.$key")
        }

        private fun JSONObject.requireNonEmptyString(key: String, context: String): String {
            val raw = opt(key)
            if (raw !is String || raw.trim().isEmpty()) {
                throw IllegalArgumentException("$context.$key must be a non-empty string")
            }
            return raw.trim()
        }

        private fun JSONObject.optionalNonEmptyString(key: String, context: String): String? {
            if (!has(key)) return null
            val raw = opt(key)
            if (raw !is String || raw.trim().isEmpty()) {
                throw IllegalArgumentException("$context.$key must be a non-empty string")
            }
            return raw.trim()
        }

        private fun JSONObject.requireStringSet(key: String, context: String): Set<String> {
            val array = optJSONArray(key)
                ?: throw IllegalArgumentException("$context.$key must be an array")
            val values = LinkedHashSet<String>()
            for (index in 0 until array.length()) {
                val raw = array.opt(index)
                if (raw !is String || raw.trim().isEmpty()) {
                    throw IllegalArgumentException(
                        "$context.$key[$index] must be a non-empty string",
                    )
                }
                val value = raw.trim().lowercase()
                if (!values.add(value)) {
                    throw IllegalArgumentException("$context.$key repeats '$value'")
                }
            }
            return values
        }

        private fun JSONObject.rejectUnknownKeys(context: String, allowed: Set<String>) {
            val unknown = keys().asSequence().filterNot { it in allowed }.toList()
            if (unknown.isNotEmpty()) {
                throw IllegalArgumentException(
                    "$context has unknown keys: ${unknown.joinToString()}",
                )
            }
        }
    }
}