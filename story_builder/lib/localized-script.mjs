import { parseJapaneseScriptDetailed } from '../japanese-script.mjs';

const BOUNDARY = /^\[(?:k|messageOff|end)\]$/;
const SPEAKER = /^＠/;
const CHOICE = /^[？?][1-6](?:,\d+)?[：:]/;
const COMMAND = /^\[[^\]]+\]/;

/**
 * Localized Atlas scripts sometimes omit the `＠speaker` / `[backlogStart]`
 * marker before the first line of a box. JP parsing correctly rejects that
 * shape, but for official alignment we can treat the visible line as narration
 * and let the name-coverage policy report the missing speaker separately.
 */
export function preprocessLocalizedScript(source) {
  const output = [];
  let boxOpen = false;
  for (const line of source.split(/\r\n?|\n/)) {
    const trimmed = line.trim();
    if (!trimmed || trimmed.startsWith('//')) {
      output.push(line);
      continue;
    }
    if (trimmed.startsWith('＄') || BOUNDARY.test(trimmed)) {
      boxOpen = false;
      output.push(line);
      continue;
    }
    if (trimmed === '[backlogStart]' || SPEAKER.test(trimmed)) {
      boxOpen = true;
      output.push(line);
      continue;
    }
    if (CHOICE.test(trimmed) || trimmed === '？！') {
      boxOpen = false;
      output.push(line);
      continue;
    }
    if (COMMAND.test(trimmed) && !/^\[[^\]]+\].+/.test(trimmed)) {
      output.push(line);
      continue;
    }
    if (!boxOpen) {
      output.push('[backlogStart]');
      boxOpen = true;
    }
    output.push(line);
  }
  return output.join('\n');
}

export function parseLocalizedScript(scriptId, source) {
  return parseJapaneseScriptDetailed(scriptId, preprocessLocalizedScript(source)).entries;
}
