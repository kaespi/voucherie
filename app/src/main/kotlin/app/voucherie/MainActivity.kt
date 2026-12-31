package app.voucherie

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.voucherie.ui.App
import app.voucherie.ui.LockScreen
import app.voucherie.ui.VoucherieTheme

class MainActivity : FragmentActivity() {
    private val model: MainViewModel by viewModels { viewModelFactory { initializer { MainViewModel(voucherie) } } }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        Language.override(newBase)?.let(::applyOverrideConfiguration)
        Language.applyDefault(newBase) // Android resets it when the phone's configuration changes
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Again, because their names depend on the language
        voucherie.reminders.createChannel()
        voucherie.updates.createChannel()
        enableEdgeToEdge()
        // No screenshots, no screen recording, and no readable preview in the list of recent apps.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        if (savedInstanceState == null) follow(intent)
        setContent {
            VoucherieTheme {
                if (model.locked) LockScreen(onUnlock = ::askToUnlock) else App(model)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        follow(intent)
    }

    private fun follow(intent: Intent) {
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return // seen already
        if (intent.getBooleanExtra(EXTRA_UPDATE, false)) model.showUpdate()
        intent.getStringExtra(EXTRA_COUPON)?.let(model::openFromNotification)
        if (intent.data?.scheme == "voucherie") model.openResetLink(intent.dataString.orEmpty())
    }

    override fun onStart() {
        super.onStart()
        val away = model.leftAt?.let { SystemClock.elapsedRealtime() - it > LOCK_AFTER_MS } ?: false
        if (away) model.locked = true
        if (!voucherie.settings.appLock || !canLock(this)) model.locked = false
        model.leftAt = null
        if (model.locked) askToUnlock()
        model.onForeground()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) model.leftAt = SystemClock.elapsedRealtime()
    }

    private fun askToUnlock() {
        val prompt = BiometricPrompt(
            this, ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    model.locked = false
                }
            },
        )
        prompt.authenticate(
            BiometricPrompt.PromptInfo.Builder().setTitle(getString(R.string.unlock_title)).setAllowedAuthenticators(AUTHENTICATORS).build(),
        )
    }

    companion object {
        const val EXTRA_COUPON = "coupon"
        const val EXTRA_UPDATE = "update"
        private const val LOCK_AFTER_MS = 60_000L
        private const val AUTHENTICATORS = BIOMETRIC_WEAK or DEVICE_CREDENTIAL

        /**
         * False if the phone itself has no screen lock, because then there is nothing to ask for. Problems with
         * the fingerprint reader do not count: the PIN always works, and they must not open the app.
         */
        fun canLock(context: Context) = context.getSystemService(KeyguardManager::class.java).isDeviceSecure
    }
}
