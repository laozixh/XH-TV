package com.acplus.tv.ui.policy

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import com.acplus.tv.policy.PolicyModeCoordinator
import com.planyourtv.policy.PolicyMode
import com.planyourtv.policy.PolicyRuntime
import com.planyourtv.runtime.FamilyHub
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * The child-media subject key the wallpaper and music composables re-read on.
 *
 * The product mode comes from the coordinator's published state, which keeps reporting CLOUD
 * while the hosted rule guard runs the local engine — the runtime's own state must not flip the
 * subject namespace. CLOUD keys on the garden member id, everything else keys on the local
 * roster id, matching [com.acplus.tv.policy.media.PolicyVideoLibrary]'s subject provider. The
 * two namespaces are deliberately disjoint, so a member switch in either mode re-resolves the
 * selections while the other mode's keys are never read.
 */
@Composable
internal fun rememberPolicyMediaSubjectKey(): String {
    val policyMode by PolicyModeCoordinator.state
        .map { it.mode }
        .distinctUntilChanged()
        .collectAsState(initial = PolicyModeCoordinator.mode)
    val cloudMemberFlow = remember(policyMode) {
        if (policyMode == PolicyMode.CLOUD) {
            // The runtime state changes every second during a session; only a member change
            // may re-key the wallpaper.
            PolicyRuntime.state.map { it.cloudActiveMemberId }.distinctUntilChanged()
        } else {
            flowOf<Long?>(null)
        }
    }
    val cloudMemberId by cloudMemberFlow.collectAsState(
        initial = if (policyMode == PolicyMode.CLOUD) {
            PolicyRuntime.state.value.cloudActiveMemberId
        } else {
            null
        },
    )
    val family by FamilyHub.state.collectAsState()
    val activeUserId = if (policyMode == PolicyMode.CLOUD) null else family.activeUserId
    return remember(policyMode, cloudMemberId, activeUserId) {
        when {
            policyMode == PolicyMode.CLOUD ->
                cloudMemberId?.takeIf { it > 0L }?.let { "cloud:$it" } ?: "cloud:"
            else ->
                activeUserId?.takeIf { it.isNotBlank() }?.let { "local:$it" } ?: "local:"
        }
    }
}