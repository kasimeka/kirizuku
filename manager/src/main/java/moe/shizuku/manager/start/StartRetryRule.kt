package moe.shizuku.manager.start

/**
 * Whether a failed start should be retried, or whether it should stop and say why.
 *
 * A start that forces wireless debugging asks the framework to leave the daemon on without a network, which it will
 * not: with no Wi-Fi every write the attempt makes is taken back within about a tenth of a second, so the attempt
 * spends its full window asking and then finds no port. That is worth a few tries - a refusal on the first pass is not
 * a promise about the second, and the phone may well join a network while an attempt is running - but not the hours
 * WorkManager would spend on it. Nothing in the app can change the answer, so past a couple of tries the retry only
 * asks the framework the same question again, a couple of minutes of writes at a time. That was issue #302: a
 * two-minute burst, a backoff, and the same burst again, indefinitely.
 *
 * Deliberately just the arithmetic, so the rule can be tested without WorkManager or a device.
 */
internal object StartRetryRule {

    /**
     * How many attempts a start that waits for nothing gets before it gives up.
     *
     * Three: the first is the one the request was for, and the two after it cover the transient refusals that are the
     * point of retrying at all. Whether it works is decided by the framework and the network, neither of which changes
     * in the next couple of minutes without somebody doing something - and when somebody does something, they can press
     * Start.
     */
    const val ATTEMPTS_WITHOUT_WAIT = 3

    /**
     * Whether a failed start should be retried after it made [attemptsMade] attempts.
     *
     * With a Wi-Fi constraint ([waitsForWifi]) a retry is a wait for the network as much as another attempt, and a
     * start that cannot succeed now may well succeed once the phone has one. The others, Loopback's and the user's own
     * among them, only repeat the attempt itself, and there is a limit past which that is all they do.
     */
    fun shouldRetry(waitsForWifi: Boolean, attemptsMade: Int): Boolean =
        waitsForWifi || attemptsMade < ATTEMPTS_WITHOUT_WAIT
}
