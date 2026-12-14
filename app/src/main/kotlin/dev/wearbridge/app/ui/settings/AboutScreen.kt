package dev.wearbridge.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.wearbridge.app.BuildConfig

@Composable
fun AboutScreen(padding: PaddingValues) {
    Column(
        Modifier
            .verticalScroll(rememberScrollState())
            .padding(top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 16.dp, start = 16.dp, end = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("WearBridge ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.headlineSmall)
        Text(
            "A local-first companion app for wearables. No account, no cloud, no internet permission.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Text("Licence", style = MaterialTheme.typography.titleMedium)
        Text(
            "WearBridge is free software under the GNU Affero General Public License v3.0. " +
                "You may use, study, share and modify it under that licence. The source code is published with every release.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Text("Acknowledgements", style = MaterialTheme.typography.titleMedium)
        Text(
            "Protocol knowledge was derived from studying Gadgetbridge (AGPL-3.0, © the Gadgetbridge contributors), " +
                "whose developers reverse-engineered these devices for interoperability. WearBridge is an independent " +
                "implementation and is not affiliated with Gadgetbridge or any device vendor. Product names are trademarks of their owners.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Text("Honest support levels", style = MaterialTheme.typography.titleMedium)
        Text(
            "Each device shows how it was tested: verified on hardware, simulator-tested, experimental, or detected only. " +
                "No device has been verified on real hardware yet for this version.",
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}
