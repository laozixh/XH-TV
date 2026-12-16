package com.acplus.tv.quiz

import android.util.Log
import com.planyourtv.policy.quiz.QuizSession
import com.planyourtv.quiz.ReadAloudScoreResult
import com.planyourtv.quiz.ScoreFailureKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Cloud practice scoring for the feedback page.
 *
 * The clip is scored by the question bank (Tencent SOE server-side proxy); the
 * app holds no paid credentials and never computes a score itself. Unlike the
 * graded endpoint this call never writes the question row and never consumes a
 * graded attempt: the server records it as a PRACTICE ledger row and only
 * returns a score. The envelope is validated strictly here — a response that
 * does not match this run / question is a contract failure, never a silent 0.
 */
object CloudReadAloudPractice {
    private const val TAG = "CloudReadAloudPractice"

    suspend fun score(
        session: QuizSession,
        orderNo: Int,
        clientRequestId: String,
        wav: ByteArray,
    ): ReadAloudScoreResult = withContext(Dispatchers.IO) {
        val call = try {
            CloudRunClient.scoreReadAloudPractice(
                session = session,
                orderNo = orderNo,
                clientRequestId = clientRequestId,
                audio = wav,
            )
        } catch (error: CloudRunClient.RunExpiredException) {
            Log.w(TAG, "practice refused: run expired", error)
            return@withContext ReadAloudScoreResult.Failed(
                ScoreFailureKind.AUTH,
                retryable = false,
            )
        } catch (error: QbClient.QbContractException) {
            Log.e(TAG, "practice contract failed", error)
            return@withContext ReadAloudScoreResult.Failed(
                ScoreFailureKind.INVALID_RESPONSE,
                retryable = false,
            )
        } catch (error: QbClient.QbException) {
            return@withContext failureOf(error)
        } catch (error: IOException) {
            Log.w(TAG, "practice failed", error)
            return@withContext ReadAloudScoreResult.Failed(
                ScoreFailureKind.NETWORK,
                retryable = true,
            )
        }
        val result = call.result
        if (result.optString("runUid", "").trim() != session.cloudRunUid) {
            Log.e(TAG, "practice response run mismatch")
            return@withContext ReadAloudScoreResult.Failed(
                ScoreFailureKind.INVALID_RESPONSE,
                retryable = false,
            )
        }
        if (result.optInt("orderNo", 0) != orderNo) {
            Log.e(TAG, "practice response order mismatch order=$orderNo")
            return@withContext ReadAloudScoreResult.Failed(
                ScoreFailureKind.INVALID_RESPONSE,
                retryable = false,
            )
        }
        if (!"READ_ALOUD".equals(result.optString("questionType", "").trim(), ignoreCase = true)) {
            Log.e(TAG, "practice response is not a read-aloud question")
            return@withContext ReadAloudScoreResult.Failed(
                ScoreFailureKind.INVALID_RESPONSE,
                retryable = false,
            )
        }
        if (!result.optBoolean("practice", false)) {
            Log.e(TAG, "practice response is missing the practice marker")
            return@withContext ReadAloudScoreResult.Failed(
                ScoreFailureKind.INVALID_RESPONSE,
                retryable = false,
            )
        }
        val score = if (result.isNull("score")) null else result.optInt("score", -1)
        if (score == null || score !in 0..100) {
            Log.e(TAG, "practice response has no usable score")
            return@withContext ReadAloudScoreResult.Failed(
                ScoreFailureKind.INVALID_RESPONSE,
                retryable = false,
            )
        }
        ReadAloudScoreResult.Scored(score)
    }

    /**
     * Rejection → local failure kind, so the practice strip keeps its original
     * error presentation. The api code is the primary contract; the message
     * only separates the cases the QB documents with the same code.
     */
    private fun failureOf(error: QbClient.QbException): ReadAloudScoreResult {
        Log.w(TAG, "practice refused: http=${error.httpCode} code=${error.apiCode}", error)
        val message = error.businessMessage
        val kind = when {
            error.httpCode == 401 || error.apiCode == 401 -> ScoreFailureKind.AUTH
            // 2026-12-09: QB 429 is only "family window exhausted"; it carries
            // the next available time and must be shown verbatim.
            error.apiCode == 429 -> ScoreFailureKind.QUOTA
            error.apiCode == 400 && message?.contains("没有听清") == true ->
                ScoreFailureKind.INVALID_AUDIO
            error.apiCode == 400 -> ScoreFailureKind.INVALID_RESPONSE
            error.apiCode == 403 -> ScoreFailureKind.SERVICE_NOT_OPENED
            error.apiCode == 503 -> ScoreFailureKind.SERVER
            else -> ScoreFailureKind.SERVER
        }
        val retryable = when (kind) {
            ScoreFailureKind.INVALID_AUDIO -> false
            ScoreFailureKind.AUTH -> false
            ScoreFailureKind.QUOTA -> false
            else -> true
        }
        return ReadAloudScoreResult.Failed(kind, retryable, message)
    }
}