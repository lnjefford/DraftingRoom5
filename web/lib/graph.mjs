const US_STATE_NAMES = new Set([
  'alabama', 'alaska', 'arizona', 'arkansas', 'california', 'colorado', 'connecticut',
  'delaware', 'florida', 'georgia', 'hawaii', 'idaho', 'illinois', 'indiana', 'iowa',
  'kansas', 'kentucky', 'louisiana', 'maine', 'maryland', 'massachusetts', 'michigan',
  'minnesota', 'mississippi', 'missouri', 'montana', 'nebraska', 'nevada', 'new hampshire',
  'new jersey', 'new mexico', 'new york', 'north carolina', 'north dakota', 'ohio',
  'oklahoma', 'oregon', 'pennsylvania', 'rhode island', 'south carolina', 'south dakota',
  'tennessee', 'texas', 'utah', 'vermont', 'virginia', 'washington', 'west virginia',
  'wisconsin', 'wyoming', 'district of columbia', 'united states', 'usa', 'u.s.a.',
  'united states of america', 'indina', 'illnois', 'pennsylvannia', 'califonia',
]);

const US_STATE_ABBREVS = new Set([
  'al', 'ak', 'az', 'ar', 'ca', 'co', 'ct', 'de', 'fl', 'ga', 'hi', 'id', 'il', 'in', 'ia',
  'ks', 'ky', 'la', 'me', 'md', 'ma', 'mi', 'mn', 'ms', 'mo', 'mt', 'ne', 'nv', 'nh', 'nj',
  'nm', 'ny', 'nc', 'nd', 'oh', 'ok', 'or', 'pa', 'ri', 'sc', 'sd', 'tn', 'tx', 'ut', 'vt',
  'va', 'wa', 'wv', 'wi', 'wy', 'dc', 'us', 'usa',
]);

const INDIGENOUS_PLACE_TOKENS = [
  'indian territory', 'cherokee', 'shawnee', 'miami nation', 'choctaw', 'chickasaw',
  'creek nation', 'seminole', 'iroquois', 'mohawk', 'sioux', 'navajo', 'apache',
  'potawatomi', 'powhatan', 'lenape', 'chippewa', 'ojibwe', 'reservation', 'native american',
];

const COUNTRY_MATCHERS = [
  [['england', 'yorkshire', 'lancashire', 'kent, eng', 'devon', 'cornwall', 'somerset', 'suffolk', 'norfolk', 'essex', 'sussex', 'surrey', 'london', 'cheshire', 'derbyshire', 'gloucestershire', 'hampshire', 'lincolnshire', 'warwickshire', 'wiltshire', 'dorset', 'leicestershire', 'nottinghamshire', 'shropshire', 'staffordshire', 'worcestershire', 'berkshire', 'buckinghamshire', 'cambridgeshire', 'cumberland', 'durham', 'herefordshire', 'hertfordshire', 'northamptonshire', 'northumberland', 'oxfordshire', 'westmorland', 'bedfordshire'], 'England'],
  [['scotland', 'aberdeen', 'edinburgh', 'glasgow', 'ayrshire', 'lanarkshire', 'perthshire', 'fife', 'argyll', 'inverness', 'midlothian', 'renfrewshire', 'stirlingshire'], 'Scotland'],
  [['ireland', 'eire', 'ulster', 'antrim', 'armagh', 'cork', 'donegal', 'down, ire', 'dublin', 'galway', 'kerry', 'londonderry', 'mayo', 'tyrone', 'tipperary', 'waterford'], 'Ireland'],
  [['wales', 'glamorgan', 'monmouthshire', 'carmarthen', 'pembroke', 'cardiff', 'caernarvon', 'denbigh'], 'Wales'],
  [['germany', 'deutschland', 'prussia', 'preussen', 'bavaria', 'bayern', 'baden', 'wurttemberg', 'württemberg', 'hesse', 'hessen', 'palatinate', 'pfalz', 'saxony', 'sachsen', 'hanover', 'hannover', 'westphalia', 'rhineland', 'alsace-lorraine', 'brandenburg', 'mecklenburg', 'pomerania', 'silesia', 'thuringia', 'holstein', 'schleswig'], 'Germany'],
  [['france', 'normandy', 'normandie', 'brittany', 'alsace', 'lorraine', 'picardy', 'aquitaine', 'paris', 'burgundy', 'champagne', 'poitou'], 'France'],
  [['switzerland', 'schweiz', 'suisse', 'bern', 'zurich', 'zürich', 'basel', 'aargau', 'geneva'], 'Switzerland'],
  [['netherlands', 'holland', 'dutch', 'utrecht', 'gelderland', 'friesland', 'zeeland', 'amsterdam'], 'Netherlands'],
  [['belgium', 'flanders', 'wallonia', 'brabant', 'antwerp'], 'Belgium'],
  [['norway', 'norge', 'oslo', 'bergen', 'akershus', 'oppland', 'hedmark', 'rogaland', 'telemark'], 'Norway'],
  [['sweden', 'sverige', 'stockholm', 'gothenburg', 'skane', 'smaland', 'varmland', 'ostergotland'], 'Sweden'],
  [['denmark', 'danmark', 'copenhagen', 'jutland', 'zealand'], 'Denmark'],
  [['italy', 'italia', 'sicily', 'sicilia', 'napoli', 'naples', 'calabria', 'campania', 'lombardy', 'piedmont', 'veneto', 'tuscany'], 'Italy'],
  [['poland', 'polska', 'galicia', 'krakow', 'warsaw', 'poznan'], 'Poland'],
  [['austria', 'österreich', 'vienna', 'tyrol', 'bohemia', 'moravia', 'czech', 'czechoslovakia', 'slovakia', 'hungary'], 'Austria / Central Europe'],
  [['spain', 'españa', 'castile', 'andalusia', 'catalonia', 'portugal', 'azores'], 'Spain / Portugal'],
  [['russia', 'ukraine', 'belarus', 'lithuania', 'latvia', 'estonia', 'finland'], 'Eastern Europe / Nordic'],
  [['mexico', 'méxico', 'jalisco', 'chihuahua', 'sonora', 'nuevo leon', 'puerto rico', 'cuba'], 'Mexico / Latin America'],
  [['canada', 'ontario', 'quebec', 'québec', 'nova scotia', 'new brunswick', 'acadia', 'acadie', 'manitoba', 'alberta', 'british columbia', 'saskatchewan', 'newfoundland', 'prince edward island'], 'Canada'],
  [['united kingdom', 'great britain', 'britain', 'uk'], 'United Kingdom'],
];

