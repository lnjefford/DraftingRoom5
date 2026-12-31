import crypto from 'node:crypto';
import { gatherQuestionContext, pickRichStoryCandidate } from './graph.mjs';

const GEMINI_BASE = 'https://generativelanguage.googleapis.com/v1beta/models';
const PREFERRED_MODELS = [
  'gemini-2.5-flash',
  'gemini-flash-latest',
  'gemini-2.5-flash-lite',
  'gemini-flash-lite-latest',
];

let cachedWorkingModel = null;

function extractJsonObject(rawText) {
  if (!rawText) return null;
  let cleaned = rawText.trim();
  if (cleaned.startsWith('```')) {
    cleaned = cleaned.replace(/^```(?:json)?\s*/i, '').replace(/\s*```$/, '').trim();
  }
  try {
    return JSON.parse(cleaned);
  } catch {
    const start = cleaned.indexOf('{');
    const end = cleaned.lastIndexOf('}');
    if (start >= 0 && end > start) {
      try {
        return JSON.parse(cleaned.slice(start, end + 1));
      } catch {
        return null;
      }
    }
    return null;
  }
}

async function callGeminiWithFallback(apiKey, prompt) {
  const candidates = [...new Set([cachedWorkingModel, ...PREFERRED_MODELS].filter(Boolean))];
  let lastErr = null;

  for (const model of candidates) {
    try {
      const resp = await fetch(`${GEMINI_BASE}/${encodeURIComponent(model)}:generateContent?key=${encodeURIComponent(apiKey)}`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          contents: [{ role: 'user', parts: [{ text: prompt }] }],
          generationConfig: {
            temperature: 0.4,
            responseMimeType: 'application/json',
          },
        }),
        signal: AbortSignal.timeout(25000),
      });
      if (!resp.ok) {
        const bodyText = await resp.text().catch(() => '');
        lastErr = new Error(`Gemini ${model} returned ${resp.status}: ${bodyText.slice(0, 180)}`);
        if (resp.status === 404 || resp.status === 429 || resp.status >= 500) continue;
        throw lastErr;
      }
      const data = await resp.json();
      const text = (data?.candidates?.[0]?.content?.parts || [])
        .map((p) => p.text || '')
        .join('\n')
        .trim();
      if (!text) {
        lastErr = new Error(`Empty response from ${model}`);
        continue;
      }
      cachedWorkingModel = model;
      return text;
    } catch (err) {
      lastErr = err;
    }
  }
  throw lastErr || new Error('Gemini request failed.');
}

