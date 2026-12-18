package com.example

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.example.data.prefs.LocaleHelper
import com.example.data.prefs.SettingsRepository
import com.example.domain.model.AppLanguage
import com.example.domain.model.AppRoute
import com.example.domain.model.DocFormat
import com.example.domain.model.ThemeMode
import com.example.ui.screens.archive.ArchiveScreen
import com.example.ui.screens.archive.ArchiveViewModel
import com.example.ui.screens.home.HomeScreen
import com.example.ui.screens.home.HomeViewModel
import com.example.ui.screens.licenses.LicensesScreen
import com.example.ui.screens.office.OfficeEditorScreen
import com.example.ui.screens.office.OfficeEditorViewModel
import com.example.ui.screens.pdf.PdfScreen
import com.example.ui.screens.pdf.PdfViewModel
import com.example.ui.screens.rename.BatchRenameScreen
import com.example.ui.screens.rename.BatchRenameViewModel
import com.example.ui.screens.scanner.ScannerScreen
import com.example.ui.screens.scanner.ScannerViewModel
import com.example.ui.theme.DocBoxTheme
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {

    private val incomingUriFlow = MutableStateFlow<Uri?>(null)
    private var appliedLanguage: AppLanguage = AppLanguage.RU

    override fun attachBaseContext(newBase: Context) {
        val lang = SettingsRepository.getSavedLanguageSync(newBase)
        appliedLanguage = lang
        super.attachBaseContext(LocaleHelper.localizedContext(newBase, lang))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        extractIncomingUri(intent)?.let { incomingUriFlow.value = it }

        setContent {
            val app = application as DocBoxApp
            val themeMode by app.settingsRepository.themeMode.collectAsStateWithLifecycle(initialValue = ThemeMode.SYSTEM)
            val language by app.settingsRepository.appLanguage.collectAsStateWithLifecycle(initialValue = appliedLanguage)

            LaunchedEffect(language) {
                if (language != appliedLanguage) {
                    recreate()
                }
            }

            val darkTheme = when (themeMode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }

            DocBoxTheme(darkTheme = darkTheme) {
                DocBoxNavHost(incomingUriFlow = incomingUriFlow)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        extractIncomingUri(intent)?.let { incomingUriFlow.value = it }
    }

    private fun extractIncomingUri(intent: Intent?): Uri? {
        if (intent == null) return null
        return when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
            }
            else -> null
        }
    }
}

@Composable
private fun DocBoxNavHost(incomingUriFlow: MutableStateFlow<Uri?>) {
    val navController = rememberNavController()
    val homeViewModel: HomeViewModel = viewModel()
    val pendingExternalUri by incomingUriFlow.collectAsStateWithLifecycle()

    fun navigateToDoc(uri: Uri, name: String, format: DocFormat) {
        when {
            format == DocFormat.PDF -> navController.navigate(AppRoute.PdfViewer(uri.toString(), name))
            format.isArchive -> navController.navigate(AppRoute.ArchiveBrowser(uri.toString(), name))
            else -> navController.navigate(AppRoute.OfficeEditor(uri.toString(), name, format.name))
        }
    }

    LaunchedEffect(pendingExternalUri) {
        val uri = pendingExternalUri ?: return@LaunchedEffect
        val (name, format, _) = homeViewModel.recordOpenedUri(uri)
        incomingUriFlow.value = null
        navigateToDoc(uri, name, format)
    }

    NavHost(navController = navController, startDestination = AppRoute.Home) {
        composable<AppRoute.Home> {
            HomeScreen(
                viewModel = homeViewModel,
                onOpenDocument = { uri, name, format -> navigateToDoc(uri, name, format) },
                onOpenScanner = { navController.navigate(AppRoute.Scanner) },
                onOpenArchives = { uri, name ->
                    navController.navigate(
                        AppRoute.ArchiveBrowser(
                            uriString = uri?.toString().orEmpty(),
                            displayName = name.orEmpty()
                        )
                    )
                },
                onOpenBatchRename = { navController.navigate(AppRoute.BatchRename) },
                onOpenLicenses = { navController.navigate(AppRoute.Licenses) }
            )
        }

        composable<AppRoute.PdfViewer> { backStackEntry ->
            val route: AppRoute.PdfViewer = backStackEntry.toRoute()
            val vm: PdfViewModel = viewModel()
            PdfScreen(
                viewModel = vm,
                uriString = route.uriString,
                displayName = route.displayName,
                onBack = { navController.popBackStack() }
            )
        }

        composable<AppRoute.Scanner> {
            val vm: ScannerViewModel = viewModel()
            ScannerScreen(
                viewModel = vm,
                onBack = { navController.popBackStack() },
                onPdfSaved = { savedUri, name ->
                    navController.popBackStack()
                    navController.navigate(AppRoute.PdfViewer(savedUri.toString(), name))
                }
            )
        }

        composable<AppRoute.ArchiveBrowser> { backStackEntry ->
            val route: AppRoute.ArchiveBrowser = backStackEntry.toRoute()
            val vm: ArchiveViewModel = viewModel()
            ArchiveScreen(
                viewModel = vm,
                initialUriString = route.uriString,
                initialDisplayName = route.displayName,
                onBack = { navController.popBackStack() }
            )
        }

        composable<AppRoute.OfficeEditor> { backStackEntry ->
            val route: AppRoute.OfficeEditor = backStackEntry.toRoute()
            val vm: OfficeEditorViewModel = viewModel()
            OfficeEditorScreen(
                viewModel = vm,
                uriString = route.uriString,
                displayName = route.displayName,
                formatName = route.formatName,
                onBack = { navController.popBackStack() }
            )
        }

        composable<AppRoute.Licenses> {
            LicensesScreen(onBack = { navController.popBackStack() })
        }

        composable<AppRoute.BatchRename> {
            val vm: BatchRenameViewModel = viewModel()
            BatchRenameScreen(
                viewModel = vm,
                onBack = { navController.popBackStack() }
            )
        }
    }
}
