package com.example.smstend

import android.app.Activity
import android.os.Bundle
import android.view.Gravity

/** Tablets: the right half until a conversation is chosen on the left (see res/xml/split_rules.xml). */
class PickConversationActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(column().apply {
            setBackgroundColor(BG)
            gravity = Gravity.CENTER
            addView(text("Choose a conversation", 18f, true).apply { gravity = Gravity.CENTER })
            add(text("It opens here, beside your messages.", 14f, false, MUTED).apply { gravity = Gravity.CENTER }, 8)
        })
    }
}
