package com.example

import android.app.Application
import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList
import android.os.Looper
import androidx.compose.runtime.snapshots.Snapshot
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.example.ui.viewmodel.MeasureViewModel
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.robolectric.Shadows
import java.util.concurrent.atomic.AtomicInteger

/**
 * JUnit rule that binds test-created [MeasureViewModel] instances to a [ViewModelStore]
 * and clears the store on teardown so [MeasureViewModel.onCleared] stops background threads,
 * thermal monitors, receivers, and coroutine scopes deterministically between tests.
 */
class ManagedViewModelRule : TestWatcher() {
    private val store = ViewModelStore()
    private val counter = AtomicInteger(0)

    fun create(app: Application): MeasureViewModel {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                if (modelClass.isAssignableFrom(MeasureViewModel::class.java)) {
                    return MeasureViewModel(app) as T
                }
                throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
            }
        }
        val key = "test_measure_vm_${counter.getAndIncrement()}"
        return ViewModelProvider(store, factory)[key, MeasureViewModel::class.java]
    }

    override fun starting(description: Description) {
        clearAppState()
    }

    override fun finished(description: Description) {
        store.clear()
        clearAppState()
        runCatching { Shadows.shadowOf(Looper.getMainLooper()).idle() }
        if (Snapshot.current.hasPendingChanges()) {
            Snapshot.sendApplyNotifications()
        }
    }

    private fun clearAppState() {
        runCatching {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            ctx.getSharedPreferences("measure_app_prefs", Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val localeManager = ctx.getSystemService(Context.LOCALE_SERVICE) as? LocaleManager
                localeManager?.applicationLocales = LocaleList.getEmptyLocaleList()
            }
        }
    }
}
