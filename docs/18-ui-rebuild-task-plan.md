# BotForge Complete Engineering & UI Rebuild Task Plan

> **Root-Cause Diagnosis Summary (Verified Against `a2006-dev/botforge-harness` Source):**
> Opening the app does **not** hang or crash (`MainActivity.kt` simply calls `enableEdgeToEdge()` and renders `BotForgeApp(vm)`). It looks like *"just a 'Local Agent' row and nothing else"* because of **four compounding UX defects**:
> 1. `ChatViewModel.kt` (`bootstrapSession()`) seeds a single empty session: `title = "Local Agent"`, `preview = ""` (`"No messages"`), `kind = SessionKind.AGENT`.
> 2. `ChatState.kt` defaults to `MobileScreen.LIST`, and on phones (`< 768.dp`), `Shell.kt` renders **only `ThreadListPane`**—no `TopHeader`, no Settings icon, no drawer, no Plugin Market, no Approvals, no Inspector.
> 3. `Dialogs.kt` **already implements** `SettingsDialog` (Provider, API endpoint, API key, Model name, Token/Cost budgets, Shell tiers) and `CommandPaletteDialog`, **but**:
>    - `SettingsDialog` is buried inside `TopHeader`'s `⋮` menu (**only visible after tapping into `"Local Agent"`**).
>    - `CommandPaletteDialog` is bound only to hardware `Ctrl+K` / `Meta+K` (**completely unreachable on touch phones**).
> 4. `HarnessHolder.kt` silently falls back to `OfflineModelGateway` when `settings.toResolvedConfig(modelSettings) == null` (replying `"未配置模型提供方，Harness 以离线模式运行。"`), while `Header.kt` **hardcodes `subtitle = "Online"`** instead of reflecting offline/unconfigured state.

---

## Execution Order Overview

| Phase | Priority | Scope | Target Files |
|---|---|---|---|
| **Phase 0** | P0 (Blocker) | Fix First-Run Experience, Navigation Chrome & Offline State Honesty | `ThreadList.kt`, `Header.kt`, `Shell.kt`, `ChatState.kt`, `ChatViewModel.kt`, `HarnessHolder.kt`, `Dialogs.kt` |
| **Phase 1** | P0 (Foundation) | Complete Material 3 Color Roles, Typography Scale, Light/Dark Contrast | `Theme.kt`, `Composer.kt`, `ChatThread.kt`, `ThreadList.kt` |
| **Phase 2** | P1 (Core Fix) | True Edge-to-Edge Layered Chrome, Real Blur & Telegram Push/Pop Navigation | `Shell.kt`, `Header.kt`, `Motion.kt` |
| **Phase 3** | P1 (Chat Core) | Fix Z-Order / O(N²) / Reverse Scroll, Bubbles, Inline Cursor & Markdown | `ChatThread.kt`, `MessageBubble.kt`, `Markdown.kt`, `ToolPills.kt` |
| **Phase 4** | P1 (Input & List) | Rebuild `ThreadList.kt` & `Composer.kt` (Soft Keyboard Send, `/` Menu, Swipe Archive) | `ThreadList.kt`, `Composer.kt`, `ApprovalCard.kt`, `Inspector.kt` |
| **Phase 5** | P2 (Perf & Polish) | 120 Hz Frame-Coalesced Streaming, Haptics, `BaselineProfile` | `ChatViewModel.kt`, `ChatState.kt`, `Motion.kt`, `baselineprofile` |
| **Phase 6** | P2 (Harness & Memory) | Close Audit Gaps, Budgets, `SUPERSEDE` Backfill, SSE Resume Tests, Repo Drift | `HarnessHolder.kt`, `memory-core`, `harness-tools`, `docs/` |

---

## Phase 0 — Fix First-Run Experience & Discoverability (Do This First!)

**Goal:** When a user opens the app on a phone for the first time, it must look like a complete, living Telegram-grade AI workspace—never a dead screen with one `"Local Agent"` row.