export function buildTreeQuestionPrompt(question, ctx) {
  const lines = [
    "You are a concise, accurate genealogy analyst answering a family member's question about THEIR OWN family tree.",
    'Rules:',
    '1) Use ONLY the verified tree data below. Never invent ancestors, tribes, nationalities, or records.',
    '2) Clearly distinguish DIRECT ANCESTORS (bloodline of the signed-in Home person) from EXTENDED TREE relatives (in-laws, cousins, collateral lines).',
    '3) For nationality/heritage percentage questions, report the exact pedigree-weight breakdown below, mention the % of branches still US-only or unknown, and cite key earliest immigrant ancestors.',
    '4) Keep the answer short, clear, and easy to scan (short paragraphs or crisp bullet points).',
    '',
    `USER QUESTION: ${question}`,
    '',
    'TREE SUMMARY:',
    `- Total people: ${ctx.totalPeople} | Families: ${ctx.totalFamilies}`,
    ctx.homePerson
      ? `- Home person ("me" / "I"): ${ctx.homePerson.id} · ${ctx.homePerson.fullName} (${ctx.homePerson.lifespanLabel}, ${ctx.homePerson.birthPlace || 'place unknown'})`
      : '- Home person: not set',
  ];

  if (ctx.origins) {
    lines.push('');
    lines.push(`COMPUTED DIRECT-PEDIGREE ORIGIN BREAKDOWN (up to 10 generations, ${ctx.origins.directAncestorCount} unique direct ancestors, deepest gen ${ctx.origins.maxGenerationFound}):`);
    for (const [country, pct] of ctx.origins.originPercentages) {
      lines.push(`- ${country}: ${pct.toFixed(1)}%`);
    }
    if (ctx.origins.sampleImmigrants.length) {
      lines.push('Earliest recorded non-US direct ancestors:');
      for (const imm of ctx.origins.sampleImmigrants.slice(0, 16)) {
        lines.push(`  * ${imm}`);
      }
    }
  }

  if (ctx.directMatches.length) {
    lines.push('');
    lines.push(`DIRECT ANCESTOR MATCHES FOR KEYWORDS (${ctx.keywords.join(', ')}):`);
    for (const m of ctx.directMatches.slice(0, 25)) {
      lines.push(`- ${m.id} | ${m.fullName} (${m.lifespan}) | ${m.relationLabel || ''} | Places: ${m.places || 'none'} | Match: ${m.snippet}`);
    }
  }

  if (ctx.extendedMatches.length) {
    lines.push('');
    lines.push('EXTENDED TREE MATCHES (NOT direct ancestors):');
    for (const m of ctx.extendedMatches.slice(0, 15)) {
      lines.push(`- ${m.id} | ${m.fullName} (${m.lifespan}) | Places: ${m.places || 'none'} | Match: ${m.snippet}`);
    }
  }

  if (ctx.closeAncestors.length) {
    lines.push('');
    lines.push('CLOSE DIRECT LINEAGE (Gens 1-4):');
    for (const a of ctx.closeAncestors.slice(0, 20)) lines.push(`- ${a}`);
  }

  lines.push('');
  lines.push('Return ONLY valid JSON: {"answer": "concise, scannable plain-text answer (newlines & \'-\' bullets OK, no markdown tables)", "mentionedPeople": [{"id": "@I123@", "name": "Full Name", "detail": "short role or fact, e.g. Maternal 4th Great-Grandmother"}]}.');
  lines.push('Include up to 8 relevant people in mentionedPeople using their exact @I...@ IDs from the data above.');
  return lines.join('\n');
}

function buildOfflineTreeAnswer(question, ctx) {
  const out = [];
  const lower = question.toLowerCase();
  const asksHeritage = ['percent', 'nationality', 'heritage', 'ethnicity', 'origin', 'where', 'from'].some((k) => lower.includes(k));

  if (asksHeritage && ctx.origins) {
    out.push(`Pedigree origin breakdown (${ctx.origins.directAncestorCount} direct ancestors, up to 10 generations):`);
    for (const [country, pct] of ctx.origins.originPercentages.slice(0, 8)) {
      out.push(`- ${country}: ${pct.toFixed(1)}%`);
    }
  } else if (ctx.directMatches.length || ctx.extendedMatches.length) {
    const directWord = ctx.directMatches.length === 1 ? 'match' : 'matches';
    const extWord = ctx.extendedMatches.length === 1 ? 'match' : 'matches';
    out.push(`Found ${ctx.directMatches.length} direct ancestor ${directWord} and ${ctx.extendedMatches.length} extended tree ${extWord}.`);
    for (const m of ctx.directMatches.slice(0, 5)) {
      out.push(`- ${m.fullName} (${m.relationLabel || 'Direct ancestor'}): ${m.snippet}`);
    }
  } else {
    out.push(`No matching notes or places found in your tree for "${ctx.keywords.join(', ')}".`);
  }
  out.push('\nAI summarization is currently in offline fallback mode until the site administrator adds a Gemini API key.');

  const people = [...ctx.directMatches, ...ctx.extendedMatches].slice(0, 6).map((m) => ({
    id: m.id,
    name: m.fullName,
    detail: m.relationLabel || m.lifespan,
  }));
  return { answer: out.join('\n').trim(), mentionedPeople: people, usedGemini: false };
}

