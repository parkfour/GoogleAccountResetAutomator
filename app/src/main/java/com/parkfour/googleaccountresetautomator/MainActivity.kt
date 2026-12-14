package com.parkfour.googleaccountresetautomator

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import android.util.Patterns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.parkfour.googleaccountresetautomator.ui.theme.GoogleAccountResetAutomatorTheme
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

class MainActivity : ComponentActivity() {

    // First-run ask only; the screen shows each permission's state inline and offers a fix.
    private val requestPermissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Status/nav bar icons follow the light or dark scheme instead of the XML theme's light-only bars.
        enableEdgeToEdge()

        val missingPermissions = listOfNotNull(
            Manifest.permission.BLUETOOTH_CONNECT.takeIf {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !isGranted(this, it)
            },
            Manifest.permission.POST_NOTIFICATIONS.takeIf {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !isGranted(this, it)
            }
        )
        // Only on a fresh start: rotation or a theme change would otherwise re-prompt.
        if (savedInstanceState == null && missingPermissions.isNotEmpty()) {
            requestPermissionsLauncher.launch(missingPermissions.toTypedArray())
        }

        ContextCompat.startForegroundService(this, Intent(this, DockWatcherService::class.java))

        setContent {
            GoogleAccountResetAutomatorTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    MainScreen()
                }
            }
        }
    }
}

private fun isGranted(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

private fun isBluetoothGranted(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.S || isGranted(context, Manifest.permission.BLUETOOTH_CONNECT)

/** Covers both the runtime permission (13+) and the user switching the app's notifications off. */
private fun areNotificationsOn(context: Context): Boolean =
    NotificationManagerCompat.from(context).areNotificationsEnabled()

/** "Unrestricted" battery usage in Settings is what exempts the app from battery optimization. */
private fun isBatteryUnrestricted(context: Context): Boolean =
    (context.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(context.packageName)

fun isValidEmail(email: String): Boolean = Patterns.EMAIL_ADDRESS.matcher(email).matches()

internal fun openAppSettings(context: Context) {
    context.startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    )
}

private fun openNotificationSettings(context: Context) {
    context.startActivity(
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    )
}

/**
 * Accessibility services have no runtime-permission dialog; the only way to grant one
 * is the user flipping it on under Settings > Accessibility, so we just report status here.
 */
private fun isAccessibilityServiceEnabled(context: Context): Boolean {
    val expected = ComponentName(context, AccountSwitchAccessibilityService::class.java).flattenToString()
    val enabledServices = Settings.Secure.getString(
        context.contentResolver,
        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
    ) ?: return false

    val splitter = TextUtils.SimpleStringSplitter(':')
    splitter.setString(enabledServices)
    while (splitter.hasNext()) {
        if (splitter.next().equals(expected, ignoreCase = true)) return true
    }
    return false
}

/**
 * Asks for [permission] again; once Android has stopped showing the dialog (denied twice, or
 * "don't ask again"), the request returns denied with no rationale, so fall back to app settings.
 */
@Composable
private fun rememberPermissionFixer(
    permission: String,
    onResult: () -> Unit,
    whenGranted: (Context) -> Unit = ::openAppSettings
): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val activity = context as? Activity
        if (!granted && activity != null &&
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
        ) {
            openAppSettings(context)
        }
        onResult()
    }
    // Granted but still a problem (e.g. notifications switched off): the dialog can't help.
    return { if (isGranted(context, permission)) whenGranted(context) else launcher.launch(permission) }
}

