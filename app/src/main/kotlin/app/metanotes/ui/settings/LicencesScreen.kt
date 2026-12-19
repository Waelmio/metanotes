package app.metanotes.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.metanotes.R

/** One open-source library in the app, with its licence. Written by hand: the list changes only with a new library. */
private data class Library(val name: String, val by: String, val licence: Int, val notice: String? = null)

private const val APACHE_URL = "https://www.apache.org/licenses/LICENSE-2.0"

private val COMMONMARK_NOTICE = """
Copyright (c) 2015, Robin Stocker
All rights reserved.

Redistribution and use in source and binary forms, with or without modification, are permitted provided that the following conditions are met:

* Redistributions of source code must retain the above copyright notice, this list of conditions and the following disclaimer.

* Redistributions in binary form must reproduce the above copyright notice, this list of conditions and the following disclaimer in the documentation and/or other materials provided with the distribution.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
""".trim()

private val CALENDAR_NOTICE = """
Copyright (c) 2019 Kizito Nwose

Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
""".trim()

/** Every library shipped in the app (test-only libraries and build tools are not shipped, so not listed). */
private val LIBRARIES = listOf(
    Library("commonmark-java 0.33.0 (with its tables, strikethrough and task list extensions)", "Robin Stocker and contributors", R.string.licences_bsd2, COMMONMARK_NOTICE),
    Library("Kotlin standard library 2.5.0", "JetBrains", R.string.licences_apache),
    Library("kotlinx.coroutines 1.11.0, kotlinx.serialization 1.13.0", "JetBrains", R.string.licences_apache),
    Library("OkHttp 5.5.1 and Okio", "Square", R.string.licences_apache),
    Library("Coil 3.7.0", "Coil Contributors", R.string.licences_apache),
    Library("ZXing core 3.5.4", "ZXing authors", R.string.licences_apache),
    Library("dav4jvm 5.0.0 (unchanged; source: github.com/bitfireAT/dav4jvm)", "bitfire web engineering", R.string.licences_mpl2),
    Library("Ktor client 3.6.2 and kotlinx-io", "JetBrains", R.string.licences_apache),
    Library("Guava 33.7.2", "The Guava Authors", R.string.licences_apache),
    Library("Reorderable 3.1.0", "Calvin Liang", R.string.licences_apache),
    Library("Calendar 2.10.1", "Kizito Nwose", R.string.licences_mit, CALENDAR_NOTICE),
    Library("Dagger / Hilt 2.61", "Google", R.string.licences_apache),
    Library("Jetpack Compose (BOM 2026.12.00), Activity 1.13.0", "The Android Open Source Project", R.string.licences_apache),
    Library("Navigation 3 1.2.2, Lifecycle 2.11.1, Hilt for AndroidX 1.4.0", "The Android Open Source Project", R.string.licences_apache),
    Library("Room 2.8.5, DataStore 1.3.0, WorkManager 2.12.0", "The Android Open Source Project", R.string.licences_apache),
    Library("CameraX 1.7.0, AndroidX Browser 1.10.0", "The Android Open Source Project", R.string.licences_apache),
)

/** Settings › About: the app's licence and the open-source libraries it is built with. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LicencesScreen(onBack: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.licences_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) } },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp)) {
            Text(stringResource(R.string.licences_app), fontSize = 15.sp, lineHeight = 22.sp)
            Text(APACHE_URL, fontSize = 14.sp, color = c.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
            Text(
                stringResource(R.string.licences_libraries),
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = c.primary,
                modifier = Modifier.padding(top = 24.dp, bottom = 4.dp),
            )
            for (lib in LIBRARIES) {
                Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                    Text(lib.name, fontSize = 16.sp)
                    Text("${lib.by} · ${stringResource(lib.licence)}", fontSize = 14.sp, color = c.onSurfaceVariant)
                }
                HorizontalDivider(color = c.outlineVariant)
            }
            Text(stringResource(R.string.licences_apache) + ": " + APACHE_URL, fontSize = 13.sp, color = c.onSurfaceVariant, modifier = Modifier.padding(top = 16.dp))
            // Licences that ask for their notice to be shown with the app.
            for (lib in LIBRARIES) if (lib.notice != null) {
                Text(lib.name.substringBefore(" ("), fontSize = 13.sp, fontWeight = FontWeight.Bold, color = c.primary, modifier = Modifier.padding(top = 24.dp, bottom = 6.dp))
                Text(lib.notice, fontSize = 12.sp, lineHeight = 17.sp, fontFamily = FontFamily.Monospace, color = c.onSurfaceVariant)
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
