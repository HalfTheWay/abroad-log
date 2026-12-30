package app.abroadlog

import android.graphics.Color
import android.os.Bundle
import android.text.format.DateFormat
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val vm: Vm by viewModels()

    /** Reads the phone's 12/24 hour setting. Returns true when it changed since the last read. */
    private fun syncClock(): Boolean {
        val h12 = !DateFormat.is24HourFormat(this)
        val changed = TimeFmt.h12 != h12
        TimeFmt.h12 = h12
        return changed
    }

    override fun onResume() {
        super.onResume()
        if (syncClock()) recreate()   // the setting was changed while the app was in the background
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) Splash.show = true
        syncClock()
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        val st = Store(this)
        if (st.key().isNotEmpty()) PollWorker.schedule(this, st.bool("bg", true))
        // While the app is on screen it refreshes every 30 s (longer after failures). When closed, PollWorker takes over.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // Coming back (for example after unpausing the key in Torn) tries again at once.
                vm.wake()
                while (true) {
                    vm.refresh()
                    // Checked every few seconds, so leaving the always-on screen goes straight back to the short interval.
                    var waited = 0L
                    do {
                        delay(5_000)
                        waited += 5_000
                    } while (waited < if (Aod.on) maxOf(vm.nextDelay(), 120_000L) else vm.nextDelay())
                }
            }
        }
        setContent { AbroadTheme { Root(vm) } }
    }
}
