package net.coraxx.evbatteryinspector.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Feedback
import androidx.compose.material.icons.filled.PrivacyTip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import net.coraxx.evbatteryinspector.i18n.L
import net.coraxx.evbatteryinspector.vehicles.ProfileInfo

private const val REPO = "https://github.com/coraxx/EvBatteryInspector"

/** Version, project links, privacy and where the vehicle data comes from. */
@Composable
fun AboutScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    fun open(url: String) = context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    val divider = @Composable { HorizontalDivider(color = Theme.neutral.copy(alpha = 0.5f)) }

    Screen(L.aboutTitle, onBack = onBack) {
        item {
            Section {
                Column(Modifier.padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("EV Battery Inspector", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(L.aboutTagline, style = MaterialTheme.typography.bodyMedium, color = Theme.secondary)
                }
                divider()
                LabeledRow(L.aboutVersion, appVersion(context))
                divider()
                LabeledRow(L.aboutDeveloper, "Jan Arnold")
            }
        }
        item {
            Section(footer = L.aboutSupportText) {
                NavRow(Icons.Default.Code, L.aboutGithub) { open(REPO) }
                divider()
                NavRow(Icons.Default.Feedback, L.aboutReport) { open("$REPO/issues/new") }
            }
        }
        item {
            Section(footer = L.aboutPrivacyShort) {
                NavRow(Icons.Default.PrivacyTip, L.aboutPrivacy) { open("$REPO/blob/main/PRIVACY.md") }
                divider()
                NavRow(Icons.Default.Description, L.aboutLicence) { open("$REPO/blob/main/LICENSE") }
            }
        }
        item {
            Section(L.aboutCredits, footer = L.aboutDisclaimer) {
                for (info in ProfileInfo.all.filter { it.sources.isNotEmpty() }) {
                    Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(info.name)
                        for (source in info.sources) {
                            Text(source, style = MaterialTheme.typography.bodySmall, color = Theme.secondary)
                        }
                    }
                    divider()
                }
                NavRow(Icons.AutoMirrored.Filled.List, L.aboutCreditsAll) { open("$REPO/blob/main/NOTICE.md") }
            }
        }
    }
}
