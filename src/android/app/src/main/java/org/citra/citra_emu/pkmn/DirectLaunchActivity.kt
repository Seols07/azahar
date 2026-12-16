package org.citra.citra_emu.pkmn

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import org.citra.citra_emu.activities.EmulationActivity
import org.citra.citra_emu.ui.main.MainActivity
import org.citra.citra_emu.utils.PermissionsHandler

class DirectLaunchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val romUri = PkmnPrefs.getRomUri(this)
        val canDirectLaunch = romUri != null &&
            PermissionsHandler.hasWriteAccess(this) &&
            PkmnPrefs.isRomUriReadable(this, romUri)

        if (canDirectLaunch) {
            val emuIntent = Intent(this, EmulationActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                data = romUri
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                putExtra("launchedFromShortcut", true)
            }
            startActivity(emuIntent)
        } else {
            startActivity(Intent(this, MainActivity::class.java))
        }
        finish()
    }
}
