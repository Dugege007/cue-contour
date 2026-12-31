package io.github.dugege007.cuecontour

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import io.github.dugege007.cuecontour.capture.StripeStore
import io.github.dugege007.cuecontour.core.TableProfiles
import io.github.dugege007.cuecontour.ui.CueContourApp
import io.github.dugege007.cuecontour.ui.CueContourTheme
import io.github.dugege007.cuecontour.ui.Skin

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        StripeStore.open(applicationContext)
        val preferences = getSharedPreferences("appearance", MODE_PRIVATE)
        setContent {
            var skin by remember {
                mutableStateOf(Skin.fromId(preferences.getString("skin", null)))
            }
            var profile by remember {
                mutableStateOf(TableProfiles.find(preferences.getString("table", null)) ?: TableProfiles.STUDY)
            }
            CueContourTheme(skin) {
                CueContourApp(
                    skin, profile,
                    onSkinChange = { next ->
                        skin = next
                        preferences.edit { putString("skin", next.id) }
                    },
                    onProfileChange = { next ->
                        profile = next
                        preferences.edit { putString("table", next.table.revision) }
                    },
                )
            }
        }
    }
}
