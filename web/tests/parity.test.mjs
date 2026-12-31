import test from 'node:test';
import assert from 'node:assert/strict';
import AdmZip from 'adm-zip';
import {
  parseGedcomDate,
  parseGedcomNameParts,
  parseGdzOrGedBuffer,
  parseGedcomText,
} from '../lib/gedcom.mjs';
import {
  computePedigreeOrigins,
  findRelationship,
  gatherQuestionContext,
  loadPedigree,
  pickRichStoryCandidate,
  searchPeople,
} from '../lib/graph.mjs';

const SAMPLE_GEDCOM = `0 HEAD
1 GEDC
2 VERS 7.0
0 @I1@ INDI
1 NAME Alex /Jefford/
1 SEX M
1 BIRT
2 DATE 14 MAY 1990
2 PLAC Indianapolis, Indiana, USA
0 @I2@ INDI
1 NAME Robert /Jefford/
1 SEX M
1 BIRT
2 DATE 10 JUN 1962
2 PLAC Columbus, Ohio, USA
0 @I3@ INDI
1 NAME Mary /O'Connor/
1 SEX F
1 BIRT
2 DATE 4 MAR 1964
2 PLAC Cork, Ireland
1 NOTE She grew up near Cork Harbor and immigrated to Ohio in 1982 where she became a beloved community teacher and church organist.
0 @I4@ INDI
1 NAME William /Jefford/
1 SEX M
1 BIRT
2 DATE ABT 1930
2 PLAC Yorkshire, England
1 DEAT
2 DATE 1998
2 PLAC Ohio, USA
1 NOTE Served in the military before immigrating by ship from England to the United States in 1954.
0 @I5@ INDI
1 NAME Sarah /Miller/
1 SEX F
1 BIRT
2 DATE 1932
2 PLAC Bavaria, Germany
0 @I6@ INDI
1 NAME Emily /Jefford/
1 SEX F
1 BIRT
2 DATE 1993
2 PLAC Indianapolis, Indiana, USA
0 @I7@ INDI
1 NAME Jordan /Taylor/
1 SEX F
1 BIRT
2 DATE 1991
2 PLAC Chicago, Illinois, USA
0 @F1@ FAM
1 HUSB @I2@
1 WIFE @I3@
1 CHIL @I1@
1 CHIL @I6@
1 MARR
2 DATE 12 AUG 1988
2 PLAC Ohio, USA
0 @F2@ FAM
1 HUSB @I4@
1 WIFE @I5@
1 CHIL @I2@
0 @F3@ FAM
1 HUSB @I1@
1 WIFE @I7@
1 MARR
2 DATE 2018
0 @S1@ SOUR
1 TITL 1954 Passenger Arrival Manifest
1 PUBL National Archives
1 WWW https://example.org/manifest
1 OBJE
2 FILE sources/manifest.txt
0 TRLR
`;

test('parseGedcomDate matches Android date parsing', () => {
  const exact = parseGedcomDate('14 MAY 1990');
  assert.equal(exact.year, 1990);
  assert.equal(exact.month, 5);
  assert.equal(exact.day, 14);
  assert.equal(exact.approximate, false);

  const approx = parseGedcomDate('ABT 1930');
  assert.equal(approx.year, 1930);
  assert.equal(approx.approximate, true);
});

test('parseGedcomNameParts parses slash surnames accurately', () => {
  const parts = parseGedcomNameParts('Mary /O\'Connor/');
  assert.equal(parts.display, "Mary O'Connor");
  assert.equal(parts.given, 'Mary');
  assert.equal(parts.surname, "O'Connor");
});

test('parseGdzOrGedBuffer extracts gedcom.ged, media, and sources from .gdz ZIP', () => {
  const zip = new AdmZip();
  zip.addFile('gedcom.ged', Buffer.from(SAMPLE_GEDCOM, 'utf8'));
  zip.addFile('media/alex.jpg', Buffer.from([0xff, 0xd8, 0xff, 0xd9]));
  zip.addFile('sources/manifest.txt', Buffer.from('Passenger arrival record for William Jefford.', 'utf8'));

  const store = parseGdzOrGedBuffer(zip.toBuffer());
  assert.equal(store.gedcomVersion, '7.0');
  assert.equal(store.stats.personCount, 7);
  assert.equal(store.stats.familyCount, 3);
  assert.equal(store.stats.extractedMediaFiles, 1);
  assert.equal(store.stats.extractedSourceFiles, 1);
  assert.equal(store.sources.get('@S1@').hasOfflineArchive, true);
});

test('findRelationship computes exact blood and marriage relationships', () => {
  const store = parseGedcomText(SAMPLE_GEDCOM);

  assert.equal(findRelationship(store, '@I1@', '@I1@').label, 'You (Home)');
  assert.equal(findRelationship(store, '@I1@', '@I2@').label, 'Father');
  assert.equal(findRelationship(store, '@I1@', '@I3@').label, 'Mother');
  assert.equal(findRelationship(store, '@I1@', '@I4@').label, 'Paternal Grandfather');
  assert.equal(findRelationship(store, '@I1@', '@I5@').label, 'Paternal Grandmother');
  assert.equal(findRelationship(store, '@I1@', '@I6@').label, 'Sister');
  assert.equal(findRelationship(store, '@I1@', '@I7@').label, 'Spouse');
});

test('computePedigreeOrigins calculates exact branch weights', () => {
  const store = parseGedcomText(SAMPLE_GEDCOM);
  const origins = computePedigreeOrigins(store, '@I1@', 10);
  const pctMap = Object.fromEntries(origins.originPercentages);

  assert.equal(pctMap.Ireland, 50);
  assert.equal(pctMap.England, 25);
  assert.equal(pctMap.Germany, 25);
});

test('loadPedigree, searchPeople, gatherQuestionContext, and pickRichStoryCandidate work end-to-end', () => {
  const store = parseGedcomText(SAMPLE_GEDCOM);
  const ped = loadPedigree(store, '@I1@', 3);
  assert.equal(ped.person.id, '@I1@');
  assert.equal(ped.father.person.id, '@I2@');
  assert.equal(ped.father.father.person.id, '@I4@');

  const hits = searchPeople(store, 'Ireland');
  assert.equal(hits.length, 1);
  assert.equal(hits[0].id, '@I3@');

  const ctx = gatherQuestionContext(store, '@I1@', 'Which of my ancestors served in the military?');
  assert.ok(ctx.directMatches.some((m) => m.id === '@I4@'));

  const candidate = pickRichStoryCandidate(store, '@I1@', new Set());
  assert.ok(candidate);
  assert.ok(['@I3@', '@I4@'].includes(candidate.person.id));
});
