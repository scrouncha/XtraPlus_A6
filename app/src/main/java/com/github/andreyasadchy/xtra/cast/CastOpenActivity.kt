package com.github.andreyasadchy.xtra.cast

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.github.andreyasadchy.xtra.ui.main.MainActivity

/**
 * Opened by the Cast SDK from its notification and from the mini controller (in place of an expanded controller):
 * the player itself is the remote, MainActivity opens it on what is cast.
 */
class CastOpenActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(
            Intent(this, MainActivity::class.java)
                .setAction(MainActivity.INTENT_OPEN_CAST)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
        finish()
    }
}
