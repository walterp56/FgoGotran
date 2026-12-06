import { DIALOGUE_MARKERS } from './lib/dialogue-size.mjs';

const choice = /^？([1-6])(?:,[^：]*)?：(.*)$/;
// Atlas appends choice-only controls to the option text, for example
// `？1：マシュとの仲について；hide_sel1` or `？1：...；flag_1000`. They are
// stage commands, not visible text. Match only a trailing snake_case command so
// a genuine full-width semicolon in the prose stays.
const choiceCommand = /；[a-z][a-z0-9]*(?:_[a-z0-9]+)+$/;

export function hasChoiceCommand(text) {
  return choiceCommand.test(text.trimEnd());
}

export function stripChoiceCommands(text) {
  if (!choiceCommand.test(text.trimEnd())) return text;
  let value = text.trimEnd();
  while (choiceCommand.test(value)) {
    value = value.replace(choiceCommand, '').trimEnd();
  }
  return value;
}
const boundary = /^\[(?:k|messageOff|end)\]$/;
const standaloneCommand = /^(?:\[[a-z][a-z0-9]*(?: [^\[\]\r\n]*)?\])+$/i;
const visibleTag = /\[(?:#[^\[\]]+|%[0-9]+|&[^\[\]]+|r|sr)\]/;
const bracketTag = /\[([^\[\]\r\n]*)\]/g;
// Atlas raw scripts place presentation commands inline in dialogue text
// (for example [messageShake 0.03 4 4 0.7]) and append spot metadata to
// speaker lines (for example ＠長州藩兵=spot[U,M]). Commands change the stage,
// not the visible text, so they are dropped; any other unknown tag still fails.
const inlineCommand = /^[A-Za-z][A-Za-z0-9]*(?: [^\[\]]*)?$/;
const speakerSpot = /=spot\[[^\[\]]*\]$/;
// Narration boxes without a speaker line are opened by [backlogStart] and
// closed by the following [k]. Emphasis is written as [#word] (no colon).
const narrationStart = '[backlogStart]';
const emphasis = /^#([^:]+)$/;
// A leading size command is part of the line's presentation, not a stage action:
// the pack keeps it as a marker the app can turn into a render size.
const sizeCommand = /^\[f (large|small|x-large)\]/;
const sizeKey = (value) => (value === 'x-large' ? 'xlarge' : value);

function splitControlVariants(value) {
  let depth = 0;
  for (let index = 0; index < value.length; index++) {
    const char = value[index];
    if (char === '[') depth++;
    else if (char === ']') depth--;
    else if (char === ':' && depth === 0) {
      return [value.slice(0, index), value.slice(index + 1)];
    }
  }
  return null;
}

function expandGenderControls(text, fail) {
  let output = '';
  let index = 0;
  while (index < text.length) {
    if (!text.startsWith('[&', index)) {
      output += text[index++];
      continue;
    }
    let depth = 0;
    let end = -1;
    for (let cursor = index + 2; cursor < text.length; cursor++) {
      if (text[cursor] === '[') depth++;
      else if (text[cursor] === ']') {
        if (depth === 0) { end = cursor; break; }
        depth--;
      }
    }
    if (end < 0) {
      output += text[index++];
      continue;
    }
    const variants = splitControlVariants(text.slice(index + 2, end));
    if (!variants) {
      output += text.slice(index, end + 1);
    } else {
      output += '[&' + displayText(variants[0], fail) + ':' + displayText(variants[1], fail) + ']';
    }
    index = end + 1;
  }
  return output;
}

function displayText(text, fail) {
  // A placeholder is a complete visible token, not a bracket tag. Protect it
  // before expanding a gender wrapper so `[&text:[%1]]` is not mistaken for an
  // unbalanced nested bracket pair.
  const placeholders = [];
  text = text.replace(/\[%[0-9]+\]/g, (tag) => {
    const token = '\uE000' + placeholders.length + '\uE001';
    placeholders.push(tag);
    return token;
  });
  // A line rule can be nested inside a gender/template control. Expand it before
  // bracket parsing so the wrapper remains one well-formed tag.
  text = text.replace(/\[line ([0-9]+)\]/gi, (_, value) => '―'.repeat(Number(value)));
  text = expandGenderControls(text, fail);
  if (/[\[\]]/.test(text.replace(bracketTag, ''))) fail('unclosed or nested bracket tag');
  let output = text.replace(bracketTag, (tag, value) => {
    const ruby = /^#([^:]+):(.*)$/.exec(value);
    if (ruby) {
      const reading = ruby[2].trim();
      return reading ? ruby[1] + '〈' + reading + '〉' : ruby[1];
    }
    const mark = emphasis.exec(value);
    if (mark && !/^[0-9a-f]{6}$/i.test(mark[1])) return '⟦' + mark[1] + '⟧';
    if (/^(?:%[0-9]+|&[^:]*:.*)$/.test(value)) return tag;
    if (value === 'r' || value === 'sr') return '\n';
    // `[line N]` is a draw command: the game (and the Atlas viewer) paints a
    // horizontal rule N character-widths long. Store it as the visible bar so the
    // table and the translations keep the separator; matching strips it again.
    const lineMark = /^line ([0-9]+)$/i.exec(value);
    if (lineMark) return '―'.repeat(Number(lineMark[1]));
    if (/^(?:[0-9a-f]{6}|-)$/i.test(value)) return '';
    if (inlineCommand.test(value)) return '';
    fail('unsupported inline bracket tag');
  });
  for (const [index, tag] of placeholders.entries()) {
    output = output.replace('\uE000' + index + '\uE001', tag);
  }
  return output;
}

// This parser handles the line grammar exercised by the Story Library fixtures.
// Standalone presentation commands inside a box are ignored; visible text and
// the known control tags still need explicit conversion.
export function parseJapaneseScript(scriptId, source) {
  return parseJapaneseScriptDetailed(scriptId, source).entries;
}

/**
 * Same conversion, plus the size commands the marker cannot carry.
 *
 * A row stores at most one size marker, so a command after the first line of a
 * box (`text[f large]`) and every size the app does not render (`medium`,
 * `x-small`, the alignment variants) are counted instead of being dropped
 * silently.
 */
export function parseJapaneseScriptDetailed(scriptId, source) {
  const sizes = { large: 0, small: 0, xlarge: 0, skippedMidLine: 0, skippedOther: {} };
  const lines = source.split(/\r\n?|\n/);
  const opening = lines.find((line) => line.trim());
  if (!opening?.startsWith('＄') && opening !== '[soundStopAll]') {
    throw new Error(scriptId + ': unsupported script opening');
  }
  const entries = [];
  const selections = [];
  let lineNumber = 0;
  let box = null;
  let continuationName = null;
  let afterEnd = false;
  const fail = (problem) => {
    throw new Error(scriptId + ':' + lineNumber + ': ' + problem);
  };

  const branchPath = () => selections.map(({ group, slot }) => group + '.' + slot).join('/');

  // `[end]` closes the branch that is playing, not necessarily the file: Atlas
  // concatenates every branch of a choice into one script, and a later branch
  // starts with a choice, a label/branch marker, or a scene. Keep parsing at
  // those markers and ignore only the cleanup or trailing junk in between.
  const startsBranch = (line) =>
    line.startsWith('＄') ||
    line.startsWith('＠') ||
    line === '？！' ||
    line === narrationStart ||
    /^\[line [0-9]+\]/i.test(line) ||
    /^\[(?:label|branch|masterBranch|scene)\b/.test(line) ||
    line.startsWith('[branchQuest') ||
    choice.test(line);

  function closeBox() {
    if (box?.parts.length) {
      entries.push({
        line: box.line,
        type: 'dialogue',
        name: box.name,
        dialog: box.parts.join('\n'),
        branch: box.branch,
      });
    }
    box = null;
  }

  for (const line of lines) {
    lineNumber++;
    if (!line.trim() || line.startsWith('//')) continue;
    if (afterEnd) {
      if (!startsBranch(line)) continue;
      afterEnd = false;
    }
    if (line.startsWith('＄') || boundary.test(line)) {
      const isPageBreak = line === '[k]';
      const isMessageOff = line === '[messageOff]';
      const previousName = box?.name ?? continuationName ?? '';
      closeBox();
      continuationName = isPageBreak ? previousName : isMessageOff ? '' : null;
      if (line === '[end]') afterEnd = true;
      continue;
    }
    if (line === narrationStart) {
      closeBox();
      continuationName = null;
      box = { line: lineNumber, name: '', parts: [], branch: branchPath() };
      continue;
    }
    if (line.startsWith('＠')) {
      closeBox();
      continuationName = null;
      box = {
        line: lineNumber,
        name: displayText(line.slice(1).replace(/^[A-Z]：/, '').replace(speakerSpot, ''), fail),
        parts: [],
        branch: branchPath(),
      };
      continue;
    }
    if (line === '？！') {
      closeBox();
      // Branch labels can carry a terminator without a choice group on this
      // script segment; there is nothing to close in that case.
      if (selections.length) selections.pop();
      continue;
    }
    // The script uses "？？" for a no-selection / disabled entry between real
    // numbered choices. It has no translatable text and must not open a box.
    if (/^？？(?:\s*[,，:：]|$)/.test(line)) continue;
    const option = choice.exec(line);
    if (option) {
      closeBox();
      const slot = Number(option[1]);
      if (slot === 1) selections.push({ group: lineNumber, slot: 0 });
      const selection = selections.at(-1);
      if (!selection || slot !== selection.slot + 1) fail('unexpected choice slot');
      const dialog = displayText(stripChoiceCommands(option[2]), fail);
      selection.slot = slot;
      // Image-only choices have no text to translate or OCR. Keep the branch
      // state, but do not create an empty TSV row.
      if (!dialog.trim()) continue;
      entries.push({
        line: lineNumber,
        type: 'choice',
        name: '',
        dialog,
        branch: branchPath(),
        choiceGroup: selection.group,
        choiceSlot: slot,
      });
      continue;
    }
    if (standaloneCommand.test(line) && !visibleTag.test(line)) {
      continue;
    }
    if (!box) {
      if (/^\[line [0-9]+\]/i.test(line)) {
        box = {
          line: lineNumber,
          name: continuationName ?? '',
          parts: [],
          branch: branchPath(),
        };
        continuationName = null;
      } else {
        if (continuationName == null) fail('visible text outside a dialogue box');
        box = {
          line: lineNumber,
          name: continuationName,
          parts: [],
          branch: branchPath(),
        };
        continuationName = null;
      }
    }
    let body = line;
    let marker = '';
    const leading = sizeCommand.exec(line);
    if (leading && box.parts.length === 0) {
      const value = sizeKey(leading[1]);
      marker = DIALOGUE_MARKERS[value];
      sizes[value]++;
      body = line.slice(leading[0].length);
    }
    for (const tag of line.matchAll(/\[f ([^\[\]]+)\]/g)) {
      const value = tag[1].trim();
      if (leading && tag.index === 0 && value === leading[1]) continue;
      if (value === 'large' || value === 'small' || value === 'x-large') {
        sizes.skippedMidLine++;
      } else {
        sizes.skippedOther[value] = (sizes.skippedOther[value] ?? 0) + 1;
      }
    }
    const visible = displayText(body, fail);
    if (visible) box.parts.push(marker + visible);
  }
  closeBox();
  if (selections.length) fail('choice group is still open');
  return { entries, sizes };
}

const columns = [
  'jp_name', 'jp_dialog', 'cn_name', 'cn_dialog',
  'tw_name', 'tw_dialog', 'en_name', 'en_dialog', 'type', 'script',
];

export function japaneseTsv(entries) {
  const field = (value) => /["\t\r\n]/.test(value)
    ? '"' + value.replaceAll('"', '""') + '"'
    : value;
  const rows = entries.map(({ name, dialog, type, script }) => [
    field(name), field(dialog), '', '', '', '', '', '', type, field(script ?? ''),
  ].join('\t'));
  return [columns.join('\t'), ...rows].join('\n') + '\n';
}
