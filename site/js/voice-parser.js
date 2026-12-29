// Blood Aura — offline natural-language → spatial tool-call parser.
// Maps free-form speech/text onto the 24 commands in shared/protocol/aura_commands.json.
// Pure and deterministic: no network, no API keys, no DOM. In the real Android XR app the
// same tool schemas are routed through the user's OpenAI Subscription (OAuth PKCE).

import {
  APPS,
  APP_BY_ID,
  MODES,
  MODE_BY_ID,
  THEMES,
  VOICES,
  VOICE_BY_ID,
  BLOOD_XR_WORLDS,
  WORLD_BY_ID,
  LAYOUT_BY_ID,
  DIM_LABELS,
  BACKDROP_LABELS,
  EQ_LABELS,
  ANCHOR_LABELS,
  PUCK_LABELS,
  resolveLocaleCode,
  voiceLanguage,
} from './protocol-data.js';

// ── Small text helpers ──────────────────────────────────────────────────────

export function normalizePrompt(text) {
  return String(text ?? '')
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .replace(/[’‘]/g, "'")
    .replace(/[“”]/g, '"')
    .replace(/[\u2010-\u2015\u2212]/g, '-')
    .replace(/\s+/g, ' ')
    .trim();
}

// Both strings are normalized once by the caller. Keep whole-word boundaries
// without compiling a regular expression for every catalog alias on every turn.
const wordChar = /[a-z0-9]/;

