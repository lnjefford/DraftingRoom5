import AdmZip from 'adm-zip';

const GEDCOM_MONTHS = {
  JAN: 1, FEB: 2, MAR: 3, APR: 4, MAY: 5, JUN: 6,
  JUL: 7, AUG: 8, SEP: 9, OCT: 10, NOV: 11, DEC: 12,
  JANUARY: 1, FEBRUARY: 2, MARCH: 3, APRIL: 4,
  JUNE: 6, JULY: 7, AUGUST: 8, SEPTEMBER: 9,
  OCTOBER: 10, NOVEMBER: 11, DECEMBER: 12,
};

const YEAR_REGEX = /\b(1\d{3}|20\d{2}|[5-9]\d{2})\b/;
const DAY_MONTH_YEAR_REGEX = /\b(\d{1,2})\s+([A-Z]{3,9})\s+(\d{3,4})\b/;
const MONTH_DAY_YEAR_REGEX = /\b([A-Z]{3,9})\s+(\d{1,2}),?\s+(\d{3,4})\b/;
const MONTH_YEAR_REGEX = /\b([A-Z]{3,9})\s+(\d{3,4})\b/;
const ISO_DATE_REGEX = /\b(\d{4})-(\d{2})-(\d{2})\b/;

const PERSON_EVENT_TAGS = new Set([
  'BIRT', 'CHR', 'BAPM', 'DEAT', 'BURI', 'RESI', 'EVEN',
  'OCCU', 'EDUC', 'CENS', 'IMMI', 'EMIG', 'NATU', 'PROB', 'WILL', 'RETI',
]);

export function parseGedcomDate(raw) {
  const clean = (raw || '').trim();
  if (!clean) return { raw: '', year: null, month: null, day: null, approximate: false };
  const upper = clean.toUpperCase();
  const approximate =
    upper.startsWith('ABT') || upper.startsWith('EST') || upper.startsWith('CAL') ||
    upper.startsWith('BEF') || upper.startsWith('AFT') || upper.startsWith('BET') ||
    upper.startsWith('~');

  let m = ISO_DATE_REGEX.exec(upper);
  if (m) {
    const year = parseInt(m[1], 10);
    const mo = parseInt(m[2], 10);
    const d = parseInt(m[3], 10);
    return {
      raw: clean,
      year: Number.isFinite(year) ? year : null,
      month: mo >= 1 && mo <= 12 ? mo : null,
      day: d >= 1 && d <= 31 ? d : null,
      approximate,
    };
  }
  m = DAY_MONTH_YEAR_REGEX.exec(upper);
  if (m && GEDCOM_MONTHS[m[2]]) {
    const d = parseInt(m[1], 10);
    return {
      raw: clean,
      year: parseInt(m[3], 10),
      month: GEDCOM_MONTHS[m[2]],
      day: d >= 1 && d <= 31 ? d : null,
      approximate,
    };
  }
  m = MONTH_DAY_YEAR_REGEX.exec(upper);
  if (m && GEDCOM_MONTHS[m[1]]) {
    const d = parseInt(m[2], 10);
    return {
      raw: clean,
      year: parseInt(m[3], 10),
      month: GEDCOM_MONTHS[m[1]],
      day: d >= 1 && d <= 31 ? d : null,
      approximate,
    };
  }
  m = MONTH_YEAR_REGEX.exec(upper);
  if (m && GEDCOM_MONTHS[m[1]]) {
    return {
      raw: clean,
      year: parseInt(m[2], 10),
      month: GEDCOM_MONTHS[m[1]],
      day: null,
      approximate,
    };
  }
  m = YEAR_REGEX.exec(upper);
  return {
    raw: clean,
    year: m ? parseInt(m[1], 10) : null,
    month: null,
    day: null,
    approximate,
  };
}

