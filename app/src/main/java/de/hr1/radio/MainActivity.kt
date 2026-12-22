package de.hr1.radio

import android.Manifest
import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Helle Statusleisten-Symbole erzwingen, da die App immer einen dunklen Hintergrund hat
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            Hr1RadioTheme {
                RadioScreen()
            }
        }
    }
}

@Composable
private fun Hr1RadioTheme(content: @Composable () -> Unit) {
    val colorScheme = darkColorScheme(
        primary = Color(0xFF00A3E0),
        onPrimary = Color.White,
        background = Color(0xFF071526),
        surface = Color(0xFF0B1F3A),
        onBackground = Color.White,
        onSurface = Color.White
    )
    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}

@Composable
private fun RadioScreen() {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current

    var controller by remember { mutableStateOf<MediaController?>(null) }
    var isPlaying by remember { mutableStateOf(false) }
    var isConnecting by remember { mutableStateOf(false) }
    var isAudioFocusPaused by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var hasRequestedNotificationPermission by rememberSaveable { mutableStateOf(false) }
    var lastToggleTimeMs by remember { mutableLongStateOf(0L) }

    // Benachrichtigungsberechtigung für Android 13+ (damit der Player im Sperrbildschirm erscheint)
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
        onResult = { /* Service läuft unabhängig davon weiter */ }
    )

    fun syncPlayerState(player: Player) {
        val playing = player.isPlaying
        val suppressed = player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE
        isPlaying = playing
        isAudioFocusPaused = player.playWhenReady && !playing && suppressed
        isConnecting = player.playWhenReady && !playing && !suppressed

        if (playing) {
            errorMessage = null
        } else if (!player.playWhenReady && errorMessage == "Verbindung unterbrochen – verbinde neu…") {
            errorMessage = "Keine Verbindung – erneut tippen"
        }
    }

    // Lifecycle-sichere Verbindung zum MediaSessionService (inkl. sauberem Release bei Abbruch)
    DisposableEffect(context) {
        val sessionToken = SessionToken(
            context,
            ComponentName(context, PlaybackService::class.java)
        )
        val controllerFuture = MediaController.Builder(context, sessionToken).buildAsync()
        var attachedController: MediaController? = null

        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                attachedController?.let(::syncPlayerState)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                attachedController?.let(::syncPlayerState)
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                attachedController?.let(::syncPlayerState)
            }

            override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
                attachedController?.let(::syncPlayerState)
            }

            override fun onPlayerError(error: PlaybackException) {
                errorMessage = "Verbindung unterbrochen – verbinde neu…"
                attachedController?.let(::syncPlayerState)
            }
        }

        controllerFuture.addListener(
            {
                if (controllerFuture.isCancelled) return@addListener
                val builtController = runCatching { controllerFuture.get() }.getOrNull() ?: return@addListener
                attachedController = builtController
                controller = builtController
                builtController.addListener(listener)
                syncPlayerState(builtController)
            },
            ContextCompat.getMainExecutor(context)
        )

        onDispose {
            attachedController?.removeListener(listener)
            attachedController = null
            controller = null
            MediaController.releaseFuture(controllerFuture)
        }
    }

    val isActive = isPlaying || isConnecting || isAudioFocusPaused

    // Sanfte Puls-Animation während das Radio läuft
    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = if (isPlaying) 1.09f else 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseScale"
    )

    val buttonColor by animateColorAsState(
        targetValue = if (isActive) Color(0xFFD9383A) else Color(0xFF0088CC),
        animationSpec = tween(durationMillis = 250),
        label = "buttonColor"
    )

    fun toggleRadio() {
        val activeController = controller ?: return

        // Doppelklick-Schutz (400 ms), damit ein versehentlicher Doppeltipp nicht sofort wieder stoppt
        val now = SystemClock.elapsedRealtime()
        if (now - lastToggleTimeMs < 400L) return
        lastToggleTimeMs = now

        haptics.performHapticFeedback(HapticFeedbackType.LongPress)

        if (isActive) {
            // Erst pause() setzen (playWhenReady = false bricht laufende Reconnects sofort ab),
            // dann stop() + clearMediaItems(), damit beim nächsten Start wieder echtes Live-Programm läuft
            errorMessage = null
            SleepTimer.cancel()
            activeController.pause()
            activeController.stop()
            activeController.clearMediaItems()
            syncPlayerState(activeController)
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasRequestedNotificationPermission) {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
                if (!granted) {
                    hasRequestedNotificationPermission = true
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }

            errorMessage = null
            isConnecting = true
            activeController.setMediaItem(StreamConfig.createMediaItem())
            activeController.prepare()
            activeController.play()
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color(0xFF0D2749),
                            Color(0xFF071526)
                        )
                    )
                )
                .systemBarsPadding()
                .padding(horizontal = 24.dp, vertical = 16.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                // Sendername
                Text(
                    text = "hr1",
                    fontSize = 54.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color.White,
                    letterSpacing = (-1).sp
                )

                Spacer(modifier = Modifier.height(40.dp))

                // Großer zentraler Start / Stopp-Knopf
                Box(contentAlignment = Alignment.Center) {
                    // Äußerer Pulsring bei aktiver Wiedergabe
                    if (isPlaying) {
                        Box(
                            modifier = Modifier
                                .size(256.dp)
                                .scale(pulseScale)
                                .background(
                                    color = buttonColor.copy(alpha = 0.22f),
                                    shape = CircleShape
                                )
                        )
                    }

                    Button(
                        onClick = { toggleRadio() },
                        enabled = controller != null,
                        shape = CircleShape,
                        contentPadding = PaddingValues(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = buttonColor,
                            contentColor = Color.White
                        ),
                        elevation = ButtonDefaults.buttonElevation(
                            defaultElevation = 12.dp,
                            pressedElevation = 4.dp
                        ),
                        modifier = Modifier
                            .size(240.dp)
                            .semantics {
                                contentDescription = if (isActive) "hr1 stoppen" else "hr1 starten"
                            }
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            if (isConnecting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(60.dp),
                                    color = Color.White,
                                    strokeWidth = 5.dp
                                )
                            } else {
                                Icon(
                                    painter = painterResource(
                                        id = if (isActive) R.drawable.ic_stop else R.drawable.ic_play
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(76.dp)
                                )
                            }

                            Spacer(modifier = Modifier.height(8.dp))

                            Text(
                                text = when {
                                    isConnecting -> "LÄDT…"
                                    isActive -> "STOPP"
                                    else -> "START"
                                },
                                fontSize = 26.sp,
                                maxLines = 1,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.5.sp
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(36.dp))

                // Kurze, klare Statusanzeige
                val statusText = when {
                    errorMessage != null -> errorMessage!!
                    isAudioFocusPaused -> "Pausiert (z. B. Anruf)"
                    isConnecting -> "Verbinde mit hr1…"
                    isPlaying -> "Läuft live"
                    controller == null -> "Initialisiere…"
                    else -> "Antippen zum Hören"
                }

                Text(
                    text = statusText,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (errorMessage != null) Color(0xFFFFB74D) else Color.White.copy(alpha = 0.78f),
                    textAlign = TextAlign.Center
                )

                // Platz immer reservieren, damit der große Knopf beim Start nicht verrutscht
                Box(
                    modifier = Modifier.height(64.dp),
                    contentAlignment = Alignment.BottomCenter
                ) {
                    if (isActive) {
                        SleepTimerButton()
                    }
                }
            }
        }
    }
}

