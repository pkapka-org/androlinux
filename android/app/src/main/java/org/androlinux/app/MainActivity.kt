package org.androlinux.app

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.material3.Switch
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.androlinux.app.linux.LinuxSessionService
import org.androlinux.app.linux.ProotCommand
import org.androlinux.app.desktop.DesktopScreen
import org.androlinux.app.ui.TerminalScreen

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            vm.service = (binder as LinuxSessionService.LocalBinder).service
        }
        override fun onServiceDisconnected(name: ComponentName?) { vm.service = null }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as AndroLinuxApp
        if (app.installer.isInstalled) LinuxSessionService.start(this)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) { App(vm, app) }
        }
    }

    override fun onStart() {
        super.onStart()
        org.androlinux.app.phone.AppVisibility.started++
        // Flag 0: don't create the service just by binding. It starts only once Linux is
        // installed (LinuxSessionService.start), and the binding then connects by itself.
        bindService(Intent(this, LinuxSessionService::class.java), connection, 0)
    }

    override fun onStop() {
        org.androlinux.app.phone.AppVisibility.started--
        unbindService(connection)
        super.onStop()
    }
}

@Composable
private fun App(vm: MainViewModel, app: AndroLinuxApp) {
    BackHandler(enabled = vm.screen != Screen.Home && vm.screen != Screen.Setup) { vm.screen = Screen.Home }
    when (vm.screen) {
        Screen.Setup -> SetupScreen(vm)
        Screen.Home -> HomeScreen(vm)
        Screen.Terminal -> TerminalScreen(ProotCommand.shell(app.paths), app.paths.rootfs.absolutePath) {
            vm.screen = Screen.Home
        }
        Screen.Desktop -> DesktopScreen(app, vm.service) { vm.screen = Screen.Home }
        Screen.Hardware -> HardwareScreen(vm)
        Screen.Settings -> SettingsScreen(vm)
    }
}

@Composable
private fun SetupScreen(vm: MainViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val chosen = remember { mutableStateListOf("coding") }
    var picked by remember { mutableStateOf<Uri?>(null) }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { picked = it }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    Scaffold { pad ->
        Column(
            Modifier.padding(pad).padding(20.dp).fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Welcome to AndroLinux", fontSize = 28.sp)
            Text("Your phone is about to become a Linux computer. Pick what you'd like to start with — you can add more later with androlinux-pack.")
            vm.packs.forEach { pack ->
                Row(verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clickable {
                        if (pack in chosen) chosen.remove(pack) else chosen.add(pack)
                    }) {
                    Checkbox(checked = pack in chosen, onCheckedChange = null)
                    Text(packLabel(pack), Modifier.padding(start = 8.dp))
                }
            }
            OutlinedButton(onClick = { pickFile.launch(arrayOf("*/*")) }, enabled = !vm.busy) {
                Text(if (picked == null) "Already have the Linux file? (from another phone or a PC)" else "Using the file you picked")
            }
            Button(
                onClick = {
                    if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                    askBatteryExemption(context)
                    vm.install(chosen.toList(), picked)
                },
                enabled = !vm.busy,
                modifier = Modifier.fillMaxWidth().height(56.dp),
            ) { Text(if (vm.busy) "Setting up…" else "Set up my Linux computer") }
            Text(
                vm.setupLog,
                fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                modifier = Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
            )
        }
    }
}

private fun packLabel(pack: String) = when (pack) {
    "coding" -> "Coding — Python, Git, C/C++"
    "web" -> "Web — Node.js and npm (bigger download)"
    "notebooks" -> "Notebooks — JupyterLab, NumPy, pandas, charts"
    "office" -> "Office — documents, spreadsheets, slides"
    "desktop" -> "Desktop — windows and mouse (big download)"
    else -> pack
}

/** Ask Android not to freeze Linux to save battery (the user can say no). */
private fun askBatteryExemption(context: Context) {
    val pm = context.getSystemService(PowerManager::class.java)
    if (!pm.isIgnoringBatteryOptimizations(context.packageName)) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
            )
        }
    }
}

private data class Tile(val label: String, val icon: ImageVector, val screen: Screen?, val note: String = "")

@Composable
private fun HomeScreen(vm: MainViewModel) {
    val tiles = listOf(
        Tile("Terminal", Icons.Filled.Terminal, Screen.Terminal),
        Tile("Hardware", Icons.Filled.Memory, Screen.Hardware),
        Tile("Desktop", Icons.Filled.Computer, Screen.Desktop),
        Tile("Settings", Icons.Filled.Settings, Screen.Settings),
    )
    Scaffold { pad ->
        Column(Modifier.padding(pad).padding(20.dp)) {
            Text("AndroLinux", fontSize = 28.sp)
            Text("Your Linux computer is running.")
            Spacer(Modifier.height(16.dp))
            LazyVerticalGrid(columns = GridCells.Adaptive(140.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(tiles) { t ->
                    Card(Modifier.height(140.dp).clickable(enabled = t.screen != null) {
                        t.screen?.let { vm.screen = it }
                    }) {
                        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center) {
                            Icon(t.icon, contentDescription = null, modifier = Modifier.size(48.dp))
                            Text(t.label, fontSize = 18.sp)
                            if (t.note.isNotEmpty()) Text(t.note, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HardwareScreen(vm: MainViewModel) {
    LaunchedEffect(Unit) { vm.refreshHardware() }
    Scaffold { pad ->
        Column(Modifier.padding(pad).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Hardware", fontSize = 28.sp)
            Text("Extra hardware you bring yourself (a rented GPU, a server, storage). Plug it in from the Terminal:")
            Text("sudo hoodfit add gpu --ssh user@host", fontFamily = FontFamily.Monospace)
            vm.hardware.forEach { h ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text("${if (h.state == "online") "🟢" else "⚪"}  ${h.name}  ·  ${h.type}", fontSize = 18.sp)
                        Text(h.where, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                    }
                }
            }
            if (vm.hardwareMessage.isNotEmpty()) Text(vm.hardwareMessage)
            OutlinedButton(onClick = { vm.refreshHardware() }) { Text("Refresh") }
            OutlinedButton(onClick = { vm.screen = Screen.Home }) { Text("Back") }
        }
    }
}

@Composable
private fun SettingsScreen(vm: MainViewModel) {
    var current by remember { mutableStateOf("") }
    var newPin by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    Scaffold { pad ->
        Column(Modifier.padding(pad).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Settings", fontSize = 28.sp)
            Text("Vault PIN (optional): when set, it's needed to add or remove hardware and saved keys. Leave the new PIN empty to turn it off.")
            OutlinedTextField(current, { current = it }, label = { Text("Current PIN (if set)") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword))
            OutlinedTextField(newPin, { newPin = it }, label = { Text("New PIN") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword))
            Button(onClick = {
                message = if (vm.setPin(newPin, current)) "PIN saved." else "Current PIN is wrong."
                current = ""; newPin = ""
            }) { Text("Save PIN") }
            if (message.isNotEmpty()) Text(message)
            Row(verticalAlignment = Alignment.CenterVertically) {
                var compat by remember { mutableStateOf(vm.compatMode) }
                Switch(compat, { compat = it; vm.compatMode = it })
                Spacer(Modifier.width(12.dp))
                Text("Compatibility mode: slower, but try it if commands freeze or Linux stops unexpectedly. Applies to new terminals.")
            }
            OutlinedButton(onClick = { vm.screen = Screen.Home }) { Text("Back") }
        }
    }
}
