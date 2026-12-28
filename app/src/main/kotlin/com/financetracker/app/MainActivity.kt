package com.financetracker.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.content.IntentCompat
import com.financetracker.app.data.db.FinanceTrackerDatabase
import com.financetracker.app.data.repository.FinanceRepository
import com.financetracker.app.ui.FinanceApp
import com.financetracker.app.ui.FinanceViewModel
import com.financetracker.app.ui.theme.FinanceTrackerTheme

/**
 * Single-activity entry point for the offline FinanceTracker app.
 *
 * Also acts as a share target (`ACTION_SEND`) so statement files can be shared
 * straight from Mail or Files apps into FinanceTracker without cloud uploads.
 */
class MainActivity : ComponentActivity() {

    private val viewModel: FinanceViewModel by viewModels {
        val database = FinanceTrackerDatabase.getInstance(applicationContext)
        FinanceViewModel.Factory(FinanceRepository(database))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIncomingShare(intent)
        setContent {
            FinanceTrackerTheme {
                FinanceApp(viewModel = viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingShare(intent)
    }

    private fun handleIncomingShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val uri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            ?: return
        viewModel.setPendingSharedUri(uri)
    }
}