@Composable
private fun SleepTimerButton() {
    val endAtMs by SleepTimer.endAtElapsedMs.collectAsState()
    var showDialog by remember { mutableStateOf(false) }
    var nowMs by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }

    LaunchedEffect(endAtMs) {
        while (endAtMs != null) {
            nowMs = SystemClock.elapsedRealtime()
            delay(1_000L)
        }
    }

    TextButton(onClick = { showDialog = true }) {
        Text(
            text = endAtMs?.let { "Stoppt in ${SleepTimer.remainingMinutes(it, nowMs)} Min." } ?: "Sleep-Timer",
            fontSize = 16.sp,
            color = Color.White.copy(alpha = 0.78f)
        )
    }

    if (showDialog) {
        AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text("Radio stoppen in …") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SleepTimer.OPTIONS_MINUTES.forEach { minutes ->
                        TextButton(
                            onClick = {
                                SleepTimer.start(minutes)
                                showDialog = false
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("$minutes Minuten", fontSize = 18.sp)
                        }
                    }
                    if (endAtMs != null) {
                        TextButton(
                            onClick = {
                                SleepTimer.cancel()
                                showDialog = false
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Timer ausschalten", fontSize = 18.sp)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showDialog = false }) { Text("Schließen") }
            }
        )
    }
}
