package com.parkfour.googleaccountresetautomator

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** Everything that decides whether the next car connection will actually switch accounts. */
data class SetupStatus(
    val accessibilityEnabled: Boolean,
    val accessibilityRunning: Boolean,
    val emailValid: Boolean,
    val notificationsOn: Boolean,
    val batteryUnrestricted: Boolean,
    val email: String,
    /** Null when no car has been picked; docking still triggers a switch without one. */
    val carName: String?
) {
    val accessibilityOk get() = accessibilityEnabled && accessibilityRunning
    val isReady get() = accessibilityOk && emailValid
}

/** One verdict up top, so "will this work next time I get in the car?" needs no adding up. */
@Composable
fun ReadinessCard(status: SetupStatus, onFixNotifications: () -> Unit) {
    val context = LocalContext.current
    val ready = status.isReady
    Card(
        modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (ready) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.errorContainer
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = if (ready) "Ready" else "Not ready to switch",
                style = MaterialTheme.typography.headlineSmall
            )
            Text(
                text = readinessSummary(status),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 4.dp)
            )

            if (!status.accessibilityOk) {
                Problem(
                    message = if (status.accessibilityEnabled)
                        "Android has stopped the Accessibility Service. Turn it off and on again in Settings to restart it."
                    else
                        "The Accessibility Service is off. It's what taps through the Google app's account switcher, and Android only lets you turn it on in Settings.",
                    actionLabel = "Open Accessibility settings",
                    onFix = { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                )
            }
            if (!status.emailValid) {
                Problem(message = "Enter your primary account's email below.")
            }
            if (!status.notificationsOn) {
                Problem(
                    message = "Notifications are off, so you won't hear about a switch that fails or needs you to unlock.",
                    actionLabel = "Turn on notifications",
                    onFix = onFixNotifications
                )
            }
            if (!status.batteryUnrestricted) {
                Problem(
                    message = "Battery usage isn't Unrestricted, so Android may stop the service while the phone is locked. In app settings, open Battery and choose Unrestricted.",
                    actionLabel = "Open app settings",
                    onFix = { openAppSettings(context) }
                )
            }
        }
    }
}

private fun readinessSummary(status: SetupStatus): String = when {
    !status.isReady -> "Fix the items below and the Google app will switch back to your primary account on its own."
    status.carName != null -> "When ${status.carName} connects, the Google app switches back to ${status.email}."
    else -> "Switches the Google app back to ${status.email} when this device docks. Pick your car below to also switch when it connects."
}

/** A problem sentence with an optional fix button under it; used in every setup card. */
@Composable
internal fun Problem(message: String, actionLabel: String? = null, onFix: () -> Unit = {}) {
    Text(
        text = message,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp)
    )
    if (actionLabel != null) {
        OutlinedButton(onClick = onFix, modifier = Modifier.fillMaxWidth()) {
            Text(actionLabel)
        }
    }
}

/** The README's setup notes, where people actually look for them: in the app. */
@Composable
fun HowItWorks() {
    var expanded by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.padding(top = 16.dp)) {
        Text(if (expanded) "Hide how it works" else "How it works")
    }
    if (!expanded) return
    Column(modifier = Modifier.fillMaxWidth()) {
        listOf(
            "When your phone connects to the car you picked, or this device is placed on a dock, the app opens the Google app and taps its account switcher to put your primary account back.",
            "If the phone is locked, it wakes the screen and asks you to unlock, then finishes the switch.",
            "The button above does the same switch on demand, then restarts Android Auto so it picks up the account.",
            "Hands-free: long-press the app icon for the Reset my account shortcut. To use your voice, create a routine in the Google Home app with a starter phrase such as \"reset my account\" and the action Open app, Reset my account.",
            "Set battery usage to Unrestricted so Android doesn't stop the service in the background.",
        ).forEach {
            Text(
                text = it,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(bottom = 12.dp)
            )
        }
    }
}
