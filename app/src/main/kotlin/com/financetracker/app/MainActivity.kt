package com.financetracker.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.financetracker.app.ui.theme.FinanceTrackerTheme
import com.financetracker.core.parser.hdfc.HdfcDelimitedParser

/**
 * Minimal entry point for the offline Android app.
 *
 * Right now it confirms that `:app` compiles cleanly with Jetpack Compose
 * and links directly against the pure Kotlin `:core` module.
 */
class MainActivity : ComponentActivity() {
    private val hdfcParser = HdfcDelimitedParser()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            FinanceTrackerTheme {
                HomeScreen(
                    supportedBank = hdfcParser.bankName,
                    supportedFormat = hdfcParser.formatName,
                )
            }
        }
    }
}

@Composable
private fun HomeScreen(
    supportedBank: String,
    supportedFormat: String,
) {
    Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "FinanceTracker",
                style = MaterialTheme.typography.headlineMedium,
            )
            Text(
                text = "Offline personal tracker for UPI transfers and automatic loan payments.",
                style = MaterialTheme.typography.bodyLarge,
            )
            Card {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "Phase 1 ready",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = "Parser: $supportedBank ($supportedFormat)",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = "Permissions: none (no internet access)",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}
