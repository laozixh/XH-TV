package com.acplus.tv.owner

/** One line of feedback shown below the account card on the uninstall-protection page. */
data class UninstallProtectionNote(val text: String, val warning: Boolean)

/**
 * Everything the uninstall-protection page draws. It intentionally contains only the three
 * account types and the protection status; account enumeration details stay on the system pages.
 */
data class UninstallProtectionUiState(
    val snapshot: OwnerStatus.Snapshot? = null,
    val checking: Boolean = true,
    val busy: Boolean = false,
    val removalUnsupported: Boolean = false,
    val note: UninstallProtectionNote? = null,
)