# FgoGotran

FgoGotran is an Android floating translation tool for **Fate/Grand Order JP story content and battle subtitles**. It reads the current game screen with OCR, applies an FGO glossary/RAG layer, sends the recognized text to a user-configured translation API, and renders the translation above the game.

| At a glance | |
| --- | --- |
| Source content | FGO JP story dialogue, choices, speaker names, and battle subtitles |
| Story Library source | Atlas Academy JP scripts and quest metadata; regional text used as reference |
| Story Library translation | Prebuilt with DeepSeek; stored as reviewed/draft chapter packs |
| Interface and output | Supports Simplified Chinese, Traditional Chinese, and English; the interface can also follow the system language |
| Platform | Android 11+ |
| Translation backend | Live OCR: user-provided cloud API key or authenticated local OpenAI-compatible server. Story Library: prebuilt DeepSeek packs. |
| Local AI | FgoGotran Local for Windows 10/11 x64 with llama.cpp |

## Resources

- [Website](https://fgogotran.com/en/)
- [Downloads](https://github.com/walterp56/FgoGotran/releases)
- [User Guide](https://fgogotran.com/en/guide/)
- [API Guide](https://fgogotran.com/en/api-guide/)
- [Media and demos](https://fgogotran.com/en/media/)
- [FgoGotran Local guide](FgoGotranLocal/README.md)

> [!NOTE]
> On Android 11+, installation may be blocked by Google Play Protect. If needed, install [APKMirror Installer](https://play.google.com/store/apps/details?id=com.apkmirror.helper.prod) first, then install FgoGotran.

## Features

- Floating translation overlay for story dialogue, choices, and speaker names.
- Manual, semi-automatic, automatic, crop, summon subtitle, and battle subtitle modes.
- Local PaddleOCR PP-OCRv6 engine for on-device Japanese, Chinese, and English text recognition.
- Online terminology database updated from the CDN.
- Glossary/RAG protection for character names, classes, Noble Phantasms, places, and other official terms.
- Translation cache with a session LOG for reviewing recognized and translated text.
- Live voice subtitles from eligible FGO playback audio.
- Optional Azure TTS read-aloud.
- Story Library with downloadable offline chapter packs for selected chapters.
- Localized update checks and release notes.
- Provider presets for DeepSeek, Zhipu GLM, Alibaba Qwen, OpenAI, Gemini, Claude, and custom or local endpoints.

## Quick Start

1. Download the latest APK from [GitHub Releases](https://github.com/walterp56/FgoGotran/releases).
2. Install the APK. Use APKMirror Installer if Google Play Protect blocks installation.
3. Enable the overlay and Accessibility permissions requested by FgoGotran.
4. Configure a translation provider and API key. For a local model, see [FgoGotran Local](FgoGotranLocal/README.md).
5. Apply the recommended FGO story settings:

```text
Text Speed: MAX
Page Speed: MAX
Punctuation Wait Time: 0
```

6. Start the FgoGotran service, open FGO, and use the floating button or selected translation mode.

## Translation Modes

| Mode | Description |
| --- | --- |
| Manual | Translates when you tap the floating button. |
| Semi-auto | Translates story dialogue automatically and leaves choices for manual confirmation. |
| Full-auto | Watches the screen and refreshes translations automatically. |
| Crop | Lets you select a screen region for OCR and translation. |
| Summon subtitles | Automatically translates Servant summoning dialogue and in-game replays into subtitles, with no need to tap for each line. |
| Battle subtitles | Locks onto the battle subtitle area for short in-battle dialogue. |

## Story Library

Story Library is the offline story path. A user downloads a chapter pack, applies
it, and Story Mode matches OCR text against the active pack instead of calling a
live translation API.

- **Source:** Atlas Academy provides the JP script text, quest/event inventory,
  and regional official text references.
- **Translation:** chapter packs are translated with DeepSeek through the
  `story_builder` translation-agent workflow before release.
- **Runtime:** the Android app does not call Atlas Academy or DeepSeek for Story
  Library; it downloads the published SQLite pack from the CDN and reads it
  locally.
- **Updates:** one SQLite database per chapter. Day-by-day releases add or change
  only affected rows; existing translations are not automatically retranslated.
- **Quality state:** translations are stored with coverage and review provenance;
  they are AI drafts/reviews, not official localizations.

Atlas Academy is a source and indexing service, not the rights holder. FGO story
text and all related content remain the property of their respective rights
holders. See [story_builder/README.md](story_builder/README.md) for the build and
translation workflow.

## Local AI with FgoGotran Local

FgoGotran Local is an optional Windows 10/11 x64 companion for running an authenticated local translation server with llama.cpp.

```powershell
cd FgoGotranLocal
.\Start-FgoGotranLocal.cmd
```

Open `http://127.0.0.1:18081`, then choose the interface language from the page header. The interface, runtime messages, validation errors, logs, and REST responses follow the selected language or `Accept-Language`. GGUF models remain user-managed. See [FgoGotranLocal/README.md](FgoGotranLocal/README.md) for setup and security details.

## Development

### Android

Open the project with Android Studio, or build a debug APK from the command line:

```powershell
.\gradlew.bat assembleDebug
```

Generate release APKs with your own signing key in Android Studio. Do not commit keystores, `key.properties`, `local.properties`, or API keys.

### Website

```powershell
cd web
npm ci
npm run check:messages
npm run dev
```

Production build:

```powershell
cd web
npm run typecheck
npm run build
```

Static output:

```text
web/out
```

### FgoGotran Local

```powershell
cd FgoGotranLocal
.\Start-FgoGotranLocal.cmd
```

### Story data stays local

Full story scripts, translated TSVs, inventories, translation ledgers, chapter
SQLite packs, and `release/cdn/story/` are never committed. Only the builder,
tools, and docs are versioned.

```text
story_builder/work/     story TSV, DB, inventory, ledgers   (ignored)
release/cdn/story/      downloadable chapter packs          (ignored)
story_assets/           local Atlas sources                 (ignored)
temp/                   scratch downloads and probes        (ignored)
```

Pre-commit and pre-push guards reject story paths and script/TSV/ledger content.
Enable them once per clone:

```powershell
git config core.hooksPath .githooks
node scripts\check-story-content.mjs --files <path-to-test>
```

Never attach a story pack to a GitHub Release; story packs are published to the
CDN only.

## Project Structure

```text
app/                 Android app source and localized UI resources
web/                 Localized Next.js website and static export
web/messages/        Website text catalogs
FgoGotranLocal/      Windows local-AI setup and control interface
story_builder/       Atlas source preparation, DeepSeek translation, and SQLite story packs
term_builder/        Glossary TSVs and database build scripts
scripts/             APK, DB, voice, and preview release workflows
```

## Terminology Database

Editable glossary sources:

```text
term_builder/character_names.tsv
term_builder/term.tsv
```

The TSVs include English name and term columns used by the English translation target.

Build the database:

```powershell
python -m pip install -r term_builder\requirements.txt
python term_builder\py\ingest_atlas.py --skip-atlas
python term_builder\py\build_db.py
```

Create the release package:

```powershell
.\scripts\release-db.ps1
```

See [term_builder/README.md](term_builder/README.md) for details.

## Privacy and Security

FgoGotran does not upload game screenshots. Screenshots are used locally for OCR. When translation is enabled, recognized text and the translation prompt are sent to the configured online or local translation API.

When real-time voice translation is enabled, eligible FGO playback audio is streamed to the configured Azure Speech resource for speech recognition. When AI read-aloud is enabled, translated subtitle text is sent to Azure for speech synthesis. FgoGotran does not store the captured audio. See [PRIVACY_POLICY.md](PRIVACY_POLICY.md).

Before committing, make sure the repository does not contain API keys, AWS secrets, access tokens, Android signing files, local machine paths, debug logs, virtual environments, caches, or generated release packages.

## Contributing

Issues and pull requests are welcome. Keep changes focused, avoid committing generated files or credentials, and update documentation when behavior changes.

## License

Licensed under the [Apache License 2.0](LICENSE).

## Disclaimer

FgoGotran is an independent, unofficial project. It is not affiliated with, endorsed by, sponsored by, or approved by TYPE-MOON, Aniplex, Lasengle, or any other owner, publisher, or rights holder for Fate/Grand Order. It is also not affiliated with or endorsed by any third-party translation, speech, hosting, or AI service provider.

Story Library material is prepared from data published by Atlas Academy and translated with DeepSeek. Atlas Academy and DeepSeek are independent third-party services; their names and trademarks belong to their respective owners. Atlas Academy is an indexing and reference service, not the rights holder for FGO content.

Story Library translations are machine-generated AI drafts or reviews, not official localizations. They may contain errors, omissions, or terminology differences. The coverage and status shown in the app describe the build and review state of a pack; they are not a guarantee of accuracy.

Fate/Grand Order and all related names, characters, artwork, audio, trademarks, and other game content belong to their respective rights holders. Third-party service names and trademarks belong to their respective owners. FgoGotran’s Apache 2.0 license applies only to material owned by the project and does not grant any rights to third-party game content, trademarks, or services.

FgoGotran is provided on an “as is” and “as available” basis, without warranties of any kind. You are solely responsible for how you use the software, including compliance with FGO’s terms of service, applicable laws, and the terms of any translation, speech, or hosting service you configure. You are also responsible for confirming that you have the right to download, use, or redistribute any Story Library pack. The developers do not condone use that violates those terms and are not responsible for account restrictions, data loss, service interruptions, or other consequences arising from use of the software.