@Composable
fun MainScreen() {
    val context = LocalContext.current

    val sharedPrefs = remember { context.getSharedPreferences("AutomatorPrefs", Context.MODE_PRIVATE) }
    var savedDeviceName by remember { mutableStateOf(sharedPrefs.getString("TARGET_BT_NAME", "No car picked") ?: "No car picked") }

    // Primary Email Persistence State variables
    var primaryEmailInput by remember { mutableStateOf(sharedPrefs.getString("PRIMARY_EMAIL", "") ?: "") }
    val emailValid = isValidEmail(primaryEmailInput)

    var accessibilityEnabled by remember { mutableStateOf(isAccessibilityServiceEnabled(context)) }
    // Switched on in Settings isn't enough: Android can stop the service and not restart it.
    var accessibilityRunning by remember { mutableStateOf(AccountSwitchAccessibilityService.isRunning()) }
    val accessibilityOk = accessibilityEnabled && accessibilityRunning

    var bluetoothGranted by remember { mutableStateOf(isBluetoothGranted(context)) }
    var notificationsOn by remember { mutableStateOf(areNotificationsOn(context)) }
    var batteryUnrestricted by remember { mutableStateOf(isBatteryUnrestricted(context)) }
    var savedDeviceAddress by remember { mutableStateOf(sharedPrefs.getString("TARGET_BT_ADDRESS", null)) }

    val refreshStatus = {
        accessibilityEnabled = isAccessibilityServiceEnabled(context)
        accessibilityRunning = AccountSwitchAccessibilityService.isRunning()
        bluetoothGranted = isBluetoothGranted(context)
        notificationsOn = areNotificationsOn(context)
        batteryUnrestricted = isBatteryUnrestricted(context)
    }

    // Refresh the status when the user comes back from Settings.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshStatus()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val fixBluetooth = rememberPermissionFixer(Manifest.permission.BLUETOOTH_CONNECT, refreshStatus)
    val notificationPermissionFixer = rememberPermissionFixer(
        Manifest.permission.POST_NOTIFICATIONS, refreshStatus, ::openNotificationSettings
    )
    // Below 13 there's no runtime permission: notifications can only be off in app settings.
    val fixNotifications = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
        notificationPermissionFixer
    else {
        { openNotificationSettings(context) }
    }

    val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    val bluetoothAdapter: BluetoothAdapter? = bluetoothManager.adapter
    var expanded by remember { mutableStateOf(false) }
    var pairedDevices by remember { mutableStateOf<List<BluetoothDevice>>(emptyList()) }

    // Scrolls and keeps clear of system bars and the keyboard: targetSdk 35+ draws edge to edge,
    // and the screen outgrows a small phone at large font sizes.
    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 16.dp)
    ) {
        ReadinessCard(
            status = SetupStatus(
                accessibilityEnabled = accessibilityEnabled,
                accessibilityRunning = accessibilityRunning,
                emailValid = emailValid,
                notificationsOn = notificationsOn,
                batteryUnrestricted = batteryUnrestricted,
                email = primaryEmailInput,
                carName = savedDeviceAddress?.let { savedDeviceName }
            ),
            onFixNotifications = fixNotifications
        )

        // --- PRIMARY ACCOUNT ---
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(text = "Primary account", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(8.dp))

                val showEmailError = primaryEmailInput.isNotEmpty() && !emailValid
                OutlinedTextField(
                    value = primaryEmailInput,
                    onValueChange = { newValue ->
                        primaryEmailInput = newValue.trim()
                        // Only complete addresses reach the background trigger; a half-typed
                        // edit keeps the last good one.
                        if (isValidEmail(primaryEmailInput)) {
                            sharedPrefs.edit().putString("PRIMARY_EMAIL", primaryEmailInput).apply()
                        }
                    },
                    placeholder = { Text("you@gmail.com") },
                    singleLine = true,
                    isError = showEmailError,
                    supportingText = {
                        when {
                            showEmailError -> Text("That isn't a complete email address yet.")
                            emailValid -> Text("Saved. It must match the account exactly as the Google app lists it.")
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Email,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Done
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        // --- CAR ---
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 32.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(text = "Car", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = savedDeviceName,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (savedDeviceAddress == null) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(top = 4.dp, bottom = 8.dp)
                )

                if (!bluetoothGranted) {
                    Problem(
                        message = "Bluetooth access is needed to list your paired car and notice when it connects.",
                        actionLabel = "Allow Bluetooth access",
                        onFix = fixBluetooth
                    )
                } else Box {
                    OutlinedButton(
                        onClick = {
                            pairedDevices = bluetoothAdapter?.bondedDevices?.toList() ?: emptyList()
                            expanded = true
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (savedDeviceAddress == null) "Choose car" else "Change car")
                    }

                    DropdownMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false },
                        modifier = Modifier.fillMaxWidth(0.8f)
                    ) {
                        if (pairedDevices.isEmpty()) {
                            DropdownMenuItem(
                                text = { Text("No paired Bluetooth devices. Pair your car in Bluetooth settings first.") },
                                onClick = { expanded = false }
                            )
                        } else {
                            pairedDevices.forEach { device ->
                                @Suppress("MissingPermission")
                                val deviceName = device.name ?: "Unnamed device"
                                @Suppress("MissingPermission")
                                val deviceAddress = device.address

                                DropdownMenuItem(
                                    text = { Text(deviceName) },
                                    onClick = {
                                        savedDeviceName = deviceName
                                        savedDeviceAddress = deviceAddress
                                        sharedPrefs.edit()
                                            .putString("TARGET_BT_NAME", deviceName)
                                            .putString("TARGET_BT_ADDRESS", deviceAddress)
                                            .apply()
                                        expanded = false
                                        Toast.makeText(context, "Saved: $deviceName", Toast.LENGTH_SHORT).show()
                                    }
                                )
                            }
                        }
                    }
                }
                if (savedDeviceAddress != null) {
                    TextButton(
                        onClick = {
                            sharedPrefs.edit().remove("TARGET_BT_NAME").remove("TARGET_BT_ADDRESS").apply()
                            savedDeviceName = "No car picked"
                            savedDeviceAddress = null
                        }
                    ) {
                        Text("Forget car")
                    }
                }
            }
        }

        // --- SWITCH NOW ---
        val triggerBlockedReason = when {
            !accessibilityOk -> "Fix the Accessibility Service at the top first."
            !emailValid -> "Enter your primary account's email above first."
            else -> null
        }
        Button(
            onClick = {
                val started = AccountSwitchAccessibilityService.switchToPrimaryAccount(
                    context,
                    primaryEmailInput,
                    restartAndroidAuto = true
                )
                if (started) {
                    Toast.makeText(context, "Switching to $primaryEmailInput…", Toast.LENGTH_SHORT).show()
                } else {
                    // Service died between the last resume check and the tap.
                    refreshStatus()
                }
            },
            enabled = triggerBlockedReason == null,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
        ) {
            Text("Switch to primary account now", style = MaterialTheme.typography.titleMedium)
        }
        Text(
            text = triggerBlockedReason ?: "Also restarts Android Auto so it picks up the account.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp)
        )

        HowItWorks()
    }
}
