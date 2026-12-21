# BotForge Next-Gen Architecture & Telegram-Fluid UI Blueprint

> **Audit Scope Notice:** Direct automated access to `a2006-dev/botforge-harness` and `a2006-dev/BotForge-MemoryEngine` was blocked in this environment. Accordingly, Sections 1 and 2 are structured as **zero-assumption verification & hardening specifications** to run directly against your actual repositories (or share your README / directory tree / core modules for a line-by-line audit). Sections 3–6 deliver a **complete, implementation-ready Telegram-inspired UI/UX redesign and engineering specification** with concrete prompts for your coding agent.

---

## 1. BotForge-MemoryEngine Verification Checklist

Do not treat the memory engine as "done" until each contract below is verified with automated tests. Memory bugs are silent—they degrade answer quality slowly rather than throwing exceptions.

### 1.1 Storage, Indexing & Retrieval Integrity
- **Hybrid Retrieval & RRF Fusion:** Confirm lexical (BM25 / FTS5) and vector (cosine / HNSW) scores are fused via Reciprocal Rank Fusion (`score = sum(1 / (k + rank_i))`, typical `k = 60`) rather than raw weighted addition, since embedding similarities and BM25 scores live on incomparable scales.
- **Temporal Decay & Superseding:** Verify that updated or contradicted facts either soft-delete (`superseded_by_id`, `valid_until`) or apply exponential recency decay without erasing immutable core preferences.
- **Idempotent Writes & Deduplication:** Test repeated ingestion of identical or near-duplicate memories (e.g., cosine similarity `>= 0.92` or normalized hash match) to confirm upsert/merge behavior instead of unbounded duplication.
- **Scope & Tenant Isolation:** Enforce hard filters on `(user_id, workspace_id, agent_id, session_id)` at the database query layer—never post-filter in application code after a top-k vector query.

