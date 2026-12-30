package app.voucherie

import android.app.Application
import android.content.Context
import app.voucherie.core.DeviceKey
import app.voucherie.core.ReleaseSource
import app.voucherie.core.Repository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

open class VoucherieApp : Application() {
    /** For work that must finish even if the user leaves the screen, such as saving. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val settings by lazy { Settings(this) }
    val repository by lazy { Repository(SqliteStore(this), createDeviceKey()) }
    val reminders by lazy { ReminderScheduler(this, repository, settings) }

    val updates by lazy { Updates(this, settings, createReleaseSource()) }

    val scanner by lazy { CouponScanner(createPictureReader()) }

    protected open fun createPictureReader(): PictureReader = MlKitReader
    protected open fun createReleaseSource() = ReleaseSource()
    protected open fun createDeviceKey(): DeviceKey = KeystoreKey()

    override fun onCreate() {
        super.onCreate()
        Language.handOver(this)
        Language.applyDefault(this)
        reminders.createChannel()
        reminders.scheduleNext()
        updates.createChannel()
        updates.schedule()
        scope.launch {
            repository.state.filter { it.loaded }.map { it.account?.signedOut == false }.distinctUntilChanged()
                .collect { signedIn -> SyncWorker.setPeriodic(this@VoucherieApp, signedIn) }
        }
    }
}

val Context.voucherie: VoucherieApp get() = applicationContext as VoucherieApp
