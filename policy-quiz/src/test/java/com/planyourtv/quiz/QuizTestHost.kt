package com.planyourtv.quiz

import com.planyourtv.policy.PolicyMode

/**
 * Test shell for the shared quiz stores: no LOCAL mode and no parent page session.
 *
 * Store tests install this before touching host-dependent stores so the seam behaves like an
 * unstarted shell instead of throwing "QuizHost is not installed".
 */
object QuizTestHost : QuizHost {
    override fun mode(): PolicyMode = PolicyMode.NONE

    override fun parentPageInUse(): Boolean = false
}