### 1.2 Concurrency, Latency & Failure Modes
- **WAL Mode / Connection Pooling:** If backed by SQLite, confirm `PRAGMA journal_mode=WAL;`, `PRAGMA busy_timeout=5000;`, and single-writer serialization or async queue so concurrent harness runs do not throw `SQLITE_BUSY`.
- **Token-Budgeted Packing:** Confirm retrieval returns a structured payload bounded by a strict `max_tokens` budget (using the target model's tokenizer, not naive `len(text) / 4`), with truncation metadata included.
- **Embedding Failure Fallback:** If the embedding API times out or rate-limits, degrade gracefully to FTS/keyword search and enqueue failed embeddings for background retry rather than blocking the agent turn.

> **Prompt Hint for Your Agent:**
> *"Audit `BotForge-MemoryEngine` against these 7 invariants: (1) hybrid RRF score fusion, (2) fact superseding/temporal validity, (3) semantic deduplication on write, (4) DB-level tenant/agent scope filtering, (5) concurrent write safety (WAL/locking), (6) tokenizer-exact context packing, and (7) embedding-outage fallback. Output a table with `Invariant | Status (Pass/Partial/Missing) | File:Line | Fix Proposal`, and write failing unit tests for every Partial/Missing item before implementing fixes."*

---

## 2. BotForge-Harness Hardening & Completion Roadmap

Most agent harnesses stall at "works on the happy path." Prioritize the following subsystems to move from prototype to production-grade reliability.

### 2.1 Execution Loop & State Machine
- **Explicit Turn State Machine:** Model each run as a deterministic state machine (`IDLE → PLANNING → THINKING → TOOL_CALLING → AWAITING_APPROVAL → STREAMING → COMPLETED | FAILED | CANCELLED`) rather than nested boolean flags (`isLoading`, `isStreaming`, `isToolRunning`).
- **Hard Guardrails & Budgets:** Enforce per-run limits on `max_steps`, `max_wall_time_ms`, `max_input_tokens`, `max_output_tokens`, and `max_cost_usd`. Add a loop detector that halts or injects a reflection prompt when the same `(tool_name, args_hash)` repeats `>= 3` consecutive times.
- **Cooperative Cancellation (`AbortController`):** Propagate a single cancellation signal from UI Stop button → HTTP/WS endpoint → LLM stream → subprocess/tool execution → cleanup hook. Persist partial assistant output with `status: "cancelled"` instead of discarding it.

### 2.2 Tool Execution, Sandboxing & Approval Gates
- **JSON Schema Validation & Self-Repair:** Validate every tool argument payload against strict JSON Schema / Zod before execution. On validation error, return a compact, structured error payload to the model so it can self-correct on the next step.
- **Risk-Tiered Human-in-the-Loop (HITL):** Classify tools into `read_only` (auto-run), `reversible_write` (auto-run with undo/toast or policy flag), and `destructive_or_external` (pause harness in `AWAITING_APPROVAL`, emit approval card to UI, wait for signed user decision with timeout).
- **Idempotency Keys:** Attach deterministic `idempotency_key = hash(run_id, step_id, tool_name, canonical_args)` to side-effecting tool calls so network retries do not execute mutations twice.
- **Output Truncation & Spill-to-File:** Cap inline tool output returned to the LLM context (e.g., 8 KB / 2,000 tokens). When exceeded, persist full output to an artifact store and return head + tail + artifact reference path.

### 2.3 MemoryEngine ↔ Harness Integration Contract
- **Asynchronous Post-Turn Extraction:** Never block time-to-first-token (TTFT) with synchronous memory extraction or summarization. Stream the assistant response first, then emit a background `memory.extract` job triggered after `run.completed`.
- **Pre-Turn Injection Transparency:** Attach a lightweight `memory_context_used` metadata array (memory IDs, titles, scores, token count) to each run event so the UI can show *why* the agent remembered something without cluttering the chat bubble.

### 2.4 Event Streaming Protocol & Resume Support
Replace ad-hoc text streaming with a versioned, sequence-numbered event envelope (SSE or WebSocket):

```typescript
export interface HarnessEventEnvelope {
  schemaVersion: 1;
  runId: string;
  sessionId: string;
  seq: number;                 // Monotonically increasing per session
  ts: string;                  // ISO-8601 timestamp
  type:
    | 'run.started'
    | 'run.state_changed'
    | 'message.created'
    | 'message.delta'          // Token or chunk append
    | 'message.completed'
    | 'thinking.delta'         // Optional collapsible reasoning trace
    | 'tool.call_started'
    | 'tool.call_progress'
    | 'tool.call_completed'
    | 'approval.requested'
    | 'approval.resolved'
    | 'memory.injected'
    | 'memory.saved'
    | 'run.error'
    | 'run.cancelled'
    | 'run.completed';
  payload: Record<string, unknown>;
}
```

- **Reconnect & Replay:** Support `Last-Event-ID` / `?after_seq=<n>` so refreshing the browser or recovering from mobile Wi-Fi drops replays missed deltas without duplicating messages.

### 2.5 Observability, Replay & Evaluation
- **Structured Trace Logs:** Store every run as an append-only JSONL or SQLite trace containing prompt snapshot, model ID, latency breakdown (`queue_ms`, `memory_retrieval_ms`, `ttft_ms`, `tool_ms`, `total_ms`), token usage, and estimated cost.
- **Golden Eval Suite:** Maintain 20–50 deterministic regression tasks covering single-turn QA, multi-step tool chains, memory recall across sessions, error recovery, and cancellation.

> **Prompt Hint for Your Agent:**
> *"Refactor `botforge-harness` to emit sequence-numbered `HarnessEventEnvelope` events over SSE/WebSocket with `after_seq` replay support, add an explicit run state machine with loop detection and per-run budgets, propagate `AbortSignal` through both LLM streams and tool executors, and make post-turn memory writes non-blocking. Keep tool schemas validated strictly with Zod/Pydantic and spill tool outputs >8 KB to an artifact store."*

---

## 3. Telegram-Inspired UI/UX Redesign Specification

The goal is **Telegram-level fluidity**: zero perceived lag, instant navigation, calm visual hierarchy, physical spring motion, and zero clutter during high-frequency agent tool calls.

### 3.1 Spatial Layout (3-Pane Adaptive Architecture)
| Viewport | Layout | Panel Behavior |
|---|---|---|
| **Desktop (`>= 1200px`)** | 3-pane split | Left: Chats/Agents (`280–320px`, resizable) · Center: Active Thread (`1fr`, max readable bubble width `720px`) · Right: Collapsible Inspector Drawer (`340px`, closed by default, opens smoothly for Tool Trace / Memory / Artifacts) |
| **Tablet (`768px–1199px`)** | 2-pane split | Left: Thread list (`260px`) · Center: Active Thread · Right Inspector opens as spring-animated overlay sheet |
| **Mobile (`< 768px`)** | Single-pane stack | Telegram-style push/pop navigation with horizontal swipe-back gesture (`dragElastic: 0.15`, velocity threshold `500 px/s`) |

### 3.2 Design Tokens (Calm Light & True-Dark OLED Themes)
Use semantic CSS custom properties with zero hard-coded hex values in components:

```css
:root[data-theme="dark"] {
  --bg-canvas: #0E1621;            /* Deep Telegram-night slate */
  --bg-surface: #17212B;           /* Sidebar, header, composer bar */
  --bg-surface-elevated: #202B36;  /* Modals, popovers, tool cards */
  --bg-bubble-user: #2B5278;       /* Calm muted blue outgoing bubble */
  --bg-bubble-agent: #182533;      /* Crisp low-contrast incoming bubble */
  --border-subtle: rgba(255, 255, 255, 0.06);
  --text-primary: #F5F5F5;
  --text-secondary: #8A9BA8;
  --text-muted: #5C6F7E;
  --accent-primary: #5288C1;
  --accent-success: #46C47E;
  --accent-warning: #E5A93C;
  --accent-danger: #E05D5D;
  --blur-chrome: saturate(180%) blur(18px);
}

:root[data-theme="light"] {
  --bg-canvas: #E6EBEE;            /* Soft neutral chat canvas */
  --bg-surface: #FFFFFF;
  --bg-surface-elevated: #F4F6F8;
  --bg-bubble-user: #EFFDDE;       /* Soft Telegram mint outgoing tint */
  --bg-bubble-agent: #FFFFFF;
  --border-subtle: rgba(16, 24, 40, 0.08);
  --text-primary: #14191F;
  --text-secondary: #5B6875;
  --text-muted: #8E9AA6;
  --accent-primary: #3390EC;
  --accent-success: #2EA043;
  --accent-warning: #C98200;
  --accent-danger: #D93838;
  --blur-chrome: saturate(180%) blur(18px);
}
```

- **Typography:** System UI stack (`"Inter", -apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC", sans-serif`) for zero FOIT; `"JetBrains Mono", ui-monospace, SFMono-Regular, monospace` for code blocks and tool JSON. Use `font-variant-numeric: tabular-nums` on timestamps, token counts, and latencies.
- **Bubble Geometry & Message Grouping:** Group consecutive messages from the same sender within `120s`. Round outer corners to `16px`, tighten grouped inner corners to `6px`, and render a subtle tail only on the **last** bubble of a group.

### 3.3 Motion & Physics Specification (The "Silky" Feel)
Keep every animation strictly on GPU-composited properties (`transform`, `opacity`, `clip-path`). Never animate `height`, `width`, `top`, `left`, or `margin`.

| Interaction | Implementation Spec | Target Feel |
|---|---|---|
| **Message Send / Appear** | `transform: translateY(10px) scale(0.98) → translateY(0) scale(1)`, `opacity: 0 → 1`, spring `{ stiffness: 460, damping: 34, mass: 0.7 }` | Crisp pop-in from composer, zero bounce wobble |
| **Streaming Token Render** | Batch incoming SSE deltas with `requestAnimationFrame` (max 60 Hz flush). Append text inside a dedicated `<span>` with a soft fade cursor (`opacity` pulse) | Butter-smooth typing without triggering React re-renders per token |
| **Floating Date Pill** | Sticky capsule pinned below translucent header; appears on scroll and fades out after `900ms` idle | Exact Telegram scroll orientation cue |
| **Scroll-to-Bottom FAB** | Scale spring `{ stiffness: 500, damping: 30 }` when user scrolls `> 160px` above bottom; displays live unread/streaming badge | One-tap snap back to active stream |
| **Collapsible Tool Card** | Use CSS Grid row transition (`grid-template-rows: 0fr → 1fr`) or Framer Motion `layout` projection | Smooth accordion expansion with zero jitter |
| **Sidebar / Drawer / Sheet** | Backdrop opacity `0 → 0.4`, panel `translate3d`, `will-change: transform` only during drag/transition | Native-app 60/120 fps feel |
| **Reduced Motion** | Respect `@media (prefers-reduced-motion: reduce)` by swapping springs for `120ms` opacity fades | Accessibility compliance |

### 3.4 Signature Component Specifications

1. **Translucent Top Header (`56px` height):**
   - `position: sticky; top: 0; backdrop-filter: var(--blur-chrome); background: color-mix(in srgb, var(--bg-surface) 82%, transparent);`
   - Shows Agent Avatar, Name, **live status subtitle** (`Online`, `Thinking…`, `Running bash (2/5)`, `Awaiting approval`, `Memory updated`), and quick actions (Search in chat, Inspector toggle, Menu).
2. **Thread List (Left Rail):**
   - Instant client-side fuzzy filter + Telegram-style horizontal **folder tabs** (`All`, `Agents`, `Tasks`, `Pinned`, `Archived`) with shared-element sliding underline (`layoutId="folder-pill"`).
   - Pin, mute, unread badge, subtle typing/running spinner icon inside row preview.
   - Keyboard navigation: `Cmd/Ctrl + K` opens Command Palette; `Alt + Up/Down` switches chats.
3. **Inline Tool-Call Activity Pills (Anti-Clutter Pattern):**
   - Never dump raw JSON tool outputs inline into the main chat stream.
   - Render a compact `32px` status pill inside the message group: `[spinner/check] Searching repo · 142ms [chevron]`.
   - Clicking expands a clean mini-drawer showing formatted input summary, truncated output, copy button, and `Open in Inspector` link.
   - Consecutive read-only tool calls collapse into a single stack pill (`Used 4 tools · 680ms`) while running or once finished.
4. **Risk-Tiered Approval Card:**
   - Distinct amber left accent border, plain-English action description, exact diff/command preview, compact `Approve`, `Approve for session`, and `Deny` buttons.
   - Keyboard shortcuts (`Cmd/Ctrl + Enter` to approve when focused, `Esc` to deny).
5. **Memory Context Micro-Badge:**
   - Subtle translucent footer tag inside an agent message: `3 memories used` — clicking opens the Inspector's Memory tab highlighting exact entries injected for that turn, with inline `Edit` / `Forget` controls.
6. **Floating Glass Composer:**
   - Auto-growing `<textarea>` (`min 1 line`, `max 8 lines`, smooth cap), `/` slash-command popover, `@` agent/file mention menu, drag-and-drop file attachment strip with instant thumbnail previews, and **morphing Send ↔ Stop button** (icon cross-fade + scale spring while streaming).
   - Pressing `Enter` sends; `Shift + Enter` inserts newline (configurable).

---

## 4. Recommended Frontend Stack & Architecture

If your current UI is slow or tightly coupled, target this lean, high-fps stack:

- **Framework & Build:** React 19 + TypeScript (strict) + Vite (or Next.js App Router if SSR/auth is needed).
- **Styling:** Tailwind CSS v4 (CSS-first `@theme` tokens mapped to `--bg-*` variables) + lightweight CSS transitions.
- **Motion:** `framer-motion` (`MotionConfig reducedMotion="user"`), wrapped with `domAnimation` (`LazyMotion`) to keep bundle size small.
- **Virtualization:** `@tanstack/react-virtual` (or `react-virtuoso`) configured with **bottom-anchored chat mode**, dynamic row measurement (`ResizeObserver`), and scroll-position preservation when prepending older history pages.
- **State Management:** `zustand` with **normalized entity maps** (`sessionsById`, `messagesBySession`, `messagesById`, `toolCallsById`, `runsById`) + Immer. Never store the entire chat history as a deeply nested array that clones on every token delta.
- **Markdown & Code Rendering:** `react-markdown` + `remark-gfm` + `rehype-katex` + `shiki` (incremental/lazy highlighting in a Web Worker for large code blocks). Cache parsed ASTs for completed messages so streaming the *newest* message never re-parses historical bubbles.

### Normalized Store Pattern (Zero-Lag Streaming)

```typescript
interface StreamingBuffer {
  // Mutable ref updated by SSE handler; flushed to Zustand at max 60fps via rAF
  pendingTextByMessageId: Map<string, string>;
  rafId: number | null;
}

// Memoized MessageRow selector: only the active streaming message re-renders
const useMessage = (id: string) =>
  useChatStore((s) => s.messagesById[id]);
```

---

## 5. Performance Budgets & Quality Gates

Measure these before declaring the UI redesign complete:

| Metric | Target | Verification Method |
|---|---|---|
| **Scroll Frame Rate** | `>= 60 fps` (zero dropped frames > 16.7ms on 1,000+ messages) | Chrome DevTools Performance trace during rapid fling scroll |
| **Streaming CPU Overhead** | `< 8%` main-thread usage during 80 tokens/sec stream | DevTools Profiler with `rAF` batching enabled |
| **Input Keystroke Latency** | `< 12 ms` INP while agent is actively streaming | Isolate Composer component state from message list store |
| **Optimistic Send Feel** | `< 16 ms` visual bubble append before HTTP/WS ACK | Timestamp send click → painted DOM node |
| **Bundle Budget (Initial JS)** | `< 220 KB` gzipped (lazy-load Shiki, KaTeX, Inspector charts) | `vite-bundle-visualizer` |
| **Reconnection UX** | Zero lost tokens & zero duplicate bubbles after 5s offline toggle | DevTools Network Offline → Online test during active run |

---

## 6. Phased Implementation Roadmap (Ready-to-Execute Agent Prompts)

Execute these phases sequentially so each step lands cleanly with verifiable output:

### Phase 1: Repository Audit & Event Contract (1–2 days)
- Run the **MemoryEngine** and **Harness** checklists (Sections 1 & 2) against both repos.
- Lock down `HarnessEventEnvelope` (JSON Schema / Zod / TypeScript types) as the single contract shared between backend and UI.
- Verify `after_seq` reconnect replay and `AbortSignal` cancellation with integration tests.

### Phase 2: UI Shell, Tokens & Motion Foundation (2 days)
> **Agent Prompt:** *"Scaffold the 3-pane adaptive Telegram-inspired shell with semantic CSS variables (`dark` and `light` themes), translucent sticky header (`backdrop-filter`), resizable desktop left rail, folder filter tabs with Framer Motion `layoutId` pill animation, and a collapsible right Inspector drawer. Include zero business logic yet—seed with realistic mock messages, tool calls, and long markdown blocks to stress-test layout and theme contrast."*

### Phase 3: Virtualized Thread & 60fps Streaming Pipeline (2–3 days)
> **Agent Prompt:** *"Implement the virtualized chat list with bottom-anchored scroll locking (auto-scroll only when within 120px of bottom; otherwise show spring-animated Scroll-to-Bottom FAB with unread count), sticky floating date pill that fades after 900ms idle, message grouping with subtle tail geometry, and a normalized Zustand store with a `requestAnimationFrame` delta buffer so streaming at 80 tokens/sec never re-renders historical bubbles."*

### Phase 4: Inline Tool Pills, Approvals & Memory Inspector (2 days)
> **Agent Prompt:** *"Build collapsible inline tool-call pills (auto-grouping consecutive read-only calls), the risk-tiered HITL approval card with keyboard shortcuts, the `N memories used` micro-badge linked to the right Inspector's Memory tab (showing retrieved score, source, and Forget/Edit actions), and the floating auto-growing composer with morphing Send/Stop button, `/` commands, and attachment previews."*

### Phase 5: Polish, Gestures & Performance Verification (1–2 days)
> **Agent Prompt:** *"Add mobile horizontal swipe-back navigation, `Cmd/Ctrl+K` command palette, `prefers-reduced-motion` fallbacks, offline reconnect/replay handling using `after_seq`, and lazy-load Shiki/KaTeX. Run a DevTools performance trace against a 1,000-message mock session + live token stream and fix any frame drops above 16.7ms."*