const QUESTION_STOP_WORDS = new Set([
  'which', 'what', 'who', 'where', 'when', 'why', 'how', 'are', 'is', 'was', 'were',
  'am', 'do', 'does', 'did', 'can', 'could', 'would', 'should', 'have', 'has', 'had',
  'my', 'me', 'i', 'our', 'of', 'the', 'a', 'an', 'in', 'on', 'at', 'to', 'from', 'for',
  'with', 'about', 'by', 'and', 'or', 'etc', 'like', 'that', 'this', 'these', 'those',
  'any', 'all', 'some', 'many', 'much', 'percent', 'percentage', 'percentages', 'things',
  'ancestor', 'ancestors', 'ascestor', 'ascestors', 'relative', 'relatives', 'family',
  'tree', 'people', 'person', 'nationality', 'nationalities', 'heritage', 'ethnicity',
  'ethnicities', 'origin', 'origins', 'tell', 'show', 'list', 'find',
]);

const STORY_KEYWORDS = [
  'war', 'civil', 'revolution', 'soldier', 'military', 'regiment', 'cavalry', 'infantry',
  'immigra', 'ship', 'voyage', 'pioneer', 'frontier', 'wagon', 'homestead', 'settled',
  'church', 'minister', 'preacher', 'doctor', 'sheriff', 'mayor', 'judge', 'teacher',
  'railroad', 'farm', 'newspaper', 'obituary', 'twin', 'native', 'cherokee', 'captain',
  'colonel', 'inventor', 'college', 'medal', 'traveled', 'moved', 'married', 'cemetery',
];

function ordinal(n) {
  if (n % 100 >= 11 && n % 100 <= 13) return `${n}th`;
  if (n % 10 === 1) return `${n}st`;
  if (n % 10 === 2) return `${n}nd`;
  if (n % 10 === 3) return `${n}rd`;
  return `${n}th`;
}

function specificEdgeLabel(rawEdge, person) {
  if (rawEdge === 'Home') return 'You';
  if (rawEdge === 'Parent') return person.sex === 'M' ? 'Father' : person.sex === 'F' ? 'Mother' : 'Parent';
  if (rawEdge === 'Child') return person.sex === 'M' ? 'Son' : person.sex === 'F' ? 'Daughter' : 'Child';
  if (rawEdge === 'Spouse') return person.sex === 'M' ? 'Husband' : person.sex === 'F' ? 'Wife' : 'Spouse';
  return rawEdge;
}

function stepLifespan(person) {
  return person.birthYear != null || person.deathYear != null ? person.lifespanLabel : '';
}

export function getParentRoles(store, personId) {
  const famIds = store.childToFamilies.get(personId) || [];
  const out = [];
  const seen = new Set();
  for (const fid of famIds) {
    const fam = store.families.get(fid);
    if (!fam) continue;
    if (fam.husbandId && store.people.has(fam.husbandId) && !seen.has(fam.husbandId)) {
      seen.add(fam.husbandId);
      out.push({ id: fam.husbandId, role: 'FATHER' });
    }
    if (fam.wifeId && store.people.has(fam.wifeId) && !seen.has(fam.wifeId)) {
      seen.add(fam.wifeId);
      out.push({ id: fam.wifeId, role: 'MOTHER' });
    }
  }
  return out;
}

export function getSpouseIds(store, personId) {
  const famIds = store.spouseToFamilies.get(personId) || [];
  const out = [];
  const seen = new Set();
  for (const fid of famIds) {
    const fam = store.families.get(fid);
    if (!fam) continue;
    const spouseId = fam.husbandId === personId ? fam.wifeId : fam.husbandId;
    if (spouseId && store.people.has(spouseId) && !seen.has(spouseId)) {
      seen.add(spouseId);
      out.push(spouseId);
    }
  }
  return out;
}

