package com.universalmusic.player

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import com.universalmusic.player.app.UiRequest
import com.universalmusic.player.app.ensureAppContainer
import com.universalmusic.player.platform.AndroidPlaybackService
import com.universalmusic.player.platform.BackupFilePickerRelay
import com.universalmusic.player.platform.MusicFolderPickerRelay
import com.universalmusic.player.platform.launchBackupOpenPicker
import com.universalmusic.player.platform.launchBackupSavePicker
import com.universalmusic.player.platform.initAndroidPlatform
import com.universalmusic.player.platform.launchMusicFolderPicker
import com.universalmusic.player.platform.logged
import com.universalmusic.player.ui.UniversalMusicApp
import com.universalmusic.player.ui.theme.resolveTheme
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException

class MainActivity : ComponentActivity() {
    private val requestAudioPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            ensureAppContainer().refreshLocalLibrary()
        }
    }

    private val openMusicFolder = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri: Uri? ->
        if (uri == null) {
            MusicFolderPickerRelay.complete(null)
            return@registerForActivityResult
        }
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching {
            contentResolver.takePersistableUriPermission(uri, flags)
        }.logged("Local", "folder access may not survive a restart")
        MusicFolderPickerRelay.complete(uri.toString())
    }

    private val saveBackup = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri: Uri? -> BackupFilePickerRelay.complete(uri) }

    private val openBackup = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? -> BackupFilePickerRelay.complete(uri) }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        initAndroidPlatform(applicationContext)
        launchMusicFolderPicker = { openMusicFolder.launch(null) }
        launchBackupSavePicker = { name -> saveBackup.launch(name) }
        // Many file managers report .json as plain text or octet-stream.
        launchBackupOpenPicker = { openBackup.launch(arrayOf("application/json", "text/*", "application/octet-stream")) }
        val container = ensureAppContainer()
        setContent {
            val settings by container.settings.collectAsState()
            val dark = resolveTheme(settings, isSystemInDarkTheme(), null, platform = "Android").palette.isDark
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightNavigationBars = !dark
                }
            }
            UniversalMusicApp(container) { darkStatus ->
                WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = !darkStatus
            }
        }
        requestLocalMediaPermission()
        handleLaunchIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        ensureAppContainer().apply {
            enableListeningHandoff()
            enableGuiPlayer()
            onAppForeground()
        }
    }

    override fun onStop() {
        // The process may be killed while backgrounded; persist the session before that.
        val container = ensureAppContainer()
        container.scope.launch { container.onAppBackground() }
        super.onStop()
    }

    override fun onDestroy() {
        if (launchMusicFolderPicker != null) {
            launchMusicFolderPicker = null
        }
        launchBackupSavePicker = null
        launchBackupOpenPicker = null
        super.onDestroy()
    }

    // launchMode is singleTask: when the app is already running, the OAuth redirect
    // arrives here instead of onCreate.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLaunchIntent(intent)
        setIntent(intent)
    }

    private fun handleLaunchIntent(intent: Intent?) {
        handleOpenNowPlaying(intent)
        handleSpotifyCallback(intent)
    }

    private fun handleOpenNowPlaying(intent: Intent?) {
        if (intent?.getBooleanExtra(AndroidPlaybackService.EXTRA_OPEN_NOW_PLAYING, false) != true) return
        intent.removeExtra(AndroidPlaybackService.EXTRA_OPEN_NOW_PLAYING)
        ensureAppContainer().requestUi(UiRequest.OPEN_NOW_PLAYING)
    }

    private fun handleSpotifyCallback(intent: Intent?) {
        val uri = intent?.data ?: return
        if (uri.scheme != "universalmusic" || uri.host != "spotify-callback") return
        lifecycleScope.launch {
            try {
                val container = ensureAppContainer()
                container.spotify.completeLogin(uri.toString())
                container.refreshSpotifyLibrary()
                Toast.makeText(this@MainActivity, "Spotify connected", Toast.LENGTH_SHORT).show()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                Toast.makeText(
                    this@MainActivity,
                    failure.message ?: "Spotify connection failed",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    private fun requestLocalMediaPermission() {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            requestAudioPermission.launch(permission)
        }
    }
}