### Tasks
1. **Add First-Class Home Chrome to `ThreadListPane` (Mobile & Desktop):**
   - Replace the bare `"Chats"` + `+` header with a crisp `56.dp` top bar containing:
     - Left: Drawer / Menu button (`Icons.Rounded.Menu`) opening a clean Telegram-style **navigation sheet/drawer** with: `Settings`, `Model Providers`, `Plugin Market`, `Approvals` (with live pending badge), `Developer Tools` (`Start Harness Service`, `Request Shizuku permission` behind a divider), and `Dark/Light Theme` toggle.
     - Center/Left-aligned title: `"BotForge"`.
     - Right: Search icon (toggles compact pill search bar) + New Chat (`Icons.Outlined.EditSquare`) button.
2. **Surface Unconfigured Provider State Honestly (Kill the Fake `"Online"`):**
   - Expose a reactive `connectionStatus: StateFlow<ConnectionStatus>` (`Configured(modelName)` / `OfflineUnconfigured` / `Thinking` / `RunningTool(name, step)` / `AwaitingApproval` / `Error(msg)`) from `HarnessHolder.kt` → `ChatViewModel.kt`.
   - In `Header.kt`, bind `subtitle` directly to `connectionStatus` (never hardcode `"Online"`!).
   - When `settings.toResolvedConfig(modelSettings) == null`:
     - Show a sleek, dismissible **setup banner** at the top of `ThreadListPane` (and inside `ChatThread` if opened): `"No model provider configured · Tap to connect API key & model"` → opens `SettingsDialog` directly on the Provider tab.
     - Add a one-tap **Get Started / Configure Model** card inside the empty `"Local Agent"` chat screen alongside 3 tappable starter prompts.
3. **Make `CommandPaletteDialog` Accessible on Touch:**
   - Trigger `CommandPaletteDialog` from a quick-action button or pull-down gesture on the chat list—do not limit it to `Ctrl+K` / `Meta+K`.
4. **Fix Inconsistent Session Selection:**
   - Route Desktop, Tablet, and Mobile thread taps identically through `vm.selectSession(id)` in `Shell.kt`.

