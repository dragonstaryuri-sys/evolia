package me.rerere.rikkahub.phase0

import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry

internal fun evidence(line: String) {
    InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
        putString("evidence", line)
    })
}
