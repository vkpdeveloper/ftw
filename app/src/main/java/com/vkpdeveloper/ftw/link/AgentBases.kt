package com.vkpdeveloper.ftw.link

/**
 * The few reads that an agent's batches started from, so a step planned on
 * one of them still finds its element after reads in between (a do_steps
 * that the computer split into batches to finish a note or clear a sum).
 * Only reads a batch started from are kept, not every read, so a long wait
 * between batches can't push the one that matters out, and a read that the
 * coming batch's steps still name is never dropped, however many batches a
 * do_steps was split into.
 */
internal object AgentBases {
    /** How many are kept per agent. */
    const val CAP = 4

    /**
     * Adds [read] as the newest, once per snap, dropping the oldest past
     * [CAP] that isn't in [named] (the snaps the coming batch's steps use).
     */
    fun <T> keep(list: ArrayDeque<T>, read: T, named: Set<Int> = emptySet(), snap: (T) -> Int) {
        list.removeAll { snap(it) == snap(read) }
        list.addLast(read)
        while (list.size > CAP) {
            val k = list.indexOfFirst { snap(it) !in named }
            if (k < 0) break
            list.removeAt(k)
        }
    }

    /** The snaps that the steps of a batch name, as [snap] gives each step's own (null for none). */
    fun <S> named(steps: List<S>, snap: (S) -> Int?): Set<Int> = steps.mapNotNullTo(HashSet()) { snap(it) }

    /** The kept read with [snap], or null. */
    fun <T> find(list: ArrayDeque<T>, snap: Int, snapOf: (T) -> Int): T? = list.lastOrNull { snapOf(it) == snap }
}