export async function askTreeQuestion(store, homeId, question, apiKey) {
  const trimmed = (question || '').trim();
  if (!trimmed) return { answer: '', mentionedPeople: [], error: 'Enter a question about your family tree.' };
  const ctx = gatherQuestionContext(store, homeId, trimmed);
  if (ctx.totalPeople === 0) {
    return { answer: '', mentionedPeople: [], error: 'The family tree has not finished syncing yet.' };
  }
  if (!apiKey) {
    return buildOfflineTreeAnswer(trimmed, ctx);
  }
  try {
    const prompt = buildTreeQuestionPrompt(trimmed, ctx);
    const raw = await callGeminiWithFallback(apiKey, prompt);
    const obj = extractJsonObject(raw);
    const answer = obj?.answer?.trim();
    if (!answer) {
      return { answer: '', mentionedPeople: [], error: 'Could not parse AI answer — try rephrasing your question.' };
    }
    const mentionedPeople = Array.isArray(obj.mentionedPeople)
      ? obj.mentionedPeople
          .filter((p) => p && typeof p.id === 'string' && p.id.trim() && typeof p.name === 'string' && p.name.trim())
          .slice(0, 8)
          .map((p) => ({ id: p.id.trim(), name: p.name.trim(), detail: (p.detail || '').trim() }))
      : [];
    return { answer, mentionedPeople, usedGemini: true };
  } catch (err) {
    return {
      ...buildOfflineTreeAnswer(trimmed, ctx),
      warning: err instanceof Error ? err.message : 'AI request fell back to tree search.',
    };
  }
}

export function buildDailyStoryPrompt(candidate) {
  const p = candidate.person;
  const lines = [
    'You are a warm, engaging family historian writing a daily discovery card for a descendant.',
    "Read the ancestor's actual notes and life records below and write ONE short, fascinating story about who they were.",
    'Focus on the most memorable, human, or surprising real details in their notes (migrations, military service, work, family milestones, community roles, historical era).',
    '',
    'ANCESTOR:',
    `- Name: ${p.fullName}`,
  ];
  if (candidate.relationshipLabel) lines.push(`- Relationship to reader: ${candidate.relationshipLabel}`);
  lines.push(`- Lifespan: ${p.lifespanLabel}`);
  if (p.birthDate || p.birthPlace) lines.push(`- Birth: ${p.birthDate} | ${p.birthPlace}`);
  if (p.deathDate || p.deathPlace) lines.push(`- Death: ${p.deathDate} | ${p.deathPlace}`);
  if (p.burialPlace) lines.push(`- Burial: ${p.burialPlace}`);
  if (candidate.spouses.length) lines.push(`- Spouses: ${candidate.spouses.join(', ')}`);
  if (candidate.childCount > 0) lines.push(`- Children recorded: ${candidate.childCount}`);
  if (candidate.events.length) {
    lines.push('LIFE EVENTS:');
    for (const ev of candidate.events.slice(0, 10)) {
      lines.push(`- ${ev.label}: ${[ev.dateRaw, ev.place, ev.description].filter(Boolean).join(' · ')}`);
    }
  }
  if (candidate.notes.length) {
    lines.push('NOTES FROM FAMILY TREE:');
    let chars = 0;
    for (const note of candidate.notes) {
      const trimmed = (note || '').trim();
      if (!trimmed) continue;
      const slice = trimmed.slice(0, 3600 - chars);
      lines.push(slice);
      chars += slice.length;
      if (chars >= 3600) break;
    }
  }
  lines.push('');
  lines.push('RULES:');
  lines.push('- Stay 100% faithful to the provided facts. NEVER invent events, wars, occupations, or quotes not supported above.');
  lines.push('- Do not use markdown formatting, asterisks, or bullet lists.');
  lines.push("- headline: 4 to 9 vivid words capturing what makes this ancestor memorable (never generic like 'About John Smith').");
  lines.push('- summary: 2 to 4 crisp, engaging sentences that naturally mention how they connect to the reader.');
  lines.push('- highlight_fact: one concise 6 to 14 word standout detail from the record (or empty string if none).');
  lines.push('Return STRICT JSON: {"headline": "...", "summary": "...", "highlight_fact": "..."}');
  return lines.join('\n');
}

