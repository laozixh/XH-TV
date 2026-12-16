package com.acplus.tv.ui.policy

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.acplus.tv.R
import com.acplus.tv.quiz.cloudPlanMessage
import com.planyourtv.quiz.QuizRuntime

/**
 * Why the cloud quiz cannot start right now. Both the hosted quiz setup face and the
 * unlock-choice row read this one order, so the row explains the refusal before the child
 * presses OK instead of letting the quiz page discover it afterwards.
 */
internal sealed interface QuizEntryIssue {
    /** The cloud plan itself is missing or rejected; [code] is mapped by [cloudPlanMessage]. */
    data class PlanError(val code: String) : QuizEntryIssue

    /** The backend check-in gate is closed; [message] is its own human copy when supplied. */
    data class CheckinBlocked(val message: String?) : QuizEntryIssue

    data object Disabled : QuizEntryIssue

    data object NoLevels : QuizEntryIssue

    /** Every configured level has zero usable questions right now. */
    data object NoQuestions : QuizEntryIssue

    /**
     * Every configured level contains read-aloud, which this TV cannot answer. QB
     * withheld them, so the list is empty but "a parent has not configured a level"
     * would be false.
     */
    data class ReadAloudOnly(val count: Int) : QuizEntryIssue

    /** The bound TV is fetching its cloud quiz document; the empty level list is temporary. */
    data object Syncing : QuizEntryIssue
}

/**
 * A round that is already running (or settling) is resumed, not started: its gates were
 * checked when it began, and blocking the row would strand the child mid-round.
 */
private val RESUMABLE_SESSION_STATES =
    setOf("running", "settling", "starting", "start_failed")

/** Precedence must match [QuizCloudSetupScreen]; null means a new round may start. */
internal fun quizEntryIssue(state: QuizRuntime.UiState): QuizEntryIssue? {
    if (state.sessionState in RESUMABLE_SESSION_STATES) return null
    val planError = state.cloudPlanError
    val excluded = state.cloudExcludedLevelCount
    return when {
        // A first binding clears the active document before the async sync finishes.
        // Until it has levels, report progress instead of "not configured".
        state.cloudQuizSyncing && state.answerLevels.isEmpty() -> QuizEntryIssue.Syncing
        planError != null -> QuizEntryIssue.PlanError(planError)
        state.cloudCheckinBlocked -> QuizEntryIssue.CheckinBlocked(state.cloudCheckinMessage)
        !state.enabled -> QuizEntryIssue.Disabled
        state.answerLevels.isEmpty() && excluded != null && excluded > 0 ->
            QuizEntryIssue.ReadAloudOnly(excluded)
        state.answerLevels.isEmpty() -> QuizEntryIssue.NoLevels
        state.answerLevels.none { it.available > 0 } -> QuizEntryIssue.NoQuestions
        else -> null
    }
}

@Composable
internal fun quizEntryIssueText(issue: QuizEntryIssue): String = when (issue) {
    is QuizEntryIssue.PlanError -> cloudPlanMessage(issue.code)
    is QuizEntryIssue.CheckinBlocked ->
        issue.message?.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.policy_quiz_cloud_checkin_default)

    QuizEntryIssue.Disabled -> stringResource(R.string.policy_quiz_cloud_disabled)
    QuizEntryIssue.NoLevels -> stringResource(R.string.policy_quiz_cloud_no_levels)
    is QuizEntryIssue.ReadAloudOnly ->
        stringResource(R.string.policy_quiz_cloud_read_aloud_only, issue.count)
    QuizEntryIssue.NoQuestions -> stringResource(R.string.policy_route_quiz_unavailable)
    QuizEntryIssue.Syncing -> stringResource(R.string.policy_route_quiz_syncing)
}

@Composable
internal fun quizCloudEntryBlockMessage(state: QuizRuntime.UiState): String? =
    quizEntryIssue(state)?.let { quizEntryIssueText(it) }