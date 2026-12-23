package com.botforge.harness.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable
fun BotForgeApp(vm: ChatViewModel) {
    val store = vm.store
    val reduced = rememberReducedMotion()
    val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
    val dark = when (store.themeMode.value) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> systemDark
    }
    androidx.compose.runtime.CompositionLocalProvider(
        LocalChatStore provides store,
        LocalViewModel provides vm,
        LocalReducedMotion provides reduced,
    ) {
        BotForgeTheme(dark = dark) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(LocalBotForgeColors.current.canvas)
                    .onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when {
                            event.key == Key.K && (event.isCtrlPressed || event.isMetaPressed) -> {
                                store.commandPaletteOpen.value = true
                                true
                            }
                            event.isAltPressed && event.key == Key.DirectionDown -> {
                                vm.cycleThread(1)
                                true
                            }
                            event.isAltPressed && event.key == Key.DirectionUp -> {
                                vm.cycleThread(-1)
                                true
                            }
                            else -> false
                        }
                    },
            ) {
                AdaptiveShell()
                if (store.drawerOpen.value) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.45f))
                            .clickable { store.drawerOpen.value = false },
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .width(300.dp),
                    ) {
                        NavigationDrawerContent(onClose = { store.drawerOpen.value = false })
                    }
                }
                if (store.settingsOpen.value) {
                    SettingsDialog(onDismiss = { store.settingsOpen.value = false })
                }
                if (store.commandPaletteOpen.value) {
                    CommandPaletteDialog(onDismiss = { store.commandPaletteOpen.value = false })
                }
            }
        }
    }
}

