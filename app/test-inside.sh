#!/usr/bin/env bash
set -euo pipefail
export LANG=C.UTF-8
cd /work
mkdir -p build/tests
python3 prepare_markdown.py --check
python3 prepare_script.py --check
python3 prepare_android_sdk.py --jar /toolchain/android-35/android.jar
javac --release 8 -encoding UTF-8 -cp /toolchain/json.jar:downloads/markdown/*:downloads/script/* -d build/tests src/dev/androidagent/probe/{CredentialActivity,SharedCredentials,SharedCatalog,SharedTranscript,RemoteSession,UserActionGate,WidgetRequests,NativeContract,NativeLedger,ScreenLease,NativeJobs,SdkIndex,AndroidSdk,AttentionState,CredentialVault,SkillPackage,SkillStore,SkillsRepository,PermissionPolicy,ExecutionRequests,IntentCapability,WidgetSelection,WidgetMarkdown,WidgetScroll,WidgetTable,WidgetMessages,EntryWorkspace,AppDiscovery,WebDocuments,NetworkCapability,ScriptRuntime,AgentCode,DeviceCapabilities,JsonDigest,FeedbackTool,MarkdownDocument,PreviewPolicy,ExecutionJournal,GeneratedImages,WorkspaceMirror,WorkspaceFiles,WorkspaceStore,AppServerConnection,SessionController,ModelSelection,BatteryTool,RpcClient,AuthDiagnostics}.java tests/*.java
java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* WorkspaceStoreTest
java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* AppServerConnectionTest
java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* SessionControllerTest
java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* dev.androidagent.probe.ChromeSessionTest
java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* dev.androidagent.probe.SharedTranscriptTest
java -cp build/tests:/toolchain/json.jar dev.androidagent.probe.WorkspaceMirrorTest
java -cp build/tests:/toolchain/json.jar dev.androidagent.probe.SharedCatalogTest
java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* dev.androidagent.probe.SharedHandoffTest
java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* RealSessionTest
java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* ModelSelectionTest

java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* WorkspaceFilesTest

java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* GeneratedImagesTest

java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* ExecutionJournalTest
java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* RealRecoveryTest
java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* DocumentFeaturesTest





java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* NetworkCapabilityTest

java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* DiscoveryLearningTest

java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* GenericRuntimeTest

java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* EntryWorkspaceTest

python3 -B tests/isolated_bootstrap_test.py
python3 tests/floating_manifest_test.py

java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* WidgetMessagesTest
python3 tests/widget_manifest_test.py

java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* DraftIsolationTest

java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* WidgetScrollTest

java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* WidgetMarkdownTest

java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* WidgetBlocksTest
java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* WidgetTableTest
java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* ExecutionPolicyTest

python3 tests/native_policy_test.py

java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* IntentSkillsTest

java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* SkillsTest

java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* CredentialVaultTest
java -cp build/tests:/toolchain/json.jar dev.androidagent.probe.SharedCredentialsTest
java -cp build/tests:/toolchain/json.jar:downloads/script/* dev.androidagent.probe.CredentialActivityTest

java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* FeedbackFixesTest

java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* AndroidSdkTest

java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* NativeResourcesTest
python3 tests/native_manifest_test.py

java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* WidgetRequestsTest

java -cp build/tests:/toolchain/json.jar:downloads/markdown/*:downloads/script/* RemoteSessionTest
