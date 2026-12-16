package com.acplus.tv.phone.compat

/**
 * Vendors that may carry a dedicated profile in `phone-vendors.json`.
 *
 * A device is only assigned one of these when the catalog actually matches its manufacturer or
 * brand. An unrecognised device stays [GENERIC] and is probed route by route; it is never mapped
 * to a nearby vendor (feasibility §4.3, no failback).
 */
enum class PhoneVendor(val id: String) {
    XIAOMI("xiaomi"),
    HONOR("honor"),
    HUAWEI("huawei"),
    OPPO("oppo"),
    VIVO("vivo"),
    LENOVO("lenovo"),
    SAMSUNG("samsung"),
    GENERIC("generic");

    companion object {
        /** Null for an id the app does not know; the catalog treats that as a data error. */
        fun fromId(id: String): PhoneVendor? = entries.firstOrNull { it.id == id }
    }
}