### Copy-Paste Prompt for Your Agent (Phase 0)
> *"Fix the broken first-run experience in `botforge-harness` (`app/src/main/kotlin/com/botforge/harness/app/`). Right now `MainActivity` opens on `MobileScreen.LIST`, rendering only `ThreadListPane` with a single empty `Local Agent` row, hiding `SettingsDialog`, `Plugin Market`, `Approvals`, and `Inspector` inside `TopHeader` (which is only visible after entering a chat). Meanwhile `HarnessHolder` falls back to `OfflineModelGateway` when no provider is configured, yet `Header.kt` hardcodes `subtitle = \"Online\"`.*
>
> *Implement:*
> *1. Expose a reactive `ConnectionStatus` (`OfflineUnconfigured`, `Ready(modelName)`, `Thinking`, `RunningTool(name, detail)`, `AwaitingApproval`, `Error(msg)`) from `HarnessHolder.kt` -> `ChatViewModel.kt`. Replace the hardcoded `\"Online\"` subtitle in `Header.kt`.*
> *2. Add a Telegram-style `ModalNavigationDrawer` (opened by a leading menu icon in `ThreadListPane`'s top bar) giving immediate access on Mobile, Tablet, and Desktop to: `New Chat`, `Model Providers / Settings`, `Plugin Market`, `Approvals` (with live count badge), `Theme Toggle`, and a separated `Developer` section (`Start Harness Service`, `Request Shizuku permission`).*
> *3. Add a compact, non-intrusive setup banner in both `ThreadListPane` and empty `ChatThread` when `connectionStatus == OfflineUnconfigured`, with a `Configure Provider` button that opens `SettingsDialog` directly.*
> *4. Add a touch-accessible trigger for `CommandPaletteDialog` (keep `Ctrl+K` / `Meta+K` too).*
> *5. Route ALL session-list clicks across Mobile, Tablet, and Desktop in `Shell.kt` through `vm.selectSession(id)`.*
> *6. Add a proper empty-chat welcome card inside `ChatThread.kt` showing the agent avatar, concise status, and 3 tappable starter prompts."*

---

## Phase 1 — Design System, Full M3 Roles & Contrast Fix (`Theme.kt`)

### Tasks
1. **Populate ALL Material 3 `ColorScheme` Roles:**
   - Map `primary`, `onPrimary`, `secondary`, `onSecondary`, `background`, `onBackground`, `surface`, `onSurface`, `surfaceVariant`, `onSurfaceVariant`, `surfaceContainerLowest/Low/Default/High/Highest`, `outline`, `outlineVariant`, `error`, `onError`.
   - Purpose: Zero default M3 purple/gray leaking into `DropdownMenu`, `AlertDialog`, `TextField`, or `ModalNavigationDrawer`.
2. **Pass Custom `Typography` & `Shapes` into `MaterialTheme`:**
   - `headerTitle`: `16.sp`, `SemiBold`, `lineHeight = 20.sp`
   - `headerSubtitle`: `12.5.sp`, `Normal`
   - `threadTitle`: `15.sp`, `Medium`
   - `threadPreview`: `13.5.sp`, `Normal`, `lineHeight = 18.sp`
   - `messageBody`: `15.sp`, `Normal`, `lineHeight = 21.5.sp`
   - `metaTime`: `11.sp`, `fontFeatureSettings = "tnum"`
   - `codeBody`: `13.sp`, `Monospace`, `lineHeight = 19.sp`
3. **Fix Every Light-Mode Contrast Bug:**
   - Add `onAccent = Color.White` to `BotForgeColors`.
   - **`Composer.kt`:** Replace `colors.textPrimary` (black `#14191F` in light mode!) on the `#3390EC` Send button with `colors.onAccent` (pure white). Dim disabled Send button (`alpha = 0.38f`) when input is blank & idle.
   - **`ChatThread.kt` & `ThreadList.kt`:** Replace `colors.canvas` (light gray `#E6EBEE`) inside `streamingCount` and `UnreadBadge` with `colors.onAccent` (pure white).

### Copy-Paste Prompt for Your Agent (Phase 1)
> *"Rewrite `app/src/main/kotlin/com/botforge/harness/app/ui/Theme.kt` using calm Telegram Night Slate (dark) and Telegram Daylight (light) tokens. Populate EVERY Material 3 `darkColorScheme` / `lightColorScheme` role (including `surfaceVariant`, `surfaceContainerLowest` through `surfaceContainerHighest`, `outline`, `outlineVariant`, `secondary`, `onSurfaceVariant`) so zero default M3 purple leaks into dialogs, menus, or drawers. Add `onAccent = Color.White` to `BotForgeColors`. Pass a distinct `Typography` hierarchy (`headerTitle 16sp SemiBold`, `headerSubtitle 12.5sp`, `threadTitle 15sp Medium`, `messageBody 15sp/21.5sp`, `metaTime 11sp tnum`, `codeBody 13sp Mono`) and custom `Shapes` into `MaterialTheme`. Fix every dark/canvas-text-on-accent contrast bug in `Composer.kt`, `ChatThread.kt`, and `ThreadList.kt`, and dim the inactive Send button."*

---

## Phase 2 — True Layered Edge-to-Edge Chrome & Telegram Motion (`Shell.kt`, `Header.kt`)

### Tasks
1. **Replace `Column` Stack with True `Box` Overlay (`enableEdgeToEdge()`):**
   - `ChatThread` fills the entire height behind `Header` and `Composer` using `contentPadding = PaddingValues(top = statusBar + 56.dp, bottom = composerHeight + navBar + 12.dp)`.
   - Apply `statusBarsPadding()` to `Header` and `navigationBarsPadding().imePadding()` to `Composer`.
   - **Real Blur on API 31+:** Use `dev.chrisbanes.haze:haze` (or `Modifier.graphicsLayer { renderEffect = RenderEffect.createBlurEffect(...) }`) on Android 12+; fall back cleanly to `90%` tinted surface + `1.dp` hairline on API 26–30.
2. **Fix Tablet & Desktop Inspector Animations:**
   - Tablet: Remove `if (store.inspectorOpen.value)` wrapper around `animateFloatAsState`; use `AnimatedVisibility` / `Animatable` so both scrim fade and slide enter/exit smoothly.
   - Desktop: Animate Inspector width smoothly (no jumping from `340.dp` → `0.dp` at `0.99f`).
   - Replace the thick solid `6.dp` drag handle with a `1.dp` hairline centered inside an invisible `8.dp` hover-highlighted hit target.
3. **Rebuild Mobile Push/Pop Stack & Swipe-Back:**
   - Keep `ThreadListPane` mounted underneath `ChatPane` with parallax (`-0.25f * width * (1f - progress)` + subtle scrim).
   - Replace hardcoded `SWIPE_BACK_PX = 160f` with density-independent threshold (`35%` of screen width OR velocity `>= 500.dp/s`).
   - Allow dragging from `TopHeader` as well as chat body; settle smoothly with `spring(stiffness = 520f, dampingRatio = 0.86f)`.
   - Wire Android `PredictiveBackHandler` to the same normalized `progress` float.
4. **Fix `Header.kt` Icon Semantics:**
   - Replace hamburger `Icons.Default.Menu` (currently opens the RIGHT Inspector!) with `Icons.Outlined.DockToLeft` or `Icons.Outlined.Info`.
   - Separate debug actions in the overflow menu behind a `HorizontalDivider` labeled `Developer`.

### Copy-Paste Prompt for Your Agent (Phase 2)
> *"Rebuild `Shell.kt` and `Header.kt` for true Telegram-native edge-to-edge layering. Switch the chat pane from a `Column` to a `Box` so `ChatThread` scrolls physically underneath a translucent `Header` (real backdrop blur on API 31+ via Haze/`RenderEffect`, clean 90% scrim + `1.dp` hairline fallback on API 26–30) and floating `Composer` with proper `statusBarsPadding()`, `navigationBarsPadding()`, and `imePadding()`. Fix Tablet Inspector so scrim + slide animate smoothly on BOTH open and close; animate Desktop Inspector width smoothly without snapping; replace the thick `6.dp` divider with a `1.dp` hairline inside an `8.dp` hoverable hit target. On Mobile, keep `ThreadListPane` mounted underneath `ChatPane` with parallax push/pop transitions, left-edge swipe-back (including on `TopHeader`), velocity-aware dp threshold (`>= 500.dp/s` or `> 35%` width), spring rebound, and `PredictiveBackHandler`. Replace the hamburger Inspector icon in `Header.kt` with a right-panel icon and separate Developer items behind a divider."*

---

## Phase 3 — Zero-Jank `ChatThread.kt` & Telegram `MessageBubble.kt`

### Tasks
1. **Fix `ChatThread.kt` Bugs:**
   - Move Floating Date Pill **AFTER** `LazyColumn` in `Box` so messages never draw on top of it.
   - Under `reverseLayout = true`, read `layoutInfo.visibleItemsInfo.lastOrNull()?.index` (topmost visible message, **not** `firstVisibleItemIndex`). Suppress initial flash on empty chat or new-message arrival.
   - Precompute `List<ChatDisplayRow>` and group metadata (`isFirstInGroup`, `isLastInGroup`, `dateHeader`) in `ChatViewModel` — **delete** the O(N²) `messages.indexOfFirst { it.id == message.id }` inside `items(reversed)`.
   - Fix `nearBottom` offset math accurately under `reverseLayout = true`.
   - Clip Scroll-to-Bottom FAB to `CircleShape` with `elevation` + hairline border; fix unread badge text color to pure white (`onAccent`).
   - Anchor `SnackbarHost` **above** `Composer` so toasts never cover the input box.
2. **Rebuild `MessageBubble.kt` (True Telegram Bubbles):**
   - **120s grouping:** `3.dp` spacing inside group, `10.dp` between groups. Outer corners `16.dp`, inner grouped corners `6.dp`. Cached `GenericShape` tail **only** on the last bubble of a group.
   - **In-bubble timestamp:** Place `11.sp` `tnum` timestamp + status checkmarks (`clock / ✓ / !`) inside bottom-right of the bubble instead of an extra external row.
   - **Inline streaming cursor:** Render the blinking cursor **inline** at the end of the text (`AnnotatedString` / `InlineTextContent`), NEVER as a separate block below `SelectionContainer`.
   - **Full Markdown + Code Blocks:** Support **bold**, *italic*, ~~strikethrough~~, `[links](url)`, headings, bullet/numbered lists, blockquotes, and tables. Give code blocks a distinct elevated header bar (`language` + `Copy` icon that morphs to `Copied ✓` for `1.5s`) and lazy syntax highlighting.
   - **Unified Width & Memory Badge:** Match tool-pill container max width to bubble max width (`min(82% width, 600.dp)`). Fix `"1 memories used"` → `"1 memory"` / `"N memories"` with a small icon in `12.sp` UI font (not `monoSmall`).
   - **Deterministic Gradient Avatars:** 8 calm hue pairs hashed from `sessionId` instead of identical single-tint blue circles.

### Copy-Paste Prompt for Your Agent (Phase 3)
> *"Fix every bug in `ChatThread.kt` and rebuild `MessageBubble.kt`. In `ChatThread.kt`: precompute display rows + 120s grouping flags inside `ChatViewModel` to eliminate the O(N²) `indexOfFirst` inside `LazyColumn`; move the Floating Date Pill AFTER `LazyColumn` so it paints on top; read the TOPMOST visible item under `reverseLayout = true` (`visibleItemsInfo.lastOrNull()?.index`) without flashing on empty/new messages; fix `nearBottom` detection; clip the Scroll-to-Bottom FAB to `CircleShape` with elevation, border, and white badge text; anchor `SnackbarHost` above `Composer`. In `MessageBubble.kt`: render cached bubble tails only on the last bubble of a group (`3.dp` intra-group gap, `10.dp` inter-group gap); tuck `11.sp` `tnum` timestamps + status ticks inside the bottom-right corner; put the blinking streaming cursor INLINE at text end (not below `SelectionContainer`); upgrade Markdown to support bold, italic, links, headings, lists, blockquotes, tables, and distinct code-block headers with `Copied ✓` feedback; unify bubble and tool-pill max width; pluralize the memory badge properly (`1 memory` / `N memories`) with an icon; and use deterministic 8-hue gradient avatars."*

---

## Phase 4 — Rebuild `ThreadList.kt` & `Composer.kt`

### Tasks
1. **`ThreadList.kt`:**
   - Replace bloated `56.dp` M3 `TextField` with a compact `38.dp` rounded pill search bar (`BasicTextField` + leading search icon + trailing clear `×`).
   - Replace `weight(1f)` folder tabs with scrollable pill tabs (`LazyRow` / `ScrollableTabRow`) + animated sliding indicator so `260.dp` tablet width never crushes text.
   - Remove permanent `20.dp` Pin/Mute buttons from every row (and eliminate duplicate icons next to titles!). Show compact status icons *only* when pinned/muted.
   - **Wire the dead `onToggleArchive` callback** + `Pin`, `Mute`, and `Delete` into `SwipeToDismissBox` and a long-press context menu (all targets `>= 48.dp`).
   - Add a clean empty-filter state (`"No matching chats"` + `Clear filter` button).
2. **`Composer.kt`:**
   - Wire `KeyboardActions(onSend = { ... })` alongside hardware `Key.Enter` so the soft keyboard Send key actually works!
   - Match `BasicTextField` `TextStyle(fontSize = 15.sp, lineHeight = 21.sp)` to the placeholder; set `minHeight = 40.dp` vertically centered with the `40.dp` side buttons; cap max height at `144.dp` (~6 lines, NOT `320.dp`).
   - Fix `/` command popup trigger to `text.startsWith("/")` (works immediately when typing `/`, not `text.length > 1`). Style rows cleanly (tinted icon + bold `/cmd` + muted subtitle).
   - Upgrade attachments strip to a horizontal `LazyRow` with rounded `64.dp` thumbnail previews + remove `×` badge.
   - Make `Send ↔ Stop` a crisp circular `accent` button with pure white `onAccent` icon and smooth scale/morph transition (dimmed to `0.38f` alpha when blank & idle).

### Copy-Paste Prompt for Your Agent (Phase 4)
> *"Rebuild `ThreadList.kt` and `Composer.kt`. In `ThreadList.kt`: replace the `56.dp` M3 `TextField` with a `38.dp` pill search bar with clear `×`; replace `weight(1f)` folder tabs with scrollable pill tabs + animated indicator; remove permanent `20.dp` Pin/Mute row buttons (eliminating duplicate icons); wire the previously dead `onToggleArchive` callback plus Pin/Mute/Delete into `SwipeToDismissBox` and a long-press context menu with `>= 48.dp` touch targets; add an empty-filter state with `Clear filter`. In `Composer.kt`: bind `KeyboardActions(onSend = ...)` so soft keyboard Send works; match `BasicTextField` `lineHeight` (`21.sp`) to placeholder and vertically align single-line input with `40.dp` buttons; cap max height at `144.dp`; trigger the `/` command popup immediately on `text.startsWith(\"/\")` with icon + bold command + muted description rows; convert attachments to a scrollable `LazyRow` with thumbnails and remove badges; keep `Send ↔ Stop` icon pure white on `accent` with dimmed disabled state and smooth morph transition."*

---

## Phase 5 — 120 Hz Streaming, Haptics & `BaselineProfile`

- **Frame-coalesced SSE buffer:** Append raw SSE deltas into a lock-free `StringBuilder`; flush **at most once per frame** (`withFrameNanos { ... }`) into a `MutableStateFlow<String>` scoped solely to the active streaming `messageId`. Mark historical message items `@Immutable` so **only 1 `MessageBubble` recomposes per token tick**.
- **Markdown AST Cache:** Cache parsed Markdown nodes keyed by `(messageId, contentHash)` so scrolling past long responses never re-parses on the main thread.
- **Subtle Haptics:** `HapticFeedbackType.TextHandleMove` on swipe-back/reply threshold, `LongPress` on message menu, soft tick on Send and Approval actions.
- **Reduced Motion:** Honor `Settings.Global.ANIMATOR_DURATION_SCALE == 0f` by falling back to `tween(120)`.
- **Macrobenchmark & `BaselineProfile`:** Record startup, opening a thread, 1,000-message fling scroll, and live streaming; verify `< 8.3ms` frames @ 120 Hz / `< 16.6ms` @ 60 Hz.

---

## Phase 6 — Harness & MemoryEngine Remaining Hardening

1. **Memory Engine (`memory-core` & `memory-storage-android`):**
   - Backfill bidirectional pointers in `ingest`'s `SUPERSEDE` branch and filter `validUntil <= now` inside `retrieve()`.
   - Switch production write path from `ingest` → `ingestDeduped` (`0.92` cosine threshold).
   - Add retry cap + exponential backoff to the embedding retry queue drain.
   - Replace heuristic tokenizer (`CJK 1 char ≈ 1 token`, `other 4 chars ≈ 1 token`) with a calibrated/real BPE tokenizer.
   - Reconcile divergence between standalone `BotForge-MemoryEngine` (`v0.2.4`, Kotlin `1.9.22`, AGP `8.2.2`, 0 tags, About says `v0.1`) and the vendored Kotlin `2.5.0` copy in `botforge-harness` (archive standalone or publish `v0.3.0` tags).
2. **Harness (`botforge-harness`):**
   - Wire `maxInputTokens` / `maxOutputTokens` / `maxCostUsd` budgets from `SettingsDialog` into `HarnessHolder.kt` with an 80% warning bar and graceful partial-output stop.
   - Audit `harness-tools` for unfinished code from the `wip:` commit.
   - Add an end-to-end test verifying SSE disconnect → `after_seq` cursor resume produces **zero lost/duplicate tokens**.
   - Expand `eval/golden_tasks.jsonl` (29 tasks) with budget-exceeded, `SUPERSEDE` recall, and reconnect-mid-tool-call tests.
   - Add a root `README.md`, update stale `docs/README.md` (still reads `"设计文档（未开始实现）"`), and refresh `docs/17-blueprint-audit.md` against HEAD.
