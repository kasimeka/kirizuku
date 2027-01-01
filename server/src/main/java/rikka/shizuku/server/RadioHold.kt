package rikka.shizuku.server

/**
 * Keeps the phone offline over a restart, for what a restart takes away and Shizuku puts back: both radios go off as
 * the phone shuts down, and the manager turns on those that were on.
 *
 * The files are the shell user's, whose folder is readable from boot, so that a server started with root and one
 * started over ADB find the same ones.
 */
object RadioHold {
    private const val FOLDER = "/data/user_de/0/com.android.shell"

    /** There while somebody wants the hold. A folder, as making one never follows a link. */
    private const val WANTED = "$FOLDER/kirizuku-hold"

    /** There while the phone is held: a line for each radio that was on. */
    private const val HELD = "$FOLDER/kirizuku-held"

    private enum class Radio(val line: String, val off: String) {
        WIFI("wifi", "cmd wifi set-wifi-enabled disabled"),
        MOBILE_DATA("data", "cmd phone data disable");

        /**
         * Written down of one that did not go off, as mobile data without a SIM card: it says nothing about the user.
         */
        val stays = "$line-stays"
    }

    /** What [commandToLook] prints first. */
    private enum class State {
        FREE,
        HELD,
        OVERRULED,
    }

    sealed interface Phone {
        data object Free : Phone

        /**
         * [release] turns on the radios that were on, and forgets the hold once they are. [isOverruled] when the user
         * turned one on in the meantime.
         */
        data class Held(val release: String, val isOverruled: Boolean) : Phone
    }

    /**
     * `is_on <line of a radio>`. Wi-Fi that airplane mode keeps off is 3. With two SIM cards, mobile data has a setting
     * for each, and the plain one is out of date.
     */
    private const val IS_ON =
        "is_on() { if [ \$1 = wifi ]; then case $(settings get global wifi_on) in 1|2) ;; *) false ;; esac; else " +
            "on=$(settings get global mobile_data$(settings get global multi_sim_data_call)); " +
            "[ \"\$on\" != null ] || on=$(settings get global mobile_data); [ \"\$on\" != 0 ]; fi; }"

    /**
     * What a shutdown runs. The file is whole before a radio goes off, and one that an unfinished boot left is kept, as
     * the radios are off for its sake.
     */
    fun commandToHold(): String {
        val looks = Radio.entries.joinToString(" ") { "is_on ${it.line} && ${it.line}=on;" }
        val lines = Radio.entries.joinToString(" ") { "[ -z \"\$${it.line}\" ] || echo ${it.line};" }
        val off = Radio.entries.joinToString(" ") { "[ -z \"\$${it.line}\" ] || ${it.off} &" }
        val isAnyOn = Radio.entries.joinToString(" || ") { "is_on ${it.line}" }
        val still = Radio.entries.joinToString(" ") { "is_on ${it.line} && echo ${it.stays} >> $HELD;" }
        return "[ -d $WANTED ] || exit 0; $IS_ON; $looks " +
            "[ -e $HELD ] || { { $lines } > $HELD.new && mv $HELD.new $HELD; }; $off wait; sync; " +
            "${until("! { $isAnyOn; }")} $still sync"
    }

    fun commandToWant(isWanted: Boolean): String =
        if (isWanted) "mkdir $WANTED 2>/dev/null || [ -d $WANTED ]" else "rm -rf $WANTED"

    fun commandToLook(): String {
        val isAnyOn = Radio.entries.joinToString(" || ") { "{ is_on ${it.line} && ! grep -qx ${it.stays} $HELD; }" }
        return "$IS_ON; if [ ! -e $HELD ]; then echo ${State.FREE}; " +
            "elif $isAnyOn; then echo ${State.OVERRULED}; else echo ${State.HELD}; fi; cat $HELD 2>/dev/null; true"
    }

    /** What [commandToLook] printed; null when it did not run. */
    fun phoneOf(printed: String?): Phone? {
        val lines = printed.orEmpty().lines().map { it.trim() }
        val state = State.entries.find { it.name == lines.first() } ?: return null
        val off = Radio.entries.filter { it.line in lines && it.stays !in lines }
        return if (state == State.FREE) Phone.Free else Phone.Held(release(off), isOverruled = state == State.OVERRULED)
    }

    private fun release(off: List<Radio>): String {
        if (off.isEmpty()) return "rm -f $HELD"
        val areOn = off.joinToString(" && ") { "is_on ${it.line}" }
        val turnOn = off.joinToString(" ") { "svc ${it.line} enable;" }
        return "$IS_ON; $turnOn ${until(areOn)} $areOn && rm -f $HELD"
    }

    /** Waits up to 3 s: Android answers a command before the radio has changed. */
    private fun until(condition: String) =
        "for i in 1 2 3 4 5 6 7 8 9 10 11 12; do { $condition; } && break; sleep 0.25; done;"
}
