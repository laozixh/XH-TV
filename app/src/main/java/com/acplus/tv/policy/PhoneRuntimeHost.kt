package com.acplus.tv.policy

import android.content.Context
import android.content.Intent
import com.acplus.tv.BuildConfig
import com.acplus.tv.R
import com.acplus.tv.system.BootOpen
import com.planyourtv.quiz.QuizLaunchTarget
import com.planyourtv.quiz.QuizRuntime
import com.planyourtv.runtime.PolicyInstalledApps
import com.planyourtv.runtime.RuntimeHost
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * PHONE-SEAM: the phone shell's [RuntimeHost].
 *
 * The shared runtime only sees this interface. Boot/screen-off evidence is the same platform
 * fact the TV host reports; the difference is the stock-home list: on a phone the guard may not
 * be bound yet, so it is queried straight from the package manager instead of the guard cache.
 */
internal class PhoneRuntimeHost(context: Context) : RuntimeHost {
    private val appContext = context.applicationContext

    override fun bootId(): String? = BootOpen.BOOT_ID

    override fun screenOffSince(elapsedMs: Long): Boolean =
        BootOpen.screenOffSince(appContext, elapsedMs)

    override fun noteScreenOff() = BootOpen.noteScreenOff(appContext)

    override fun versionName(): String = BuildConfig.VERSION_NAME

    override fun isStockHome(packageName: String): Boolean =
        packageName in stockHomePackages()

    override fun launchablePackages(): Set<String> =
        PolicyInstalledApps.scan(appContext, stockHomePackages())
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

    /** Every package the system resolves as HOME counts as an idle screen. */
    private fun stockHomePackages(): Set<String> =
        appContext.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
            0,
        ).mapTo(HashSet()) { it.activityInfo.packageName }
}