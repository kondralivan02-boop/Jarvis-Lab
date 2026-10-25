#!/usr/bin/env python3
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]

def read(path: str) -> str:
    return (ROOT / path).read_text(encoding="utf-8")

checks = []

def require(condition: bool, message: str) -> None:
    if not condition:
        checks.append(message)

manifest_path = ROOT / "app/src/main/AndroidManifest.xml"
manifest = read("app/src/main/AndroidManifest.xml")
manifest_root = ET.parse(manifest_path).getroot()
android_ns = "{http://schemas.android.com/apk/res/android}"

def service_attrs(name: str) -> dict[str, str]:
    application = manifest_root.find("application")
    if application is None:
        return {}
    for node in application.findall("service"):
        if node.attrib.get(android_ns + "name") == name:
            return node.attrib
    return {}

accessibility_service = service_attrs(".accessibility.JarvisAccessibilityService")
notification_service = service_attrs(".notifications.JarvisNotificationListenerService")

accessibility = read(
    "app/src/main/java/io/jarvis/mobile/accessibility/"
    "JarvisAccessibilityService.kt"
)
engine = read(
    "app/src/main/java/io/jarvis/mobile/agent/ActionEngine.kt"
)
orchestrator = read(
    "app/src/main/java/io/jarvis/mobile/agent/AgentOrchestrator.kt"
)
policy = read(
    "app/src/main/java/io/jarvis/mobile/agent/ActionSafetyPolicy.kt"
)
vision = read(
    "app/src/main/java/io/jarvis/mobile/vision/ScreenCaptureService.kt"
)
voice = read(
    "app/src/main/java/io/jarvis/mobile/voice/VoiceForegroundService.kt"
)
owner_gate = read(
    "app/src/main/java/io/jarvis/mobile/security/OwnerGate.kt"
)
main_activity = read(
    "app/src/main/java/io/jarvis/mobile/MainActivity.kt"
)
contact_resolver = read(
    "app/src/main/java/io/jarvis/mobile/contacts/ContactResolver.kt"
)

require(
    "[REDACTED]" in accessibility and "isPassword" in accessibility,
    "Password fields must be redacted from Accessibility observations",
)
require(
    "override fun onUnbind(" in accessibility
    and "if (instance === this) instance = null" in accessibility,
    "Accessibility instance must clear on unbind",
)
require(
    "it.isEditable && !it.isPassword" in accessibility,
    "Automatic typing by view ID must reject password fields",
)
require(
    "engine.confirmationText(" in orchestrator
    and "action = action" in orchestrator,
    "AgentOrchestrator must use engine-level confirmation policy",
)
require(
    "cameraCaptureAuthorized =" in orchestrator
    and "userExplicitlyRequestedPhoto(userText)" in orchestrator,
    "Photo intent must be interpreted from the original user request",
)
require(
    'if (isCameraCaptureTarget(label)) {\n            return "Подтвердить съёмку фотографии"' in policy
    and "return if (cameraCaptureAuthorized)" not in policy,
    "Original photo intent cannot replace separate user shutter confirmation",
)
require(
    "Contact has multiple phone numbers" in contact_resolver
    and "primaryNumbers.size == 1" in contact_resolver,
    "Contacts with multiple numbers must not silently select an arbitrary number",
)
require(
    "describeViewId(action.viewId)" in engine
    and "fun describeViewId(" in accessibility,
    "View-ID safety must inspect the visible target and its labels",
)
require(
    "targetDescriptor.isBlank()" in policy
    and "нераспознанную область" in policy,
    "Unknown raw taps must require confirmation",
)
require(
    "is Action.Swipe" in policy
    and "dx > dy" in policy
    and "горизонтальный жест" in policy,
    "Horizontal raw swipes must require confirmation",
)
for action_name in (
    "CallContact",
    "CallNumber",
    "DismissNotification",
    "ClickText",
    "ClickViewId",
    "Tap",
    "Swipe",
):
    require(
        f"Action.{action_name}" in policy,
        f"Safety policy is missing {action_name}",
    )

for risky_term in (
    "send",
    "pay",
    "delete",
    "install",
    "отправ",
    "оплат",
    "удал",
):
    require(
        f'"{risky_term}"' in policy,
        f"Safety policy is missing risky term: {risky_term}",
    )

