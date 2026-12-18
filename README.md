<div align="center">
  <a href="https://fgogotran.com/en/">
    <img src="web/public/brand/gotran-icon.png" alt="FgoGotran" width="104" />
  </a>

  <h1>FgoGotran</h1>

  <p>
    <strong>Android floating OCR &amp; AI translator for Fate/Grand Order JP</strong><br />
    Story dialogue, choices, speaker names, summon lines, and battle subtitles — live via API or offline via Story Library.
  </p>

  <p>
    <a href="https://github.com/walterp56/FgoGotran/releases">
      <img src="https://img.shields.io/github/v/release/walterp56/FgoGotran?style=for-the-badge&logo=github&color=D4AF37&labelColor=0B1F3A" alt="Latest Release" />
    </a>
    <img src="https://img.shields.io/badge/Android-11%2B-3DDC84?style=for-the-badge&logo=android&logoColor=white&labelColor=0B1F3A" alt="Android 11+" />
    <img src="https://img.shields.io/badge/Output-EN%20%7C%20%E7%AE%80%E4%B8%AD%20%7C%20%E7%B9%81%E4%B8%AD-4A90E2?style=for-the-badge&labelColor=0B1F3A" alt="Output Languages" />
    <a href="LICENSE">
      <img src="https://img.shields.io/badge/License-Apache%202.0-D4AF37?style=for-the-badge&labelColor=0B1F3A" alt="Apache 2.0 License" />
    </a>
  </p>

  <p>
    <a href="https://github.com/walterp56/FgoGotran/releases"><strong>Download APK</strong></a>
    &nbsp;&middot;&nbsp;
    <a href="https://fgogotran.com/en/">Website</a>
    &nbsp;&middot;&nbsp;
    <a href="https://fgogotran.com/en/guide/">User Guide</a>
    &nbsp;&middot;&nbsp;
    <a href="https://fgogotran.com/en/api-guide/">API Guide</a>
    &nbsp;&middot;&nbsp;
    <a href="https://fgogotran.com/en/media/">Media &amp; Demos</a>
    &nbsp;&middot;&nbsp;
    <a href="FgoGotranLocal/README.md">Local AI</a>
  </p>

  <br />

  <img src="web/public/examples/en/1.jpg" alt="FgoGotran story dialogue overlay on FGO JP" width="880" />
</div>

<br />