export function getChildIds(store, personId) {
  const famIds = store.spouseToFamilies.get(personId) || [];
  const out = [];
  const seen = new Set();
  for (const fid of famIds) {
    const fam = store.families.get(fid);
    if (!fam) continue;
    for (const cid of fam.childIds) {
      if (store.people.has(cid) && !seen.has(cid)) {
        seen.add(cid);
        out.push(cid);
      }
    }
  }
  return out;
}

export function bloodRelationLabel(upFromHome, upFromTarget, targetSex, firstSide = null) {
  const male = targetSex === 'M';
  const female = targetSex === 'F';
  const sidePrefix = firstSide && upFromHome >= 2 && upFromTarget === 0 ? `${firstSide} ` : '';

  if (upFromHome === 0 && upFromTarget === 0) return 'You (Home)';
  if (upFromHome === 1 && upFromTarget === 0) return male ? 'Father' : female ? 'Mother' : 'Parent';
  if (upFromHome === 0 && upFromTarget === 1) return male ? 'Son' : female ? 'Daughter' : 'Child';
  if (upFromHome === 1 && upFromTarget === 1) return male ? 'Brother' : female ? 'Sister' : 'Sibling';
  if (upFromTarget === 0) {
    const base = male ? 'Grandfather' : female ? 'Grandmother' : 'Grandparent';
    if (upFromHome === 2) return `${sidePrefix}${base}`;
    if (upFromHome === 3) return `${sidePrefix}Great-${base}`;
    return `${sidePrefix}${ordinal(upFromHome - 2)} Great-${base}`;
  }
  if (upFromHome === 0) {
    const base = male ? 'Grandson' : female ? 'Granddaughter' : 'Grandchild';
    if (upFromTarget === 2) return base;
    if (upFromTarget === 3) return `Great-${base}`;
    return `${ordinal(upFromTarget - 2)} Great-${base}`;
  }
  if (upFromTarget === 1) {
    const base = male ? 'Uncle' : female ? 'Aunt' : 'Aunt/Uncle';
    if (upFromHome === 2) return base;
    if (upFromHome === 3) return `Great-${base}`;
    return `${ordinal(upFromHome - 2)} Great-${base}`;
  }
  if (upFromHome === 1) {
    const base = male ? 'Nephew' : female ? 'Niece' : 'Niece/Nephew';
    if (upFromTarget === 2) return base;
    if (upFromTarget === 3) return `Great-${base}`;
    return `${ordinal(upFromTarget - 2)} Great-${base}`;
  }
  const degree = Math.min(upFromHome, upFromTarget) - 1;
  const removed = Math.abs(upFromHome - upFromTarget);
  const removedSuffix =
    removed === 0 ? '' : removed === 1 ? ' Once Removed' : removed === 2 ? ' Twice Removed' : ` ${removed}x Removed`;
  return `${ordinal(degree)} Cousin${removedSuffix}`;
}

function collectAncestors(store, startId, maxGen) {
  const result = new Map();
  result.set(startId, { depth: 0, path: [startId], firstSide: null });
  const queue = [startId];
  while (queue.length > 0) {
    const cur = queue.shift();
    const info = result.get(cur);
    if (info.depth >= maxGen) continue;
    for (const { id: parentId, role } of getParentRoles(store, cur)) {
      if (result.has(parentId)) continue;
      const side = info.firstSide || (role === 'FATHER' ? 'Paternal' : role === 'MOTHER' ? 'Maternal' : null);
      result.set(parentId, { depth: info.depth + 1, path: [...info.path, parentId], firstSide: side });
      queue.push(parentId);
    }
  }
  return result;
}

