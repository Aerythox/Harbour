package com.vertex.harbour.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class PersonNamesTest {
    @Test fun twoWordsGiveFirstNameAndInitial() {
        val u = User("1", "mark anthony gomez", UserRole.Regular)
        assertEquals("Mark G.", u.displayName)
        assertEquals("Mark", u.greetingName)
    }

    @Test fun oneWordStaysWhole() = assertEquals("Ana", PersonNames.displayName("ana"))

    @Test fun blankFallsBackToCardHolder() {
        assertEquals("Card holder", PersonNames.displayName("  "))
        assertEquals("Card holder", PersonNames.greetingName(null))
    }

    @Test fun hyphenatedWordsKeepEachPartCapitalised() =
        assertEquals("Jo L.", PersonNames.displayName("jo lopez-cruz"))

    @Test fun serverNamesWinOverComputed() {
        val u = User("1", "Mark Gomez", UserRole.Regular, displayName = "Coach M.", greetingName = "Coach")
        assertEquals("Coach M.", u.displayName)
        assertEquals("Coach", u.greetingName)
    }

    @Test fun heldByIsPersonal() {
        val me = User("1", "Ana Reyes", UserRole.Regular)
        val other = User("2", "Mark Gomez", UserRole.Regular)
        assertEquals("Held by you", heldByText(me, me))
        assertEquals("Held by Mark G.", heldByText(other, me))
    }
}
