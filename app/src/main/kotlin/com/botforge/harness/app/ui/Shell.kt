package com.botforge.harness.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.material3.Snackbar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
                AdaptiveShell()
                store.snackbarMessage.value?.let { message ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        Snackbar(
                            modifier = Modifier
                                .widthIn(max = 420.dp)
                                .clickable { vm.consumeSnackbar() },
                            containerColor = LocalBotForgeColors.current.surfaceElevated,
                            contentColor = LocalBotForgeColors.current.textPrimary,
                        ) {
                            androidx.compose.material3.Text(message)
                        }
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
    var searchOpen by remember { mutableStateOf(false) }
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val width: Dp = maxWidth
        val desktop = width >= 1200.dp
        val tablet = width >= 768.dp && width < 1200.dp
        val sessionId = store.activeSessionId.value
        if (desktop) {
            var railWidth by remember { mutableStateOf(300.dp) }
            val densityProvider = LocalDensity.current
            val dragHandleWidth = 6.dp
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
                        .width(dragHandleWidth)
                        .fillMaxHeight()
                        .pointerInput(densityProvider) {
                            detectHorizontalDragGestures { _, dragAmount ->
                                val deltaDp = with(densityProvider) { dragAmount.toDp() }
                                railWidth = (railWidth + deltaDp).coerceIn(240.dp, 420.dp)
                            }
                        }
                        .background(colors.borderSubtle),
                )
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
                val inspectorOffset by animateFloatAsState(
                    targetValue = if (store.inspectorOpen.value) 0f else 1f,
                    animationSpec = Motion.panel(LocalReducedMotion.current),
                    label = "inspectorOffset",
                )
                if (store.inspectorOpen.value || inspectorOffset < 0.99f) {
                    Box(
                        modifier = Modifier
                            .width(340.dp)
                            .fillMaxHeight()
                            .graphicsLayer {
                                translationX = inspectorOffset * 340f * densityProvider.density
                                alpha = 1f - inspectorOffset
                            },
                    ) {
                        InspectorPane(
                            onClose = { vm.closeInspector() },
                            modifier = Modifier.fillMaxSize(),
                        )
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
                if (store.inspectorOpen.value) {
                    val backdropAlpha by animateFloatAsState(if (store.inspectorOpen.value) 0.4f else 0f, label = "tabletBackdrop")
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(colors.canvas.copy(alpha = backdropAlpha))
                            .clickable { vm.closeInspector() },
                    )
                    InspectorPane(
                        onClose = { vm.closeInspector() },
                        modifier = Modifier
                            .width(340.dp)
                            .align(Alignment.CenterEnd),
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
    var dragOffset by remember { mutableStateOf(0f) }
    BackHandler(enabled = store.mobileScreen.value != MobileScreen.LIST) {
        when (store.mobileScreen.value) {
            MobileScreen.INSPECTOR -> store.mobileScreen.value = MobileScreen.CHAT
            MobileScreen.CHAT -> store.mobileScreen.value = MobileScreen.LIST
            MobileScreen.LIST -> Unit
        }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { translationX = dragOffset },
    ) {
        when (store.mobileScreen.value) {
            MobileScreen.LIST -> {
                ThreadListPane(onOpenThread = { id ->
                    store.activeSessionId.value = id
                    vm.selectSession(id)
                    store.mobileScreen.value = MobileScreen.CHAT
                })
            }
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
                            .weight(1f)
                            .pointerInput(Unit) {
                                detectHorizontalDragGestures(
                                    onDragEnd = {
                                        if (dragOffset > SWIPE_BACK_PX) {
                                            store.mobileScreen.value = MobileScreen.LIST
                                        }
                                        dragOffset = 0f
                                    },
                                    onDragCancel = { dragOffset = 0f },
                                    onHorizontalDrag = { _, dragAmount ->
                                        if (dragAmount > 0f || dragOffset > 0f) {
                                            dragOffset = (dragOffset + dragAmount * DRAG_ELASTIC)
                                                .coerceAtLeast(0f)
                                        }
                                    },
                                )
                            },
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
        }
    }
}

private const val DRAG_ELASTIC = 0.15f

private const val SWIPE_BACK_PX = 160f