const OFF_RE = /\b(off|disable[ds]?|hide[n]?|hidden|without|no|not|don't|dont|stop|deactivate|kill|remove|muted?)\b/;
const ON_RE = /\b(on|enable[ds]?|show|shown|visible|with|activate|keep|turn on|switch on)\b/;

function clauseAround(text, index) {
  const before = text.slice(0, Math.max(0, index));
  const boundary = /[.,;!?]|\b(?:and|then|but|while)\b/g;
  let start = 0;
  let match;
  while ((match = boundary.exec(before))) start = match.index + match[0].length;
  const after = text.slice(Math.max(0, index));
  const endMatch = /[.,;!?]|\b(?:and|then|but|while)\b/.exec(after);
  const end = endMatch ? index + endMatch.index : text.length;
  return text.slice(start, Math.max(start, end)).trim();
}

function polarityAround(text, index, fallback = true) {
  const clause = clauseAround(text, index);
  if (OFF_RE.test(clause)) return false;
  if (ON_RE.test(clause)) return true;
  return fallback;
}

const TITLE_MINOR_WORDS = new Set(['a', 'an', 'and', 'as', 'at', 'by', 'for', 'in', 'of', 'on', 'or', 'the', 'to']);
function titleCase(text) {
  return String(text)
    .trim()
    .split(/\s+/)
    .filter(Boolean)
    .map((word, index) => (index > 0 && TITLE_MINOR_WORDS.has(word.toLowerCase()) ? word.toLowerCase() : word[0].toUpperCase() + word.slice(1)))
    .join(' ');
}

function joinNatural(items) {
  const list = items.filter(Boolean);
  if (list.length <= 1) return list[0] || '';
  if (list.length === 2) return `${list[0]} and ${list[1]}`;
  return `${list.slice(0, -1).join(', ')} and ${list[list.length - 1]}`;
}

// ── App alias index ─────────────────────────────────────────────────────────

const APP_ALIAS_INDEX = [];
for (const app of APPS) {
  const seen = new Set();
  for (const rawAlias of [app.title, app.id, app.short, ...(app.aliases || [])]) {
    const alias = normalizePrompt(rawAlias).replace(/[^a-z0-9 ]+/g, ' ').replace(/\s+/g, ' ').trim();
    if (alias.length < 2 || seen.has(alias)) continue;
    seen.add(alias);
    APP_ALIAS_INDEX.push({ app, alias });
  }
}
APP_ALIAS_INDEX.sort((a, b) => b.alias.length - a.alias.length || a.alias.localeCompare(b.alias));

// Bucket aliases by their first word so matching only visits candidates for
// tokens actually present in the prompt instead of rescanning for every alias.
const APP_ALIASES_BY_FIRST = new Map();
for (const entry of APP_ALIAS_INDEX) {
  const space = entry.alias.indexOf(' ');
  const first = space === -1 ? entry.alias : entry.alias.slice(0, space);
  let list = APP_ALIASES_BY_FIRST.get(first);
  if (!list) APP_ALIASES_BY_FIRST.set(first, (list = []));
  list.push(entry);
}

/** Finds every app alias mention, never double-counting inside a longer alias. */
export function findAppMentions(text) {
  return findAppMentionsNormalized(normalizePrompt(text));
}

// Internal path for callers that already normalized the prompt once.
function findAppMentionsNormalized(normalized) {
  // Fold punctuation/hyphens to spaces in place so alias indices still line up with the raw prompt.
  const p = normalized.replace(/[^a-z0-9]+/g, (match) => ' '.repeat(match.length));
  const raw = [];
  const tokenRe = /[a-z0-9]+/g;
  let token;
  while ((token = tokenRe.exec(p))) {
    const candidates = APP_ALIASES_BY_FIRST.get(token[0]);
    if (!candidates) continue;
    const start = token.index;
    for (const { app, alias } of candidates) {
      if (!p.startsWith(alias, start)) continue;
      const end = start + alias.length;
      if (end < p.length && wordChar.test(p[end])) continue;
      raw.push({ app, alias, index: start, end });
    }
  }
  raw.sort((a, b) => b.alias.length - a.alias.length || a.index - b.index);
  const accepted = [];
  for (const item of raw) {
    const overlaps = accepted.some((other) => item.index < other.end && item.end > other.index);
    if (!overlaps) accepted.push(item);
  }
  accepted.sort((a, b) => a.index - b.index);
  const byApp = new Map();
  const ordered = [];
  for (const item of accepted) {
    if (byApp.has(item.app.id)) {
      byApp.get(item.app.id).push(item);
    } else {
      const list = [item];
      byApp.set(item.app.id, list);
      ordered.push({ app: item.app, matches: list, index: item.index, end: item.end });
    }
  }
  return ordered;
}

// ── App scope (open / close / focus) helpers ────────────────────────────────

const APP_OPEN_VERB = /\b(open|launch|spawn|start|add|fire up|pull up|bring up|put up|summon|give me|play|watch|run|use|load)\b/g;
const APP_CLOSE_VERB = /\b(close|kill|dismiss|shut down|shut|remove|exit|get rid of)\b/g;
const APP_FOCUS_VERB = /\b(focus(?: on)?|look at|center on|centre on|zoom (?:in )?(?:on|to)?|bring (?:it |that )?to the front|switch to|jump to|go to|highlight)\b/g;

function lastAppVerb(segment) {
  let best = null;
  const groups = [
    ['close', APP_CLOSE_VERB],
    ['focus', APP_FOCUS_VERB],
    ['open', APP_OPEN_VERB],
  ];
  for (const [scope, re] of groups) {
    re.lastIndex = 0;
    let match;
    while ((match = re.exec(segment))) {
      const index = match.index;
      const longer = best && index === best.index && scope === 'close';
      if (!best || index > best.index || longer) best = { scope, index };
      if (match[0].length === 0) re.lastIndex += 1;
    }
  }
  return best;
}

function scopeMentions(p, mentions) {
  const scoped = [];
  let prevScope = null;
  let prevEnd = 0;
  for (const mention of mentions) {
    let scope = 'idle';
    if (prevScope === null) {
      const pre = p.slice(Math.max(0, mention.index - 64), mention.index);
      const lastStop = Math.max(pre.lastIndexOf('.'), pre.lastIndexOf('!'), pre.lastIndexOf('?'), pre.lastIndexOf(';'));
      const windowText = lastStop >= 0 ? pre.slice(lastStop + 1) : pre;
      const verb = lastAppVerb(windowText);
      scope = verb ? verb.scope : 'idle';
    } else {
      const between = p.slice(prevEnd, mention.index);
      const lastBoundary = Math.max(between.lastIndexOf('.'), between.lastIndexOf('!'), between.lastIndexOf('?'), between.lastIndexOf(';'));
      const connector = lastBoundary >= 0 ? between.slice(lastBoundary + 1) : between;
      const connectorVerb = lastAppVerb(connector);
      if (connectorVerb) scope = connectorVerb.scope;
      else if (lastBoundary >= 0) scope = 'idle';
      else scope = prevScope;
    }
    scoped.push({ ...mention, scope });
    prevScope = scope;
    prevEnd = mention.end;
  }
  return scoped;
}

// ── World launch detection ──────────────────────────────────────────────────

function detectWorldLaunches(p, mentions) {
  const launches = [];
  let previousEnd = 0;
  let verb = '';
  for (const { app, index, end, scope } of mentions) {
    const before = p.slice(previousEnd, index);
    previousEnd = end;
    // A list of titles shares the leading verb until a new command appears.
    const strong = /\b(launch|enter|load|step (?:inside|into)|jump into|drop into|immerse(?: me)? in|take me (?:in)?to|fire up|teleport(?: me)? (?:in)?to)\b/.test(before);
    const weak = /\b(open|start|begin|go into)\b/.test(before);
    if (strong || weak) verb = strong ? 'immersive' : 'bounded';
    else if (lastAppVerb(before) || /[.!?;]/.test(before)) verb = '';
    const world = WORLD_BY_ID[app.worldId];
    if (!world || !verb || scope === 'close' || scope === 'focus') continue;
    const after = p.slice(end, end + 44).split(/[.!?;]|\b(?:and|then|but|while)\b/)[0];
    const context = before + ' ' + after;
    const explicitWorld = /\b(world|blood xr)\b/.test(context);
    if (verb === 'bounded' && !world.bundled && !explicitWorld) continue;
    const bounded = /\b(bounded|container|floating|windowed|panel|window)\b/.test(context);
    launches.push({ world, index, end, immersive: !bounded && (verb === 'immersive' || explicitWorld) });
  }
  return launches;
}

// ── Mode detection ──────────────────────────────────────────────────────────

const MODE_PATTERNS = [
  ['command_center', /\bcommand\s+cent(?:er|re)\b/],
  ['imax_cinema', /\bimax\b|\bcinema\s+mode\b|\btheat(?:er|re)\s+mode\b|\bmovie\s+mode\b|\b(?:switch|go|change|enter|take\s+me|put\s+me|back)\s+(?:in)?to\s+(?:the\s+)?cinema\b|\b(?:change|set)\s+(?:the\s+)?mode\s+to\s+cinema\b/],
  ['hyper_gaming', /\bhyper[\s-]?gaming\b|\bgaming\s+mode\b|\bgame\s+mode\b|\bgamer\s+mode\b|\b120\s*hz\s+gaming\b/],
  ['focus_pod', /\bfocus\s+pod\b|\bfocus\s+mode\b|\bdeep\s+work\s+mode\b/],
  ['spatial_party', /\bspatial\s+sandbox\b|\bsandbox\s+mode\b|\bspatial\s+party\b|\bparty\s+mode\b|\bmixed[\s-]reality\s+mode\b|\bpassthrough\s+mode\b/],
];

function detectModes(p) {
  // "Switch to YouTube Cinema" is window focus and "switch to cinema bass" is an EQ change — not the IMAX mode.
  const modeText = p.replace(/\b(?:youtube|plex)\s+cinema\b|\bcinema\s+bass\b/g, (match) => ' '.repeat(match.length));
  const found = [];
  for (const [id, re] of MODE_PATTERNS) {
    const match = re.exec(modeText);
    if (match) found.push({ id, index: match.index });
  }
  found.sort((a, b) => a.index - b.index);
  return found;
}

// ── Layout detection ────────────────────────────────────────────────────────

const LAYOUT_PATTERNS = [
  ['panoramic_arc', /\bpanoramic(?:\s+arc)?\b|\bpanorama\b|\bsemi[\s-]?circle\b|\barc\s+layout\b/],
  ['cinema_hero', /\bcinema\s+hero\b|\bhero\s+layout\b|\bbig\s+screen\s+layout\b|\bcinema\s+layout\b/],
  ['tiered_wall', /\btiered\s+wall\b|\bwall\s+layout\b|\bgrid\s+layout\b|\bgrid\s+wall\b|\bwall\s+of\s+(?:apps|panels|screens|windows)\b|\btiled?\s+layout\b/],
  ['carousel_ring', /\b(?:360(?:°|[\s-]*degrees?)?[\s-]*)?carousel(?:\s+ring)?\b|\b360(?:°|[\s-]*degrees?)?[\s-]*(?:ring|carousel|layout|arc)\b|\bring\s+around\b|\bfull\s+circle\b|\b360\s+ring\b/],
  ['gaming_cockpit', /\bgaming\s+cockpit\b|\bcockpit(?:\s+layout)?\b/],
  ['stacked_focus', /\bstacked\s+focus\b|\bstack(?:ed)?\s+layout\b|\bdeck\s+layout\b|\bfocus\s+layout\b/],
];
const ARRANGE_VERB_RE = /\b(arrange|layout|organize|reorganize|tidy|reorder|line up|fan out|lay out|spread|tile)\b/;

function detectLayout(p) {
  let best = null;
  for (const [layout, re] of LAYOUT_PATTERNS) {
    const match = re.exec(p);
    if (match && (!best || match.index < best.index || (match.index === best.index && layout === 'carousel_ring'))) {
      best = { layout, index: match.index };
    }
  }
  const arrangeVerb = ARRANGE_VERB_RE.exec(p);
  if (!best && arrangeVerb) best = { layout: 'panoramic_arc', index: arrangeVerb.index };
  if (!best) return null;
  const args = { layout: best.layout };
  const radiusMatch = /\bradius\s*(?:to|of|at|=)?\s*(\d+(?:\.\d+)?)\s*m?\b/.exec(p);
  if (radiusMatch) args.radiusMeters = Math.min(4.5, Math.max(1.0, Number(radiusMatch[1])));
  const curveMatch = /\b(?:curvature|curve)\s*(?:to|of|at|=)?\s*(\d+(?:\.\d+)?)\s*(?:°|deg(?:rees?)?)?\b/.exec(p);
  if (curveMatch) args.curvatureDeg = Math.min(60, Math.max(0, Number(curveMatch[1])));
  return { ...best, args };
}

// ── Dimming / hardware helpers ──────────────────────────────────────────────

function detectDimming(p) {
  if (/\bauto(?:matic)?\s+dim(?:ming)?\b|\bdim(?:ming)?\s+auto\b|\bauto\s+(?:lens\s+)?tint\b/.test(p)) return { auto: true };
  const numericPatterns = [
    /\bdim(?:ming)?\s+(?:the\s+)?(?:lenses?|glass(?:es)?|display|view|everything)?\s*(?:(?:up|down)\s+)?(?:to|at|=)?\s*(?:level\s+)?([0-5])\b/,
    /\b(?:set|change|put|take|turn)\s+(?:the\s+)?(?:electrochromic\s+)?(?:dimming|lens\s+tint|tint|lenses?|glass(?:es)?)\s*(?:(?:up|down)\s+)?(?:to|at|=)?\s*(?:level\s+)?([0-5])\b/,
    /\b(?:electrochromic\s+)?(?:dimming|tint)\s*(?:(?:up|down)\s+)?(?:to|at|=)?\s*(?:level\s+)?([0-5])\b/,
    /\b(?:lenses?|glasses|tint)\s*(?:to|at|=)\s*(?:level\s+)?([0-5])\b/,
    /\blevel\s+([0-5])\s*(?:dimming|tint|blackout)?\b/,
  ];
  for (const re of numericPatterns) {
    const match = re.exec(p);
    if (match) return { level: Number(match[1]) };
  }
  if (/\b(?:full\s+blackout|blackout|maximum\s+dim(?:ming)?|max\s+dim(?:ming)?|pitch\s+black|total\s+blackout)\b/.test(p)) return { level: 5 };
  if (/\b(?:clear\s+passthrough|full\s+passthrough|clear\s+(?:the\s+)?lenses|zero\s+dim|fully\s+clear|clear\s+view|transparent\s+lenses)\b/.test(p)) return { level: 0 };
  if (/\b(?:lenses?|lens\s+tint|electrochromic|the\s+view)\b[^.]*\b(?:clear|transparent)\b/.test(p)) return { level: 0 };
  if (/\bdim\s+(?:the\s+)?(?:lenses?|glass(?:es)?|view|everything|it)\b|\bdim\s+the\s+lenses?\b/.test(p)) return { level: 4 };
  return null;
}

function detectRefresh(p) {
  const match = /\b(72|90|120)\s*hz\b/.exec(p) || /\b(?:refresh(?:\s+rate)?|hz)\s*(?:to|at|=)?\s*(72|90|120)\b/.exec(p);
  return match ? Number(match[1]) : null;
}

function detectBrightness(p) {
  const explicit = /\bbrightness\s*(?:to|at|=)?\s*(\d{1,3})\s*%?/.exec(p) || /\b(\d{1,3})\s*%\s*brightness\b/.exec(p);
  if (explicit) return Math.min(100, Math.max(5, Number(explicit[1])));
  if (/\b(?:max(?:imum)?|full|100%?)\s+brightness\b|\bbrightness\s+(?:to\s+|at\s+)?(?:max|full|100|maximum)\b/.test(p)) return 100;
  if (/\bbrightness\s+(?:up|higher|boost)\b/.test(p)) return 100;
  return null;
}

// ── Media / audio / gaming ──────────────────────────────────────────────────

function detectMedia(p, { playTargetsApp = false } = {}) {
  const actions = [];
  const add = (action, extra = {}) => actions.push({ action, ...extra });

  const seek = /(?:seek|skip|jump)\s+(forward|ahead|back|backward|backwards)\b(?:\s+(?:by\s+)?(\d+)\s*(?:s|sec|secs|seconds?)?)?/.exec(p);
  if (seek) {
    const seconds = seek[2] ? Math.min(3600, Math.max(1, Number(seek[2]))) : 10;
    add(seek[1] === 'forward' || seek[1] === 'ahead' ? 'seek_forward' : 'seek_back', { seconds });
  } else {
    const next = /\bnext\s+(?:track|song|title|chapter|episode|video|item)\b|\bskip\s+(?:this\s+|the\s+)?(?:track|song|title|chapter|episode|video|intro)\b|\bplay\s+(?:the\s+)?next\b|^\s*next[.!]?\s*$/.exec(p);
    if (next) add('next');
    else {
      const previous = /\b(?:previous|prev)\s+(?:track|song|title|chapter|episode|video|item)\b|\bgo\s+back\s+(?:a\s+)?(?:track|song|title|chapter|episode)\b|^\s*(?:previous|prev)[.!]?\s*$/.exec(p);
      if (previous) add('previous');
    }
  }

  if (/\btoggle\s+(?:playback|play|pause)\b/.test(p)) add('toggle');
  else if (/\b(play|resume|unpause)\b/.test(p)) {
    const hasMediaNoun = /\b(music|movie|video|song|playback|track|episode|film|media|subtitles?|audio)\b/.test(p);
    if (!playTargetsApp || hasMediaNoun) add('play');
  } else if (/\bpause\b|\bfreeze\s+(?:playback|the\s+video|the\s+movie)\b/.test(p)) add('pause');

  const withoutVoiceCaptions = p.replace(/\b(?:spatial|voice)\s+captions?\b/g, ' ');
  if (/\bsubtitles?\b|\bcaptions?\b/.test(withoutVoiceCaptions)) add('toggle_subtitles');
  if (/\bambient\s+(?:glow|light|backlight|theater|theatre)\b|\b(?:theater|theatre)\s+glow\b|\bbacklight\b|\btoggle\s+ambient\b/.test(p)) add('toggle_ambient_glow');
  return actions;
}

function detectAudio(p) {
  const args = {};
  const volume = /\bvolume\s*(?:to|at|=)?\s*(\d{1,3})\s*%?/.exec(p) || /\b(?:set|turn|put)\s+(?:the\s+)?volume\s+(?:to\s+)?(\d{1,3})\s*%?/.exec(p) || /\b(\d{1,3})\s*%\s*(?:volume|audio)\b/.exec(p);
  if (volume) args.volumePercent = Math.min(100, Math.max(0, Number(volume[1])));
  if (/\b(?:max(?:imum)?|full)\s+volume\b/.test(p)) args.volumePercent = 100;
  if (/\bunmute\b|\bun-mute\b/.test(p)) args.mute = false;
  else if (/\bmute\b|\bsilence\b/.test(p)) args.mute = true;
  if (/\beq\s*(?:profile\s*)?(?:to\s+|as\s+)?(cinema_bass|gaming_footsteps|voice_clarity|bose_spatial)\b/.test(p)) {
    args.eqPreset = /\beq\s*(?:profile\s*)?(?:to\s+|as\s+)?(cinema_bass|gaming_footsteps|voice_clarity|bose_spatial)\b/.exec(p)[1];
  } else if (/\bcinema\s+bass\b|\bbass\s+boost\b|\btheat(?:er|re)\s+bass\b|\bdeep\s+bass\b/.test(p)) {
    args.eqPreset = 'cinema_bass';
  } else if (/\bgaming\s+footsteps?\b|\bfootsteps?\b/.test(p)) {
    args.eqPreset = 'gaming_footsteps';
  } else if (/\bvoice\s+clarity\b|\bpodcast\s+eq\b|\bclarity\s+eq\b/.test(p)) {
    args.eqPreset = 'voice_clarity';
  } else if (/\bbose\s+spatial\b|\bspatial\s+eq\b|\bdefault\s+eq\b|\bbalanced\s+eq\b/.test(p)) {
    args.eqPreset = 'bose_spatial';
  }
  const anchor = /\b(spatial\s+anchor(?:ed)?|anchor(?:ed)?\s+audio|per-window\s+(?:spatial\s+)?audio|window\s+audio\s+anchors?|spatial\s+anchors?)\b/.exec(p);
  if (anchor) args.spatialAnchorAudio = polarityAround(p, anchor.index, true);
  return args;
}

function detectGaming(p) {
  const args = {};
  const fps = /\bfps\s*(?:overlay|hud|counter|display)\b|\b(?:show|hide|enable|disable|toggle|turn\s+(?:on|off))\s+fps\b|\bfps\s+(?:on|off)\b/.exec(p);
  if (fps) args.fpsOverlay = polarityAround(p, fps.index, true);
  const crosshair = /\bcrosshair(?:\s+hud)?\b/.exec(p);
  if (crosshair) args.crosshairHud = polarityAround(p, crosshair.index, true);
  const latency = /\blow[\s-]?latency(?:\s+mode)?\b|\bx1s\s+(?:low[\s-]?latency|boost|mode)\b/.exec(p);
  if (latency) args.lowLatencyMode = polarityAround(p, latency.index, true);
  const dpIn = /\bdp[\s-]?in(?:\s+(?:passthrough|input|enabled|mode|on|off))?\b/.exec(p);
  if (dpIn) {
    const clause = clauseAround(p, dpIn.index);
    const configCue = /\b(enable|disable|turn\s+(?:on|off)|toggle|configure|passthrough|input|on|off)\b/.test(clause);
    if (configCue) args.dpInEnabled = polarityAround(p, dpIn.index, true);
  }
  return args;
}

function detectPanelTransforms(p, mentions) {
  const windowTarget = mentions[0]?.app?.id || 'focused';
  const hasPanelWord = Boolean(mentions.length) || /\b(?:panel|window|screen|display|app|it|this|that|focused|everything)\b/.test(p);
  const moveResize = {};

  if (hasPanelWord) {
    if (/\b(?:enlarge|maximize)\b|\b(?:make|scale|resize|grow|blow up)\b[^.]*\b(?:bigger|larger|wider|taller)\b|\bbigger\b/.test(p)) moveResize.scale = 1.25;
    if (/\b(?:minimize|shrink)\b|\b(?:make|scale|resize)\b[^.]*\b(?:smaller|tinier|narrower|shorter)\b|\bsmaller\b/.test(p)) moveResize.scale = 0.8;
    if (/\bdouble(?:\s+(?:it|the\s+(?:panel|window|screen|app)))?\b/.test(p)) moveResize.scale = 2.0;
    if (/\b(?:halve|half(?:\s+size)?)\b/.test(p)) moveResize.scale = 0.5;
    const numericScale =
      /\b(?:scale|resize)\b[^.;]*?(\d{1,3})\s*%/.exec(p) ||
      /\b(?:scale|resize)\b[^.;]*?(\d+(?:\.\d+)?)\s*[x×]/.exec(p) ||
      /\b(?:scale|resize)\s+(?:it\s+|the\s+(?:panel|window|screen|app)\s+|this\s+)?(?:to\s+)?(\d+(?:\.\d+)?)\b/.exec(p);
    if (numericScale) {
      const raw = numericScale[0].includes('%') ? Number(numericScale[1]) / 100 : Number(numericScale[1]);
      if (Number.isFinite(raw)) moveResize.scale = Math.min(3.0, Math.max(0.4, raw));
    }
    const curve =
      /\b(?:curve|bend)\b[^.;]*?\b(?:to\s+|at\s+)?(-?\d{1,2})\s*(?:°|deg(?:rees?)?)\b/.exec(p) ||
      /\b(-?\d{1,2})\s*(?:°|deg(?:rees?)?)\s*(?:of\s+)?(?:curve|curvature)\b/.exec(p);
    if (curve) moveResize.curveDeg = Math.min(60, Math.max(0, Number(curve[1])));
    else if (/\b(?:flatten|unbend|zero\s+curve|no\s+curve)\b/.test(p)) moveResize.curveDeg = 0;
  }

  const moveClause = /\b(?:move|bring|push|send|pull|put)\b[^.;]*/.exec(p);
  if (moveClause && hasPanelWord && !/\b(?:bring|put)\s+up\b/.test(moveClause[0])) {
    const clause = moveClause[0];
    if (/\bleft\b/.test(clause)) moveResize.x = -1.15;
    if (/\bright\b/.test(clause)) moveResize.x = 1.15;
    if (/\b(?:up|upward|higher)\b/.test(clause)) moveResize.y = 0.45;
    if (/\b(?:down|downward|lower)\b/.test(clause)) moveResize.y = -0.4;
    if (/\b(?:closer|nearer|forward)\b/.test(clause)) moveResize.z = 1.6;
    if (/\b(?:back|farther|further|away|deeper)\b/.test(clause)) moveResize.z = 3.0;
    if (/\b(?:center|centre|middle)\b/.test(clause)) {
      moveResize.x = 0;
      moveResize.y = 0.02;
      moveResize.z = 2.0;
    }
  }

  let pin = null;
  const unpin = /\bunpin\b/.exec(p);
  const pinCue = /\bpin\b/.exec(p);
  if (unpin) {
    pin = { windowId: windowTarget, anchorMode: 'world_6dof', unpin: true };
  } else if (pinCue) {
    let anchorMode = 'world_6dof';
    if (/\bhead[\s-]?hud\b|\bhead[\s-]?locked\b|\block(?:ed)?\s+to\s+(?:my|the)\s+head\b|\bpin(?:ned)?\b[^.;]*\bto\s+(?:my|the)\s+head\b|\bfollows?\s+my\s+head\b/.test(p)) anchorMode = 'head_hud';
    else if (/\bbody[\s-]?follow\b|\bfollows?\s+(?:me|my\s+body)\b|\bbody\s+anchor\b|\bpin(?:ned)?\b[^.;]*\bto\s+(?:my|the)\s+body\b/.test(p)) anchorMode = 'body_follow';
    pin = { windowId: windowTarget, anchorMode };
  }

  return {
    moveResize: Object.keys(moveResize).length ? { windowId: windowTarget, ...moveResize } : null,
    pin,
  };
}

// ── Voice, clone, theme, scene, snapshots, hands, recenter ──────────────────

const LANGUAGE_PATTERNS = [
  ['en-GB', /\b(?:british\s+english|uk\s+english|en-gb|british\s+accent|uk\s+accent|british)\b|\benglish\s*\(\s*uk\s*\)/],
  ['en', /\b(?:american\s+english|us\s+english|en-us|english|american\s+accent)\b|\benglish\s*\(\s*us\s*\)/],
  ['fr', /\b(french|francais|france)\b/],
  ['de', /\b(german|deutsch|germany)\b/],
  ['es', /\b(spanish|espanol|castellano|spain)\b/],
  ['pt', /\b(portuguese|portugues|portugal|brazil)\b/],
  ['it', /\b(italian|italiano|italy)\b/],
  ['ko', /\b(korean|hangul|korea)\b/],
  ['zh', /\b(chinese|mandarin|china)\b/],
  ['ja', /\b(japanese|nihongo|japan)\b/],
];

const VOICE_ALIASES = VOICES.flatMap((voice) =>
  [...new Set([normalizePrompt(voice.name), normalizePrompt(voice.id)])].map((alias) => ({ voice, alias })),
);
const VOICE_ALIASES_BY_TOKEN = new Map();
for (const { voice, alias } of VOICE_ALIASES) {
  if (!alias || /\s/.test(alias)) continue;
  let list = VOICE_ALIASES_BY_TOKEN.get(alias);
  if (!list) VOICE_ALIASES_BY_TOKEN.set(alias, (list = []));
  list.push(voice);
}
const VOICE_NAME_NORMALIZED = new Map(VOICES.map((voice) => [voice.id, normalizePrompt(voice.name)]));

function detectVoice(p) {
  const args = {};

  // Voice cloning: record 5–8s through the 4-mic array and compile locally.
  const cloneCue = /\b(?:clone\s+(?:my\s+|the\s+|a\s+)?voice|voice\s+clon(?:e|ing)|start\s+voice\s+clone|clone\s+a\s+voice|create\s+a\s+voice\s+clone|record\s+(?:a\s+|my\s+)?(?:5\s*[-–to]{1,3}\s*8\s*(?:second|seconds|s)?\s+)?voice\s+(?:sample|clone)|record\s+(?:a\s+|my\s+)?(?:\d+\s*(?:s|sec|secs|second|seconds)?\s*)?(?:voice\s+)?sample(?:\s+of\s+my\s+voice)?)\b/.exec(p);
  let clone = null;
  if (cloneCue) {
    const nameMatch = /\b(?:as|called|named)\s+([a-z0-9][a-z0-9 _-]{1,28}?)(?=\s+(?:and|then|in|with|for|please|from|using)\b|[,.;!?]|$)/.exec(p);
    let voiceName = nameMatch ? titleCase(nameMatch[1].replace(/[-_]+/g, ' ')) : 'My Voice';
    voiceName = voiceName.replace(/\s+(?:and|then|please|in|with|for)$/i, '').trim() || 'My Voice';
    clone = {
      voiceName,
      nameIndex: nameMatch ? nameMatch.index + nameMatch[0].indexOf(nameMatch[1]) : -1,
      nameEnd: nameMatch ? nameMatch.index + nameMatch[0].length - 1 : -1,
    };
  }

  const captionsMatch = /\b(?:spatial|voice)\s+captions?\b/.exec(p);
  if (captionsMatch) args.spatialCaptions = polarityAround(p, captionsMatch.index, true);

  const rate =
    /\b(?:speech|speaking|voice|talk)\s+rate\s*(?:to|at|=)?\s*(\d(?:\.\d+)?)\s*(?:x|×)?\b/.exec(p) ||
    /\brate\s*(?:to|at|=)?\s*(\d\.\d+)\s*(?:x|×)?\b/.exec(p) ||
    /\b(\d(?:\.\d+)?)\s*[x×]\s*(?:speed|rate|voice|speech)\b/.exec(p) ||
    /\b(?:speak|talk|say|voice|speech|tts)\b[^.]*?\b(\d(?:\.\d+)?)\s*[x×]\b/.exec(p);
  if (rate) args.speechRate = Math.min(1.5, Math.max(0.75, Number(rate[1])));

  // Language mentions (with or without a named voice).
  let languageHit = null;
  for (const [code, re] of LANGUAGE_PATTERNS) {
    const match = re.exec(p);
    if (match && (!languageHit || match.index < languageHit.index || (match.index === languageHit.index && code === 'en-GB'))) {
      languageHit = { code, index: match.index, end: match.index + match[0].length };
    }
  }
  let cloneLanguage = null;
  if (languageHit) {
    if (clone) {
      const insideCloneName = languageHit.index >= clone.nameIndex && languageHit.end <= clone.nameEnd;
      const before = p.slice(Math.max(0, languageHit.index - 26), languageHit.index);
      const namedAs = /\b(?:as|called|named)\s+(?:the\s+)?$/.test(before);
      if (!insideCloneName && !namedAs) cloneLanguage = languageHit.code;
    } else {
      args.language = languageHit.code;
    }
  }

  // Named NeuTTS Mini 1 voices.
  const voiceMentions = [];
  const tokenRe = /[a-z0-9]+/g;
  let token;
  while ((token = tokenRe.exec(p))) {
    const voices = VOICE_ALIASES_BY_TOKEN.get(token[0]);
    if (!voices) continue;
    const end = token.index + token[0].length;
    for (const voice of voices) voiceMentions.push({ voice, index: token.index, end });
  }
  voiceMentions.sort((a, b) => a.index - b.index || b.end - b.index - (a.end - a.index));
  const cloneNameNormalized = clone ? normalizePrompt(clone.voiceName) : null;
  const acceptedVoice = voiceMentions.find((mention) => {
    if (!clone) return true;
    const insideCloneName = mention.index >= clone.nameIndex && mention.end <= clone.nameEnd;
    if (insideCloneName) return false;
    if (cloneNameNormalized === VOICE_NAME_NORMALIZED.get(mention.voice.id)) return false;
    const before = p.slice(Math.max(0, mention.index - 18), mention.index);
    return !/\b(?:as|called|named)\s+(?:the\s+)?$/.test(before);
  });
  if (acceptedVoice) args.voiceId = acceptedVoice.voice.id;

  return {
    args,
    clone: clone ? { voiceName: clone.voiceName, ...(cloneLanguage ? { language: cloneLanguage } : {}) } : null,
  };
}

const THEME_PRESETS = [
  ['blood_crimson', /\bblood\s+crimson\b|\bcrimson\s+theme\b|\bblood\s+theme\b|\bdefault\s+theme\b|\bred\s+theme\b|\btheme\s+(?:to\s+|is\s+|as\s+)?(?:blood\s+crimson|crimson|blood|red)\b/],
  ['prism_cyan', /\bprism\s+cyan\b|\bcyan\s+theme\b|\bblue\s+theme\b|\bprism\s+theme\b|\btheme\s+(?:to\s+|is\s+|as\s+)?(?:prism\s+cyan|cyan|prism|blue)\b/],
  ['obsidian_gold', /\bobsidian\s+gold\b|\bgold\s+theme\b|\bobsidian\s+theme\b|\btheme\s+(?:to\s+|is\s+|as\s+)?(?:obsidian\s+gold|gold|obsidian)\b/],
  ['pure_minimal', /\bpure\s+minimal\b|\bminimal(?:ist)?\s+theme\b|\bmonochrome\b|\bwhite\s+theme\b|\btheme\s+(?:to\s+|is\s+|as\s+)?(?:pure\s+minimal|minimal|white|monochrome)\b/],
  ['neon_arcade', /\bneon\s+arcade\b|\barcade\s+theme\b|\bneon\s+theme\b|\btheme\s+(?:to\s+|is\s+|as\s+)?(?:neon\s+arcade|neon|arcade|purple)\b/],
];

function detectTheme(p) {
  const args = {};
  let bestPreset = null;
  for (const [preset, re] of THEME_PRESETS) {
    const match = re.exec(p);
    if (match && (!bestPreset || match.index < bestPreset.index)) bestPreset = { preset, index: match.index };
  }
  if (bestPreset) args.preset = bestPreset.preset;

  const toUnit = (raw, token) => {
    const n = Number(raw);
    if (!Number.isFinite(n)) return null;
    if (token === '%' || n > 1) return Math.min(1, Math.max(0, n / 100));
    return Math.min(1, Math.max(0, n));
  };
  const glowMatch = /\b(?:border|rim)\s+glow\s*(?:to|at|=)?\s*(\d{1,3}(?:\.\d+)?)\s*(%?)/.exec(p) || /\b(?:panel|ui|glass)\s+glow\s*(?:to|at|=)?\s*(\d{1,3}(?:\.\d+)?)\s*(%?)/.exec(p);
  if (glowMatch) {
    const unit = toUnit(glowMatch[1], glowMatch[2]);
    if (unit != null) args.borderGlow = unit;
  } else {
    const generic = /\bglow\s*(?:to|at|=)\s*(\d{1,3}(?:\.\d+)?)\s*(%?)/.exec(p);
    if (generic) {
      const prefix = p.slice(Math.max(0, generic.index - 12), generic.index);
      if (!/ambient\s+$|theat(?:er|re)\s+$/.test(prefix)) {
        const unit = toUnit(generic[1], generic[2]);
        if (unit != null) args.borderGlow = unit;
      }
    }
  }
  const opacityMatch = /\bpanel\s+opacity\s*(?:to|at|=)?\s*(0?\.\d+|\d{1,3})\s*(%?)/.exec(p) || /\bopacity\s*(?:to|at|=)\s*(0?\.\d+|\d{1,3})\s*(%?)/.exec(p);
  if (opacityMatch) {
    const raw = Number(opacityMatch[1]);
    if (Number.isFinite(raw)) {
      const unit = opacityMatch[2] === '%' || raw > 1 ? raw / 100 : raw;
      args.panelOpacity = Math.min(1.0, Math.max(0.4, unit));
    }
  }
  return args;
}

const COLOR_WORDS = {
  crimson: '#ff2e58',
  red: '#ff2e58',
  blood: '#ff2e58',
  pink: '#ff8aa3',
  rose: '#ff8aa3',
  cyan: '#38bdf8',
  blue: '#38bdf8',
  sky: '#38bdf8',
  violet: '#a78bfa',
  purple: '#a78bfa',
  magenta: '#e879f9',
  gold: '#f5c451',
  amber: '#ffb347',
  orange: '#f97316',
  green: '#2dffb3',
  mint: '#2dffb3',
  teal: '#2dd4bf',
  white: '#f4f6fb',
};

const SCENE_BACKDROPS = [
  ['passthrough_clear', /(?:\b(?:passthrough\s+clear|clear\s+passthrough|passthrough\s+backdrop|clear\s+backdrop|scene\s+(?:to\s+)?passthrough)\b)/],
  ['crimson_nebula', /\b(?:crimson|red|blood)\s+nebula\b|\bnebula\s+(?:backdrop|scene|stage|sky)\b|\bcrimson\s+space\b/],
  ['cyber_deck', /\bcyber[\s-]?deck\b|\bcyberpunk\s+deck\b|\bsynthwave\s+deck\b|\bcyber\s+backdrop\b/],
  ['midnight_cinema', /\bmidnight\s+(?:cinema|theat(?:er|re))\b|\bdark\s+cinema\s+backdrop\b/],
  ['orbital_ring', /\borbital\s+ring\b|\borbit\s+ring\b|\bspace\s+ring\s+backdrop\b|\borbital\s+backdrop\b/],
];

function detectScene(p, { themeHasPreset = false } = {}) {
  const args = {};
  let bestBackdrop = null;
  for (const [backdrop, re] of SCENE_BACKDROPS) {
    const match = re.exec(p);
    if (match && (!bestBackdrop || match.index < bestBackdrop.index)) bestBackdrop = { backdrop, index: match.index };
  }
  if (bestBackdrop) args.backdrop = bestBackdrop.backdrop;

  const colorPattern = /\b(?:accent(?:\s+color)?|glow\s+color|highlight\s+color|scene\s+color|neon\s+color)\s*(?:to|as|=|:)?\s*(#[0-9a-f]{6}|[a-z]+)\b|\b(crimson|red|pink|rose|cyan|blue|sky|violet|purple|magenta|gold|amber|orange|green|mint|teal|white)\s+(?:accent|glow|neon)\b|\b(?:make|set|turn)\s+the\s+(?:world|scene|world's\s+glow)\s+(?:glow\s+)?(crimson|red|pink|rose|cyan|blue|sky|violet|purple|magenta|gold|amber|orange|green|mint|teal|white)\b/.exec(p);
  if (colorPattern) {
    const token = colorPattern[1] || colorPattern[2] || colorPattern[3];
    if (token && token.startsWith('#') && /^#[0-9a-f]{6}$/i.test(token)) args.accentColorHex = token.toLowerCase();
    else if (token && COLOR_WORDS[token]) args.accentColorHex = COLOR_WORDS[token];
  } else if (!themeHasPreset) {
    const bareHex = /#[0-9a-f]{6}\b/.exec(p);
    if (bareHex && /\b(scene|world|backdrop|stage|accent|xr|glow)\b/.test(p)) args.accentColorHex = bareHex[0].toLowerCase();
  }

  const grid =
    /\bgrid\s+intensity\s*(?:to|at|=)?\s*(\d+(?:\.\d+)?)\s*(%?)/.exec(p) ||
    /\bgrid\s*(?:to|at|=)\s*(\d+(?:\.\d+)?)\s*(%?)/.exec(p) ||
    /\bgrid\s+(\d{1,3})\s*%/.exec(p);
  if (grid) {
    const raw = Number(grid[1]);
    if (Number.isFinite(raw)) {
      const hasPercent = grid[2] === '%' || grid[0].includes('%');
      args.gridIntensity = hasPercent || raw > 1 ? Math.min(1, Math.max(0, raw / 100)) : Math.min(1, Math.max(0, raw));
    }
  } else {
    const decimalGrid = /\bgrid\s+(?:intensity\s+)?(\d*\.\d+)\b/.exec(p);
    if (decimalGrid) {
      const raw = Number(decimalGrid[1]);
      if (Number.isFinite(raw)) args.gridIntensity = Math.min(1, Math.max(0, raw));
    }
  }

  const particles = /\b(ambient\s+particles?|particles?|spatial\s+dust|ambient\s+dust|sparkles)\b/.exec(p);
  if (particles) args.ambientParticles = polarityAround(p, particles.index, true);
  return args;
}

function cleanSnapshotName(raw) {
  let name = String(raw || '').trim().replace(/^["']|["']$/g, '').replace(/\s+/g, ' ');
  name = name.replace(/^(?:called|named|as|to)\s+/i, '').replace(/\s+(?:and then|and|then|please|so|to)$/i, '');
  if (!name) return null;
  // Leading "My"/"The" are valid in explicit names ("My Work", "The Studio");
  // only reject them when they are the entire captured fragment.
  if (/^(?:my|the)$/i.test(name)) return null;
  if (/^(?:and|then|please|this|that|it|to|in|on|for|with|back)\b/i.test(name)) return null;
  if (name.length < 2) return null;
  return titleCase(name).slice(0, 48);
}

function loadNameFrom(p) {
  const named = /\b(?:named|called)\s+["']?([a-z0-9][a-z0-9 _-]{1,36}?)["']?(?=\s+(?:and|then|please)\b|[,.;!?]|$)/.exec(p);
  if (named && cleanSnapshotName(named[1])) return cleanSnapshotName(named[1]);
  const before = /\b(?:load|restore|recall|retrieve|bring back|reopen)\s+(?:the\s+|my\s+)?(?:saved\s+)?(?!saved\b)(?!my\s+saved\b)([a-z0-9][a-z0-9 _-]{1,36}?)\s+(?:workspace|snapshot|layout)\b/.exec(p);
  if (before && cleanSnapshotName(before[1])) return cleanSnapshotName(before[1]);
  const after = /\b(?:workspace|snapshot|layout)\s+(?:named\s+|called\s+|as\s+)?([a-z0-9][a-z0-9 _-]{1,36}?)(?=\s+(?:and|then|please)\b|[,.;!?]|$)/.exec(p);
  if (after && cleanSnapshotName(after[1])) return cleanSnapshotName(after[1]);
  return null;
}

function detectSnapshots(p) {
  const saveCue = /\b(save|store|remember|bookmark)\b[^.]*\b(workspace|space|layout|snapshot|setup|arrangement|scene)\b|\bsave\s+(?:it|this)\b[^.]*\bas\b/.test(p);
  const loadCue = /\b(load|restore|recall|retrieve|bring back|reopen)\b[^.]*\b(workspace|snapshot|space|layout)\b|\bopen\s+(?:the\s+)?(?:saved\s+)?(?:workspace|snapshot)\b/.test(p);
  if (!saveCue && !loadCue) return { save: null, load: null };

  const asName = /\b(?:as|called|named)\s+["']?([a-z0-9][a-z0-9 _-]{1,36}?)["']?(?=\s+(?:and then|and|then|please|so|to)\b|[,.;!?]|$)/.exec(p);
  const saveName = cleanSnapshotName(asName?.[1]) || 'Spatial Snapshot';
  const save = saveCue ? { name: saveName } : null;
  const load = loadCue ? { name: loadNameFrom(p) || (save ? saveName : cleanSnapshotName(asName?.[1])) || 'Spatial Snapshot' } : null;
  return { save, load };
}

function detectRecenter(p) {
  const match = /\b(recenter|recentre)\b(?:\s+(?:everything|all|the\s+space|my\s+space|the\s+view|the\s+stage|the\s+origin|pinned\s+(?:panels?|windows?|anchors?)))?|\breset\s+(?:the\s+)?(?:view|space|stage|origin|camera|position|placement)\b|\bcenter\s+(?:everything|the\s+space|all\s+apps|the\s+view)\b|\balign\s+(?:everything\s+)?to\s+my\s+head\b/.exec(p);
  if (!match) return null;
  const clause = clauseAround(p, match.index);
  const includePinned = /\b(?:everything|all|pinned|including\s+pinned|anchors?)\b/.test(clause);
  return { includePinned };
}

function detectHands(p) {
  const args = {};
  let toggleRays = false;
  const rays = /\b(hand\s+rays?|hand\s+tracking\s+rays?|tracking\s+rays?|interaction\s+rays?)\b/.exec(p);
  const hands = /\b(show|hide|enable|disable|turn\s+(?:on|off))\s+(?:my\s+|the\s+)?hands\b/.exec(p);
  if (rays) {
    const clause = clauseAround(p, rays.index);
    const off = OFF_RE.test(clause);
    const on = ON_RE.test(clause);
    if (/\b(?:toggle|flip|switch)\b/.test(clause) || (!off && !on)) toggleRays = true;
    else args.raysVisible = !off && on;
  } else if (hands) {
    args.raysVisible = !OFF_RE.test(clauseAround(p, hands.index));
  }

  const palm = /\b(?:palm(?:\s+up)?\s+(?:radial\s+)?menu|radial\s+(?:command\s+)?(?:menu|wheel)|palm\s+menu)\b/.exec(p);
  if (palm) {
    const clause = clauseAround(p, palm.index);
    if (/\bboth\b/.test(clause)) args.palmMenuHand = 'both';
    else if (/\bright\b/.test(clause)) args.palmMenuHand = 'right';
    else args.palmMenuHand = 'left';
  }

  if (/\b(?:puck|touchpad)\b/.test(p)) {
    if (/\blaser(?:\s+pointer)?\b|\bpointer\b/.test(p)) args.puckTouchpadMode = 'laser_pointer';
    else if (/\bscroll\s+wheel\b|\bscroll\b/.test(p)) args.puckTouchpadMode = 'scroll_wheel';
    else if (/\btrackpad\b|\btouchpad\b|\bpuck\b/.test(p)) args.puckTouchpadMode = 'trackpad';
  }
  return { args, toggleRays };
}

function detectList(p) {
  return /\b(list|enumerate|show|tell me|what(?:'s| is| are)?|how many|inventory)\b[^.]*\b(?:open\s+|floating\s+|current\s+)?(?:windows?|apps?|panels?)\b|\bwhat(?:'s| is)\s+open\b|\binventory\b|\blist\s+(?:everything|all)\b/.test(p);
}

function detectCapture(p) {
  const cue = /\b(?:capture|take)\s+(?:a\s+|the\s+|an\s+)?(?:spatial\s+)?(?:\d+[\s-]*(?:second|seconds|sec|secs|s)\s+)?(?:photo|picture|pic|screenshot|shot|clip|video|moment|scene)\b|\bspatial\s+(?:photo|capture|clip|screenshot)\b|\bscreenshot\b|\brecord\s+(?:a\s+)?(?:\d+[\s-]*(?:second|seconds|sec|secs|s)[\s-]*)?(?:clip|video)\b|\bcapture\s+(?:this|the)\s+moment\b/.exec(p);
  if (!cue) return null;
  if (/\b(workspace|snapshot\s+of\s+the\s+workspace)\b/.test(p) && !/\bspatial\b/.test(p)) return null;
  const isClip = /\b(clip|video|record|15[\s-]?s(?:ec(?:ond)?s?)?|fifteen[\s-]?second)\b/.test(p);
  return isClip ? 'clip_15s' : 'photo';
}

function detectGenericOpen(p) {
  const verbs = /\b(?:open|launch|spawn|fire up|pull up|bring up|summon|start|run)\b/.exec(p);
  if (!verbs) return null;
  const match = /\b(?:open|launch|spawn|fire up|pull up|bring up|summon|start|run)\s+(?:up\s+)?(?:the\s+|my\s+|a\s+|an\s+)?([a-z0-9][a-z0-9 ._/#:+-]{1,64}?)(?=\s+(?:and|then|in|on|to|at|for|with|please|while)\b|[,;!?]|$)/.exec(p);
  if (!match) return null;
  const target = match[1].trim().replace(/[.,;!?]+$/, '').replace(/\s+(?:app|application)$/i, '').trim();
  if (!target || /^(?:it|this|that|them|everything|all|up|the|a|an|my)$/.test(target)) return null;
  if (/\b(?:mode|layout|carousel|window|windows|window\s+manager|workspace|space|theme|voice|scene|snapshot|rays?|fps|crosshair|sound|audio|volume|ring|cockpit|arc|wall|sandbox|cinema|gaming|focus\s+pod|subtitles?|captions?|particles?|settings|menu|apps?|panels?|screens?)\b/.test(target)) return null;
  return target;
}

// ── Main parser ─────────────────────────────────────────────────────────────

/**
 * Parses a natural-language utterance into protocol tool calls.
 * @param {string} rawText
 * @returns {{text: string, toolCalls: Array<{name: string, arguments: object}>}}
 */
export function parseVoicePrompt(rawText) {
  const text = String(rawText ?? '').trim();
  const toolCalls = [];
  if (!text) return { text: '', toolCalls };
  const p = normalizePrompt(text);
  const add = (name, args = {}) => toolCalls.push({ name, arguments: args });

  // Reuse the same longest-match results and per-clause verbs for apps and worlds.
  const allMentions = scopeMentions(p, findAppMentionsNormalized(p));
  const launches = detectWorldLaunches(p, allMentions);
  const launchedApps = new Set(launches.map((launch) => launch.world.appId));
  const mentions = allMentions.filter((mention) => !launchedApps.has(mention.app.id));

  // 3. Non-app intents.
  const modeHits = detectModes(p);
  const layoutHit = detectLayout(p);
  const dimming = detectDimming(p);
  const refreshHz = detectRefresh(p);
  const brightness = detectBrightness(p);
  const themeArgs = detectTheme(p);
  const hasPreset = Boolean(themeArgs.preset);
  // "Aura Cyberdeck" names a world. "Set the backdrop to cyber deck" edits the scene.
  const sceneText = allMentions.some((m) => m.app.worldId === 'aura-cyberdeck')
    ? p.replace(/\baura[\s-]+cyber[\s-]?deck\b|\bcyberdeck\b/g, ' ') : p;
  const sceneArgs = detectScene(sceneText, { themeHasPreset: hasPreset });
  const audioArgs = detectAudio(p);
  const gamingArgs = detectGaming(p);
  const voiceResult = detectVoice(p);
  const voiceArgs = voiceResult.args;
  const clone = voiceResult.clone;
  const snapshots = detectSnapshots(p);
  const recenter = detectRecenter(p);
  const handsResult = detectHands(p);
  const handsArgs = handsResult.args;
  const handsToggle = handsResult.toggleRays;
  const listCue = detectList(p);
  const captureKind = detectCapture(p);
  const transforms = detectPanelTransforms(p, mentions);

  // "Play Blood Hunt" opens the game without also firing media play unless a media noun is present.
  const playTargetsApp = allMentions.some((mention) => /\b(?:play|watch)\s+(?:the\s+)?(?:[\w-]+\s+){0,2}$/.test(p.slice(Math.max(0, mention.index - 32), mention.index)));
  const mediaActions = detectMedia(p, { playTargetsApp });

  const hardBlockingIntents =
    modeHits.length > 0 ||
    Boolean(dimming) ||
    refreshHz != null ||
    brightness != null ||
    mediaActions.length > 0 ||
    Object.keys(audioArgs).length > 0 ||
    Object.keys(gamingArgs).length > 0 ||
    Object.keys(voiceArgs).length > 0 ||
    Boolean(clone) ||
    Object.keys(themeArgs).length > 0 ||
    Object.keys(sceneArgs).length > 0 ||
    Boolean(snapshots.save || snapshots.load) ||
    Boolean(recenter) ||
    Object.keys(handsArgs).length > 0 ||
    handsToggle ||
    Boolean(listCue) ||
    Boolean(captureKind) ||
    Boolean(transforms.moveResize || transforms.pin);

  // 4. App interactions (open / close / focus), scoped per mention.
  const scoped = mentions;
  const closeAll = /\b(?:close|kill|dismiss|shut(?:\s+down)?|remove|exit|get rid of)\b[^.]*\b(?:all|everything|every\s+(?:app|window|panel|thing))\b|\bclose\s+(?:all|everything)\b/.test(p);

  const closeCalls = [];
  const appOpenCalls = [];
  const focusCalls = [];

  if (closeAll) {
    closeCalls.push({ name: 'close_app', arguments: { closeAll: true } });
  } else {
    for (const item of scoped) {
      if (item.scope === 'close') closeCalls.push({ name: 'close_app', arguments: { titleMatch: item.app.title } });
    }
    const hasCloseMsg = /\b(?:close|kill|dismiss|shut(?:\s+down)?|remove|exit|get rid of)\b/.test(p);
    if (hasCloseMsg && !closeCalls.length && /\b(?:it|this|that|the\s+(?:focused|current|active)?\s*(?:panel|window|app)|focused\s+panel|current\s+panel)\b/.test(p)) {
      closeCalls.push({ name: 'close_app', arguments: {} });
    }
  }

  for (const item of scoped) {
    if (item.scope === 'focus') {
      focusCalls.push({ name: 'focus_window', arguments: { titleMatch: item.app.title } });
    } else if (item.scope === 'open') {
      appOpenCalls.push({ name: 'open_app', arguments: { target: item.app.id, kind: item.app.kind, slot: 'auto' } });
    } else if (item.scope === 'idle' && !hardBlockingIntents) {
      appOpenCalls.push({ name: 'open_app', arguments: { target: item.app.id, kind: item.app.kind, slot: 'auto' } });
    }
  }

  // Generic "open <anything>" fallback (Android apps, URLs) when no catalog app matched.
  // `p` keeps dots/slashes intact, so URLs pass through without a second normalization pass.
  if (!allMentions.length && !launches.length) {
    const generic = detectGenericOpen(p);
    if (generic && appOpenCalls.length === 0 && closeCalls.length === 0 && focusCalls.length === 0) {
      const isUrl = /^https?:\/\//.test(generic) || /\.[a-z]{2,}(\/|$)/.test(generic);
      appOpenCalls.push({
        name: 'open_app',
        arguments: { target: generic.replace(/\s+(?:app|application)\b$/i, '').trim(), kind: isUrl ? 'web_panel' : 'android_app', slot: 'auto' },
      });
    }
  }

  // 5. Assemble calls in a natural, deterministic order.
  for (const call of closeCalls) add(call.name, call.arguments);
  for (const launch of launches) add('launch_blood_xr_world', { worldId: launch.world.id, immersive: launch.immersive });
  for (const call of appOpenCalls) add(call.name, call.arguments);
  for (const call of focusCalls) add(call.name, call.arguments);
  if (transforms.moveResize) add('move_resize_window', transforms.moveResize);
  if (transforms.pin) add('pin_window', transforms.pin);

  for (const hit of modeHits) add('switch_mode', { mode: hit.id });
  if (layoutHit) add('arrange_workspace', layoutHit.args);

  if (dimming) add('set_electrochromic_dimming', dimming.auto ? { auto: true } : { level: dimming.level });
  if (refreshHz != null) add('set_refresh_rate', { hz: refreshHz });
  if (brightness != null) add('set_display_brightness', { percent: brightness });

  for (const action of mediaActions) {
    const args = { action: action.action };
    if (action.seconds != null) args.seconds = action.seconds;
    add('media_control', args);
  }
  if (Object.keys(audioArgs).length) add('audio_control', audioArgs);
  if (Object.keys(gamingArgs).length) add('gaming_profile', gamingArgs);

  if (clone) {
    const args = { voiceName: clone.voiceName };
    if (clone.language) args.language = clone.language;
    add('start_voice_clone', args);
  }
  if (Object.keys(voiceArgs).length) add('set_voice_persona', voiceArgs);
  if (Object.keys(themeArgs).length) add('customize_theme', themeArgs);
  if (Object.keys(sceneArgs).length) add('mutate_xr_scene', sceneArgs);
  if (snapshots.save) add('save_workspace_snapshot', { name: snapshots.save.name });
  if (snapshots.load) add('load_workspace_snapshot', { name: snapshots.load.name });
  if (recenter) add('recenter_space', { includePinned: recenter.includePinned });
  if (handsToggle && !Object.keys(handsArgs).length) add('toggle_hand_rays', {});
  else if (Object.keys(handsArgs).length) add('toggle_hand_rays', handsArgs);
  if (listCue) add('list_open_windows', {});
  if (captureKind) add('capture_spatial_moment', { kind: captureKind });

  return { text, toolCalls };
}

// ── Assistant reply composer ────────────────────────────────────────────────

const APP_PRETTY_LOOKUP = new Map();
for (const candidate of APPS) {
  for (const raw of [candidate.id, candidate.title, ...(candidate.aliases || [])]) {
    const key = normalizePrompt(raw);
    if (!APP_PRETTY_LOOKUP.has(key)) APP_PRETTY_LOOKUP.set(key, candidate.title);
  }
}
const WORLD_PRETTY_LOOKUP = new Map();
for (const candidate of BLOOD_XR_WORLDS) {
  for (const raw of [candidate.id, candidate.title]) {
    const key = normalizePrompt(raw);
    if (!WORLD_PRETTY_LOOKUP.has(key)) WORLD_PRETTY_LOOKUP.set(key, candidate.title);
  }
}

function prettyTarget(target) {
  const key = String(target ?? '').trim();
  if (APP_BY_ID[key]) return APP_BY_ID[key].title;
  const lower = normalizePrompt(key);
  const appTitle = APP_PRETTY_LOOKUP.get(lower);
  if (appTitle) return appTitle;
  const worldTitle = WORLD_PRETTY_LOOKUP.get(lower);
  if (worldTitle) return worldTitle;
  return titleCase(key.replace(/[_/.-]+/g, ' '));
}

function modeReply(modeId, result) {
  switch (modeId) {
    case 'command_center':
      return 'Command Center is up — panoramic arc, 90Hz, dimming at 2.';
    case 'imax_cinema':
      return 'IMAX Cinema engaged — a 42° curved hero screen at 90Hz, lenses at full blackout.';
    case 'hyper_gaming':
      return 'Hyper Gaming live — 120Hz, X1S low-latency, DP-In cockpit armed.';
    case 'focus_pod':
      return 'Focus Pod engaged — one primary panel up front, everything else receding.';
    case 'spatial_party':
      return 'Spatial Sandbox open — the Blood XR world blends into passthrough around your floating panels.';
    default:
      return result?.message || `Switched to ${modeId}.`;
  }
}

function layoutReply(layoutId) {
  switch (layoutId) {
    case 'panoramic_arc':
      return 'Fanning your panels into a curved panoramic arc.';
    case 'cinema_hero':
      return 'Setting a cinema-hero screen with everything else at the edges.';
    case 'tiered_wall':
      return 'Stacking every panel into a tiered wall.';
    case 'carousel_ring':
      return 'Spreading every panel into a 360° carousel ring around you — drag the stage to look around.';
    case 'gaming_cockpit':
      return 'Locking in the gaming cockpit — main feed centre, chat and media flanking.';
    case 'stacked_focus':
      return 'Pulling everything into a stacked focus stack.';
    default:
      return 'Workspace arranged.';
  }
}

function mediaReply(args, result) {
  const action = result?.action || args.action;
  switch (action) {
    case 'play':
      return 'Playback rolling.';
    case 'pause':
      return 'Playback paused.';
    case 'toggle':
      return result?.playing ? 'Playback rolling.' : 'Playback paused.';
    case 'next':
      return 'Next title queued up.';
    case 'previous':
      return 'Back to the previous title.';
    case 'seek_forward':
      return `Skipped ahead ${args.seconds ?? 10} seconds.`;
    case 'seek_back':
      return `Jumped back ${args.seconds ?? 10} seconds.`;
    case 'toggle_subtitles':
      return result?.subtitles === false ? 'Spatial subtitles off.' : 'Spatial subtitles on — word-synced captions.';
    case 'toggle_ambient_glow':
      return result?.ambientGlow === false ? 'Ambient theater glow off.' : 'Ambient theater glow on.';
    default:
      return 'Media updated.';
  }
}

function sentenceFor(call, res, world) {
  const args = call.arguments || {};
  const result = res?.result || {};
  const ok = !res || res.ok !== false;
  if (!ok) return `That one bounced — ${res.message}`;
  switch (call.name) {
    case 'close_app':
      if (args.closeAll) return 'Cleared every non-pinned panel — pinned screens stayed anchored.';
      if (args.titleMatch) return `Closing ${prettyTarget(args.titleMatch)}.`;
      return 'Closed the focused panel.';
    case 'focus_window':
      return `Bringing ${prettyTarget(result.window?.title || args.titleMatch || 'that panel')} to the sweet spot.`;
    case 'arrange_workspace': {
      let text = layoutReply(result.layout || args.layout);
      if (args.radiusMeters != null) text += ` Radius ${Number(args.radiusMeters).toFixed(1)}m.`;
      return text;
    }
    case 'move_resize_window': {
      const title = result.window?.title || 'panel';
      return `Adjusted ${title} to ${Number(result.window?.widthMeters ?? 0).toFixed(2)}m wide at ${Math.round(result.window?.curveDeg ?? args.curveDeg ?? 0)}° curve.`;
    }
    case 'pin_window':
      return result.pinned === false
        ? `Unpinned ${result.title || result.window?.title || prettyTarget(args.windowId || 'panel')}.`
        : `Pinned ${result.title || result.window?.title || ''}${result.title || result.window?.title ? ' ' : ''}to a ${ANCHOR_LABELS[result.anchorMode || args.anchorMode] || args.anchorMode} anchor.`;
    case 'switch_mode':
      return modeReply(result.mode || args.mode, result);
    case 'set_electrochromic_dimming': {
      const level = result.level ?? args.level ?? 0;
      if (result.auto || args.auto) return `Auto dimming on — level ${level}, tuned for this mode.`;
      if (level === 5) return 'Lenses at level 5 — full cinema blackout.';
      if (level === 0) return 'Lenses crystal clear — full passthrough.';
      return `Electrochromic dimming at level ${level} — ${String(DIM_LABELS[level] || '').toLowerCase()}.`;
    }
    case 'set_refresh_rate':
      return `${result.hz ?? args.hz} hertz locked in.`;
    case 'set_display_brightness':
      return `Micro-OLED luminance at ${result.percent ?? args.percent}% — ${result.nits ?? Math.round(10.5 * (result.percent ?? args.percent ?? 0))} nits peak.`;
    case 'media_control':
      return mediaReply(args, result);
    case 'audio_control': {
      if (result.muted) return 'Bose open-ear audio muted.';
      return `Bose open-ear audio at ${result.volumePercent ?? 70}% with ${EQ_LABELS[result.eqPreset] || 'Bose Spatial'} tuning.`;
    }
    case 'launch_blood_xr_world': {
      const meta = WORLD_BY_ID[result.worldId || args.worldId];
      const title = meta?.title || titleCase(String(args.worldId || 'Blood XR').replace(/-/g, ' '));
      const mode = result.immersive === false ? 'a bounded Spatial Container' : 'Full Space immersion';
      return `${title} is live in ${mode} — ${BACKDROP_LABELS[result.backdrop] || 'Blood XR'} lighting.`;
    }
    case 'mutate_xr_scene': {
      const bits = [];
      if (result.backdrop || args.backdrop) bits.push(`${BACKDROP_LABELS[result.backdrop || args.backdrop] || 'new'} lighting`);
      if (result.accentColorHex || args.accentColorHex) bits.push(`accent ${result.accentColorHex || args.accentColorHex}`);
      if (result.gridIntensity != null || args.gridIntensity != null) bits.push(`grid ${Math.round((result.gridIntensity ?? args.gridIntensity) * 100)}%`);
      if (result.ambientParticles != null || args.ambientParticles != null) bits.push(`particles ${(result.ambientParticles ?? args.ambientParticles) ? 'on' : 'off'}`);
      return `Blood XR scene retuned — ${bits.join(', ') || 'live edit applied'}.`;
    }
    case 'gaming_profile':
      return res?.message || 'Gaming profile updated.';
    case 'set_voice_persona':
      if (result.voiceName) {
        return `Voice switched to ${result.voiceName} — ${result.voiceStyle || 'NeuTTS Mini 1'}, ${result.language || args.language || 'en'} at ${result.speechRate ?? 1}×.`;
      }
      return `Speech set to ${result.language || args.language || 'en'}${result.speechRate ? ` at ${result.speechRate}×` : ''}${args.spatialCaptions != null ? ` — spatial captions ${args.spatialCaptions ? 'on' : 'off'}` : ''}.`;
    case 'start_voice_clone':
      return `Recording 5–8 seconds for “${args.voiceName}” — NeuTTS Mini 1 will pack it into a local .mtv voice.`;
    case 'save_workspace_snapshot':
      return `Saved workspace “${result.name || args.name}”.`;
    case 'load_workspace_snapshot':
      return `Restored workspace “${result.name || args.name}” — ${result.windows ?? 0} panels back in place.`;
    case 'recenter_space':
      return `Recentered the spatial origin${args.includePinned ? ' with pinned anchors' : ''}.`;
    case 'toggle_hand_rays': {
      if (result.raysVisible === false && Object.keys(args).length === 0) return 'Hand rays hidden.';
      if (args.raysVisible === false) return 'Hand rays hidden.';
      if (args.raysVisible === true || result.raysVisible === true) return `Hand rays on — palm menu on the ${result.palmMenuHand || 'left'} hand, puck set to ${PUCK_LABELS[result.puckTouchpadMode] || 'laser pointer'}.`;
      return res?.message || 'Hand input updated.';
    }
    case 'customize_theme': {
      const label = THEMES[result.preset || args.preset]?.label || 'new';
      let text = `Theme switched to ${label} — glass rims and site accents relit.`;
      if (args.borderGlow != null) text += ` Rim glow at ${Math.round(Number(args.borderGlow) * 100)}%.`;
      return text;
    }
    case 'list_open_windows': {
      const count = result.count ?? 0;
      if (!count) return 'Nothing floating right now — say “open YouTube and Discord” to fill the space.';
      const titles = (result.windows || []).map((win) => win.title);
      return `${count} panel${count === 1 ? '' : 's'} floating: ${joinNatural(titles)}.`;
    }
    case 'capture_spatial_moment':
      return args.kind === 'clip_15s'
        ? '15-second spatial clip captured at 120Hz.'
        : 'Spatial photo captured — RGB camera and floating UI, privacy LED on.';
    case 'open_app':
      return `Opening ${prettyTarget(args.target)}.`;
    default:
      return res?.message || `${call.name} complete.`;
  }
}

/**
 * Builds the local NeuTTS Mini 1 spoken/caption reply for executed tool calls.
 * @param {Array<{name: string, arguments?: object}>} toolCalls
 * @param {Array<{ok?: boolean, message?: string, result?: object}>} [results]
 * @param {object} [world]
 */
export function buildAssistantReply(toolCalls, results = [], world = null) {
  if (!Array.isArray(toolCalls) || !toolCalls.length) {
    return "I didn't catch a spatial tool call in that. Try “Switch to IMAX Cinema and dim lenses to 5”, “Open Discord, Steam Link, and Blood Hunt in a gaming cockpit”, or “Change theme to Prism Cyan”.";
  }
  const resultsList = Array.isArray(results) ? results : [];
  const sentences = [];

  const opens = toolCalls
    .map((call, index) => ({ call, res: resultsList[index] }))
    .filter(({ call }) => call.name === 'open_app');
  const successfulOpens = opens.filter(({ res }) => !res || res.ok !== false);
  if (successfulOpens.length) {
    const titles = successfulOpens.map(({ call, res }) => res?.result?.window?.title || prettyTarget(call.arguments?.target));
    sentences.push(successfulOpens.length === 1 ? `Opening ${titles[0]}.` : `Opening ${joinNatural(titles)}.`);
  }

  toolCalls.forEach((call, index) => {
    if (call.name === 'open_app') return;
    const sentence = sentenceFor(call, resultsList[index], world);
    if (sentence) sentences.push(sentence);
  });

  // Failed open_app calls still need to be reported.
  for (const { call, res } of opens) {
    if (res && res.ok === false) sentences.unshift(sentenceFor(call, res, world));
  }

  const unique = [...new Set(sentences.filter(Boolean))];
  if (unique.length > 4) {
    const extra = unique.length - 3;
    return `${unique.slice(0, 3).join(' ')} Plus ${extra} more adjustment${extra === 1 ? '' : 's'}.`;
  }
  return unique.join(' ');
}

export default parseVoicePrompt;
