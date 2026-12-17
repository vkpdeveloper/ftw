package com.vkpdeveloper.ftw.link

import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll

/**
 * Stops of a closed test display's app that are still on their way, so a new run of that app starts only once
 * they've landed: a stop that lands after the launch would end the new run.
 */
class PendingStops {
    private val jobs = mutableListOf<Pair<String, Job>>()

    /** Tracks [job], which stops [pkg], until it ends. Track it before it starts, so nobody misses it. */
    fun track(pkg: String, job: Job) {
        synchronized(jobs) { jobs += pkg to job }
        job.invokeOnCompletion { synchronized(jobs) { jobs.removeAll { it.second === job } } }
    }

    /** Whether a stop of [pkg] is still on its way. */
    fun pending(pkg: String): Boolean = synchronized(jobs) { jobs.any { it.first == pkg } }

    /** Waits for every stop of [pkg] tracked now. */
    suspend fun await(pkg: String) {
        synchronized(jobs) { jobs.filter { it.first == pkg }.map { it.second } }.joinAll()
    }
}
