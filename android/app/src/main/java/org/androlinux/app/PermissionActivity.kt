package org.androlinux.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/** Shows Android's permission dialog for something Linux asked to use (e.g. Bluetooth), then closes. */
class PermissionActivity : ComponentActivity() {
    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { finish() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val perms = intent.getStringArrayExtra(EXTRA_PERMISSIONS)
        if (perms.isNullOrEmpty()) finish() else if (savedInstanceState == null) ask.launch(perms)
    }

    companion object { const val EXTRA_PERMISSIONS = "permissions" }
}
