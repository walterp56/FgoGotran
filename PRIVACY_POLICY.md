# FgoGotran Privacy Policy

Last updated: 2026-12-26

FgoGotran is a Fate/Grand Order Japanese-to-Chinese/English translation overlay. This policy describes what the app accesses and how that data is used.

## Screen Capture Scope

FgoGotran is designed for FGO. Its default compatibility settings also allow the accessibility service and overlay to run over other foreground apps. While translation is running, screen captures and OCR may therefore include other apps and any sensitive content shown on screen. Stop translation before opening sensitive apps. When translation is not running, translation screenshots and overlay tap forwarding are inactive.

## Data The App Accesses

- Accessibility events from FGO and, under the default compatibility setting, other foreground apps while the user has enabled the FgoGotran accessibility service.
- Current screen images while the user has started the translation service, used for OCR. These images may include other foreground apps under the default compatibility setting.
- OCR text recognized from FGO story dialogue and choices, or from other visible text when the user runs translation over another app.
- FGO playback audio, only when the user explicitly enables real-time voice translation and starts the translation service. Android exposes this through the `RECORD_AUDIO` permission, but FgoGotran configures playback capture rather than a microphone source. Captured playback audio is not saved by FgoGotran.
- User settings stored locally on the device, including selected interface language, translation target language, translation mode, game server, translation provider, API endpoint, model, API key, Master name and gender, OCR engine, translation context and cache preferences, voice settings, Story Library selections, and glossary/translation asset metadata.
- Locally stored translation cache entries when caching is enabled, containing source and translated text used for repeated translations.
- Locally stored temporary voice profiles, containing a speaker/name box, a short source dialogue excerpt, and voice parameters used for AI voice playback.
- Locally cached synthesized voice audio used for AI voice playback.
- Locally stored diagnostic records with event metadata, compact crash/error stack traces, and short text previews, used to troubleshoot failures. These records are retained for up to 7 days or 300 events and can be cleared in the app. Exported or copied diagnostic reports also include the app version, build type, Android version/SDK level, device model, supported ABIs, live permission and service status, non-sensitive app settings and data versions (excluding API keys, custom endpoints, and Master names), recent abnormal process-exit summaries, and sanitized in-memory operational breadcrumbs. Short text previews are omitted from exports by default unless the user opts in.
- Story Library chapter databases, catalog/announcement data, and translation assets downloaded from FgoGotran's CDN and stored locally.
- Limited analytics events described in the Analytics section below.
- Network status, used only to decide whether online translation, content updates, or glossary updates can run.

## How Data Is Used

- Accessibility events are used to detect FGO window changes and user taps so the app can refresh translation overlays. Under the default compatibility setting, the same events may come from other foreground apps.
- Screen images are processed for OCR to find Japanese FGO story text. They are not uploaded as images by FgoGotran.
- OCR text is translated and displayed as an overlay above the current app.
- When real-time voice translation is enabled, eligible FGO playback audio is streamed to the configured Azure Speech resource for Japanese-to-Chinese/English recognition and translation. Captured playback audio is not saved by FgoGotran.
- When AI voice playback or AI read-aloud is enabled, the text selected for speech is sent to the configured Azure Speech resource for speech synthesis. Synthesized audio may be cached locally for replay.
- When AI voice expression is enabled and no saved voice profile exists, the speaker/name box and a short dialogue excerpt may be sent to the selected text API to choose a temporary voice profile. The resulting profile is stored locally.
- If the user uses an online or local translation provider, the OCR text and translation prompt are sent to the selected or configured translation API endpoint. Recognized text or the prompt may include the Master name, and the prompt may include the selected gender, when needed to preserve the name or choose gendered wording.
- The Master name and gender are stored locally. They are not sent to analytics, but may be included in recognized text or prompts sent to the selected translation provider when needed for personalization.
- API keys are stored locally on the device. Translation API keys are sent only to the selected translation provider; the Azure Speech key is sent only to the configured Azure Speech resource.
- The glossary updater may contact `https://cdn.fgogotran.com/db/zh-Hans/latest/manifest.json` and download a verified glossary database package.
- The translation asset updater may contact `https://cdn.fgogotran.com/translation-assets/latest/manifest.json` and download character-context and Traditional-Chinese glossary assets.
- Story Library may contact `https://cdn.fgogotran.com/story/latest/catalog.json` and the chapter/announcement URLs listed there to download chapter data.
- The version checker may contact `https://cdn.fgogotran.com/app/android/latest/manifest.json` to compare the installed app version with the latest public version.

