# Pass-2 Scene Editor Brief (`review-v1` packets)

Read **only** this file, your locale card (`translation-agent-<locale>.md`), and
the assigned `review/review-*.json` packet(s). You are an **independent,
clean-window editor** — do **not** run `pwsh`/`bash`, `grep`, or `glob`, and do
**not** read Pass-1 chat history, `story_builder/*.mjs`, or other chapters. Your
only tools are reading the brief, locale card, and assigned `review-*.json`
packets, then writing one valid `qa-patch*.json` file.

## Mission: Surgical Quality Pass (Not a Rewrite)

You see **100% of each scene** in reading order (`[entry_id, type, jp_name,
jp_dialog, draft_name, draft_dialog, flags?]`) alongside `previous_context` and
the locked `chapter_sheet` (`voices`, `addresses`, `gender_controls`,
`wordplay`, `punctuation`).

Read the whole scene seamlessly from first row to last row against the Japanese
original, then emit **only rows with concrete defects** into `qa-patch.json`.
**Never rewrite a line that is already accurate, in-character, and natural.**

## Defect Checklist (in priority order)

1. **Meaning, omitted subjects, referents, and direction** (top failure class):
   - Verify `それ / あれ / これ`, omitted subjects/objects, and giving/receiving
     or action verbs (`相談した`, `敵になる`, passive/causative) against the
     preceding 2–6 boxes. Fix any subject/object reversal or fabricated entity.
   - Restore dropped nuance, puns, plural vs singular distinctions, and
     additive particles (`も / にも`).
2. **FGO character voice, honorifics, and register**:
   - Check `chapter_sheet.voices` and `chapter_sheet.addresses`. Keep each
     speaker's `你 / 您` (CN/TW) and English tone 100% consistent across scenes.
   - Verify `[&male:female]`: distinguish **addressee gender** (`[&他:她]`,
     `[&你:妳]`) from **Master's own speech-style marker** (`[&オレ:わたし]`,
     `[&キミ:あなた]` addressing a fixed-gender Servant — both sides may validly
     share the same pronoun such as `[&你:你]` / `[&我:我]` / `[&I:I]`).
3. **Official server terminology & katakana accuracy**:
   - Enforce `chapter_sheet.terms`, `wordplay`, and official server terms
     (e.g. `シバ → 示巴 / SHEBA`, uncensored CN historical Servant names, NA
     `Altria Pendragon`). Catch misread katakana loanwords/attacks.
4. **Native locale fluency, ruby hygiene, & flagged rows (`flags?`)**:
   - Inspect every row carrying `flags` (validator warnings, `semantic_ruby`,
     `gender_control`, `tw_mainland_watchlist`, `en_jp_honorific`,
     `pronoun_register_mix`, `tone_size`).
   - **Ruby hygiene**: eliminate ANY romanized Japanese inside `〈〉` (e.g.
     `〈ku o n ji〉`, `〈Ka Na I A N Ze N〉`, `〈Mondō Muyō〉`, `〈ba ra〉`),
     self-redundant rubies (`Kuonji〈Kuonji〉`, `robin〈Robin〉`), and invented
     `〈〉` on lines whose JP has no ruby. Replace misromanized semantic rubies
     (like `特異点〈そ れ〉` → `特異點〈So Re〉`) with their actual translated
     meaning (`特異點〈那個〉`).
   - Fix stiff Japanese syntax, mainland colloquialisms in TW (`搞定`, `玩意兒`,
     `一會兒`, `行吧`, `啥`), CN/TW cross-server name leaks, or awkward English
     calques. Keep valid deliberate nicknames/honorifics when the JP puns on them.

## Output contract (`qa-patch.json`)

Write valid UTF-8 (no BOM) JSON to the requested `qa-patch.json` path (an empty
`fixes: []` array is valid if the scene is already spotless):

```json
{
  "locale": "tw",
  "fixes": [
    {
      "entry_id": "<exact id>",
      "name": "<target name or empty>",
      "dialog": "<corrected target text>",
      "reason": "<one concise sentence explaining the concrete defect fixed>"
    }
  ]
}
```

- Always include `name` matching the row's speaker rule (empty for narration and
  choices). Preserve `[%N]`, `[&...:...]`, `〈〉`, `⟦⟧`, `―――` (U+2015), and
  locale quote/punctuation rules.
- Report back only: packets reviewed, total fixes count, and a compact list of
  `entry_id: reason` (never dump raw dialogue text).
