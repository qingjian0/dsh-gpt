# Rattle Hook Core — feasibility spike

Status: design spike only. This branch is isolated from PR #66 and does not change the installable LSPosed module.

## Executive decision

Use Rattle as an **x86-64 Linux host-side reference implementation and contract laboratory**, not as the Android runtime implementation.

The current Rattle repository states that it supports x86-64 Linux only (without glibc), is a research preview, is not maintained, is not security-audited, and should not be used for production deployment or verification of untrusted code. Its verified backend targets x86/Linux; it does not currently produce Android ARM64 binaries. Therefore a Rattle binary cannot replace the Kotlin/Java LSPosed entrypoints or run natively on the target phone today.

Official upstream: https://github.com/anthropics/rattle

## Existing implementation boundary

The current Android implementation remains authoritative:

- LSPosed / libxposed lifecycle and method interception: Kotlin/Java.
- Android framework objects, ClassLoader, Activity, Intent, Compose and Valdi boundaries: Kotlin/Java.
- Event collection and UI bridge: current Kotlin implementation.
- Optional future native acceleration: a separately versioned JNI/NDK component, only after independent ARM64 tests.

Rattle experiments must not be linked into the Android APK and must not change Hook behavior.

## First verification target: bounded EventBuffer semantics

Source under test:
`app/src/main/java/com/gpt/hook/diagnostics/EventBuffer.kt`

Current observable behavior:

1. Capacity is constrained to 10..1000.
2. Every append assigns a monotonically increasing sequence using AtomicLong.
3. When full, append removes exactly the oldest event, then appends the new event.
4. Snapshot returns the currently retained events in insertion order.
5. The callback is invoked after releasing the buffer lock.
6. Callback exceptions are swallowed by the current runCatching wrapper.
7. Event payload fields are bounded before storage; the buffer stores metadata, not hook arguments or return values.
8. `elapsedNanos` is hook execution duration; `capturedAtElapsedNanos` is the monotonic capture clock. They are different dimensions and must never be conflated.

### Contract candidates

These are specification obligations for the Rattle reference model, not claims that proofs have been run.

- Capacity invariant: `10 <= capacity <= 1000`.
- Size invariant: `0 <= size <= capacity`.
- Append invariant: after appending to a non-full buffer, size increases by one.
- Full-buffer invariant: after appending to a full buffer, size remains capacity and the previous oldest event is absent.
- Ordering invariant: retained sequence numbers are strictly increasing.
- Retention invariant: the buffer contains exactly the newest `min(total_appends, capacity)` events.
- Snapshot invariant: snapshot does not mutate the buffer.
- Timestamp invariant: capture timestamps are monotonic-clock samples; no wall-clock ordering claim is made.
- Separation invariant: hook duration is not used as the event capture timestamp.
- Metadata invariant: event records contain only the declared metadata fields and bounded strings.

Concurrency is a separate proof obligation. A sequential model does **not** prove the Kotlin implementation's AtomicLong + synchronized-lock behavior. The host model must explicitly model the chosen linearization point and then be compared against concurrent JVM tests.

## Differential test design

Use the same deterministic operation traces against:
- the existing Kotlin EventBuffer (authoritative implementation);
- a pure Rattle reference model (host-only);
- a small independent test oracle.

Operations:
- Append(event)
- Snapshot
- Append until capacity
- Append capacity + k
- Interleave Snapshot and Append
- Inject callback exception
- Boundary capacities 10 and 1000

For every trace compare:
- retained event IDs and order;
- resulting size;
- next sequence;
- eviction count;
- snapshot non-mutation.

Randomized testing should use fixed, recorded seeds. Preserve failing traces as regression fixtures.

## Proof boundary and FFI policy

A proof of the Rattle model does not prove the Android Kotlin implementation. A proof about a foreign function call relies on its declared contract unless the foreign implementation is separately verified. The JNI / ART / LSPosed boundary therefore remains outside the Rattle theorem unless a future verified cross-language boundary is constructed.

The intended evidence chain is:

1. Rattle proves the pure reference model against explicit invariants.
2. Differential tests establish equivalence for tested traces between reference model and Kotlin implementation.
3. JVM concurrency tests probe the actual synchronized implementation.
4. Android instrumentation verifies the real process lifecycle and event delivery.
5. These evidence classes are reported separately; none is silently promoted into another.

## Promotion gates

Do not promote this experiment into the app until all gates pass:

- [ ] A minimal Rattle program builds on supported x86-64 Linux.
- [ ] The EventBuffer reference model compiles with proofs enabled (not `--unproved`).
- [ ] Every listed sequential invariant has a checked proof.
- [ ] Differential tests pass on deterministic and randomized traces.
- [ ] Kotlin/JVM concurrency tests pass under stress.
- [ ] Runtime overhead and memory are measured against the current implementation.
- [ ] The Android boundary and all unverified assumptions are documented.

Even after these gates, the result remains a verified reference model, not an Android Rattle runtime. Production adoption requires a supported ARM64/Android target and a substantially stronger upstream assurance story.

## Next experiments

1. Build the upstream Rattle toolchain in an x86-64 Linux environment with AVX2, Bazelisk and the documented memory/disk budget.
2. Port only the sequential bounded-ring model first; avoid Android APIs, threads and FFI in the initial proof.
3. Add a second model for HookRule lifecycle: Registered -> Installed -> Active -> Uninstalled, with idempotent removal and no events after removal.
4. Add a third model for event correlation: operation IDs, monotonic timestamps and bounded retention.
5. Compare proof effort and runtime cost against Kotlin property-based tests and Rust + a mature verification toolchain before choosing a long-term implementation language.

## Source references

- Rattle upstream README: https://github.com/anthropics/rattle
- Rattle language guide: https://github.com/anthropics/rattle/blob/main/rattle/README.md
- Current EventBuffer source: https://github.com/qingjian0/dsh-gpt/blob/feat/chatgpt-state-hooks-latest-ui/app/src/main/java/com/gpt/hook/diagnostics/EventBuffer.kt
