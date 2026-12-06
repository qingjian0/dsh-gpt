# DSH-GPT Product Rebuild Specification

> Status: proposed implementation baseline
> Reference: [ZW-SYS/Deekseep-Custom](https://github.com/ZW-SYS/Deekseep-Custom) (YunSeek 1.8.1.1) and its upstream Deekseep feature lineage.
> Target host: ChatGPT Android (`com.openai.chatgpt`), version-aware adapters.
> This document defines a functional redesign, not a source-code fork or a claim that reference features already work in ChatGPT.

## 1. Product direction

Rebuild DSH-GPT as a native Android companion + narrowly scoped ChatGPT-process module. The product combines:
- ChatGPT client reverse engineering and version compatibility.
- Prompt library and transparent prompt injection/inspection.
- Conversation tools, local drafts, search, export and backup.
- Chat appearance and navigation customization where runtime bindings are verified.
- Agent/MCP extension surfaces only where explicitly approved and backed by a host contract.
- A local authenticated API gateway and request/token diagnostics.
- Reliable module activation, per-feature isolation, rollback and diagnostics.

The reference project is useful for its feature taxonomy and UX patterns: independent feature categories, searchable settings, local-first chat tools, prompt library, data center, privacy controls, drafts, immersive reading, and conservative experimental-feature gating. ChatGPT internals and protocol adapters must be implemented independently.

## 1.1 Reference fidelity requirement — UI and functionality

The reference is the primary product specification for both **visual design and feature behavior**, not merely a source of ideas. Rebuild the user-facing experience against the reference in two parallel tracks:

**UI/interaction parity**
- Inventory every reachable screen, tab, settings category, dialog, bottom sheet, card, list row, editor, empty state, loading state, error state and navigation transition in the reference.
- Reproduce the information hierarchy, navigation model, density, spacing, typography, icon treatment, color system, component shapes, feedback, gestures and interaction sequences as closely as practical.
- Use reference screenshots and actual runtime behavior as visual acceptance evidence. Do not substitute a generic Material settings template or retain the old DSH-GPT visual structure merely recolored.
- Translate the reference design into native Android/Compose components and adapt platform conventions only where required for usability or host compatibility.

**Functional parity**
- Build a complete feature inventory from the reference README, feature matrix, settings catalogue, changelog and source-visible implementation.
- For each reference feature, record: user-visible behavior, entry point, settings, data model, host dependency, permission, compatibility constraint, DSH-GPT implementation, tests and parity status.
- Preserve the reference's feature grouping and interaction semantics unless ChatGPT's architecture makes a specific behavior impossible or unsafe; document each deviation rather than silently dropping it.
- Separate reusable standalone module functions from DeepSeek-specific host adapters. Reimplement host-dependent behavior for ChatGPT; do not copy DeepSeek endpoints, database assumptions, model identifiers or class hooks.
- A feature may be marked complete only when both its UI/interaction and its underlying behavior pass their respective acceptance tests.

**Parity tracking**
- Maintain a screen-by-screen UI parity matrix and a feature-by-feature functional parity matrix.
- Status values: Not inventoried, Designed, UI implemented, Logic implemented, Integrated, Tested, Device accepted, Blocked/unsupported.
- Release readiness is based on the matrices, not on a handful of representative pages or a successful APK build.

## 2. Non-goals and hard boundaries

- Do not implement account/login/region unlocks, credential capture, quota unlocks, anti-ban, risk-control bypass, device-fingerprint spoofing, or evasion/disguise behavior.
- Do not claim access to hidden server-side system/developer prompts. Inspect only client-owned strings/configuration and content actually observable in authorized client requests.
- Do not modify ChatGPT private databases until schema, transaction semantics, ownership and recovery are verified. Begin with module-owned local data and read-only host observations.
- Do not silently rewrite model IDs, tool results, or upstream responses. Every transformation must be explicit, reversible, and inspectable.
- Do not revive the previously cancelled DSH Agent host integration. A generic extension/MCP page may describe available interfaces, but no DSH Agent integration work is authorized by this spec.
- Never treat compile/CI success as device acceptance.

## 3. Navigation and information architecture

Use a clean Material 3 / Compose shell with consistent visual language, compact typography, clear status semantics and a searchable settings catalogue. Avoid a separate page for every toggle.

Primary destinations:
1. **Overview** — module activation, ChatGPT version/channel, compatibility profile, gateway state, recent diagnostics.
2. **Chat** — prompt library, conversation tools, drafts, message utilities, immersive reading.
3. **Appearance** — theme, typography, display labels, navigation/menu customization, per-feature preview.
4. **Reverse** — DEX/class/method/field discovery, call-chain evidence, request-construction map, version diff.
5. **API & Models** — local gateway, model aliases/discovery, upstream mode, reasoning controls, API clients.
6. **Inspector** — request timeline, prompt composition, context/token analysis, latency, errors and redacted traces.
7. **Data Center** — conversation export, module settings export/import, backup retention, restore validation.
8. **Privacy & Diagnostics** — app lock, recent-app privacy, screenshot policy where supported, crash reports, redacted log export.
9. **Extensions** — Hook catalog, rule lifecycle, optional generic plugin/MCP interfaces (not DSH Agent integration).
10. **Settings** — language, appearance mode, security, compatibility, storage and developer options.

The home screen should expose feature categories and activation health, not a wall of toggles. Search results and category placement must share one catalogue so navigation never disagrees.

## 4. Feature requirements

### 4.1 Prompt Library and Prompt Inspector (P0)

- Built-in and user-created prompt collections with categories, tags, search, import/export and duplicate.
- Prompt scopes: global default, user profile, conversation, request/task, tool-specific.
- Explicit ordering and precedence; preview the exact client-side composition before applying.
- Enable/disable each prompt independently; edit/delete/reset built-ins without corrupting defaults.
- Injection marker and provenance metadata; prevent duplicate injection on retries/continuations.
- Compare original and transformed request payloads with sensitive fields redacted.
- Separate observed client prompts, user prompts, module prompts, tool schemas, and unknown/server-owned content.
- Test in a disposable conversation and provide one-tap rollback.

### 4.2 Conversation and message tools (P0)

- Local conversation index, keyword search, filters, message export (Markdown/plain text), copy-clean-text, code extraction and share.
- Draft autosave/recovery per conversation, debounced and local-only; clear after confirmed send.
- Immersive reading for a selected assistant response, adjustable typography and code styling.
- Conversation pin/hide metadata stored in module-owned storage initially.
- Backup and restore with schema version, integrity hash, size limits, retention and restore preview.
- Host database editing/deletion is deferred until a version-specific adapter passes backup/restore and device regression tests.

### 4.3 Appearance and navigation (P1)

- Unified light/dark/system theme, accent palette, font scaling and optional local fonts.
- Chat bubble/background/avatar/label changes only when a stable runtime binding is found.
- Menu inventory, hide/show/reorder and custom entry insertion with per-version compatibility checks.
- UI changes must have preview, enable state, installation evidence and rollback.
- Unsupported Compose surfaces must be reported as unsupported, not represented as a working switch.

### 4.4 Reverse engineering workbench (P0)

- Version/channel fingerprint and adapter selection; unknown builds fail closed.
- Bounded DEX discovery with class/member filters, pagination, time/byte budgets and truncation indicators.
- Runtime class-load observation and method metadata catalog.
- Evidence records: app version, class loader, class/method signature, observation time, confidence, source and reproducible steps.
- Request pipeline map: UI action -> request DTO -> serializer -> transport -> SSE parser -> conversation state.
- Version-to-version symbol mapping must be evidence-backed; ambiguous matches are never hooked.
- Safe observation defaults; behavior-changing hooks require explicit allowlisted target and regression tests.

### 4.5 API gateway and model controls (P1)

- Preserve the existing local OpenAI-compatible gateway and current ChatGPT upstream adapter.
- Add provider/protocol adapters only behind capability negotiation and contract tests.
- Model discovery, account-visible model availability and client-side request controls; distinguish UI selection from upstream acceptance.
- Streaming, conversation continuation, tool-call round trips and structured error mapping.
- Images/files/audio are capability-gated and must not be advertised until end-to-end tested.
- Local API key, loopback default, explicit LAN opt-in, rate limits, redacted request history and credential-safe export.
- Never expose a session-backed gateway publicly by default.

### 4.6 Token/context inspector (P1)

- Per-request model, prompt sections, input/output usage, TTFT, total latency, status and retry count.
- Prefer authoritative upstream usage fields; otherwise label tokenizer/character estimates and their uncertainty.
- Detect repeated prompt blocks, duplicate tool schemas and oversized conversation history.
- Provide optional context compaction preview; never silently delete or summarize source history.
- Compare before/after token and latency metrics for each optimization.

### 4.7 Privacy, reliability and diagnostics (P0)

- Per-feature kill switch and isolated installation; one failing Hook must not prevent other features from loading.
- Activation handshake distinguishes framework loaded, target process injected, feature installed and feature triggered.
- Crash-safe startup, bounded event buffers, redaction, log rotation and export.
- App lock and recent-task privacy controls where supported by Android APIs.
- Every experimental feature disabled by default, with concise impact disclosure, explicit opt-in and rollback.
- No credentials, cookies, bearer tokens, DPoP proofs, private conversation content or device identifiers in routine logs.

### 4.8 Extension architecture (P2)

- Declarative Hook catalog and typed capability contracts.
- Plugin manifest, permissions, lifecycle, version compatibility and rollback.
- Generic MCP client/tool discovery may be added as an independent capability.
- No embedded DSH Agent runtime or host bridge without a separate explicit user decision.

## 5. Runtime architecture

Separate the product into:
- **Control app**: Compose UI, preferences, local database, backups, API server and diagnostics.
- **ChatGPT adapter**: version fingerprint, symbol maps, capability profile and host-specific hook installers.
- **Observation layer**: class loading, bounded DEX inspection, metadata events and request-pipeline evidence.
- **Prompt engine**: scoped prompt records, deterministic composition, provenance and reversible transforms.
- **Conversation data layer**: module-owned index/drafts/exports first; optional read-only host adapter later.
- **Gateway**: authenticated local HTTP server, protocol translators, upstream session adapter and SSE handling.
- **Compatibility registry**: app version -> adapter -> supported features -> evidence/test status.

UI components must consume repositories/state flows; no network, disk scans or long-running work inside composables. All host hooks must be idempotent, bounded and independently recoverable.

## 6. Feature status vocabulary

Every feature reports one of:
- Planned
- Available in control app
- Target not detected
- Compatible / awaiting target process
- Installed
- Triggered
- Partially supported
- Unsupported on this host version
- Failed (with stage and reason)
- Disabled by user

Never infer "Installed" from a saved preference or "Triggered" from a successful hook installation.

## 7. Delivery sequence

### Phase A — Baseline and architecture (P0)
- Reconcile main, PR #59 and all open branches before implementation.
- Keep PR #59 model-routing/send-control work isolated until its review and device acceptance are complete.
- Inventory every existing feature against this specification.
- Establish a compatibility registry and unified feature catalogue.
- Replace stale UI/product docs with this architecture after implementation boundaries are confirmed.

### Phase B — Product shell and reliability (P0)
- Overview health card and category navigation.
- Searchable feature catalogue and consistent settings rows.
- Per-feature installation isolation, activation handshake, status model and crash diagnostics.
- Settings/data export and restore tests.

### Phase C — Prompt and conversation tools (P0)
- Prompt library and prompt provenance.
- Request preview and duplicate-injection protection.
- Local drafts, conversation index/search, message export and immersive reading.
- No direct host database writes in this phase.

### Phase D — Reverse engineering workbench (P0)
- Version fingerprinting, bounded DEX discovery and evidence store.
- Request-construction/serialization/transport/SSE trace map.
- Current ChatGPT APK prompt/config inventory with client/server ownership labels.

### Phase E — API, model and context (P1)
- Stabilize current gateway, model discovery and request controls.
- Add request timeline, usage provenance, context diagnostics and optimization preview.
- Add image/file capabilities only after protocol and device validation.

### Phase F — Appearance and extensions (P1/P2)
- Verified appearance/menu hooks.
- Plugin contracts and optional generic MCP support.
- Host database editor only after recovery and migration tests.

### Phase G — Acceptance and release
- JVM/unit tests, adapter regression tests, APK build and signature checks.
- Install/upgrade/uninstall/rollback tests.
- Real ChatGPT device tests on the exact app build and framework.
- Performance, memory, battery and crash regression.
- Publish a feature matrix that distinguishes code, CI, runtime installation and device acceptance.

## 8. Acceptance gates

A feature is not complete until:
1. Its source and target-version evidence are documented.
2. Unit/contract tests cover normal, failure and unsupported paths.
3. Hook installation is idempotent and isolated.
4. It can be disabled and rolled back without corrupting host data.
5. Runtime status is observable without exposing secrets.
6. Exact target app version is tested on device, or is explicitly marked device-unverified.

## 9. Reference mapping

| YunSeek / Deekseep concept | DSH-GPT implementation |
|---|---|
| Prompt library / system prompt injection | Prompt Library + Prompt Inspector |
| Chat editor / search / export | Module-owned conversation tools first |
| Draft autosave / immersive reading | Local drafts + reading mode |
| UI categories / settings search | Unified feature catalogue |
| Data center ZIP/JSON | Versioned encrypted-or-redacted configuration backup |
| Multi-host symbol maps | ChatGPT versioned adapter registry |
| Hook isolation / activation status | Feature lifecycle and health model |
| Local API / diagnostics | Existing gateway + Inspector |
| Agent / MCP | Generic extension contract only; DSH Agent integration remains cancelled |

## 10. Reference and licensing

YunSeek identifies itself as GPL-3.0 and derives substantial code from Deekseep. This specification uses its public feature behavior and UX as a reference. No Deekseep/YunSeek source files are copied into DSH-GPT by this document. Any future source-level reuse must first reconcile license compatibility and preserve required notices.