> [!NOTE]
> Use [APKMirror Installer](https://play.google.com/store/apps/details?id=com.apkmirror.helper.prod) to install FgoGotran if Google Play Protect blocks the installation, if the package is split, or if the accessibility service cannot be enabled.

---

## Showcase

<table>
  <tr>
    <td align="center" width="33%">
      <img src="web/public/examples/en/3.jpg" alt="FgoGotran Session LOG translation" width="100%" /><br />
      <strong>Session LOG &amp; Dialogue</strong><br />
      <sub>Preserves speakers, dialogue, and choices</sub>
    </td>
    <td align="center" width="33%">
      <img src="web/public/guide/en/battle.jpg" alt="FgoGotran Battle Subtitles" width="100%" /><br />
      <strong>Battle Subtitles</strong><br />
      <sub>Locks onto short in-battle dialogue</sub>
    </td>
    <td align="center" width="33%">
      <img src="web/public/guide/en/summon.jpg" alt="FgoGotran Summon Subtitles" width="100%" /><br />
      <strong>Summon Subtitles</strong><br />
      <sub>Hands-free Servant summoning subtitles</sub>
    </td>
  </tr>
</table>

See more screenshots and video demos at [fgogotran.com/en/media](https://fgogotran.com/en/media/).

---

## At a Glance

| | |
| :--- | :--- |
| **Source content** | FGO JP story dialogue, choices, speaker names, summon lines, and battle subtitles |
| **Interface &amp; output** | Simplified Chinese, Traditional Chinese, and English (UI can also follow system language) |
| **Platform** | Android 11+ |
| **Live OCR backend** | User-provided cloud API key or authenticated local OpenAI-compatible server |
| **Story Library** | Prebuilt offline SQLite chapter packs (Atlas Academy JP scripts + DeepSeek prebuilt drafts/reviews) |
| **Local AI companion** | [FgoGotran Local](FgoGotranLocal/README.md) for Windows 10/11 x64 powered by `llama.cpp` |

---

## Highlights

<table>
  <tr>
    <td valign="top" width="33%">
      <h4>On-Device OCR &amp; Overlay</h4>
      <ul>
        <li>Local <strong>PaddleOCR PP-OCRv6</strong> engine for Japanese, Chinese, and English recognition.</li>
        <li>Floating overlay rendered directly over the game dialogue box.</li>
        <li>6 translation modes plus translation cache and session <strong>LOG</strong> review.</li>
      </ul>
    </td>
    <td valign="top" width="33%">
      <h4>FGO-Aware Translation</h4>
      <ul>
        <li>CDN-updated terminology database with <strong>Glossary / RAG</strong> protection for characters, classes, Noble Phantasms, and places.</li>
        <li>Presets for <strong>DeepSeek</strong>, <strong>Zhipu GLM</strong>, <strong>Alibaba Qwen</strong>, <strong>OpenAI</strong>, <strong>Gemini</strong>, <strong>Claude</strong>, and custom/local endpoints.</li>
      </ul>
    </td>
    <td valign="top" width="33%">
      <h4>Offline, Voice &amp; Updates</h4>
      <ul>
        <li><strong>Story Library</strong> offline chapter packs for reading without a live API.</li>
        <li>Live voice subtitles from eligible FGO playback audio and optional <strong>Azure TTS</strong> read-aloud.</li>
        <li>Localized update checks and release notes.</li>
      </ul>
    </td>
  </tr>
</table>

---

## How It Works

```mermaid
flowchart LR
    Game["FGO JP Screen"] --> OCR["PaddleOCR PP-OCRv6<br/>(On-Device)"]

    subgraph Live["Live OCR Path"]
        direction LR
        RAG["FGO Glossary / RAG"] --> API["Cloud API or<br/>FgoGotran Local"]
    end

    subgraph Offline["Story Library Path"]
        direction LR
        Pack["Local SQLite<br/>Chapter Pack"]
    end

    OCR --> RAG
    OCR --> Pack
    API --> Overlay["Floating Overlay<br/>&amp; Session LOG"]
    Pack --> Overlay
```

---

## Translation Modes

| Mode | How it works | Best for |
| :--- | :--- | :--- |
| **Manual** | Translates when you tap the floating button. | Full control over when API calls happen |
| **Semi-auto** | Translates story dialogue automatically; leaves choices for manual confirmation. | Relaxed reading with control over choices |
| **Full-auto** | Watches the screen and refreshes translations automatically. | Hands-off continuous story reading |
| **Crop** | Drag to select any screen region for OCR and translation. | Menus, tooltips, or non-story screens |
| **Summon subtitles** | Automatically translates Servant summoning dialogue and in-game replays into subtitles. | Gacha rolls and Servant profiles without tapping |
| **Battle subtitles** | Locks onto the battle subtitle area for short in-battle dialogue. | Story bosses and in-battle lines |

---

## Quick Start

1. Download the latest APK from [GitHub Releases](https://github.com/walterp56/FgoGotran/releases).
2. Install the APK (use **APKMirror Installer** if Google Play Protect blocks installation).
3. Grant the **Overlay** and **Accessibility** permissions requested by FgoGotran.
4. Configure a translation provider and API key — or set up [FgoGotran Local](FgoGotranLocal/README.md) for a local model.
5. Apply the recommended FGO in-game story settings:

```text
Text Speed: MAX
Page Speed: MAX
Punctuation Wait Time: 0
```

6. Start the FgoGotran service, open FGO, and tap the floating button or select your preferred mode.

---

## Story Library

Story Library is the **offline story path**. Download a chapter pack, apply it in the app, and Story Mode matches OCR text against the active pack locally instead of calling a live translation API.

- **Source:** Atlas Academy provides the JP script text, quest/event inventory, and regional official text references.
- **Translation:** Chapter packs are translated with DeepSeek through the `story_builder` translation-agent workflow before release.
- **Runtime:** The Android app does not call Atlas Academy or DeepSeek for Story Library; it downloads the published SQLite pack from the CDN and reads it locally.
- **Updates:** One SQLite database per chapter. Day-by-day releases add or change only affected rows; existing translations are not automatically retranslated.
- **Quality state:** Translations are stored with coverage and review provenance; they are AI drafts/reviews, not official localizations.

Atlas Academy is a source and indexing service, not the rights holder. FGO story text and all related content remain the property of their respective rights holders. See [story_builder/README.md](story_builder/README.md) for the build and translation workflow.

---

## Local AI with FgoGotran Local

FgoGotran Local is an optional **Windows 10/11 x64** companion for running an authenticated local translation server with `llama.cpp`.

```powershell
cd FgoGotranLocal
.\Start-FgoGotranLocal.cmd
```

Open `http://127.0.0.1:18081` and choose the interface language from the page header. The UI, runtime messages, validation errors, logs, and REST responses follow the selected language or `Accept-Language`. GGUF models remain user-managed. See [FgoGotranLocal/README.md](FgoGotranLocal/README.md) for setup and security details.

---

## Development

<details>
<summary><strong>Build from Source (Android, Website, FgoGotran Local)</strong></summary>

<br />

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

Production build (static output in `web/out`):

```powershell
cd web
npm run typecheck
npm run build
```

### FgoGotran Local

```powershell
cd FgoGotranLocal
.\Start-FgoGotranLocal.cmd
```

</details>

<details>
<summary><strong>Terminology Database (<code>term_builder</code>)</strong></summary>

<br />

Editable glossary sources (including English name and term columns for the English translation target):

```text
term_builder/character_names.tsv
term_builder/term.tsv
```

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

</details>

<details>
<summary><strong>Project Structure &amp; Story Data Commit Guards</strong></summary>

<br />

### Repository Layout

```text
app/                 Android app source and localized UI resources
web/                 Localized Next.js website and static export
web/messages/        Website text catalogs
FgoGotranLocal/      Windows local-AI setup and control interface
story_builder/       Atlas source preparation, DeepSeek translation, and SQLite story packs
term_builder/        Glossary TSVs and database build scripts
scripts/             APK, DB, voice, and preview release workflows
```

### Story data stays local

Full story scripts, translated TSVs, inventories, translation ledgers, chapter SQLite packs, and `release/cdn/story/` are never committed. Only the builder, tools, and docs are versioned.

```text
story_builder/work/     story TSV, DB, inventory, ledgers   (ignored)
release/cdn/story/      downloadable chapter packs          (ignored)
story_assets/           local Atlas sources                 (ignored)
temp/                   scratch downloads and probes        (ignored)
```

Pre-commit and pre-push guards reject story paths and script/TSV/ledger content. Enable them once per clone:

```powershell
git config core.hooksPath .githooks
node scripts\check-story-content.mjs --files <path-to-test>
```

Never attach a story pack to a GitHub Release; story packs are published to the CDN only.

</details>

---

## Privacy &amp; Security

- **Screenshots stay on-device:** FgoGotran does not upload game screenshots; they are used locally for OCR. When translation is enabled, only recognized text and the translation prompt are sent to your configured online or local translation API.
- **Voice &amp; TTS:** When real-time voice translation is enabled, eligible FGO playback audio is streamed to your configured Azure Speech resource for recognition. When AI read-aloud is enabled, translated subtitle text is sent to Azure for synthesis. FgoGotran does not store captured audio. See [PRIVACY_POLICY.md](PRIVACY_POLICY.md).
- **Before committing:** Ensure the repository does not contain API keys, AWS secrets, access tokens, Android signing files, local machine paths, debug logs, virtual environments, caches, or generated release packages.

---

## Contributing &amp; License

Issues and pull requests are welcome. Keep changes focused, avoid committing generated files or credentials, and update documentation when behavior changes.

Licensed under the [Apache License 2.0](LICENSE).

---

## Disclaimer

FgoGotran is an independent, unofficial project. It is not affiliated with, endorsed by, sponsored by, or approved by TYPE-MOON, Aniplex, Lasengle, or any other owner, publisher, or rights holder for Fate/Grand Order. It is also not affiliated with or endorsed by any third-party translation, speech, hosting, or AI service provider.

Story Library material is prepared from data published by Atlas Academy and translated with DeepSeek. Atlas Academy and DeepSeek are independent third-party services; their names and trademarks belong to their respective owners. Atlas Academy is an indexing and reference service, not the rights holder for FGO content.

Story Library translations are machine-generated AI drafts or reviews, not official localizations. They may contain errors, omissions, or terminology differences. The coverage and status shown in the app describe the build and review state of a pack; they are not a guarantee of accuracy.

Fate/Grand Order and all related names, characters, artwork, audio, trademarks, and other game content belong to their respective rights holders. Third-party service names and trademarks belong to their respective owners. FgoGotran’s Apache 2.0 license applies only to material owned by the project and does not grant any rights to third-party game content, trademarks, or services.

FgoGotran is provided on an “as is” and “as available” basis, without warranties of any kind. You are solely responsible for how you use the software, including compliance with FGO’s terms of service, applicable laws, and the terms of any translation, speech, or hosting service you configure. You are also responsible for confirming that you have the right to download, use, or redistribute any Story Library pack. The developers do not condone use that violates those terms and are not responsible for account restrictions, data loss, service interruptions, or other consequences arising from use of the software.
