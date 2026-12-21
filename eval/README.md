# Golden Eval Suite

Deterministic, offline regression tasks for the agent runtime. No network, no real model, no wall-clock
dependence: every task is replayed by a scripted `ModelGateway` and checked in
`harness-runtime/src/test/kotlin/com/botforge/harness/runtime/GoldenEvalTest.kt`.

## Files

- `golden_tasks.jsonl` — one JSON object per line, 29 tasks.
- `README.md` — this file.

## Task schema

```json
{
  "id": "chain-01",
  "category": "tool_chain",
  "input": "user message text",
  "script": [
    {"kind": "tool", "name": "echo", "callId": "c1", "args": {"x": 1}},
    {"kind": "text", "text": "echoed 1"}
  ],
  "expect": {
    "result": "completed",
    "finalText": "echoed 1",
    "toolExecutions": 1,
    "stateSequence": ["PLANNING", "THINKING", "TOOL_CALLING", "THINKING", "COMPLETED"],
    "memoryIds": ["mem-1", "mem-2"]
  }
}
```

Field notes:

- `id` — unique task id; also used to derive the session and message ids.
- `category` — one of `single_turn_qa`, `tool_chain`, `error_recovery`, `cancellation`,
  `loop_detection`, `memory_injected`, `idempotency`.
- `input` — the user message handed to `RunRequest`.
- `script` — replayed per model call. The gateway walks the list with a cursor; each model call consumes
  the next group:
  - `{"kind":"tool", ...}` — emits `ModelStreamEvent.ToolCallComplete(ToolCall(callId, name, args))`.
    Consecutive `tool` entries that share the same non-empty `batch` value are emitted in the *same* model
    response; a `tool` entry without `batch` forms its own response.
  - `{"kind":"text","text":"..."}` — emits `ModelStreamEvent.TextDelta(text)` followed by
    `ModelStreamEvent.Done`, so the run completes on that turn.
- `expect.result` — `completed` | `cancelled` | `failed`, mapped to `RunResult.Completed`,
  `RunResult.Cancelled`, `RunResult.Failed`.
- `expect.finalText` — asserted (equality) only when present; used for `completed` tasks.
- `expect.toolExecutions` — asserted against an `AtomicInteger` incremented inside the fake tool executors
  (i.e. real executor invocations, not ledger replays or validation rejections).
- `expect.stateSequence` — asserted as an ordered subsequence of the `AgentEvent.StateChanged` states
  observed via `runtime.observe(runId)`; the last observed state must equal the last expected state.
- `expect.memoryIds` — when present, the fake `MemoryAdapter` reports these ids as `injectedMemoryIds` and
  the test asserts an `AgentEvent.MemoryInjected` carries exactly them.

## Tools available to scripts

- `echo` — returns its `x` argument as a string. `x < 0` fails the executor's `validate()` with
  `ValidationStatus.INVALID`, so the runtime reports a parameter error and does not execute the tool.
- `fail_once` — first invocation returns `ToolResult.Failure`, later invocations return
  `ToolResult.Success("recovered")`.

## Category semantics

- `single_turn_qa` — one text-only model response; asserts final text and no tool executions.
- `tool_chain` — one or more tool responses followed by a text response; asserts execution count, final
  text, and the `PLANNING -> THINKING -> TOOL_CALLING -> THINKING -> COMPLETED` shape.
- `error_recovery` — a response that is rejected (`validate()` returns INVALID, or the tool returns a
  `Failure`), followed by a successful text response; asserts `completed` plus the expected execution count
  (0 for validation rejections, 1 for a real failing call).
- `cancellation` — the gateway emits one `TextDelta` and then suspends; the runner observes
  `AgentEvent.ModelDelta` and calls `runtime.cancel(handle.runId)`. Asserts `RunResult.Cancelled`, zero tool
  executions, and a `CANCELLED` terminal state.
- `loop_detection` — the same tool + args repeated across three separate model responses with different
  callIds; hits `DefaultAgentRuntime.MAX_IDENTICAL_CALL_REPEATS` and asserts `failed` after exactly two
  executions (the third repeat is rejected before execution).
- `memory_injected` — the fake `MemoryAdapter.buildContext` returns
  `ContextResult(renderedPrompt = "ctx", contextUsage = 0.0, injectedMemoryIds = listOf("mem-1","mem-2"))`;
  asserts the `MemoryInjected` event and, for the tool variant, one tool execution.
- `idempotency` — two identical tool calls (same name and args, different callId) in the *same* model
  response with `toolLedger = InMemoryToolExecutionLedger()`; the second call reuses the cached ledger
  result, so `toolExecutions == 1`.

## Running

`GoldenEvalTest` resolves the data file by trying `eval/golden_tasks.jsonl`, then
`../eval/golden_tasks.jsonl`, then walking up to four parent directories. It fails with an explicit message
if none exists, so it works from the module directory as well as from the repository root.