@Composable
private fun AdaptiveShell() {
    val store = LocalChatStore.current
    val vm = LocalViewModel.current
    val colors = LocalBotForgeColors.current
    val reduced = LocalReducedMotion.current
    var searchOpen by remember { mutableStateOf(false) }
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val width: Dp = maxWidth
        val desktop = width >= 1200.dp
        val tablet = width >= 768.dp && width < 1200.dp
        val sessionId = store.activeSessionId.value
        if (desktop) {
            var railWidth by remember { mutableStateOf(300.dp) }
            val densityProvider = LocalDensity.current
            Row(modifier = Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier
                        .width(railWidth)
                        .fillMaxHeight(),
                ) {
                    ThreadListPane(onOpenThread = { id ->
                        vm.selectSession(id)
                        store.activeSessionId.value = id
                    })
                }
                Box(
                    modifier = Modifier
                        .width(HANDLE_TARGET_WIDTH)
                        .fillMaxHeight()
                        .pointerInput(densityProvider) {
                            detectHorizontalDragGestures { _, dragAmount ->
                                val deltaDp = with(densityProvider) { dragAmount.toDp() }
                                railWidth = (railWidth + deltaDp).coerceIn(240.dp, 420.dp)
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .width(HAIRLINE_WIDTH)
                            .fillMaxHeight()
                            .background(colors.borderSubtle),
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                ) {
                    TopHeader(
                        sessionId = sessionId,
                        showBack = false,
                        onBack = {},
                        onOpenSettings = { store.settingsOpen.value = true },
                        onSearch = { searchOpen = true },
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        Box(modifier = Modifier.widthIn(max = 720.dp)) {
                            ChatThread(
                                sessionId = sessionId,
                                onOpenToolInspector = { callId ->
                                    vm.openInspector(InspectorTab.TOOL_TRACE, callId)
                                },
                                onOpenMemoryInspector = { ids ->
                                    vm.openInspector(InspectorTab.MEMORY, memoryIds = ids)
                                },
                            )
                        }
                    }
                }
                val inspectorWidth by animateDpAsState(
                    targetValue = if (store.inspectorOpen.value) INSPECTOR_WIDTH else 0.dp,
                    animationSpec = Motion.panel(reduced),
                    label = "inspectorWidth",
                )
                if (inspectorWidth > 0.dp) {
                    Box(
                        modifier = Modifier
                            .width(inspectorWidth)
                            .fillMaxHeight()
                            .clipToBounds(),
                    ) {
                        Box(
                            modifier = Modifier
                                .width(INSPECTOR_WIDTH)
                                .fillMaxHeight(),
                        ) {
                            InspectorPane(
                                onClose = { vm.closeInspector() },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
            }
        } else if (tablet) {
            Box(modifier = Modifier.fillMaxSize()) {
                Row(modifier = Modifier.fillMaxSize()) {
                    ThreadListPane(
                        onOpenThread = { id ->
                            vm.selectSession(id)
                            store.activeSessionId.value = id
                        },
                        modifier = Modifier.width(260.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        TopHeader(
                            sessionId = sessionId,
                            showBack = false,
                            onBack = {},
                            onOpenSettings = { store.settingsOpen.value = true },
                            onSearch = { searchOpen = true },
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            contentAlignment = Alignment.TopCenter,
                        ) {
                            Box(modifier = Modifier.widthIn(max = 720.dp)) {
                                ChatThread(
                                    sessionId = sessionId,
                                    onOpenToolInspector = { callId ->
                                        vm.openInspector(InspectorTab.TOOL_TRACE, callId)
                                    },
                                    onOpenMemoryInspector = { ids ->
                                        vm.openInspector(InspectorTab.MEMORY, memoryIds = ids)
                                    },
                                )
                            }
                        }
                    }
                }
                AnimatedVisibility(
                    visible = store.inspectorOpen.value,
                    enter = fadeIn(Motion.fade(reduced)),
                    exit = fadeOut(Motion.fade(reduced)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(colors.canvas.copy(alpha = 0.4f))
                            .clickable { vm.closeInspector() },
                    )
                }
                AnimatedVisibility(
                    visible = store.inspectorOpen.value,
                    enter = slideInHorizontally(Motion.panel(reduced)) { it },
                    exit = slideOutHorizontally(Motion.panel(reduced)) { it },
                    modifier = Modifier.align(Alignment.CenterEnd),
                ) {
                    InspectorPane(
                        onClose = { vm.closeInspector() },
                        modifier = Modifier
                            .width(INSPECTOR_WIDTH)
                            .fillMaxHeight(),
                    )
                }
            }
        } else {
            MobileShell(sessionId = sessionId, onSearch = { searchOpen = true })
        }
        if (searchOpen) {
            SearchInChatDialog(sessionId = sessionId, onDismiss = { searchOpen = false })
        }
    }
}

@Composable
private fun MobileShell(sessionId: String, onSearch: () -> Unit) {
    val store = LocalChatStore.current
    val vm = LocalViewModel.current
    val reduced = LocalReducedMotion.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val drag = remember { Animatable(0f) }
    val screen = store.mobileScreen.value
    BackHandler(enabled = screen != MobileScreen.LIST) {
        when (screen) {
            MobileScreen.INSPECTOR -> store.mobileScreen.value = MobileScreen.CHAT
            MobileScreen.CHAT -> store.mobileScreen.value = MobileScreen.LIST
            MobileScreen.LIST -> Unit
        }
    }
    LaunchedEffect(screen) {
        if (screen == MobileScreen.LIST) drag.snapTo(0f)
    }
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val widthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val closeThreshold = widthPx * SWIPE_BACK_FRACTION
        val velocityThreshold = with(density) { SWIPE_BACK_VELOCITY.toPx() }
        val progress = (drag.value / widthPx).coerceIn(0f, 1f)
        val settle = remember(reduced) {
            spring<Float>(stiffness = SPRING_STIFFNESS, dampingRatio = SPRING_DAMPING)
        }
        Box(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { translationX = -LIST_PARALLAX * widthPx * progress },
            ) {
                ThreadListPane(onOpenThread = { id ->
                    store.activeSessionId.value = id
                    vm.selectSession(id)
                    store.mobileScreen.value = MobileScreen.CHAT
                })
            }
            if (screen != MobileScreen.LIST) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            translationX = drag.value
                            alpha = 1f - progress * SCRIM_ALPHA
                        }
                        .draggable(
                            state = rememberDraggableState { delta ->
                                scope.launch {
                                    drag.snapTo((drag.value + delta).coerceIn(0f, widthPx))
                                }
                            },
                            orientation = Orientation.Horizontal,
                            onDragStopped = { velocity ->
                                scope.launch {
                                    val shouldClose = drag.value > closeThreshold || velocity > velocityThreshold
                                    if (shouldClose) {
                                        drag.animateTo(widthPx, settle)
                                        store.mobileScreen.value = MobileScreen.LIST
                                        drag.snapTo(0f)
                                    } else {
                                        drag.animateTo(0f, settle)
                                    }
                                }
                            },
                        ),
                ) {
                    when (screen) {
                        MobileScreen.CHAT -> {
                            Column(modifier = Modifier.fillMaxSize()) {
                                TopHeader(
                                    sessionId = sessionId,
                                    showBack = true,
                                    onBack = { store.mobileScreen.value = MobileScreen.LIST },
                                    onOpenSettings = { store.settingsOpen.value = true },
                                    onSearch = onSearch,
                                )
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f),
                                ) {
                                    ChatThread(
                                        sessionId = sessionId,
                                        onOpenToolInspector = { callId ->
                                            vm.openInspector(InspectorTab.TOOL_TRACE, callId)
                                        },
                                        onOpenMemoryInspector = { ids ->
                                            vm.openInspector(InspectorTab.MEMORY, memoryIds = ids)
                                        },
                                    )
                                }
                            }
                        }
                        MobileScreen.INSPECTOR -> {
                            Column(modifier = Modifier.fillMaxSize()) {
                                TopHeader(
                                    sessionId = sessionId,
                                    showBack = true,
                                    onBack = { store.mobileScreen.value = MobileScreen.CHAT },
                                    onOpenSettings = { store.settingsOpen.value = true },
                                    onSearch = onSearch,
                                )
                                InspectorPane(onClose = { store.mobileScreen.value = MobileScreen.CHAT })
                            }
                        }
                        MobileScreen.LIST -> Unit
                    }
                }
            }
        }
    }
}

private val HANDLE_TARGET_WIDTH = 8.dp

private val HAIRLINE_WIDTH = 1.dp

private val INSPECTOR_WIDTH = 340.dp

private const val LIST_PARALLAX = 0.25f

private const val SCRIM_ALPHA = 0.18f

private const val SWIPE_BACK_FRACTION = 0.35f

private val SWIPE_BACK_VELOCITY = 500.dp

private const val SPRING_STIFFNESS = 520f

private const val SPRING_DAMPING = 0.86f
