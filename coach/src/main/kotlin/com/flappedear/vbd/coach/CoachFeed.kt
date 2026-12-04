package com.flappedear.vbd.coach

import com.flappedear.betterdriver.coach.CoachFix
import com.flappedear.betterdriver.timing.track.Track

/** What a [SimSession] gives its coach: the track once, then the fixes in order ([SimCoach]). */
interface CoachFeed {
    fun start(track: Track)

    fun fix(fix: CoachFix)

    /** Waits until what was given is done with. */
    fun awaitIdle()
}
