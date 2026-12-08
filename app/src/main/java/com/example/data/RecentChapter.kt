package com.example.data

import androidx.room.Entity

@Entity(tableName = "recent_chapters", primaryKeys = ["chapterId", "bibleId"])
data class RecentChapter(
    val chapterId: String,
    val bibleId: String,
    val reference: String,
    val timestamp: Long = System.currentTimeMillis()
)
