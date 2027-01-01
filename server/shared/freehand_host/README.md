# FreeHand host

Ubuntu and Android use the same [FreeHand 0.2.2 agent loop](https://github.com/microsoft/FreeHand/tree/3650ace04a9d71e786bea5e60e77171f7be65fb5/src/freehand). The MIT license and third-party notices ship with the runtime. Local changes include the Android Agent registration name, user cancellation, fixed service origins and redirect handling. FreeHand is the default runtime on both hosts. See the [M11 adoption record](https://github.com/Yushin-L/android-agent/milestone/12) and [account checks](https://github.com/Yushin-L/android-agent/issues/162).

## Runtime updates

[M20](https://github.com/Yushin-L/android-agent/milestone/21) pins the [v0.2.2 preview](https://github.com/microsoft/FreeHand/releases/tag/v0.2.2). Sync the Python modules from `src/freehand/runtime/`, `src/freehand/prompt.md` and the root license and notices into `upstream/`. Compare against the previous tag first. Preserve Android Agent login and callback checks in `auth.py`, image redaction in `calltrace.py`, and tool-output image handling and account headers in `providers.py`. Update the Android provenance and notice, rebuild the APK payload and verify the same code runs on both hosts.

Within one Responses stream, repeated final items at the same explicit output index are applied once. The session records tools before execution and each result before the next call. A missing result after an interruption still requires checking the external effect before retrying. For direct GPT-6.3 Astra requests the fixed prompt goes first to support prefix caching. Actual cache hits depend on the service.

## Accounts and models

Sign in separately on each execution host using [Sign in with ChatGPT](https://developers.openai.com/siwc/token-sharing-open-source/sign-in). Existing Codex credentials remain untouched. FreeHand registers its own client using browser consent, PKCE and a loopback callback. It stores credentials in the private FreeHand home and serializes refreshes with a file lock. Logout clears local tokens and attempts remote revocation. The web owner login, the shared interactive Ubuntu GitHub CLI login and phone pairing are separate.

On Android open the sign-in page in the system browser. For remote Ubuntu the owner can request a second authorization in the paired Android app. Compare the numbers and server address before approving. The phone receives the loopback callback and the server exchanges the new code with its own verifier. Each host keeps its own refresh token. For PC-only access run the [one-time PC helper](../README.md) in the browser’s environment or use SSH port forwarding. The helper waits for a single matching redirect. It returns the result in a fragment to the original web tab, which clears the address and submits it using the owner session and the original OAuth state. Ubuntu verifies the ID token against the issuer’s signing keys before saving the registration. The callback listener binds to 127.0.0.1 for up to ten minutes. Never publish the callback port or paste a callback URL into chat.

The host reads the [account catalog and Responses API](https://developers.openai.com/siwc/token-sharing-open-source/models-and-inference) directly. It keeps listed models in service order, honors explicit defaults and uses medium when reasoning metadata is absent. A failed lookup or missing saved choice stops the request and preserves the preference. ChatGPT requests use streaming, store=false and namespaced function tools. Hosted image generation is unavailable with this login. Ubuntu also supports a server-configured OPENAI_API_KEY before any account registration. That endpoint supplies IDs only, so the picker uses a conservative family and effort filter.

## Execution and recovery

* Ubuntu uses bubblewrap with private namespaces, the selected workspace as HOME, and a private temporary directory. The shared profile provides HTTPS proxy access to public IPv4 addresses on TCP 443. A namespace failure stops execution. The web terminal uses the same isolation.
* The default Android build uses a restricted workspace shell. See the command list in [phone_shell.py](phone_shell.py). File operations use directory-relative handles. Manual mode asks before execution. Automatic review and full access run the same supported commands without a prompt. All modes exclude arbitrary programs and access outside the workspace. Use the app tools for device operations.
* The [M18 build with `M18_ISOLATED=1`](../../../app/README.md#m18-격리-셸) launches a fresh isolated Android service per command. [The host broker](isolated.py) mediates workspace operations and public TCP 443 connections. A failed launch never retries a command under the app UID.
* A shared message or follow-up includes pinned JPEG, PNG, GIF and WebP files as image inputs, up to 24 MiB combined. The host checks the file signature. Without a new photo, the latest image attachment set in the chat (up to ten files within 24 MiB) is available by path. Use `fh-image 'relative path'` to open a relevant image under the workspace shell approval policy. The private transcript retains image content. The receipt keeps paths and the diagnostic request trace substitutes image hashes.
* Each host keeps sessions under its private FreeHand home, by default ~/.freehand on Ubuntu and files/online-runtime/freehand-home on Android. The model can edit transcript.json through fh-context. The independent host-turns.json and shared turn records retain messages and execution receipts. For older sessions, the importer matches the session ID and workspace in the local rollout and reads user and assistant text and completion events once. It never replays tools or marks incomplete work successful.

Before upgrading, stop active turns and back up the shared database, workspace files, and private host state. Track compatibility and restore tests for the current deployment in [#161](https://github.com/Yushin-L/android-agent/issues/161).

<details>
<summary>Historical rollback targets for the M11 transition only</summary>

To revert the standalone changes select the verified server image built from a14c189. To revert catalog separation too use [#106](https://github.com/Yushin-L/android-agent/pull/106) at 9c99426. On Android build the matching earlier sources with the original signing key and a versionCode higher than the installed candidate. Keep app data. Both earlier versions use the older login and runtime. Check existing and new sessions on each host before resuming work. The transition does not migrate the database schema or copy authentication between clients.

</details>

## Build and test

For Android place Python.org python-3.14.9-aarch64-linux-android.tar.gz and Google android-ndk-r27d-linux.zip under app/downloads/. The [APK build](../../../app/README.md) verifies both SHA-256 digests. ARM64 Linux needs GCC and GNU gold. x86_64 uses NDK Clang for the launcher.

Run the server tests on Linux with bubblewrap and unprivileged user namespaces available. The ARM64 Docker test requires the candidate server image and the local Termux Bionic test image. It exercises the APK payload against a loopback Responses provider, a temporary database and a simulated device tool. Real account and physical phone checks are separate.

```sh
(cd server/shared && python3 -m unittest test_freehand test_freehand_catalog test_freehand_commands test_runtime)
tag=android-agent/shared:m20-$(git rev-parse --short HEAD)
docker build -t "$tag" -f server/shared/Dockerfile server/shared
FREEHAND_TEST_IMAGE="$tag" python3 app/tests/freehand_bionic.py app/artifacts/android-agent-m11-freehand-arm64.apk
```
