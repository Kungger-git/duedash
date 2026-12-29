package com.duedash.app.data

import android.content.Context
import java.io.File

/** Single SQLite file shared by the UI session, notifications and the home-screen widget. */
fun coreDatabasePath(context: Context): String =
    File(context.applicationContext.filesDir, "duedash.db").absolutePath
