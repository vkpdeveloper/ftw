package com.vkpdeveloper.ftw.link

/**
 * The few reads that an agent's batches started from, so a step planned on
 * one of them still finds its element after reads in between (a do_steps
 * that the computer split into batches to finish a note or clear a sum).
 * Only reads a batch started from are kept, not every read, so a long wait
 * between batches can't push the one that matters out.
 */
internal object AgentBases {
    /** How many are kept per agent. */
    const val CAP = 4

    /** Adds [read] as the newest, once per snap, dropping the oldest past [CAP]. */
    fun <T> keep(list: ArrayDeque<T>, read: T, snap: (T) -> Int) {
        list.removeAll { snap(it) == snap(read) }
        list.addLast(read)
        while (list.size > CAP) list.removeFirst()
    }

    /** The kept read with [snap], or null. */
    fun <T> find(list: ArrayDeque<T>, snap: Int, snapOf: (T) -> Int): T? = list.lastOrNull { snapOf(it) == snap }
}
