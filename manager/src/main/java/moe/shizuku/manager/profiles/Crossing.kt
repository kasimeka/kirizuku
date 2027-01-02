package moe.shizuku.manager.profiles

import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.users.UserId

/** The phone's own user, which every work profile belongs to. */
val PERSONAL = UserId(0)

/** An intent as a rule between two users has to describe it: one with a type only matches where types are named. */
class IntentShape(
    val action: String,
    val categories: List<String> = emptyList(),
    val types: List<String> = emptyList(),
    val schemes: List<String> = emptyList(),
)

private val ANY_TYPE = listOf("*/*")
private val OPENABLE = listOf("android.intent.category.OPENABLE")
private val WEB_LINK =
    IntentShape(
        "android.intent.action.VIEW",
        listOf("android.intent.category.BROWSABLE"),
        schemes = listOf("http", "https"),
    )

/** What may cross between the personal side and a work profile. Extensions choose among these, and make none. */
enum class Crossing(val wire: String, val startsInProfile: Boolean, val shapes: List<IntentShape>) {
    PICK_FILES(
        "pick_files",
        startsInProfile = false,
        listOf(
            IntentShape("android.intent.action.OPEN_DOCUMENT", OPENABLE, ANY_TYPE),
            IntentShape("android.intent.action.GET_CONTENT", OPENABLE, ANY_TYPE),
        ),
    ),
    PICK_PHOTOS(
        "pick_photos",
        startsInProfile = false,
        listOf(
            IntentShape("android.provider.action.PICK_IMAGES"),
            IntentShape("android.provider.action.PICK_IMAGES", types = listOf("image/*", "video/*")),
        ),
    ),
    SHARE_TO_PERSONAL(
        "share_to_personal",
        startsInProfile = true,
        listOf(
            IntentShape("android.intent.action.SEND", types = ANY_TYPE),
            IntentShape("android.intent.action.SEND_MULTIPLE", types = ANY_TYPE),
        ),
    ),
    LINKS_TO_PERSONAL("links_to_personal", startsInProfile = true, listOf(WEB_LINK)),
    LINKS_TO_WORK("links_to_work", startsInProfile = false, listOf(WEB_LINK)),
}

data class CrossingRule(val profile: UserId, val kind: Crossing) {
    val source: UserId
        get() = if (kind.startsInProfile) profile else PERSONAL

    val target: UserId
        get() = if (kind.startsInProfile) PERSONAL else profile

    /** Read back by [parse]. */
    override fun toString(): String = "${profile.value}:${kind.wire}"

    companion object {
        fun parse(text: String): CrossingRule = checkNotNull(parseOrNull(text)) { "$text is no rule" }

        fun parseOrNull(text: String): CrossingRule? {
            val profile = text.substringBefore(':').toIntOrNull() ?: return null
            val kind = Crossing.entries.firstOrNull { it.wire == text.substringAfter(':') } ?: return null
            return CrossingRule(UserId(profile), kind)
        }
    }
}

/** A rule and the extension that wants it. */
data class AskedCrossing(val extension: ExtensionId, val rule: CrossingRule) {
    /** Read back by [parse]. */
    override fun toString(): String = "${extension.value} $rule"

    companion object {
        fun parse(text: String): AskedCrossing? {
            val extension = ExtensionId.parse(text.substringBefore(' ')) ?: return null
            return CrossingRule.parseOrNull(text.substringAfter(' '))?.let { AskedCrossing(extension, it) }
        }
    }
}

/**
 * The rules that extensions want, and those that the phone has. Of the [unsure] users nobody knows which they have, as
 * a change did not end well, so theirs are due whatever [applied] says.
 */
data class Crossings(
    val asked: Set<AskedCrossing> = emptySet(),
    val applied: Set<CrossingRule> = emptySet(),
    val unsure: Set<UserId> = emptySet(),
) {
    private val wanted = asked.mapTo(mutableSetOf()) { it.rule }

    fun with(one: AskedCrossing, isAllowed: Boolean): Crossings =
        copy(asked = if (isAllowed) asked + one else asked - one)

    /**
     * After [one] was asked for or taken back. [give] gives a user exactly these rules and says whether it did. What
     * could not be allowed is forgotten, and what could not be taken back stays due.
     */
    fun changed(one: AskedCrossing, isAllowed: Boolean, give: (UserId, Set<CrossingRule>) -> Boolean): Crossings {
        val after = with(one, isAllowed).settled(give)
        val isRefused = isAllowed && one.rule.source in after.due()
        return if (isRefused) after.copy(asked = asked).settled(give) else after
    }

    fun settled(give: (UserId, Set<CrossingRule>) -> Boolean): Crossings =
        due().entries.fold(this) { now, (source, rules) ->
            if (give(source, rules)) now.given(source, rules) else now.copy(unsure = now.unsure + source)
        }

    fun has(one: AskedCrossing, isAllowed: Boolean): Boolean = (one in asked) == isAllowed && one.rule.source !in due()

    fun only(kept: (AskedCrossing) -> Boolean): Crossings = copy(asked = asked.filterTo(mutableSetOf(), kept))

    val profiles: Set<UserId>
        get() = (wanted + applied).mapTo(mutableSetOf()) { it.profile } + (unsure - PERSONAL)

    /** Android forgets the rules of a profile with the profile. */
    fun without(deleted: Set<UserId>): Crossings =
        Crossings(
            asked.filterTo(mutableSetOf()) { it.rule.profile !in deleted },
            applied.filterTo(mutableSetOf()) { it.profile !in deleted },
            unsure - deleted,
        )

    /** What each user has to be given, all of it at once, where the phone has something else. */
    fun due(): Map<UserId, Set<CrossingRule>> =
        ((wanted + applied).map { it.source } + unsure)
            .distinct()
            .associateWith { source -> wanted.filterTo(mutableSetOf()) { it.source == source } }
            .filter { (source, rules) ->
                source in unsure || rules != applied.filterTo(mutableSetOf()) { it.source == source }
            }

    fun given(source: UserId, rules: Set<CrossingRule>): Crossings =
        copy(applied = applied.filterTo(mutableSetOf()) { it.source != source } + rules, unsure = unsure - source)
}

/** A user and the number that no other user of this phone ever gets, while the id goes to a new one some day. */
data class NumberedUser(val id: UserId, val serial: Long) {
    /** Read back by [parse]. */
    override fun toString(): String = "${id.value}:$serial"

    companion object {
        fun parse(text: String): NumberedUser? {
            val id = text.substringBefore(':').toIntOrNull() ?: return null
            return text.substringAfter(':', "").toLongOrNull()?.let { NumberedUser(UserId(id), it) }
        }
    }
}

/** Those whose id belongs to another user by now. [serialOf] is null for one that is gone or could not be read. */
fun replacedUsers(known: Collection<NumberedUser>, serialOf: (UserId) -> Long?): Set<UserId> =
    known.filter { user -> serialOf(user.id).let { it != null && it != user.serial } }.mapTo(mutableSetOf()) { it.id }
