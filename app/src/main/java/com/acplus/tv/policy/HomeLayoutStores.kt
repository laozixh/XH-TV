package com.acplus.tv.policy

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.util.Log
import com.acplus.tv.ProductTraits
import com.acplus.tv.apps.LayoutStore
import com.planyourtv.policy.GuardStatus
import com.planyourtv.policy.PolicyMode
import com.planyourtv.runtime.FamilyHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Which child-mode environment the launcher's layout belongs to.
 *
 * [Admin] is the owner's Home: no policy, or the parent's temporary exit. [Child] is one member
 * of the active policy environment. The two never share a LayoutStore, and two Child scopes never
 * share one either.
 */
internal sealed interface LayoutScope {
    data object Admin : LayoutScope

    /** [key] is "cloud:<memberId>" or "local:<userId>". */
    data class Child(val key: String) : LayoutScope
}

/**
 * The layout scope the policy state names right now. A child environment whose member identity
 * has not arrived yet gets an explicit "cloud:" / "local:" partition: it must never fall back to
 * the owner's layout, and the blank key is visible in logs instead of silently borrowing another
 * member's arrangement.
 */
internal fun resolveLayoutScope(
    loaded: Boolean,
    mode: PolicyMode,
    guard: GuardStatus,
    cloudMemberId: Long?,
    localUserId: String,
): LayoutScope {
    if (!loaded || mode == PolicyMode.NONE || guard == GuardStatus.PARENT_OVERRIDE) {
        return LayoutScope.Admin
    }
    return when (mode) {
        PolicyMode.CLOUD -> LayoutScope.Child(
            "cloud:" + (cloudMemberId?.takeIf { it > 0L } ?: ""),
        )
        else -> LayoutScope.Child("local:" + localUserId.trim())
    }
}

/**
 * The active/pending pair that makes a scope switch atomic with Home's next arrangement.
 *
 * [pending] follows the policy state, but [active] changes only in [commit], which the launcher
 * calls at the start of its arrange step. Until then every read and write keeps using the store
 * of the layout still on screen, so an action that started in the old environment cannot land in
 * the new member's layout.
 */
internal class LayoutScopeState(initial: LayoutScope) {
    var active: LayoutScope = initial
        private set

    var pending: LayoutScope = initial
        private set

    /** Returns true when the next arrangement must be requested. */
    fun setPending(scope: LayoutScope): Boolean {
        if (scope == pending) return false
        pending = scope
        return true
    }

    /** Returns true when the active store changed and Compose must re-read it. */
    fun commit(): Boolean {
        if (pending == active) return false
        active = pending
        return true
    }
}

/**
 * A Context that gives every SharedPreferences name its own prefix.
 *
 * Aerial's LayoutStore takes a Context and reads its one "layout" file through
 * `getSharedPreferences`. Handing it this wrapper is how the product keeps one LayoutStore per
 * environment without editing LayoutStore, which the Aerial merge gate keeps untouched. The
 * prefix is applied to every name so a future upstream LayoutStore key stays scoped too.
 */
internal class ScopedPrefsContext(
    base: Context,
    private val prefix: String,
) : ContextWrapper(base.applicationContext) {
    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
        super.getSharedPreferences(prefix + name, mode)
}

/**
 * The layout data plane: the owner's unchanged "layout" file plus one child store per member.
 *
 * Aerial's HomeViewModel asks [store] for the store to use. The policy scope observer only moves
 * [LayoutScopeState.pending]; the launcher commits it while arranging, so the store, `vm.apps`
 * and the phone page's layout switch together. The Aerial side is two thin calls in
 * HomeViewModel, checked by tools/check_upstream_merge.sh.
 */
internal object HomeLayoutStores {
    private const val TAG = "HomeLayoutStores"

    private var appContext: Context? = null
    private var scopes: LayoutScopeState? = null
    private var observer: Job? = null
    private var adminStore: LayoutStore? = null
    private val childStores = HashMap<String, LayoutStore>()
    private val missingIdentityReported = HashSet<String>()

    private val _activeScope = MutableStateFlow<LayoutScope>(LayoutScope.Admin)

    /** The scope whose layout is on screen; the child desktop re-keys its port on this. */
    val activeScope: StateFlow<LayoutScope> = _activeScope.asStateFlow()

    fun install(context: Context) {
        if (appContext != null) return
        val application = context.applicationContext
        appContext = application
        val initial = currentScope()
        scopes = LayoutScopeState(initial)
        _activeScope.value = initial
        observer = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob()).launch {
            combine(
                PolicyModeCoordinator.state,
                FamilyHub.state,
            ) { _, _ -> currentScope() }
                .distinctUntilChanged()
                .collect { next ->
                    val state = scopes ?: return@collect
                    if (state.setPending(next)) {
                        // The launcher's existing revision collector reloads Home; its arrange
                        // step commits the pending scope with the new layout.
                        PolicyModeCoordinator.requestHomeReload()
                    }
                }
        }
    }

    fun store(application: Application): LayoutStore {
        if (appContext == null) install(application.applicationContext)
        val context = application.applicationContext
        return when (val scope = scopes?.active ?: LayoutScope.Admin) {
            LayoutScope.Admin -> adminStore ?: LayoutStore(
                context,
                dissolveLoneFolder = ProductTraits.isPhone,
            ).also { adminStore = it }

            is LayoutScope.Child -> childStores.getOrPut(scope.key) {
                reportMissingIdentity(scope.key)
                LayoutStore(
                    ScopedPrefsContext(context, childPrefix(scope.key)),
                    dissolveLoneFolder = ProductTraits.isPhone,
                )
            }
        }
    }

    /** Called by HomeViewModel at the start of its arrange step, on the main thread. */
    fun commit() {
        val state = scopes ?: return
        if (state.commit()) _activeScope.value = state.active
    }

    /** "cloud:<id>" / "local:<id>" while a child layout is on screen, null for the owner's. */
    fun activeKey(): String? = (scopes?.active as? LayoutScope.Child)?.key

    private fun currentScope(): LayoutScope {
        val state = PolicyModeCoordinator.state.value
        return resolveLayoutScope(
            loaded = state.loaded,
            mode = state.mode,
            guard = state.guardState,
            cloudMemberId = state.cloudActiveMemberId,
            localUserId = FamilyHub.state.value.activeUserId,
        )
    }

    private fun childPrefix(key: String): String {
        val safe = key.replace(UNSAFE_PREFS_CHARS, "_").take(64)
        return "child_${safe}_${Integer.toHexString(key.hashCode())}_"
    }

    private fun reportMissingIdentity(key: String) {
        if (!key.endsWith(':')) return
        if (!missingIdentityReported.add(key)) return
        Log.w(TAG, "child layout has no member identity yet; using explicit partition $key")
    }

    private val UNSAFE_PREFS_CHARS = Regex("[^A-Za-z0-9._-]")
}