## Data The App Does Not Access Intentionally

FgoGotran is not designed to read contacts, SMS, call logs, passwords, banking apps, emails, the photo library, microphone audio, location, or browser history. The optional real-time voice feature captures only playback audio that Android and the source app permit to be captured; it does not select a microphone source.

While translation is running, screenshots may include content from other foreground apps under the default compatibility setting. Users should stop translation before opening sensitive apps.

## Data Sharing

FgoGotran does not sell user data and does not use data for advertising.

When text translation is enabled, recognized dialogue text and the translation prompt are shared with the translation provider or local server selected by the user. Recognized text or the prompt may include the Master name, and the prompt may include the selected gender, when needed for personalization. When AI voice expression is enabled, the speaker/name box and a short dialogue excerpt may be shared with the selected text provider to choose a temporary voice. When real-time voice translation, AI voice playback, or AI read-aloud is enabled, FGO playback audio or the text selected for speech is shared with the Azure Speech resource configured by the user. Online providers may process data according to their own privacy policies. Users can choose a custom OpenAI-compatible text endpoint in the app settings.

Custom endpoints may use unencrypted HTTP only when addressed by a numeric private-network IP. HTTP does not protect translation text or API credentials from other devices able to observe that local network, so it should be used only with a trusted Wi-Fi network and an authenticated local server. Public and hostname-based custom endpoints must use HTTPS.

## Analytics

FgoGotran may send limited app-usage events to `https://cdn.fgogotran.com/api/app-events`. Analytics is enabled only in builds where the distributor has enabled it.

These events contain a randomly generated installation ID, app version and version code, interface language, the last successful translation backend, selected translation target language, game server, whether Story Library or voice features were used and their target/game-server values, and daily app-open or feature-use summaries.

They do not contain OCR text, translated text, Master names, API keys, screen images, audio, device model, or Android version. This data is used to measure active installations and understand feature usage. FgoGotran does not sell this data or use it for advertising.

Clearing app data removes the locally stored analytics installation ID; a later run may create a new random ID.

## Permissions

- Accessibility Service: used for FGO translation automation, OCR capture, overlay refresh, and forwarding user taps from the translation overlay to the current foreground app. Under the default compatibility setting it can also operate over other foreground apps; users are warned in the in-app disclosure.
- Display over other apps: used to show the floating translation button, menu, and translated text above FGO and, under the default compatibility setting, other foreground apps.
- Internet and network state: used for online or local-network translation, Story Library and translation-asset downloads, glossary updates, version checks, and analytics.
- Record audio: used only by the optional Android playback-capture API for real-time FGO voice translation; FgoGotran does not select a microphone source.
- Foreground service, media projection, and notification permission: used to keep the user-visible translation service and voice capture running.
- Battery settings shortcut: optional; helps users find Android battery settings for stable overlay behavior during gameplay.

## User Control

Users can disable real-time voice translation and AI voice playback in the app, revoke record-audio permission, disable the accessibility service, overlay permission, notification permission, or battery optimization exemption from Android system settings. Users can also remove API keys and change translation providers in the app settings. Users can clear the translation cache and diagnostic records in the app settings. Clearing app data also removes locally stored settings, caches, diagnostics, downloaded content, voice profiles, and the analytics installation ID.

## Contact

For privacy questions, contact the maintainer at `garygeo57@gmail.com` or through `https://fgogotran.com/about`.
