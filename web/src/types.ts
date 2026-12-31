export interface GenealogyPerson {
  id: string;
  fullName: string;
  givenName: string;
  surname: string;
  suffix: string;
  aka: string;
  sex: string;
  birthDate: string;
  birthYear: number | null;
  birthMonth: number | null;
  birthDay: number | null;
  birthPlace: string;
  deathDate: string;
  deathYear: number | null;
  deathMonth: number | null;
  deathDay: number | null;
  deathPlace: string;
  burialDate: string;
  burialPlace: string;
  primaryPhotoFileName: string;
  hasPrimaryPhoto: boolean;
  lifespanLabel: string;
  ageLabel: string | null;
  initials: string;
}

export interface GenealogyFamily {
  id: string;
  husbandId: string | null;
  wifeId: string | null;
  marriageDate: string;
  marriageYear: number | null;
  marriagePlace: string;
  marriageAttribution: string;
  marriageSourceId: string;
  divorced: boolean;
  divorceDate: string;
  childIds: string[];
}

export interface GenealogyEvent {
  personId: string | null;
  familyId: string | null;
  tag: string;
  label: string;
  dateRaw: string;
  year: number | null;
  month: number | null;
  day: number | null;
  place: string;
  description: string;
  attribution: string;
  sourceId: string;
}

export interface GenealogyNote {
  ownerId: string;
  text: string;
  attribution: string;
  sourceId: string;
}

export interface GenealogyMedia {
  ownerId: string;
  filePath: string;
  fileName: string;
  title: string;
  note: string;
  isPrimary: boolean;
  sourceUrl: string;
  hasAsset: boolean;
}

export interface GenealogySourceRecord {
  id: string;
  title: string;
  author: string;
  publication: string;
  url: string;
  archiveFileName: string;
  mimeType: string;
  excerpt: string;
  hasOfflineArchive: boolean;
}

export interface GenealogySpouseGroup {
  family: GenealogyFamily;
  spouse: GenealogyPerson | null;
  children: GenealogyPerson[];
}

export interface GenealogyPersonDetail {
  person: GenealogyPerson;
  events: GenealogyEvent[];
  notes: GenealogyNote[];
  media: GenealogyMedia[];
  parents: GenealogyPerson[];
  spouseGroups: GenealogySpouseGroup[];
  siblings: GenealogyPerson[];
  sources: GenealogySourceRecord[];
}

export interface PedigreeNode {
  person: GenealogyPerson;
  father: PedigreeNode | null;
  mother: PedigreeNode | null;
}

export interface RelationshipStep {
  personId: string;
  personName: string;
  edgeLabel: string;
  lifespan: string;
}

export interface RelationshipResult {
  label: string;
  steps: RelationshipStep[];
  distance: number;
}

export interface ExternalSearchLink {
  label: string;
  subtitle: string;
  url: string;
}

export interface TreeMentionedPerson {
  id: string;
  name: string;
  detail: string;
}

export interface TreeQuestionAnswer {
  answer: string;
  mentionedPeople: TreeMentionedPerson[];
  usedGemini?: boolean;
  error?: string;
  warning?: string;
}

export interface DailyFamilyStory {
  id: string;
  ownerId: string;
  homePersonId?: string;
  storyDate: string;
  personId: string;
  personName: string;
  relationshipLabel: string;
  headline: string;
  summary: string;
  highlightFact: string;
  usedGemini: boolean;
  createdAtMillis: number;
}

export interface MemberProfile {
  ownerId: string;
  email: string;
  displayName: string;
  homePersonId?: string;
  homePersonName?: string;
  updatedAtMillis: number;
}

export interface SyncStatus {
  loaded: boolean;
  syncState: string;
  driveFileId: string;
  driveFileName: string;
  driveModifiedTime: string;
  lastSyncAtMillis: number;
  lastSyncError: string;
  personCount: number;
  familyCount: number;
  noteCount: number;
  mediaCount: number;
  sourceCount: number;
  extractedMediaFiles: number;
  extractedSourceFiles: number;
}

export interface SessionInfo {
  allowed: boolean;
  isOwner: boolean;
  email: string;
  displayName: string;
  profile?: MemberProfile | null;
  syncStatus?: SyncStatus;
  hasGeminiKey?: boolean;
  caps?: {
    maxExtraStoriesPerDay: number;
    maxQuestionsPerDay: number;
  };
  usageToday?: {
    extraStoriesGenerated: number;
    questionsAsked: number;
  };
  serviceAccountEmail?: string;
}

export interface AllowlistEntry {
  id: string;
  email: string;
  label: string;
  active: boolean;
  addedBy?: string;
  addedAtMillis: number;
}
