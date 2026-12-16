package com.acplus.tv.policy

import com.planyourtv.quiz.*
import android.app.Application
import android.content.Context
import com.acplus.tv.apps.LayoutStore
import com.acplus.tv.policy.media.HostedMediaStore
import com.acplus.tv.policy.media.PolicyMediaSubject
import com.acplus.tv.policy.media.PolicyVideoLibrary
import com.acplus.tv.policy.esc.EscBackSetup
import com.acplus.tv.policy.web.KidsWallLibraryHost
import com.acplus.tv.policy.web.ParentWebCenter
import com.acplus.tv.quiz.TvQuizHost
import com.acplus.tv.BuildConfig
import com.acplus.tv.ProductTraits
import com.planyourtv.log.TvLog
import com.planyourtv.policy.PolicyRuntime
import com.planyourtv.policy.quiz.QuizUnitCatalog
import com.planyourtv.quiz.QuizQuestionCache
import com.planyourtv.quiz.QuizHostHolder
import com.planyourtv.quiz.QuizOwnershipMigration
import com.acplus.tv.quiz.QuizRecovery
import com.acplus.tv.quiz.QuizResultReporter
import com.planyourtv.quiz.QuizRuntime
import com.planyourtv.quiz.QuizSeedBank
import com.planyourtv.runtime.FamilyHub
import com.planyourtv.web.KidsWallAdmin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The only entry point Aerial needs. It starts the LOCAL/CLOUD coordinator and exposes the
 * parent-center overlay switch. Aerial imports only this object and one Control Center row.
 *
 * The community build is local-first: without a backend baked in, the remote adapter and MQTT
 * are not installed at all and the parent center hides the remote-management row.
 */
object PolicyProduct {
    val cloudEnabled: Boolean = BuildConfig.CLOUD_ENABLED

    private val _parentCenterVisible = MutableStateFlow(false)
    val parentCenterVisible: StateFlow<Boolean> = _parentCenterVisible.asStateFlow()

    private var appContext: Context? = null

    /**
     * The layout store for the environment currently on screen. Aerial's HomeViewModel reads it
     * through a getter, so the owner's Home and every child's Home use separate preferences
     * without a second launcher or an Aerial LayoutStore change.
     */
    fun layoutStore(app: Application): LayoutStore = HomeLayoutStores.store(app)

    /**
     * Commits the pending layout scope while Home arranges. Kept separate from [layoutStore] so
     * an in-flight action on the old layout can never write the next member's store.
     */
    fun commitLayoutScope() {
        HomeLayoutStores.commit()
    }

