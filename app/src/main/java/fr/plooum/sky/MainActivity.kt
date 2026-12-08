package fr.plooum.sky

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import fr.plooum.sky.ui.SkyScreen
import fr.plooum.sky.ui.theme.PlooumSkyTheme

class MainActivity : ComponentActivity() {
    private val vm: SkyViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            PlooumSkyTheme {
                SkyScreen(vm)
            }
        }
    }
}
