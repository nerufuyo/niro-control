// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2027 Niro Control contributors.
package dev.niro.phone

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.widget.Toast

/**
 * What a shortcut with a NOIR icon opens: the app it stands for. Not that app's entry itself, as an app may rename it
 * with an update or a season's icon, and the shortcut has to outlive that.
 */
class OpenActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = intent.data?.schemeSpecificPart.orEmpty()
        val entry = intent.getStringExtra(ENTRY)?.let { Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(ComponentName(app, it)) }
        val open = listOfNotNull(entry, packageManager.getLaunchIntentForPackage(app)).any { runCatching { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)) }.isSuccess }
        if (!open) Toast.makeText(this, R.string.icons_gone, Toast.LENGTH_LONG).show()
        finish()
    }

    companion object { const val ENTRY = "entry" }
}