    fun install(context: Context) {
        appContext = context.applicationContext
        // The keyboard-Escape service is product-owned and knows nothing of Aerial's own code;
        // turn it on with the guard path instead of teaching Aerial files about it.
        EscBackSetup.ensure(context.applicationContext)
        // The shared quiz stores read the mode and the parent-page session through this seam;
        // install it before any quiz key is resolved.
        QuizHostHolder.install(TvQuizHost)
        // Structured logging is a debug/dev/preview aid. The official release and the
        // community build keep it off so field formatting and logcat writes cost nothing.
        TvLog.setEnabled(
            BuildConfig.DEBUG ||
                // A diagnostic release build (preview/pro with --diag) keeps the structured
                // trace available for field checks; ordinary official builds stay quiet.
                BuildConfig.DIAG ||
                // A temporary field-debug build (--debug-logs) keeps every product log on.
                BuildConfig.DEBUG_LOGS ||
                (BuildConfig.TV_API_BASE.isNotBlank() && !BuildConfig.OFFICIAL_BUILD),
        )
        // Voice cues are local policy feedback and must work without a backend too.
        PolicyVoicePlayer.install(context.applicationContext)
        // Read the source-entry display switch before Home builds its first list.
        SourceEntrySettings.install(context.applicationContext)
        // Read the parent desktop's wallpaper-sound switch before Home builds its first film.
        ParentWallpaperSoundSettings.install(context.applicationContext)
        // Read the system-entry/uninstall switch and resolve this brand's maker entries before
        // Home builds its first list.
        SystemEntrySettings.install(context.applicationContext)
        SystemEntryCatalog.install(context.applicationContext)
        // Read the old device-wide switch before the roster exists. Its value is migrated to
        // each member below; until that write succeeds it still guards upgraded devices.
        MemberSwitchAuth.install(context.applicationContext)
        // The device-wide switch policy is local-only. Install before the roster exists; its
        // one-time migration runs below once active members are available.
        SwitchProtectionSettings.install(context.applicationContext)
        // Extra parent-PIN prompts inside the web user-configuration tab default on.
        UserConfigPinSettings.install(context.applicationContext)
        // The family roster must exist before any quiz key is resolved: the QCD, session and
        // question state are namespaced by the active child. FamilyHub initializes TvStore
        // itself; when it fails the quiz keeps its legacy single-user keys.
        val familyReady = FamilyHub.initialize(
            context.applicationContext,
            BuildConfig.VERSION_NAME,
        )
        // Wallpaper and quiz-intro selections are child-mode member settings, not device
        // settings. The product mode is the coordinator's (the runtime can read LOCAL while
        // the hosted rule guard is active), and the two modes use separate namespaces so a
        // local roster id and a garden member id can never share a selection.
        PolicyVideoLibrary.installSubjectScope {
            if (PolicyModeCoordinator.isCloud()) {
                PolicyMediaSubject.cloud(PolicyRuntime.state.value.cloudActiveMemberId)
            } else {
                PolicyMediaSubject.local(FamilyHub.state.value.activeUserId)
            }
        }
        // V50 hosted cache. The directory is separate from every local library; installing it
        // only removes interrupted downloads and over-budget member directories.
        if (cloudEnabled) HostedMediaStore.install(context.applicationContext)
        // The quiz engine reads only this cache. A failure here is logged by the
        // caller at first use (CACHE_UNAVAILABLE); it is never silently replaced.
        QuizQuestionCache.init(context.applicationContext)
        // Mixed sources include every drawable question kind. Read-aloud is
        // phone-only, so the TV shell excludes it from counts and draws while
        // every other (including future) kind stays in the mixed pool.
        QuizQuestionCache.setReadAloudDrawable(ProductTraits.isPhone)
        // Durable result outbox: finished rounds upload from SQLite in the background,
        // so a network drop only delays the record and never blocks local play.
        QuizResultReporter.start(context)
        // The shared content rows carry one child's answer state. Adopt the upgraded
        // single-child state, or repair a pointer/state mismatch, before recovery reads it.
        if (familyReady) {
            QuizQuestionCache.reconcileSubjectState(FamilyHub.state.value.activeUserId)
        }
        // Finish or import whatever the previous process left behind before
        // the lock screen reads the quiz entry. Recovery may import a pre-V41
        // READY session, so it must run before the one-time ownership split.
        QuizRecovery.reconcile()
        // Historical generated and imported rows were shared by the whole
        // family. The confirmed V41 decision gives them to the default member
        // ("大宝"); only the bundled seed rows stay public.
        if (familyReady) {
            QuizQuestionCache.migrateContentOwnership(FamilyHub.state.value.defaultUserId)
            // Siblings never inherit the pre-V41 global tags. Remove their
            // packages that reference those tags exactly once.
            QuizOwnershipMigration.reconcile()
            // A data-empty fresh install gets one editable parent example next to the default
            // child. Upgrades never enter this path; see FamilyDefaultSeed.
            FamilyDefaultSeed.install(context.applicationContext)
            // V48: the old device-wide switch becomes a per-member flag. Run once per boot
            // after the roster is ready so every existing member inherits the old protection.
            MemberSwitchAuth.migrateLegacyToMembers()
            // V57: collapse the per-member flags into one local device policy. This is
            // fail-closed: the old device-wide switch or any protected member keeps protection
            // on, and a waiver is inherited only when every protected member shared it exactly.
            val protectionMigrated = SwitchProtectionSettings.migrateFromMembers(
                members = FamilyHub.state.value.activeMembers,
                legacyFallbackRequired = MemberSwitchAuth.legacyFallbackActive(),
            )
            if (!protectionMigrated) {
                TvLog.w("PolicyProduct", "switch protection migration failed; keeping fallback")
            }
        }
        if (cloudEnabled) PolicyCloud.install(context)
        // One product-owned bring-home path for installs without a Home Guard.
        AerialHome.install(context.applicationContext)
        PolicyRuntime.attachFallbackHost(AerialHome.policyHost)
        PolicyAppInventory.start(context)
        PolicyModeCoordinator.start(
            context,
            debugPin = if (BuildConfig.DEBUG) "123456" else null,
        )
        // The launcher's layout is partitioned by the active child environment. Install after
        // the coordinator so the first store read already sees the saved policy state; the
        // observer only moves the pending scope until Home's arrange step commits it.
        HomeLayoutStores.install(context.applicationContext)
        // TV-only voice-assistant policy: feed the always-on assistant blocklist into the
        // runtime. The tablet/phone shell has no TV remote microphone path.
        if (!ProductTraits.isPhone) PolicyAssistant.install(context.applicationContext)
        // CloudMediaSync is intentionally not installed: kids wallpaper is configured from
        // the device-local personalization service and never downloads media through the
        // uniapp/cloud chain. The class stays for the old hosted cache and rollback only.
        // Stop media an app left playing once the lock desktop is in front.
        LockAudioGate.install(context.applicationContext)
        PolicyLockWatcher.install(context.applicationContext)
        ParentWebCenter.install(context.applicationContext)
        // The independent children-wallpaper service shares the phone-page server but not the
        // parent center: each QR scan opens a session bound to one child, and both LOCAL and
        // CLOUD modes edit that child's own namespaced selections.
        KidsWallAdmin.install(KidsWallLibraryHost)
        // Ship a usable local bank so the quiz works before an AI key or the
        // network exists. After the coordinator because the durable marker
        // lives in TvStore, which it initializes. The bundled set is now large
        // enough that parsing it on the main thread would delay Home, so import
        // once in the background; the quiz entry refreshes when it finishes.
        val appContext = context.applicationContext
        Thread({
            // Drop one-time legacy role values and stale media downloads. Role reads also
            // migrate on demand, so this thread never races the lock screen.
            runCatching { PolicyVideoLibrary.install(appContext) }
                .onFailure { error -> TvLog.w("PolicyProduct", "video library setup failed", error) }
            // The unit catalogue is display/prompt data only, but its JSON is
            // large enough that parsing it on the first scope card would be
            // visible. Warm it on this disposable thread.
            QuizUnitCatalog.current()
            runCatching { QuizSeedBank.install(appContext) }
                .onSuccess { added -> if (added > 0) QuizRuntime.refresh() }
                .onFailure { error -> TvLog.w("PolicyProduct", "quiz seed import failed", error) }
            // Read-aloud stays phone-only: it records through the microphone and
            // scores with Tencent SOE. Every shell bundles the bank asset because
            // dictation derives its rows from the same file.
            if (ProductTraits.isPhone) {
                runCatching { QuizSeedBank.installReadAloud(appContext) }
                    .onSuccess { added -> if (added > 0) QuizRuntime.refresh() }
                    .onFailure { error ->
                        TvLog.w("PolicyProduct", "read-aloud seed import failed", error)
                    }
            }
            // Dictation runs on every shell. A TV has no microphone, but it only
            // needs to play the prompt and read typed letters from the on-screen
            // keyboard (remote) or a physical keyboard.
            runCatching { QuizSeedBank.installDictation(appContext) }
                .onSuccess { added -> if (added > 0) QuizRuntime.refresh() }
                .onFailure { error ->
                    TvLog.w("PolicyProduct", "dictation seed import failed", error)
                }
        }, "quiz-seed-import").apply {
            isDaemon = true
            start()
        }
    }

    fun openParentSettings() {
        // The V29 TV panel is read-only (switch, remote management, QR, recovery code), so it
        // neither takes the web editor lease nor blocks a phone from configuring the TV.
        _parentCenterVisible.value = true
    }

    fun closeParentSettings() {
        _parentCenterVisible.value = false
    }

    suspend fun syncOnStartup() {
        if (cloudEnabled && PolicyModeCoordinator.isCloud()) {
            withContext(Dispatchers.IO) { PolicyCloud.syncOnStartup() }
            PolicyAppInventory.requestSync("startup")
        }
    }
}
