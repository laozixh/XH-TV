package com.acplus.tv.policy

import android.content.Context
import androidx.annotation.DrawableRes
import com.acplus.tv.R
import com.planyourtv.policy.FamilyMember
import com.planyourtv.runtime.MemberAvatarStore
import java.io.InputStream

/**
 * TV shell wrapper around the shared [MemberAvatarStore].
 *
 * The upload/read/delete path lives in policy-runtime so the phone shell reuses the exact same
 * storage contract; only the built-in portrait drawables are shell-local.
 */
object FamilyAvatarStore {
    const val MAX_UPLOAD_BYTES = MemberAvatarStore.MAX_UPLOAD_BYTES

    /** Built-in family portraits; both Web and TV share these IDs. */
    const val DEFAULT_PRESET = MemberAvatarStore.DEFAULT_PRESET
    val PRESETS: Set<String> = MemberAvatarStore.PRESETS

    /** Returns the canonical portrait ID, or null for an unknown value. */
    fun resolvePreset(preset: String?): String? = MemberAvatarStore.resolvePreset(preset)

    fun canonicalPreset(preset: String?): String = MemberAvatarStore.canonicalPreset(preset)

    @DrawableRes
    fun presetDrawable(preset: String?): Int = when (canonicalPreset(preset)) {
        "dad" -> R.drawable.family_avatar_dad
        "mom" -> R.drawable.family_avatar_mom
        "grandpa" -> R.drawable.family_avatar_grandpa
        "grandma" -> R.drawable.family_avatar_grandma
        "girl" -> R.drawable.family_avatar_girl
        else -> R.drawable.family_avatar_boy
    }

    /** Serves the same bundled bytes to the TV and the parent-center Web page. */
    fun presetBytes(context: Context, preset: String?): ByteArray? =
        runCatching {
            context.resources.openRawResource(presetDrawable(preset)).use { it.readBytes() }
        }.getOrNull()

    sealed interface ReceiveResult {
        data class Ok(val relativePath: String) : ReceiveResult

        data class Rejected(val code: String) : ReceiveResult
    }

    fun receive(
        context: Context,
        familyId: String,
        userId: String,
        input: InputStream,
        declaredLength: Long,
        now: Long = System.currentTimeMillis(),
    ): ReceiveResult = when (
        val result = MemberAvatarStore.receive(
            context = context,
            familyId = familyId,
            userId = userId,
            input = input,
            declaredLength = declaredLength,
            now = now,
        )
    ) {
        is MemberAvatarStore.ReceiveResult.Ok -> ReceiveResult.Ok(result.relativePath)
        is MemberAvatarStore.ReceiveResult.Rejected -> ReceiveResult.Rejected(result.code)
    }

    fun read(context: Context, member: FamilyMember): ByteArray? =
        MemberAvatarStore.read(context, member)

    fun deleteForMember(context: Context, member: FamilyMember): Boolean =
        MemberAvatarStore.deleteForMember(context, member)

    fun deleteAllForMember(context: Context, familyId: String, userId: String): Boolean =
        MemberAvatarStore.deleteAllForMember(context, familyId, userId)
}