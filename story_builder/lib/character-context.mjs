// Speaker-specific character guidance for Story Library batches.
// The source is term_builder/character_context_prompts.tsv (packaged to CDN for
// the app); this module only selects the profiles for speakers present in one
// batch.

const HEADER = [
  'speaker_id',
  'aliases',
  'base_general',
  'base_english',
  'source_pattern',
  'conditional_general',
  'conditional_english',
  'prompt_sakura',
];

export function normalizeCharacterName(value) {
  return String(value ?? '').normalize('NFKC').trim();
}

function splitAliases(value) {
  return String(value ?? '')
    .split(/[,，\n]/)
    .map((alias) => alias.trim().replace(/^[\[\]"'\s]+|[\[\]"'\s]+$/g, ''))
    .filter((alias) => alias.length >= 2);
}

function profileFromRow(row) {
  const speaker = normalizeCharacterName(row[0]);
  if (!speaker) return null;
  return {
    speaker,
    aliases: splitAliases(row[1]),
    base_general: (row[2] ?? '').trim(),
    base_english: (row[3] ?? '').trim(),
    source_pattern: (row[4] ?? '').trim(),
    conditional_general: (row[5] ?? '').trim(),
    conditional_english: (row[6] ?? '').trim(),
  };
}

/**
 * @param {string[][]} rows TSV rows including the header
 */
export function buildCharacterContextIndex(rows) {
  if (!rows.length) return { profiles: [], profilesByAlias: new Map() };
  const header = rows[0].map((value) => String(value ?? '').trim());
  if (JSON.stringify(header.slice(0, HEADER.length)) !== JSON.stringify(HEADER)) {
    throw new Error('Unexpected character_context_prompts.tsv header');
  }
  const profiles = [];
  const profilesByAlias = new Map();
  for (const row of rows.slice(1)) {
    const profile = profileFromRow(row);
    if (!profile) continue;
    profiles.push(profile);
    for (const name of [profile.speaker, ...profile.aliases]) {
      const key = normalizeCharacterName(name);
      if (key) profilesByAlias.set(key, profile);
    }
  }
  return { profiles, profilesByAlias };
}

/**
 * Keep only the speaker profiles that actually occur in this batch.
 * @param {{profilesByAlias: Map<string, object>}} index
 * @param {Iterable<string>} speakers
 */
export function characterContextsForSpeakers(index, speakers) {
  const selected = new Map();
  for (const rawSpeaker of speakers) {
    const speaker = normalizeCharacterName(rawSpeaker);
    if (!speaker) continue;
    const profile = index.profilesByAlias.get(speaker);
    if (!profile) continue;
    selected.set(profile.speaker, {
      speaker: profile.speaker,
      aliases: profile.aliases,
      base_general: profile.base_general,
      base_english: profile.base_english,
      source_pattern: profile.source_pattern,
      conditional_general: profile.conditional_general,
      conditional_english: profile.conditional_english,
    });
  }
  return [...selected.values()];
}