require(
    "android.permission.FOREGROUND_SERVICE_MICROPHONE" in manifest
    and 'android:foregroundServiceType="microphone"' in manifest,
    "Voice foreground-service declaration is incomplete",
)
require(
    "android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION" in manifest
    and 'android:foregroundServiceType="mediaProjection"' in manifest,
    "MediaProjection foreground-service declaration is incomplete",
)
require(
    accessibility_service.get(android_ns + "exported") == "true"
    and accessibility_service.get(android_ns + "permission")
    == "android.permission.BIND_ACCESSIBILITY_SERVICE",
    "Accessibility service must be system-bindable and protected by BIND_ACCESSIBILITY_SERVICE",
)
require(
    notification_service.get(android_ns + "exported") == "false"
    and notification_service.get(android_ns + "permission")
    == "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE",
    "Notification listener must stay non-exported and protected by BIND_NOTIFICATION_LISTENER_SERVICE",
)
require(
    "MediaProjection.Callback" in vision
    and "unregisterCallback" in vision,
    "MediaProjection lifecycle callback must be registered and unregistered",
)
screen_consent_pos = main_activity.find("createScreenCaptureIntent()")
screen_fgs_pos = main_activity.find(
    "startForegroundService(\n                    serviceIntent"
)
require(
    screen_consent_pos >= 0
    and screen_fgs_pos >= 0
    and screen_consent_pos < screen_fgs_pos,
    "MediaProjection consent must be requested before starting its foreground service",
)
vision_foreground_pos = vision.find('startAsForeground("Screen vision включён")')
vision_projection_pos = vision.find("startProjection(resultCode, data)")
require(
    vision_foreground_pos >= 0
    and vision_projection_pos >= 0
    and vision_foreground_pos < vision_projection_pos,
    "MediaProjection service must enter foreground before obtaining MediaProjection",
)
projection_callback_pos = vision.find("mediaProjection.registerCallback(")
projection_display_pos = vision.find("mediaProjection.createVirtualDisplay(")
require(
    projection_callback_pos >= 0
    and projection_display_pos >= 0
    and projection_callback_pos < projection_display_pos,
    "MediaProjection callback must be registered before createVirtualDisplay",
)
require(
    "checkSelfPermission(Manifest.permission.RECORD_AUDIO)" in main_activity
    and "VoiceForegroundService.ACTION_START" in main_activity
    and "startForegroundService(intent)" in main_activity,
    "Microphone foreground service must start from the visible permission-gated Activity path",
)
require(
    vision.count("createVirtualDisplay(") == 1,
    "A MediaProjection session must create exactly one VirtualDisplay",
)
require(
    "display.resize(" in vision
    and "display.setSurface(newReader.surface)" in vision,
    "Display changes must resize the existing VirtualDisplay surface",
)
require(
    "shouldUseVision" in engine
    and "captureVisionFrame" in engine,
    "Vision fallback must remain conditional at the action engine",
)
require(
    "START_NOT_STICKY" in voice,
    "Microphone foreground service must not silently restart itself",
)
require(
    "requireAssistantAccess" in owner_gate,
    "Enrollment mode must allow assistant smoke testing without enabling Android actions",
)
require(
    "canExecuteAndroidActions" in owner_gate,
    "OwnerGate must expose an explicit Android-action execution gate",
)
require(
    "ACTIONS_DISABLED: enrollment build" in orchestrator,
    "AgentOrchestrator must refuse Android actions in enrollment mode",
)
require(
    "Android action was not executed" in orchestrator,
    "Enrollment refusal must explicitly say the Android action was not executed",
)
require(
    "requireAssistantAccess(s)" in main_activity,
    "Text mode must use assistant-access guard instead of full owner-action guard",
)
require(
    "canExecuteAndroidActions(fresh)" in main_activity,
    "Text mode must pass Android-action execution policy to the orchestrator",
)
require(
    "requireAssistantAccess(current)" in voice,
    "Voice mode must use assistant-access guard instead of full owner-action guard",
)
require(
    "canExecuteAndroidActions(fresh)" in voice,
    "Voice mode must pass Android-action execution policy to the orchestrator",
)
require(
    "allowAndroidActions =" in orchestrator
    and "owner authorization is no longer valid" in orchestrator,
    "Confirmed actions must be re-authorized before execution",
)
require(
    "ownerGate.canExecuteAndroidActions(s)" in main_activity,
    "Text confirmation must re-check owner authorization",
)
require(
    "allowConfirmedAction" in voice
    and "ownerGate.canExecuteAndroidActions(" in voice,
    "Voice confirmation must re-check owner authorization",
)
replacement_start = voice.index("val replacementCommand = VoiceWakePhrase.commandAfterWake(raw, selectedWakeName())")
replacement_end = voice.index("executeCommand(replacementCommand)", replacement_start)
replacement_flow = voice[replacement_start:replacement_end]
require(
    "if (pending != null) {" in voice[:replacement_start]
    and "if (replacementCommand == null)" in replacement_flow
    and "return" in replacement_flow
    and "ConfirmationTicketGate.discard(pendingConfirmationTicket)" in replacement_flow
    and "pendingConfirmationTicket = null" in replacement_flow
    and "pendingConfirmation = null" in replacement_flow,
    "A new wake-word command must clear a stale pending voice confirmation before execution",
)
require(
    voice.count("pendingConfirmation = null") >= 4
    and "override fun onDestroy()" in voice
    and "ACTION_STOP -> {" in voice,
    "Stopping or destroying voice mode must invalidate pending confirmations",
)
require(
    "auth.existingSession()" in voice
    and "session = null" in voice,
    "Voice mode must reload the persisted session before command authorization",
)
require(
    "createOnDeviceSpeechRecognizer" in voice,
    "Voice mode should prefer on-device speech recognition when available",
)
require(
    "switchToSystemRecognizer" in voice
    and "ERROR_LANGUAGE_UNAVAILABLE" in voice,
    "On-device speech recognition must have a language fallback",
)

require(
    'captureDescriptor(action.text, targetDescriptor)' in policy
    and 'captureDescriptor(action.viewId, targetDescriptor)' in policy
    and 'if (observed.isBlank()) identifier else "$identifier | $observed"' in policy,
    "Semantic click confirmation must evaluate observed target context",
)
require(
    "describeText(action.text)" in engine
    and "describeViewId(action.viewId)" in engine,
    "Semantic click safety must resolve observed Accessibility target context before confirmation",
)

if checks:
    print("\n".join(checks), file=sys.stderr)
    raise SystemExit(1)

print("Security contract OK")