function buildFallbackStory(candidate, dateIso, ownerId, homePersonId) {
  const p = candidate.person;
  const relPrefix = candidate.relationshipLabel ? `Your ${candidate.relationshipLabel.toLowerCase()}, ` : '';
  const bestNote = candidate.notes
    .map((n) =>
      (n || '')
        .replace(/<\s*https?:\/\/[^>]+>/gi, '')
        .replace(/https?:\/\/\S+/gi, '')
        .replace(/\s+/g, ' ')
        .trim(),
    )
    .find((n) => n.length >= 40);
  let summary;
  if (bestNote) {
    summary = `${relPrefix}${p.fullName} (${p.lifespanLabel}): ${bestNote.slice(0, 260)}${bestNote.length > 260 ? '…' : ''}`;
  } else {
    const places = [
      p.birthPlace ? `born in ${p.birthPlace}` : null,
      p.deathPlace && p.deathPlace !== p.birthPlace ? `later settled in ${p.deathPlace}` : null,
    ].filter(Boolean).join(' and ');
    const detail = places ? ` was ${places}` : ' appears in your direct family line';
    summary = `${relPrefix}${p.fullName} (${p.lifespanLabel})${detail}.`;
  }
  const headline =
    p.birthPlace && p.deathPlace && p.birthPlace !== p.deathPlace
      ? `${p.givenName || p.fullName}'s Journey Across Generations`
      : `Meet ${p.fullName}`;
  const highlightFact = [
    p.birthPlace ? `Born in ${p.birthPlace}` : null,
    candidate.childCount > 0 ? `${candidate.childCount} ${candidate.childCount === 1 ? 'child' : 'children'} recorded` : null,
  ].filter(Boolean).join(' · ');

  return {
    id: `story_${crypto.randomBytes(6).toString('hex')}`,
    ownerId,
    homePersonId: homePersonId || '',
    storyDate: dateIso,
    personId: p.id,
    personName: p.fullName,
    relationshipLabel: candidate.relationshipLabel || '',
    headline,
    summary,
    highlightFact,
    usedGemini: false,
    createdAtMillis: Date.now(),
  };
}

export async function generateDailyStoryForMember({
  store,
  ownerId,
  homePersonId,
  dateIso,
  excludePersonIds,
  apiKey,
}) {
  const candidate =
    pickRichStoryCandidate(store, homePersonId, excludePersonIds) ||
    pickRichStoryCandidate(store, homePersonId, new Set());
  if (!candidate) return null;

  if (apiKey) {
    try {
      const prompt = buildDailyStoryPrompt(candidate);
      const raw = await callGeminiWithFallback(apiKey, prompt);
      const obj = extractJsonObject(raw);
      const headline = (obj?.headline || '').trim().replaceAll('**', '');
      const summary = (obj?.summary || '').trim().replaceAll('**', '');
      const highlightFact = (obj?.highlight_fact || '').trim().replaceAll('**', '');
      if (headline && summary.length >= 30) {
        return {
          id: `story_${crypto.randomBytes(6).toString('hex')}`,
          ownerId,
          homePersonId: homePersonId || '',
          storyDate: dateIso,
          personId: candidate.person.id,
          personName: candidate.person.fullName,
          relationshipLabel: candidate.relationshipLabel || '',
          headline,
          summary,
          highlightFact,
          usedGemini: true,
          createdAtMillis: Date.now(),
        };
      }
    } catch {
      // Fall back gracefully
    }
  }
  return buildFallbackStory(candidate, dateIso, ownerId, homePersonId);
}
