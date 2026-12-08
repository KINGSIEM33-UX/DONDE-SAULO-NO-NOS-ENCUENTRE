package com.example.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RoomIdentityModelTest {
    @Test fun sameVerseInDifferentBiblesHasDistinctIdentity() {
        val rvr = FavoriteVerse(sectionId = "JHN.3", bibleId = "RVR1960", verseReference = "Juan 3:16", verseText = "rvr")
        val nvi = FavoriteVerse(sectionId = "JHN.3", bibleId = "NVI", verseReference = "Juan 3:16", verseText = "nvi")
        assertEquals("RVR1960", rvr.bibleId)
        assertEquals("NVI", nvi.bibleId)
        assertNotEquals(rvr.bibleId, nvi.bibleId)
    }

    @Test fun legacyRowsRemainUnknown() {
        val note = VerseNote(sectionId = "JHN.3", verseReference = "Juan 3:16", noteText = "legacy")
        val favorite = FavoriteVerse(sectionId = "JHN.3", verseReference = "Juan 3:16", verseText = "legacy")
        assertNull(note.bibleId)
        assertNull(favorite.bibleId)
    }

    @Test fun recentChapterIdentityIsComposite() {
        val rvr = RecentChapter("JHN.3", "RVR1960", "Juan 3")
        val nvi = RecentChapter("JHN.3", "NVI", "Juan 3")
        assertEquals("JHN.3" to "RVR1960", rvr.chapterId to rvr.bibleId)
        assertEquals("JHN.3" to "NVI", nvi.chapterId to nvi.bibleId)
    }
}
