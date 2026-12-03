package com.napy.musicplayer.ui

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.*
import androidx.core.content.ContextCompat
import android.content.pm.PackageManager

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val audioPerm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

        setContent {
            NapyTheme {
                var granted by remember {
                    mutableStateOf(hasAccess(audioPerm))
                }
                val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
                    granted = it[audioPerm] == true || hasAccess(audioPerm)
                }
                // al ritorno dalle impostazioni di sistema ("accesso a tutti i file") ricontrolla e riscansiona
                LaunchedEffect(resumeTick) {
                    granted = hasAccess(audioPerm)
                    if (resumeTick > 0 && granted) vm.scanIfEmpty()
                }
                LaunchedEffect(Unit) {
                    if (!granted) {
                        val perms = mutableListOf(audioPerm)
                        if (Build.VERSION.SDK_INT >= 33) {
                            perms += Manifest.permission.POST_NOTIFICATIONS
                            perms += Manifest.permission.READ_MEDIA_IMAGES   // cover.jpg nelle cartelle
                        }
                        launcher.launch(perms.toTypedArray())
                    }
                }
                // scansione automatica solo se il database e' vuoto (prima volta); poi solo a mano
                LaunchedEffect(granted) { if (granted) vm.scanIfEmpty() }
                AppScreen(vm, granted, { launcher.launch(arrayOf(audioPerm)) }, { openAllFilesAccess() })
            }
        }
    }

    private var resumeTick by mutableIntStateOf(0)
    override fun onResume() { super.onResume(); resumeTick++ }
    override fun onPause() { super.onPause(); vm.saveState() }

    private fun hasAccess(audioPerm: String): Boolean =
        ContextCompat.checkSelfPermission(this, audioPerm) == PackageManager.PERMISSION_GRANTED ||
            (Build.VERSION.SDK_INT >= 30 && android.os.Environment.isExternalStorageManager())

    /** Apre la schermata di sistema "Accesso a tutti i file"; se manca (autoradio), prova le info app, poi avvisa. */
    private fun openAllFilesAccess() {
        val pkg = android.net.Uri.parse("package:$packageName")
        val tries = mutableListOf<android.content.Intent>()
        if (Build.VERSION.SDK_INT >= 30) {
            tries += android.content.Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, pkg)
            tries += android.content.Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
        }
        tries += android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)
        for (i in tries) { if (runCatching { startActivity(i) }.isSuccess) return }
        android.widget.Toast.makeText(this, "Questo dispositivo non offre la schermata dei permessi: usa adb (vedi istruzioni)", android.widget.Toast.LENGTH_LONG).show()
    }
}