export function findRelationship(store, homeId, targetId, maxDepth = 10) {
  if (!homeId || !targetId) return null;
  const home = store.people.get(homeId);
  if (!home) return null;
  if (homeId === targetId) {
    return {
      label: 'You (Home)',
      steps: [{ personId: home.id, personName: home.fullName, edgeLabel: 'You', lifespan: stepLifespan(home) }],
      distance: 0,
    };
  }
  const target = store.people.get(targetId);
  if (!target) return null;

  const homeAnc = collectAncestors(store, homeId, 8);
  const targetAnc = collectAncestors(store, targetId, 8);
  let bestLca = null;
  let bestScore = Infinity;
  for (const [ancId, upHome] of homeAnc.entries()) {
    const upTarget = targetAnc.get(ancId);
    if (!upTarget) continue;
    const total = upHome.depth + upTarget.depth;
    if (total < bestScore) {
      bestScore = total;
      bestLca = ancId;
    }
  }
  if (bestLca) {
    const upHome = homeAnc.get(bestLca);
    const upTarget = targetAnc.get(bestLca);
    const label = bloodRelationLabel(upHome.depth, upTarget.depth, target.sex, upHome.firstSide);
    const pathIds = [...upHome.path, ...upTarget.path.slice(0, -1).reverse()];
    const steps = pathIds
      .map((id, idx) => {
        const p = store.people.get(id);
        if (!p) return null;
        const rawEdge = idx === 0 ? 'Home' : idx <= upHome.depth ? 'Parent' : 'Child';
        return { personId: p.id, personName: p.fullName, edgeLabel: specificEdgeLabel(rawEdge, p), lifespan: stepLifespan(p) };
      })
      .filter(Boolean);
    return { label, steps, distance: bestScore };
  }

  // General bounded BFS (spouses & in-laws)
  const visited = new Set([homeId]);
  const queue = [{ id: homeId, depth: 0, parent: null, edge: 'Home' }];
  while (queue.length > 0 && visited.size < 350) {
    const cur = queue.shift();
    if (cur.depth >= maxDepth) continue;
    const neighbors = [
      ...getSpouseIds(store, cur.id).map((id) => ({ id, edge: 'Spouse' })),
      ...getParentRoles(store, cur.id).map((p) => ({ id: p.id, edge: 'Parent' })),
      ...getChildIds(store, cur.id).map((id) => ({ id, edge: 'Child' })),
    ];
    for (const { id: nextId, edge } of neighbors) {
      if (visited.has(nextId)) continue;
      visited.add(nextId);
      const nextNode = { id: nextId, depth: cur.depth + 1, parent: cur, edge };
      if (nextId === targetId) {
        const chain = [];
        let node = nextNode;
        while (node) {
          chain.push(node);
          node = node.parent;
        }
        chain.reverse();
        const steps = chain
          .map((n) => {
            const p = store.people.get(n.id);
            return p
              ? { personId: p.id, personName: p.fullName, edgeLabel: specificEdgeLabel(n.edge, p), lifespan: stepLifespan(p) }
              : null;
          })
          .filter(Boolean);
        const stepCount = chain.length - 1;
        const stepWord = stepCount === 1 ? 'step' : 'steps';
        const label =
          chain.length === 2 && chain[1].edge === 'Spouse'
            ? 'Spouse'
            : chain.some((c) => c.edge === 'Spouse')
              ? `Relative by Marriage (${stepCount} ${stepWord})`
              : `Connected (${stepCount} ${stepWord})`;
        return { label, steps, distance: stepCount };
      }
      queue.push(nextNode);
    }
  }
  return null;
}

export function loadPedigree(store, rootId, generations = 3, seen = new Set()) {
  if (!rootId || seen.has(rootId)) return null;
  const person = store.people.get(rootId);
  if (!person) return null;
  if (generations <= 1) return { person, father: null, mother: null };
  const nextSeen = new Set(seen);
  nextSeen.add(rootId);
  const parents = getParentRoles(store, rootId);
  const fatherRole = parents.find((p) => p.role === 'FATHER');
  const motherRole = parents.find((p) => p.role === 'MOTHER');
  return {
    person,
    father: fatherRole ? loadPedigree(store, fatherRole.id, generations - 1, nextSeen) : null,
    mother: motherRole ? loadPedigree(store, motherRole.id, generations - 1, nextSeen) : null,
  };
}

export function getPersonDetail(store, personId) {
  const person = store.people.get(personId);
  if (!person) return null;

  const parents = getParentRoles(store, personId)
    .map((r) => store.people.get(r.id))
    .filter(Boolean);

  const spouseFamIds = store.spouseToFamilies.get(personId) || [];
  const spouseGroups = [];
  const famEvents = [];
  for (const fid of spouseFamIds) {
    const family = store.families.get(fid);
    if (!family) continue;
    const spouseId = family.husbandId === personId ? family.wifeId : family.husbandId;
    const spouse = spouseId ? store.people.get(spouseId) || null : null;
    const children = family.childIds
      .map((cid) => store.people.get(cid))
      .filter(Boolean)
      .sort((a, b) => (a.birthYear ?? 9999) - (b.birthYear ?? 9999));
    spouseGroups.push({ family, spouse, children });
    for (const ev of store.familyEvents.get(fid) || []) {
      famEvents.push({
        ...ev,
        label: spouse ? `${ev.label} (${spouse.fullName})` : ev.label,
      });
    }
  }

  const siblingSet = new Set();
  const siblings = [];
  for (const fid of store.childToFamilies.get(personId) || []) {
    const fam = store.families.get(fid);
    if (!fam) continue;
    for (const cid of fam.childIds) {
      if (cid !== personId && !siblingSet.has(cid)) {
        const sib = store.people.get(cid);
        if (sib) {
          siblingSet.add(cid);
          siblings.push(sib);
        }
      }
    }
  }
  siblings.sort((a, b) => (a.birthYear ?? 9999) - (b.birthYear ?? 9999));

  const ownEvents = store.personEvents.get(personId) || [];
  const events = [...ownEvents, ...famEvents].sort((a, b) => {
    const order = (tag) => (tag === 'BIRT' ? 0 : tag === 'DEAT' ? 98 : tag === 'BURI' ? 99 : 50);
    const ya = a.year ?? (a.tag === 'BIRT' ? -1 : a.tag === 'DEAT' ? 9998 : a.tag === 'BURI' ? 9999 : 5000);
    const yb = b.year ?? (b.tag === 'BIRT' ? -1 : b.tag === 'DEAT' ? 9998 : b.tag === 'BURI' ? 9999 : 5000);
    if (ya !== yb) return ya - yb;
    return order(a.tag) - order(b.tag);
  });

  const notes = store.notesByOwner.get(personId) || [];
  const media = store.mediaByOwner.get(personId) || [];

  const sourceIdSet = new Set();
  for (const link of store.personSourceLinks.get(personId) || []) sourceIdSet.add(link.sourceId);
  for (const ev of events) if (ev.sourceId) sourceIdSet.add(ev.sourceId);
  for (const n of notes) if (n.sourceId) sourceIdSet.add(n.sourceId);
  const sources = [...sourceIdSet].map((sid) => store.sources.get(sid)).filter(Boolean);

  return { person, events, notes, media, parents, spouseGroups, siblings, sources };
}

