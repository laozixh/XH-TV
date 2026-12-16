package com.acplus.tv.policy

import com.planyourtv.quiz.*
import android.content.Context
import com.acplus.tv.BuildConfig
import com.acplus.tv.R
import com.acplus.tv.guard.HomeGuardService
import com.planyourtv.quiz.QuizRuntime
import com.acplus.tv.system.BootOpen
import com.planyourtv.runtime.PolicyInstalledApps
import com.planyourtv.runtime.RuntimeHost
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * The TV shell's [RuntimeHost]: Aerial's boot marker, guard stock-home list, launcher scan and
 * quiz launch target. The shared runtime only sees this interface, so the same policy code can
 * later run behind the phone shell with its own host.
 */
class TvRuntimeHost(context: Context) : RuntimeHost {
    private val appContext = context.applicationContext

    override fun bootId(): String? = BootOpen.BOOT_ID

    override fun screenOffSince(elapsedMs: Long): Boolean =
        BootOpen.screenOffSince(appContext, elapsedMs)

    override fun noteScreenOff() = BootOpen.noteScreenOff(appContext)

    override fun versionName(): String = BuildConfig.VERSION_NAME

    override fun isStockHome(packageName: String): Boolean =
        HomeGuardService.stockHomes()?.containsKey(packageName) == true

    override fun launchablePackages(): Set<String> =
        PolicyInstalledApps.scan(appContext, HomeGuardService.stockHomes()?.keys.orEmpty())
            .mapTo(LinkedHashSet()) { it.packageName }

    override fun confirmQuizLaunch(packageName: String?) = QuizLaunchTarget.confirm(packageName)

    override fun windowLabel(dayOffset: Int, minuteOfDay: Int): String {
        if (dayOffset < 0 || minuteOfDay < 0) return ""
        val day = when (dayOffset) {
            0 -> appContext.getString(R.string.policy_today)
            1 -> appContext.getString(R.string.policy_tomorrow)
            else -> LocalDate.now().plusDays(dayOffset.toLong()).format(
                DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Locale.getDefault()),
            )
        }
        val time = String.format(Locale.getDefault(), "%02d:%02d", minuteOfDay / 60, minuteOfDay % 60)
        return appContext.getString(R.string.policy_next_window, day, time)
    }

    override fun isQuizStateLoaded(): Boolean = QuizRuntime.isStateLoaded()

    override fun isQuizRoundActiveCached(): Boolean = QuizRuntime.isRoundActiveCached()
}