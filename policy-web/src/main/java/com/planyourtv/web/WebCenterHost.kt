package com.planyourtv.web

import android.content.Context
import com.planyourtv.policy.FamilyMember
import com.planyourtv.policy.PolicyMode
import com.planyourtv.policy.SwitchProtection
import com.planyourtv.policy.SwitchResult
import org.json.JSONObject

/**
 * Shell-provided dependencies of the shared parent-center projection and writes.
 *
 * Everything that still belongs to one product shell — the mode coordinator, the quiz
 * provisioning, the device settings stores, the avatar artwork and the TV-only media/update
 * projections — is reachable through this interface. The shared code owns authorization,
 * validation and the web contract; the shell only supplies the current state and performs the
 * requested write.
 */
interface WebCenterHost {
    /** APP filing number shown by the page; empty when the build has none. */
    fun appRecordNumber(): String

    /** Remaining parent-proof time in milliseconds. */
    fun parentProofRemainingMs(): Long

    fun isDefaultPin(): Boolean

    fun needsLocalPinSetup(): Boolean

    fun completeLocalSetup(pin: String): String?

    fun sharedParentPin(): String?

    fun changePin(oldPin: String, newPin: String): Boolean

    suspend fun requestModeSwitch(
        target: PolicyMode,
        pin: String,
        invalidateWeb: Boolean,
    ): SwitchResult

    /** Clears every quiz credential bound to the old parent PIN. */
    fun onParentPinReset()

    /** Invalidates quiz-admin web sessions after a credential change. */
    fun invalidateQuizWebSession(reason: String)

    fun sourceEntriesVisible(): Boolean

    fun setSourceEntriesVisible(visible: Boolean): Boolean

    fun systemEntriesVisible(): Boolean

    fun setSystemEntriesVisible(visible: Boolean): Boolean

    fun quizEntryVisible(): Boolean

    suspend fun setQuizEntryVisible(visible: Boolean)

    fun switchProtection(): SwitchProtection

    fun switchProtectionMigrated(): Boolean

    fun setSwitchProtection(policy: SwitchProtection): Boolean

    /** Pre-migration device-wide fallback while the per-member flags are still authoritative. */
    fun memberSwitchLegacyFallbackActive(): Boolean

    fun setUserConfigPinRequired(required: Boolean): Boolean

    fun defaultAvatarPreset(): String

    /** Whether the preset name maps to a bundled portrait. */
    fun resolveAvatarPreset(preset: String): Boolean

    fun deleteAllMemberAvatars(context: Context, familyId: String, userId: String)

    fun deleteMemberAvatar(context: Context, member: FamilyMember)

    /** Creates the member's clean local quiz document. */
    fun provisionMemberDocument(userId: String)

    /**
     * Whether this shell has the TV desktop surfaces a page row can reach (device status,
     * source/system entries, aerial entry, member switching). A shell without them says
     * false so the shared page hides those rows; the default keeps every existing TV shell
     * rendering exactly as before.
     */
    fun tvDesktopSurfacesSupported(): Boolean = true

    /**
     * Which product shell rendered this page: `"tv"` or `"phone"`. Shared copy picks its
     * wording from it; a missing value means an older snapshot, which was always a TV.
     */
    fun deviceKind(): String = "tv"

    /**
     * TV-only fields of the snapshot: `autoUpdate`, `update`, `introVideo` and `media`.
     * A shell without those surfaces returns an empty object.
     */
    fun centerExtras(context: Context): JSONObject
}