export function searchPeople(store, query, limit = 40) {
  const trimmed = (query || '').trim().toLowerCase();
  if (!trimmed) return [];
  const tokens = trimmed.split(/\s+/).filter(Boolean);
  const scored = [];

  for (const entry of store.searchIndex) {
    const combined = `${entry.fullNameLower} ${entry.akaLower} ${entry.placesLower} ${entry.years}`;
    if (!tokens.every((t) => combined.includes(t))) continue;

    let score = 0;
    if (entry.fullNameLower === trimmed) score += 100;
    else if (entry.fullNameLower.startsWith(trimmed)) score += 60;
    else if (entry.surnameLower.startsWith(tokens[0])) score += 35;
    else if (entry.givenLower.startsWith(tokens[0])) score += 30;
    if (tokens.every((t) => entry.fullNameLower.includes(t))) score += 25;

    const person = store.people.get(entry.id);
    if (person?.hasPrimaryPhoto) score += 4;
    if (person?.birthYear != null) score += 2;
    scored.push({ person, score });
  }

  scored.sort((a, b) => b.score - a.score || a.person.fullName.localeCompare(b.person.fullName));
  return scored.slice(0, limit).map((s) => s.person);
}

export function normalizeOriginCountry(place) {
  const raw = (place || '').trim();
  if (!raw) return null;
  const lower = raw.toLowerCase();
  if (INDIGENOUS_PLACE_TOKENS.some((t) => lower.includes(t))) {
    return 'Native American / Indigenous';
  }
  const segments = lower
    .split(/[,;]/)
    .map((s) => s.trim().replace(/\.+$/, ''))
    .filter(Boolean);
  const last = segments[segments.length - 1] || '';
  const secondLast = segments[segments.length - 2] || '';
  if (
    US_STATE_NAMES.has(last) ||
    US_STATE_ABBREVS.has(last) ||
    last === 'british colonial america' ||
    last === 'colonial america' ||
    US_STATE_NAMES.has(secondLast)
  ) {
    return 'United States';
  }
  for (const [tokens, country] of COUNTRY_MATCHERS) {
    if (tokens.some((tok) => segments.some((seg) => seg === tok || seg.includes(tok)))) {
      return country;
    }
  }
  if (segments.some((s) => US_STATE_NAMES.has(s))) return 'United States';
  return null;
}

export function computePedigreeOrigins(store, homeId, maxGenerations = 10) {
  const weights = new Map();
  const uniqueAncestors = new Set();
  const immigrants = [];
  let maxGenFound = 0;

  const addWeight = (k, w) => weights.set(k, (weights.get(k) || 0) + w);

  function walk(personId, gen, weight, ancestorPath) {
    const parents = getParentRoles(store, personId).slice(0, 2);
    if (parents.length === 0) {
      const p = store.people.get(personId);
      const origin = p ? normalizeOriginCountry(p.birthPlace || p.deathPlace) : null;
      const bucket = !origin
        ? 'Unknown'
        : origin === 'United States'
          ? 'United States (earlier origin not recorded)'
          : origin;
      addWeight(bucket, weight);
      return;
    }
    const nextGen = gen + 1;
    const childWeight = weight / 2.0;
    if (parents.length === 1) addWeight('Unknown', childWeight);

    for (const { id: parentId } of parents) {
      if (ancestorPath.has(parentId)) {
        addWeight('Unknown', childWeight);
        continue;
      }
      uniqueAncestors.add(parentId);
      if (nextGen > maxGenFound) maxGenFound = nextGen;
      const parent = store.people.get(parentId);
      const origin = parent ? normalizeOriginCountry(parent.birthPlace || parent.deathPlace) : null;
      if (origin && origin !== 'United States') {
        addWeight(origin, childWeight);
        if (immigrants.length < 40) {
          const place = parent.birthPlace || parent.deathPlace;
          immigrants.push({ gen: nextGen, text: `Gen ${nextGen} · ${parent.fullName} (${parent.lifespanLabel}, ${place}) → ${origin}` });
        }
      } else if (nextGen >= maxGenerations) {
        const bucket = origin === 'United States' ? 'United States (earlier origin not recorded)' : 'Unknown';
        addWeight(bucket, childWeight);
      } else {
        const nextPath = new Set(ancestorPath);
        nextPath.add(parentId);
        walk(parentId, nextGen, childWeight, nextPath);
      }
    }
  }

  walk(homeId, 0, 100.0, new Set([homeId]));

  const sorted = [...weights.entries()]
    .filter(([, v]) => v >= 0.05)
    .sort((a, b) => b[1] - a[1]);
  const nonUsCoverage = sorted
    .filter(([k]) => k !== 'Unknown' && !k.startsWith('United States'))
    .reduce((acc, [, v]) => acc + v, 0);

  const uniqueImmigrants = [...new Set(immigrants.sort((a, b) => a.gen - b.gen).map((x) => x.text))].slice(0, 20);

  return {
    originPercentages: sorted,
    knownNonUsCoveragePct: nonUsCoverage,
    directAncestorCount: uniqueAncestors.size,
    maxGenerationFound: maxGenFound,
    sampleImmigrants: uniqueImmigrants,
  };
}