export function parseGedcomNameParts(raw) {
  const clean = (raw || '').trim().replace(/\s+/g, ' ');
  if (!clean) return { display: 'Unknown', given: '', surname: '' };
  const firstSlash = clean.indexOf('/');
  const secondSlash = firstSlash >= 0 ? clean.indexOf('/', firstSlash + 1) : -1;
  if (firstSlash >= 0 && secondSlash > firstSlash) {
    const given = clean.slice(0, firstSlash).trim();
    const surname = clean.slice(firstSlash + 1, secondSlash).trim();
    const suffix = clean.slice(secondSlash + 1).trim();
    const display = [given, surname, suffix].filter(Boolean).join(' ') || 'Unknown';
    return { display, given, surname };
  }
  const normalized = clean.replaceAll('/', '').trim();
  const parts = normalized.split(' ').filter(Boolean);
  const surname = parts.length > 1 ? parts[parts.length - 1] : '';
  const given = parts.length > 1 ? parts.slice(0, -1).join(' ') : normalized;
  return { display: normalized || 'Unknown', given, surname };
}

export function extractFileName(rawPath) {
  const trimmed = (rawPath || '').trim();
  const slash = Math.max(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'));
  return slash >= 0 && slash < trimmed.length - 1 ? trimmed.slice(slash + 1) : trimmed;
}

export function formatLifespanLabel(p) {
  if (p.birthYear != null && p.deathYear != null) return `${p.birthYear} – ${p.deathYear}`;
  if (p.birthYear != null && p.deathDate) return `${p.birthYear} – ${p.deathDate.slice(0, 12)}`;
  if (p.birthYear != null) return p.birthYear <= 1916 ? `b. ${p.birthYear}` : `${p.birthYear} – Living`;
  if (p.deathYear != null) return `d. ${p.deathYear}`;
  return 'Dates unknown';
}

export function formatAgeLabel(p) {
  if (p.birthYear != null && p.deathYear != null && p.deathYear >= p.birthYear && p.deathYear - p.birthYear <= 125) {
    return `Age ${p.deathYear - p.birthYear}`;
  }
  return null;
}

export function computeInitials(givenName, surname, fullName) {
  const g = (givenName || '').match(/[A-Za-z]/)?.[0];
  const s = (surname || '').match(/[A-Za-z]/)?.[0];
  if (g && s) return `${g.toUpperCase()}${s.toUpperCase()}`;
  const letters = (fullName || '').replace(/[^A-Za-z]/g, '').slice(0, 2).toUpperCase();
  return letters || '?';
}

export function guessMimeTypeForFileName(name) {
  const lower = (name || '').toLowerCase();
  if (lower.endsWith('.html') || lower.endsWith('.htm')) return 'text/html';
  if (lower.endsWith('.pdf')) return 'application/pdf';
  if (lower.endsWith('.jpg') || lower.endsWith('.jpeg')) return 'image/jpeg';
  if (lower.endsWith('.png')) return 'image/png';
  if (lower.endsWith('.webp')) return 'image/webp';
  if (lower.endsWith('.gif')) return 'image/gif';
  if (lower.endsWith('.json')) return 'application/json';
  return 'text/plain';
}

export function eventLabelForTag(tag) {
  switch ((tag || '').toUpperCase()) {
    case 'BIRT': return 'Birth';
    case 'CHR': return 'Christening';
    case 'BAPM': return 'Baptism';
    case 'DEAT': return 'Death';
    case 'BURI': return 'Burial';
    case 'RESI': return 'Residence';
    case 'MARR': return 'Marriage';
    case 'DIV': return 'Divorce';
    case 'OCCU': return 'Occupation';
    case 'EDUC': return 'Education';
    case 'CENS': return 'Census';
    case 'IMMI': return 'Immigration';
    case 'EMIG': return 'Emigration';
    case 'NATU': return 'Naturalization';
    case 'PROB': return 'Probate';
    case 'WILL': return 'Will';
    case 'RETI': return 'Retirement';
    default: return 'Event';
  }
}

function unescapeGedcomValue(val) {
  return val.startsWith('@@') ? val.slice(1) : val;
}

function parseLine(raw) {
  const trimmed = raw.trimStart();
  if (!trimmed) return null;
  const firstSpace = trimmed.indexOf(' ');
  if (firstSpace <= 0) return null;
  const level = parseInt(trimmed.slice(0, firstSpace), 10);
  if (!Number.isFinite(level)) return null;
  const rest = trimmed.slice(firstSpace + 1).trimStart();
  if (!rest) return null;
  if (rest.startsWith('@')) {
    const secondSpace = rest.indexOf(' ');
    if (secondSpace <= 1) return null;
    const xref = rest.slice(0, secondSpace);
    const afterXref = rest.slice(secondSpace + 1).trimStart();
    const thirdSpace = afterXref.indexOf(' ');
    const tag = (thirdSpace < 0 ? afterXref : afterXref.slice(0, thirdSpace)).toUpperCase();
    const value = thirdSpace < 0 ? '' : unescapeGedcomValue(afterXref.slice(thirdSpace + 1));
    return { level, xref, tag, value };
  }
  const secondSpace = rest.indexOf(' ');
  const tag = (secondSpace < 0 ? rest : rest.slice(0, secondSpace)).toUpperCase();
  const value = secondSpace < 0 ? '' : unescapeGedcomValue(rest.slice(secondSpace + 1));
  return { level, xref: null, tag, value };
}

function collectText(lines, startIndex, baseLevel) {
  let text = lines[startIndex].value;
  let i = startIndex + 1;
  while (i < lines.length && lines[i].level > baseLevel) {
    const child = lines[i];
    if (child.level === baseLevel + 1) {
      if (child.tag === 'CONT') text += '\n' + child.value;
      else if (child.tag === 'CONC') text += child.value;
    }
    i++;
  }
  return { text: text.trim(), next: i };
}

function extractChildSource(lines, startExclusive, endExclusive, sourLevel) {
  let sourceId = '';
  let attribution = '';
  let k = startExclusive;
  while (k < endExclusive) {
    if (lines[k].level === sourLevel && lines[k].tag === 'SOUR') {
      const raw = lines[k].value.trim();
      if (raw.startsWith('@') && raw.endsWith('@')) {
        if (!sourceId) sourceId = raw;
      } else if (raw && !attribution) {
        attribution = raw;
      }
      let m = k + 1;
      while (m < endExclusive && lines[m].level > sourLevel) {
        if (lines[m].level === sourLevel + 1 && lines[m].tag === 'PAGE' && lines[m].value.trim() && !attribution) {
          attribution = lines[m].value.trim();
        }
        m++;
      }
      k = m;
    } else {
      k++;
    }
  }
  return { sourceId, attribution };
}

function buildPerson(id, lines, mediaIndex) {
  let rawName = '';
  let suffix = '';
  let aka = '';
  let sex = 'U';
  let birthDate = '';
  let birthPlace = '';
  let deathDate = '';
  let deathPlace = '';
  let burialDate = '';
  let burialPlace = '';

  const events = [];
  const notes = [];
  const media = [];
  const sourceLinks = [];

  let i = 0;
  while (i < lines.length) {
    const line = lines[i];
    if (line.level !== 1) {
      i++;
      continue;
    }
    if (line.tag === 'NAME') {
      if (!rawName) rawName = line.value;
      let j = i + 1;
      while (j < lines.length && lines[j].level > 1) {
        if (lines[j].level === 2) {
          if (lines[j].tag === 'NSFX' && !suffix) suffix = lines[j].value.trim();
          if ((lines[j].tag === '_AKA' || lines[j].tag === 'NICK') && !aka) aka = lines[j].value.trim();
        }
        j++;
      }
      i = j;
    } else if (line.tag === 'SEX') {
      sex = line.value.trim().toUpperCase().slice(0, 1) || 'U';
      i++;
    } else if (line.tag === 'TITL') {
      if (!suffix && line.value.trim()) suffix = line.value.trim();
      i++;
    } else if (line.tag === 'NOTE') {
      const { text, next } = collectText(lines, i, 1);
      const { sourceId, attribution } = extractChildSource(lines, i + 1, next, 2);
      if (text) notes.push({ ownerId: id, text, attribution, sourceId });
      i = next;
    } else if (line.tag === 'SOUR') {
      const rawSid = line.value.trim();
      let detail = '';
      let j = i + 1;
      while (j < lines.length && lines[j].level > 1) {
        if (lines[j].level === 2 && lines[j].tag === 'PAGE' && !detail) {
          detail = lines[j].value.trim();
        }
        j++;
      }
      if (rawSid.startsWith('@') && rawSid.endsWith('@') && rawSid.length >= 3) {
        sourceLinks.push({ sourceId: rawSid, detail });
      }
      i = j;
    } else if (line.tag === 'OBJE') {
      let filePath = '';
      let title = '';
      let noteText = '';
      let sourceUrl = '';
      let isPrimary = false;
      let j = i + 1;
      while (j < lines.length && lines[j].level > 1) {
        if (lines[j].level === 2) {
          if (lines[j].tag === 'FILE') filePath = lines[j].value.trim();
          else if (lines[j].tag === 'TITL') title = lines[j].value.trim();
          else if (lines[j].tag === 'WWW') sourceUrl = lines[j].value.trim();
          else if (lines[j].tag === '_PRIM') isPrimary = lines[j].value.trim().toUpperCase() === 'Y';
          else if (lines[j].tag === 'NOTE') {
            const { text, next } = collectText(lines, j, 2);
            noteText = text;
            j = next;
            continue;
          }
        }
        j++;
      }
      if (filePath || title) {
        const fileName = extractFileName(filePath);
        const hasAsset = fileName ? mediaIndex.has(fileName.toLowerCase()) : false;
        media.push({
          ownerId: id,
          filePath,
          fileName,
          title,
          note: noteText,
          isPrimary,
          sourceUrl,
          hasAsset,
        });
      }
      i = j;
    } else if (PERSON_EVENT_TAGS.has(line.tag)) {
      let dateRaw = '';
      let place = '';
      let description = line.value.trim();
      let customType = '';
      let j = i + 1;
      while (j < lines.length && lines[j].level > 1) {
        if (lines[j].level === 2) {
          if (lines[j].tag === 'DATE') dateRaw = lines[j].value.trim();
          else if (lines[j].tag === 'PLAC') place = lines[j].value.trim();
          else if (lines[j].tag === 'TYPE') customType = lines[j].value.trim();
          else if (lines[j].tag === 'NOTE') {
            const { text, next } = collectText(lines, j, 2);
            if (!description) description = text;
            j = next;
            continue;
          }
        }
        j++;
      }
      const { sourceId, attribution } = extractChildSource(lines, i + 1, j, 2);
      const parsedDate = parseGedcomDate(dateRaw);
      if (line.tag === 'BIRT') {
        if (!birthDate) birthDate = dateRaw;
        if (!birthPlace) birthPlace = place;
      } else if (line.tag === 'DEAT') {
        if (!deathDate) deathDate = dateRaw;
        if (!deathPlace) deathPlace = place;
      } else if (line.tag === 'BURI') {
        if (!burialDate) burialDate = dateRaw;
        if (!burialPlace) burialPlace = place;
      }
      const label = customType || eventLabelForTag(line.tag);
      if (dateRaw || place || description || line.tag === 'BIRT' || line.tag === 'DEAT' || line.tag === 'BURI') {
        events.push({
          personId: id,
          familyId: null,
          tag: line.tag,
          label,
          dateRaw,
          year: parsedDate.year,
          month: parsedDate.month,
          day: parsedDate.day,
          place,
          description,
          attribution,
          sourceId,
        });
      }
      i = j;
    } else {
      i++;
    }
  }

  const { display, given, surname } = parseGedcomNameParts(rawName);
  const fullName = suffix && !display.endsWith(suffix) ? `${display} ${suffix}`.trim() : display;
  const birthParsed = parseGedcomDate(birthDate);
  const deathParsed = parseGedcomDate(deathDate);
  const primaryMedia = media.find((m) => m.isPrimary) || media[0] || null;

  const person = {
    id,
    fullName,
    givenName: given,
    surname,
    suffix,
    aka,
    sex,
    birthDate,
    birthYear: birthParsed.year,
    birthMonth: birthParsed.month,
    birthDay: birthParsed.day,
    birthPlace,
    deathDate,
    deathYear: deathParsed.year,
    deathMonth: deathParsed.month,
    deathDay: deathParsed.day,
    deathPlace,
    burialDate,
    burialPlace,
    primaryPhotoFileName: primaryMedia?.fileName || '',
    hasPrimaryPhoto: Boolean(primaryMedia?.hasAsset),
  };
  person.lifespanLabel = formatLifespanLabel(person);
  person.ageLabel = formatAgeLabel(person);
  person.initials = computeInitials(person.givenName, person.surname, person.fullName);

  return { person, events, notes, media, sourceLinks };
}

function buildFamily(id, lines) {
  let husbandId = null;
  let wifeId = null;
  let marriageDate = '';
  let marriagePlace = '';
  let marriageAttribution = '';
  let marriageSourceId = '';
  let divorced = false;
  let divorceDate = '';
  const children = [];
  const events = [];
  const notes = [];

  let i = 0;
  while (i < lines.length) {
    const line = lines[i];
    if (line.level !== 1) {
      i++;
      continue;
    }
    if (line.tag === 'HUSB') {
      husbandId = line.value.trim() || null;
      i++;
    } else if (line.tag === 'WIFE') {
      wifeId = line.value.trim() || null;
      i++;
    } else if (line.tag === 'CHIL') {
      const cid = line.value.trim();
      if (cid) children.push(cid);
      i++;
    } else if (line.tag === 'NOTE') {
      const { text, next } = collectText(lines, i, 1);
      const { sourceId, attribution } = extractChildSource(lines, i + 1, next, 2);
      if (text) notes.push({ ownerId: id, text, attribution, sourceId });
      i = next;
    } else if (line.tag === 'MARR' || line.tag === 'DIV') {
      let dateRaw = '';
      let place = '';
      let j = i + 1;
      while (j < lines.length && lines[j].level > 1) {
        if (lines[j].level === 2) {
          if (lines[j].tag === 'DATE') dateRaw = lines[j].value.trim();
          else if (lines[j].tag === 'PLAC') place = lines[j].value.trim();
        }
        j++;
      }
      const { sourceId, attribution } = extractChildSource(lines, i + 1, j, 2);
      const parsed = parseGedcomDate(dateRaw);
      if (line.tag === 'MARR') {
        if (!marriageDate) marriageDate = dateRaw;
        if (!marriagePlace) marriagePlace = place;
        if (!marriageSourceId) marriageSourceId = sourceId;
        if (!marriageAttribution) marriageAttribution = attribution;
      } else {
        divorced = true;
        if (!divorceDate) divorceDate = dateRaw;
      }
      events.push({
        personId: null,
        familyId: id,
        tag: line.tag,
        label: line.tag === 'MARR' ? 'Marriage' : 'Divorce',
        dateRaw,
        year: parsed.year,
        month: parsed.month,
        day: parsed.day,
        place,
        description: '',
        attribution,
        sourceId,
      });
      i = j;
    } else {
      i++;
    }
  }

  const marrParsed = parseGedcomDate(marriageDate);
  const uniqueChildren = [...new Set(children)];
  const family = {
    id,
    husbandId,
    wifeId,
    marriageDate,
    marriageYear: marrParsed.year,
    marriageMonth: marrParsed.month,
    marriageDay: marrParsed.day,
    marriagePlace,
    marriageAttribution,
    marriageSourceId,
    divorced,
    divorceDate,
    childIds: uniqueChildren,
  };
  return { family, events, notes };
}

function buildSource(id, lines, sourceFilesIndex) {
  let title = '';
  let author = '';
  let publication = '';
  let url = '';
  let excerpt = '';
  let archiveFile = '';
  let i = 0;
  while (i < lines.length) {
    const line = lines[i];
    if (line.level === 1) {
      if (line.tag === 'TITL') {
        const { text, next } = collectText(lines, i, 1);
        title = text;
        i = next;
        continue;
      }
      if (line.tag === 'AUTH') {
        const { text, next } = collectText(lines, i, 1);
        author = text;
        i = next;
        continue;
      }
      if (line.tag === 'PUBL') {
        const { text, next } = collectText(lines, i, 1);
        publication = text;
        i = next;
        continue;
      }
      if (line.tag === 'WWW') {
        url = line.value.trim();
      } else if (line.tag === 'NOTE') {
        const { text, next } = collectText(lines, i, 1);
        if (!excerpt) excerpt = text;
        i = next;
        continue;
      } else if (line.tag === 'OBJE') {
        let j = i + 1;
        while (j < lines.length && lines[j].level > 1) {
          if (lines[j].level === 2 && lines[j].tag === 'FILE' && !archiveFile) {
            archiveFile = lines[j].value.trim();
          }
          j++;
        }
        i = j;
        continue;
      }
    }
    i++;
  }
  const archiveFileName = extractFileName(archiveFile);
  const hasOfflineArchive = Boolean(archiveFileName && sourceFilesIndex.has(archiveFileName.toLowerCase()));
  return {
    id,
    title: title || id,
    author,
    publication,
    url,
    archiveFileName,
    mimeType: archiveFileName ? guessMimeTypeForFileName(archiveFileName) : '',
    excerpt,
    hasOfflineArchive,
  };
}

function isLikelyImage(name) {
  const lower = (name || '').toLowerCase();
  return lower.endsWith('.jpg') || lower.endsWith('.jpeg') || lower.endsWith('.png') || lower.endsWith('.webp') || lower.endsWith('.gif');
}

export function parseGedcomText(text, mediaAssets = new Map(), sourceAssets = new Map()) {
  const people = new Map();
  const families = new Map();
  const sources = new Map();
  const personEvents = new Map();
  const familyEvents = new Map();
  const notesByOwner = new Map();
  const mediaByOwner = new Map();
  const personSourceLinks = new Map();
  const childToFamilies = new Map();
  const spouseToFamilies = new Map();

  let detectedVersion = '5.5.1';
  let noteCount = 0;
  let mediaCount = 0;

  let recordType = '';
  let recordId = '';
  let lines = [];

  const flushRecord = () => {
    if (!recordType) return;
    if (recordType === 'HEAD') {
      for (let i = 0; i < lines.length; i++) {
        if (lines[i].level === 1 && lines[i].tag === 'GEDC') {
          for (let j = i + 1; j < lines.length && lines[j].level > 1; j++) {
            if (lines[j].level === 2 && lines[j].tag === 'VERS' && lines[j].value.trim()) {
              detectedVersion = lines[j].value.trim();
            }
          }
        }
      }
    } else if (recordType === 'INDI' && recordId) {
      const { person, events, notes, media, sourceLinks } = buildPerson(recordId, lines, mediaAssets);
      people.set(person.id, person);
      if (events.length) personEvents.set(person.id, events);
      if (notes.length) {
        notesByOwner.set(person.id, notes);
        noteCount += notes.length;
      }
      if (media.length) {
        mediaByOwner.set(person.id, media);
        mediaCount += media.length;
      }
      if (sourceLinks.length) personSourceLinks.set(person.id, sourceLinks);
    } else if (recordType === 'FAM' && recordId) {
      const { family, events, notes } = buildFamily(recordId, lines);
      families.set(family.id, family);
      if (events.length) familyEvents.set(family.id, events);
      if (notes.length) {
        notesByOwner.set(family.id, notes);
        noteCount += notes.length;
      }
      if (family.husbandId) {
        if (!spouseToFamilies.has(family.husbandId)) spouseToFamilies.set(family.husbandId, []);
        spouseToFamilies.get(family.husbandId).push(family.id);
      }
      if (family.wifeId) {
        if (!spouseToFamilies.has(family.wifeId)) spouseToFamilies.set(family.wifeId, []);
        spouseToFamilies.get(family.wifeId).push(family.id);
      }
      for (const cid of family.childIds) {
        if (!childToFamilies.has(cid)) childToFamilies.set(cid, []);
        childToFamilies.get(cid).push(family.id);
      }
    } else if (recordType === 'SOUR' && recordId) {
      sources.set(recordId, buildSource(recordId, lines, sourceAssets));
    }
    lines = [];
  };

  const cleanText = text.charCodeAt(0) === 0xfeff ? text.slice(1) : text;
  const rawLines = cleanText.split(/\r?\n/);
  for (let idx = 0; idx < rawLines.length; idx++) {
    const parsed = parseLine(rawLines[idx]);
    if (!parsed) continue;
    if (parsed.level === 0) {
      flushRecord();
      if (parsed.xref) {
        recordId = parsed.xref;
        recordType = parsed.tag;
      } else {
        recordId = '';
        recordType = parsed.tag;
      }
    } else if (recordType) {
      lines.push(parsed);
    }
  }
  flushRecord();

  // Precompute lightweight search index entries
  const searchIndex = [];
  for (const person of people.values()) {
    const notesText = (notesByOwner.get(person.id) || []).map((n) => n.text).join(' ');
    const places = [person.birthPlace, person.deathPlace, person.burialPlace].filter(Boolean).join(' ');
    searchIndex.push({
      id: person.id,
      fullNameLower: person.fullName.toLowerCase(),
      surnameLower: person.surname.toLowerCase(),
      givenLower: person.givenName.toLowerCase(),
      akaLower: person.aka.toLowerCase(),
      placesLower: places.toLowerCase(),
      years: `${person.birthYear ?? ''} ${person.deathYear ?? ''}`,
      notesLower: notesText.slice(0, 6000).toLowerCase(),
      notesPreview: notesText.slice(0, 1200),
    });
  }

  return {
    gedcomVersion: detectedVersion,
    people,
    families,
    sources,
    personEvents,
    familyEvents,
    notesByOwner,
    mediaByOwner,
    personSourceLinks,
    childToFamilies,
    spouseToFamilies,
    mediaAssets,
    sourceAssets,
    searchIndex,
    stats: {
      personCount: people.size,
      familyCount: families.size,
      noteCount,
      mediaCount,
      sourceCount: sources.size,
      extractedMediaFiles: mediaAssets.size,
      extractedSourceFiles: sourceAssets.size,
    },
  };
}

export function parseGdzOrGedBuffer(buffer) {
  const isZip = buffer.length >= 2 && buffer[0] === 0x50 && buffer[1] === 0x4b;
  if (!isZip) {
    return parseGedcomText(buffer.toString('utf8'));
  }

  const zip = new AdmZip(buffer);
  const mediaAssets = new Map();
  const sourceAssets = new Map();
  let gedText = null;

  for (const entry of zip.getEntries()) {
    if (entry.isDirectory) continue;
    const normalized = entry.entryName.replaceAll('\\', '/').replace(/^\/+/, '');
    const safeName = extractFileName(normalized);
    if (!safeName) continue;
    const lowerPath = normalized.toLowerCase();
    const lowerName = safeName.toLowerCase();

    if (lowerName === 'gedcom.ged' || (!lowerPath.startsWith('sources/') && lowerName.endsWith('.ged'))) {
      if (!gedText || lowerName === 'gedcom.ged') {
        gedText = entry.getData().toString('utf8');
      }
    } else if (lowerPath.startsWith('sources/')) {
      sourceAssets.set(lowerName, {
        fileName: safeName,
        mimeType: guessMimeTypeForFileName(safeName),
        data: entry.getData(),
      });
    } else if (lowerPath.startsWith('media/') || isLikelyImage(safeName)) {
      mediaAssets.set(lowerName, {
        fileName: safeName,
        mimeType: guessMimeTypeForFileName(safeName),
        data: entry.getData(),
      });
    }
  }

  if (!gedText) {
    throw new Error('Archive does not contain a .ged file.');
  }
  return parseGedcomText(gedText, mediaAssets, sourceAssets);
}
