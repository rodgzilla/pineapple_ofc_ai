package ofc.engine

object Rules {
    /** Cards dealt to a player in fantasyland. */
    const val FANTASY_CARDS = 14

    /**
     * Value, in points, of being in fantasyland on the next hand rather than
     * not. Measured from self-play of the shipped AI (see the trainer's
     * `stats` output) and used as the terminal bonus by search and training.
     */
    @JvmField
    @Volatile
    var fantasyValue = 11.0f
}