export function expandQuestionKeywords(question) {
  const lower = (question || '').toLowerCase();
  const rawTokens = [...new Set(
    lower
      .replace(/[^a-z0-9\s]/g, ' ')
      .split(/\s+/)
      .map((t) => t.trim())
      .filter((t) => t.length >= 3 && !QUESTION_STOP_WORDS.has(t))
      .map((t) => (t.endsWith('s') && t.length > 4 ? t.slice(0, -1) : t)),
  )];

  const expanded = new Set(rawTokens);
  if (['native', 'indian', 'indigenous', 'tribe'].some((w) => lower.includes(w))) {
    for (const w of [
      'native', 'indian', 'cherokee', 'shawnee', 'miami', 'delaware', 'iroquois',
      'mohawk', 'sioux', 'choctaw', 'chickasaw', 'creek', 'potawatomi', 'powhatan',
      'lenape', 'tribe', 'tribal', 'indigenous', 'reservation', 'dawes',
    ]) expanded.add(w);
  }
  if (['civil war', 'military', 'soldier', 'war'].some((w) => lower.includes(w))) {
    for (const w of ['war', 'regiment', 'infantry', 'cavalry', 'soldier', 'veteran', 'confederate', 'union', 'revolutionary', 'pension']) {
      expanded.add(w);
    }
  }
  if (lower.includes('mayflower') || lower.includes('pilgrim')) {
    for (const w of ['mayflower', 'plymouth', 'pilgrim']) expanded.add(w);
  }
  if (['immigra', 'ship', 'arrived'].some((w) => lower.includes(w))) {
    for (const w of ['immigrated', 'emigrated', 'ship', 'arrived', 'passenger', 'ellis']) expanded.add(w);
  }
  if (['royalty', 'royal', 'king', 'queen'].some((w) => lower.includes(w))) {
    for (const w of ['king', 'queen', 'duke', 'earl', 'baron', 'sir', 'lord', 'lady', 'princess', 'prince']) expanded.add(w);
  }
  return [...expanded].slice(0, 22);
}

export function looksLikeTreeQuestion(query) {
  const trimmed = (query || '').trim();
  if (trimmed.length < 4) return false;
  if (trimmed.endsWith('?')) return true;
  const lower = trimmed.toLowerCase();
  const starters = ['who ', 'which ', 'what ', 'where ', 'when ', 'why ', 'how ', 'are ', 'is ', 'do ', 'did ', 'can ', 'any ', 'list ', 'tell ', 'show ', 'find '];
  if (starters.some((s) => lower.startsWith(s))) return true;
  return trimmed.split(/\s+/).length >= 4;
}

function extractSnippet(text, terms) {
  if (!text) return '';
  const lower = text.toLowerCase();
  let hitPos = -1;
  for (const t of terms) {
    const pos = lower.indexOf(t);
    if (pos >= 0 && (hitPos < 0 || pos < hitPos)) hitPos = pos;
  }
  if (hitPos < 0) return text.replace(/\n/g, ' ').slice(0, 180);
  const start = Math.max(0, hitPos - 55);
  const end = Math.min(text.length, hitPos + 145);
  return text.slice(start, end).replace(/\n/g, ' ').trim();
}

