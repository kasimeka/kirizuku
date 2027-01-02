package moe.shizuku.manager.profiles

import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.users.UserId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CrossingsTest {
    private val work = UserId(10)
    private val one = requireNotNull(ExtensionId.parse("one"))
    private val two = requireNotNull(ExtensionId.parse("two"))
    private val files = CrossingRule(work, Crossing.PICK_FILES)
    private val photos = CrossingRule(work, Crossing.PICK_PHOTOS)
    private val share = CrossingRule(work, Crossing.SHARE_TO_PERSONAL)
    private val none = Crossings()

    @Test
    fun `a rule starts on the side that picks or shares`() {
        assertEquals(PERSONAL to work, files.source to files.target)
        assertEquals(work to PERSONAL, share.source to share.target)
        val toPersonal = CrossingRule(work, Crossing.LINKS_TO_PERSONAL)
        val toWork = CrossingRule(work, Crossing.LINKS_TO_WORK)
        assertEquals(work to PERSONAL, toPersonal.source to toPersonal.target)
        assertEquals(PERSONAL to work, toWork.source to toWork.target)
        val shape = Crossing.LINKS_TO_WORK.shapes.single()
        assertEquals(listOf("http", "https"), shape.schemes)
        assertEquals(listOf("android.intent.category.BROWSABLE"), shape.categories)
    }

    @Test
    fun `only the side that changed is due, with all its rules`() {
        val crossings =
            Crossings(emptySet(), setOf(files, share))
                .with(AskedCrossing(one, files), true)
                .with(AskedCrossing(one, share), true)
        assertEquals(mapOf(PERSONAL to setOf(files, photos)), crossings.with(AskedCrossing(one, photos), true).due())
    }

    @Test
    fun `a rule stays while another extension wants it`() {
        val both =
            none
                .with(AskedCrossing(one, files), true)
                .with(AskedCrossing(two, files), true)
                .given(PERSONAL, setOf(files))
        val left = both.only { it.extension == two }
        assertEquals(emptyMap<UserId, Set<CrossingRule>>(), left.due())
        assertEquals(mapOf(PERSONAL to emptySet<CrossingRule>()), left.with(AskedCrossing(two, files), false).due())
    }

    @Test
    fun `a new user with an old one's id is not that one`() {
        val known = listOf("10:12", "11:13", "12:14").mapNotNull(NumberedUser::parse)
        val now = mapOf(UserId(10) to 12L, UserId(11) to 20L)
        assertEquals(setOf(UserId(11)), replacedUsers(known, now::get))
        assertEquals(known.first(), NumberedUser.parse(known.first().toString()))
    }

    @Test
    fun `what failed stays due`() {
        val unsure = none.copy(unsure = setOf(PERSONAL))
        assertEquals(mapOf(PERSONAL to emptySet<CrossingRule>()), unsure.due())
        assertEquals(none, unsure.given(PERSONAL, emptySet()))
        val same = unsure.copy(applied = setOf(files)).with(AskedCrossing(one, files), true)
        assertEquals(mapOf(PERSONAL to setOf(files)), same.due())
    }

    @Test
    fun `what the phone does not take is off again, and is looked at again`() {
        val asked = AskedCrossing(one, files)
        val given = mutableListOf<Set<CrossingRule>>()
        val refusing =
            none.changed(asked, isAllowed = true) { _, rules ->
                given += rules
                rules.isEmpty()
            }
        assertEquals(none, refusing)
        assertEquals(listOf(setOf(files), emptySet()), given)
        assertEquals(false, refusing.has(asked, isAllowed = true))
        val lost = none.changed(asked, isAllowed = true) { _, _ -> false }
        assertEquals(none.copy(unsure = setOf(PERSONAL)), lost)
    }

    @Test
    fun `what could not be taken back stays due`() {
        val asked = AskedCrossing(one, share)
        val on = none.changed(asked, isAllowed = true) { _, _ -> true }
        assertEquals(true, on.has(asked, isAllowed = true))
        val left = on.changed(asked, isAllowed = false) { _, _ -> false }
        assertEquals(mapOf(work to emptySet<CrossingRule>()), left.due())
        assertEquals(false, left.has(asked, isAllowed = false))
    }

    @Test
    fun `a deleted profile leaves nothing to do`() {
        val gone =
            none.with(AskedCrossing(one, share), true).given(work, setOf(share)).copy(unsure = setOf(work)).let {
                it.without(it.profiles)
            }
        assertEquals(none, gone)
    }

    @Test
    fun `rules are read back as they were written`() {
        val asked = AskedCrossing(one, share)
        assertEquals(asked, AskedCrossing.parse(asked.toString()))
        assertEquals(photos, CrossingRule.parse(photos.toString()))
        assertNull(CrossingRule.parseOrNull("10:everything"))
    }
}