export function gatherQuestionContext(store, homeId, question) {
  const homePerson = homeId ? store.people.get(homeId) || null : null;
  const keywords = expandQuestionKeywords(question);

  const directAncestorMap = new Map();
  const closeAncestors = [];
  if (homeId && homePerson) {
    const queue = [];
    for (const { id: pid, role } of getParentRoles(store, homeId)) {
      const label = role === 'FATHER' ? 'Father' : 'Mother';
      const side = role === 'FATHER' ? 'Paternal' : 'Maternal';
      if (!directAncestorMap.has(pid)) {
        directAncestorMap.set(pid, { gen: 1, label });
        queue.push({ id: pid, gen: 1, side });
      }
    }
    while (queue.length > 0 && directAncestorMap.size < 900) {
      const cur = queue.shift();
      const person = store.people.get(cur.id);
      if (person && cur.gen <= 4) {
        const rel = directAncestorMap.get(cur.id)?.label || '';
        const places = [...new Set([person.birthPlace, person.deathPlace].filter(Boolean))].join(' / ');
        closeAncestors.push(`${person.id} · ${rel}: ${person.fullName} (${person.lifespanLabel})${places ? ` — ${places}` : ''}`);
      }
      if (cur.gen >= 9) continue;
      const nextGen = cur.gen + 1;
      for (const { id: pid, role } of getParentRoles(store, cur.id)) {
        if (!directAncestorMap.has(pid)) {
          const base = role === 'FATHER' ? 'Grandfather' : 'Grandmother';
          const label =
            nextGen === 2
              ? `${cur.side} ${base}`
              : nextGen === 3
                ? `${cur.side} Great-${base}`
                : `${cur.side} ${ordinal(nextGen - 2)} Great-${base}`;
          directAncestorMap.set(pid, { gen: nextGen, label });
          queue.push({ id: pid, gen: nextGen, side: cur.side });
        }
      }
    }
  }

  const origins = homeId && homePerson ? computePedigreeOrigins(store, homeId, 10) : null;
  const directMatches = [];
  const extendedMatches = [];
  const matchedIds = new Set();

  if (keywords.length > 0 && directAncestorMap.size > 0) {
    for (const [ancId, genRel] of directAncestorMap.entries()) {
      if (directMatches.length >= 30) break;
      const p = store.people.get(ancId);
      if (!p) continue;
      const places = [...new Set([p.birthPlace, p.deathPlace, p.burialPlace].filter(Boolean))].join('; ');
      const notesCombined = (store.notesByOwner.get(ancId) || []).map((n) => n.text).join(' | ');
      const haystack = `${p.fullName} ${p.aka} ${places} ${notesCombined}`.toLowerCase();
      if (keywords.some((kw) => haystack.includes(kw))) {
        matchedIds.add(ancId);
        directMatches.push({
          id: p.id,
          fullName: p.fullName,
          lifespan: p.lifespanLabel,
          relationLabel: `Gen ${genRel.gen} (${genRel.label})`,
          isDirectAncestor: true,
          places,
          snippet: extractSnippet(notesCombined || places, keywords),
        });
      }
    }
  }

  if (keywords.length > 0) {
    for (const entry of store.searchIndex) {
      if (extendedMatches.length >= 25) break;
      if (matchedIds.has(entry.id)) continue;
      const hay = `${entry.fullNameLower} ${entry.akaLower} ${entry.placesLower} ${entry.notesLower}`;
      if (!keywords.some((kw) => hay.includes(kw))) continue;
      matchedIds.add(entry.id);
      const p = store.people.get(entry.id);
      if (!p) continue;
      const places = [...new Set([p.birthPlace, p.deathPlace, p.burialPlace].filter(Boolean))].join('; ');
      const ancInfo = directAncestorMap.get(entry.id);
      const match = {
        id: p.id,
        fullName: p.fullName,
        lifespan: p.lifespanLabel,
        relationLabel: ancInfo ? `Gen ${ancInfo.gen} (${ancInfo.label})` : null,
        isDirectAncestor: Boolean(ancInfo),
        places,
        snippet: extractSnippet(entry.notesPreview || places, keywords),
      };
      if (ancInfo) directMatches.push(match);
      else extendedMatches.push(match);
    }
  }

  return {
    homePerson,
    totalPeople: store.stats.personCount,
    totalFamilies: store.stats.familyCount,
    origins,
    closeAncestors,
    directMatches,
    extendedMatches,
    keywords,
  };
}

function isUsefulNote(text) {
  const trimmed = (text || '').trim();
  if (trimmed.length < 40) return false;
  const lower = trimmed.toLowerCase();
  if (lower.startsWith('http://') || lower.startsWith('https://')) return false;
  if (lower.includes('ancestry family trees') && trimmed.length < 140) return false;
  return true;
}

function scoreStoryPerson(person, notes, gen) {
  const usefulNotes = notes.filter(isUsefulNote);
  const totalNoteChars = Math.min(1600, usefulNotes.reduce((sum, n) => sum + n.length, 0));
  const combinedLower = usefulNotes.join(' ').toLowerCase();
  const keywordHits = Math.min(8, STORY_KEYWORDS.filter((k) => combinedLower.includes(k)).length);
  let score = Math.floor(totalNoteChars / 12) + keywordHits * 14;
  if (usefulNotes.length > 0) score += 45;
  if (person.birthPlace && person.deathPlace && person.birthPlace.toLowerCase() !== person.deathPlace.toLowerCase()) {
    score += 18;
  }
  if (person.birthYear != null && person.deathYear != null) score += 8;
  if (gen >= 2 && gen <= 6) score += 16;
  else if (gen === 1 || (gen >= 7 && gen <= 9)) score += 8;
  return score;
}

export function pickRichStoryCandidate(store, homeId, excludePersonIds = new Set()) {
  const buildCandidate = (person, relationshipLabel, notes) => {
    const detail = getPersonDetail(store, person.id);
    const events = detail?.events || [];
    const spouses = (detail?.spouseGroups || []).map((g) => g.spouse?.fullName).filter(Boolean);
    const childCount = new Set((detail?.spouseGroups || []).flatMap((g) => g.children.map((c) => c.id))).size;
    return { person, relationshipLabel, notes, events, spouses, childCount };
  };

  const directPicks = [];
  if (homeId && store.people.has(homeId)) {
    const visited = new Set([homeId]);
    const queue = [];
    for (const { id: pid, role } of getParentRoles(store, homeId)) {
      if (!visited.has(pid)) {
        visited.add(pid);
        queue.push({ id: pid, gen: 1, side: role === 'FATHER' ? 'Paternal' : 'Maternal' });
      }
    }
    const directList = [];
    while (queue.length > 0 && directList.length < 550) {
      const cur = queue.shift();
      const person = store.people.get(cur.id);
      const base = person?.sex === 'F' ? 'Grandmother' : person?.sex === 'M' ? 'Grandfather' : 'Grandparent';
      const rel =
        cur.gen === 1
          ? person?.sex === 'F' ? 'Mother' : 'Father'
          : cur.gen === 2
            ? `${cur.side} ${base}`
            : cur.gen === 3
              ? `${cur.side} Great-${base}`
              : `${cur.side} ${ordinal(cur.gen - 2)} Great-${base}`;
      directList.push({ pid: cur.id, gen: cur.gen, rel });
      if (cur.gen < 9) {
        for (const { id: pid } of getParentRoles(store, cur.id)) {
          if (!visited.has(pid)) {
            visited.add(pid);
            queue.push({ id: pid, gen: cur.gen + 1, side: cur.side });
          }
        }
      }
    }
    for (const { pid, gen, rel } of directList) {
      if (pid === homeId || excludePersonIds.has(pid)) continue;
      const person = store.people.get(pid);
      if (!person) continue;
      const notes = (store.notesByOwner.get(pid) || []).map((n) => n.text);
      const score = scoreStoryPerson(person, notes, gen);
      if (score > 0) directPicks.push({ person, relLabel: rel, notes, score });
    }
  }

  const richDirect = directPicks.filter((p) => p.score >= 55).sort((a, b) => b.score - a.score);
  if (richDirect.length > 0) {
    const pool = richDirect.slice(0, 8);
    const chosen = pool[Math.floor(Math.random() * pool.length)];
    return buildCandidate(chosen.person, chosen.relLabel, chosen.notes);
  }

  const extendedPicks = [];
  for (const [ownerId, noteRows] of store.notesByOwner.entries()) {
    if (ownerId === homeId || excludePersonIds.has(ownerId)) continue;
    const person = store.people.get(ownerId);
    if (!person) continue;
    const notes = noteRows.map((n) => n.text);
    const score = scoreStoryPerson(person, notes, 0);
    if (score < 45) continue;
    const relLabel = homeId ? findRelationship(store, homeId, ownerId)?.label || 'Family Member' : 'Family Member';
    extendedPicks.push({ person, relLabel, notes, score });
  }
  extendedPicks.sort((a, b) => b.score - a.score);
  if (extendedPicks.length > 0) {
    const pool = extendedPicks.slice(0, 6);
    const chosen = pool[Math.floor(Math.random() * pool.length)];
    return buildCandidate(chosen.person, chosen.relLabel, chosen.notes);
  }
  if (directPicks.length > 0) {
    directPicks.sort((a, b) => b.score - a.score);
    const chosen = directPicks[0];
    return buildCandidate(chosen.person, chosen.relLabel, chosen.notes);
  }
  for (const person of store.people.values()) {
    if (person.id !== homeId && !excludePersonIds.has(person.id)) {
      return buildCandidate(person, 'Family Member', []);
    }
  }
  return null;
}

export function externalSearchLinks(person) {
  const enc = (v) => encodeURIComponent(v || '');
  const given = enc(person.givenName);
  const surname = enc(person.surname);
  const full = enc(person.fullName);
  const bYear = person.birthYear;
  const dYear = person.deathYear;
  const place = enc(person.birthPlace || person.deathPlace);

  let familySearchUrl = `https://www.familysearch.org/search/record/results?q.givenName=${given}&q.surname=${surname}`;
  if (bYear != null) familySearchUrl += `&q.birthLikeDate.from=${bYear - 2}&q.birthLikeDate.to=${bYear + 2}`;
  if (dYear != null) familySearchUrl += `&q.deathLikeDate.from=${dYear - 2}&q.deathLikeDate.to=${dYear + 2}`;
  if (place) familySearchUrl += `&q.birthLikePlace=${place}`;

  let findAGraveUrl = `https://www.findagrave.com/memorial/search?firstname=${given}&lastname=${surname}`;
  if (bYear != null) findAGraveUrl += `&birthyear=${bYear}&birthyearfilter=3`;
  if (dYear != null) findAGraveUrl += `&deathyear=${dYear}&deathyearfilter=3`;

  let ancestryUrl = `https://www.ancestry.com/search/?name=${enc(`${person.givenName}_${person.surname}`)}`;
  if (bYear != null) ancestryUrl += `&birth=${bYear}`;
  if (dYear != null) ancestryUrl += `&death=${dYear}`;

  let newspapersUrl = `https://www.newspapers.com/search/?query=${full}`;
  if (bYear != null) newspapersUrl += `&dr_year=${bYear}-${dYear ?? bYear + 90}`;

  const locUrl = `https://www.loc.gov/newspapers/?q=${full}`;

  return [
    { label: 'FamilySearch', subtitle: 'Free historical records & shared tree', url: familySearchUrl },
    { label: 'Find A Grave', subtitle: 'Cemetery memorials & gravestone photos', url: findAGraveUrl },
    { label: 'Ancestry', subtitle: 'Census, vital records & family trees', url: ancestryUrl },
    { label: 'Newspapers.com', subtitle: 'Obituaries, weddings & local news', url: newspapersUrl },
    { label: 'Chronicling America', subtitle: 'Free Library of Congress newspapers', url: locUrl },
  ];
}
