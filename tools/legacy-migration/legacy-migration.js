#!/usr/bin/env node
'use strict';

const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');

const TOOL_VERSION = '0.4.0-offline-analysis';
const ISSUE = Object.freeze({
  INVALID_PATH: 'INVALID_PATH', INVALID_SNAPSHOT_SHAPE: 'INVALID_SNAPSHOT_SHAPE', INVALID_TYPED_VALUE: 'INVALID_TYPED_VALUE',
  INPUT_TOO_LARGE: 'INPUT_TOO_LARGE', NESTING_LIMIT: 'NESTING_LIMIT', VALUE_SIZE_LIMIT: 'VALUE_SIZE_LIMIT',
  UNKNOWN_DESCENDANT: 'UNKNOWN_DESCENDANT', MISSING_REGISTRY: 'MISSING_REGISTRY', REGISTRY_ORPHAN: 'REGISTRY_ORPHAN',
  GENERATION_CONFLICT: 'GENERATION_CONFLICT', CREATED_BY_NOT_MEMBER: 'CREATED_BY_NOT_MEMBER', OWNER_CONFLICT: 'OWNER_CONFLICT',
  MISSING_OWNER: 'MISSING_OWNER', ROLE_CONFLICT: 'ROLE_CONFLICT', MEMBER_PATH_MISMATCH: 'MEMBER_PATH_MISMATCH',
  INVALID_ROLE: 'INVALID_ROLE', INVALID_GROUP_ID: 'INVALID_GROUP_ID', INVALID_USER_ID: 'INVALID_USER_ID',
  RSV_PATH_MISMATCH: 'RSVP_PATH_MISMATCH', ORPHAN_RSVP: 'ORPHAN_RSVP', RSVP_CONFLICT: 'RSVP_CONFLICT',
  INVALID_RSVP: 'INVALID_RSVP', INVALID_OUTING: 'INVALID_OUTING', OUTING_CONFLICT: 'OUTING_CONFLICT',
  INVALID_MEMBER_TIMESTAMP: 'INVALID_MEMBER_TIMESTAMP', UNSUPPORTED_SHAPE: 'UNSUPPORTED_SHAPE', MISSING_GENERATION: 'MISSING_GENERATION',
  MEMBERSHIP_DUPLICATE: 'MEMBERSHIP_DUPLICATE', MEMBERSHIP_EXTRA_DOC: 'MEMBERSHIP_EXTRA_DOC',
  OUTPUT_EXISTS: 'OUTPUT_EXISTS', INCOMPLETE_REPORT: 'INCOMPLETE_REPORT', PLAN_TOO_LARGE: 'PLAN_TOO_LARGE', INVALID_PLAN: 'INVALID_PLAN', PLAN_EXECUTABLE: 'PLAN_EXECUTABLE', PLAN_OPERATIONS: 'PLAN_OPERATIONS', PLAN_MISMATCH: 'PLAN_MISMATCH', CLI_CONTRACT: 'CLI_CONTRACT'
});
const DISPOSITION = Object.freeze({ PRESERVE_UNTOUCHED: 'PRESERVE_UNTOUCHED', QUARANTINE: 'QUARANTINE', BLOCK_GROUP: 'BLOCK_GROUP' });
const KNOWN_ROOTS = new Set(['groups', 'groups_id_registry', 'group_invites', 'outings', 'chat_messages', 'stories', 'group_posts']);
const SAFE_FIELDS = new Set(['groupId', 'generationId', 'createdBy', 'memberIds', 'userId', 'role', 'outingId', 'groupGenerationId', 'choice']);
const PRIVATE_KEYS = /token|invite(code)?|credential|password|secret|accesskey|authorization/i;
const CONTENT_KEYS = /content|body|message|description|caption|text|title|name/i;
const ROLES = new Set(['OWNER', 'ADMIN', 'MEMBER']);
const RSVP_CHOICES = new Set(['YES', 'NO', 'MAYBE']);
const LIMITS = Object.freeze({ inputBytes: 16 * 1024 * 1024, planBytes: 8 * 1024 * 1024, documents: 100000, fieldsPerDocument: 1000, nesting: 64, stringBytes: 1024 * 1024, arrayItems: 10000, mapFields: 10000 });

function fail(code, message) { const e = new Error(`${code}: ${message}`); e.code = code; throw e; }
function isObject(v) { return v !== null && typeof v === 'object' && !Array.isArray(v); }
function sha256(value) { return crypto.createHash('sha256').update(String(value)).digest('hex'); }
function stable(value) { if (Array.isArray(value)) return value.map(stable); if (isObject(value)) return Object.fromEntries(Object.keys(value).sort().map(k => [k, stable(value[k])])); return value; }
function stableJson(value) { return JSON.stringify(stable(value)); }
function canonicalPath(input) {
  if (typeof input !== 'string' || !input.startsWith('/') || (input.length > 1 && input.endsWith('/'))) fail(ISSUE.INVALID_PATH, 'path must be absolute and non-trailing');
  const parts = input.split('/').slice(1);
  if (!parts.length || parts.some(p => !p || p === '.' || p === '..' || p.includes('\\') || /[\u0000-\u001f]/.test(p))) fail(ISSUE.INVALID_PATH, 'path contains an unsafe segment');
  if (parts.some(p => p.length > 150)) fail(ISSUE.INVALID_PATH, 'path segment too long');
  return '/' + parts.join('/');
}
function validId(x) { return typeof x === 'string' && /^[A-Za-z0-9_-]{1,128}$/.test(x); }
function validV2GroupId(x) { return typeof x === 'string' && /^v2_[A-Za-z0-9_-]{20,120}$/.test(x); }
function validGeneration(x) { return typeof x === 'string' && /^[a-f0-9]{32}$/.test(x); }
function validIntegerString(x) { return typeof x === 'string' && /^(?:0|-?[1-9][0-9]*)$/.test(x); }
function validTimestamp(x) { return typeof x === 'string' && /^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d{1,9})?(?:Z|[+-]\d\d:\d\d)$/.test(x) && !Number.isNaN(Date.parse(x)); }
function timestampNanoseconds(value) { if (!validTimestamp(value)) return null; const match = /^(\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d)(?:\.(\d{1,9}))?(Z|[+-]\d\d:\d\d)$/.exec(value); if (!match) return null; const epochMilliseconds = Date.parse(`${match[1]}${match[3]}`); if (Number.isNaN(epochMilliseconds)) return null; const fractionalNanoseconds = BigInt((match[2] || '').padEnd(9, '0')); return BigInt(epochMilliseconds) * 1_000_000n + fractionalNanoseconds; }
function compareTimestamps(left, right) { const a = timestampNanoseconds(left), b = timestampNanoseconds(right); return a === null || b === null ? null : a < b ? -1 : a > b ? 1 : 0; }
function validBase64(x) { return typeof x === 'string' && /^(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?$/.test(x); }
function validReference(x) {
  if (typeof x !== 'string' || x.length > 4096 || /[\u0000-\u001f\u007f\\]/.test(x) || !x.startsWith('/') || x.endsWith('/')) return false;
  const parts = x.split('/').slice(1);
  return parts.length >= 2 && parts.length % 2 === 0 && parts.every(p => p && p !== '.' && p !== '..');
}
function validDoubleString(x) {
  if (typeof x !== 'string' || !/^-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?$/.test(x)) return false;
  return Number.isFinite(Number(x));
}
function byteLength(x) { return Buffer.byteLength(x, 'utf8'); }
function typed(value, where = 'value', depth = 0) {
  if (depth > LIMITS.nesting) fail(ISSUE.NESTING_LIMIT, `${where} exceeds nesting limit`);
  if (!isObject(value) || Object.keys(value).length !== 1) fail(ISSUE.INVALID_TYPED_VALUE, `${where} must be one typed value`);
  const key = Object.keys(value)[0]; const v = value[key];
  const allowed = new Set(['nullValue', 'booleanValue', 'integerValue', 'doubleValue', 'timestampValue', 'stringValue', 'bytesValue', 'referenceValue', 'geoPointValue', 'arrayValue', 'mapValue']);
  if (!allowed.has(key)) fail(ISSUE.INVALID_TYPED_VALUE, `${where} uses unsupported type`);
  if (key === 'nullValue' && v !== null) fail(ISSUE.INVALID_TYPED_VALUE, `${where} null invalid`);
  if (key === 'booleanValue' && typeof v !== 'boolean') fail(ISSUE.INVALID_TYPED_VALUE, `${where} boolean invalid`);
  if (key === 'integerValue' && !validIntegerString(v)) fail(ISSUE.INVALID_TYPED_VALUE, `${where} integer invalid`);
  if (key === 'doubleValue' && !validDoubleString(v)) fail(ISSUE.INVALID_TYPED_VALUE, `${where} double invalid`);
  if (key === 'timestampValue' && !validTimestamp(v)) fail(ISSUE.INVALID_TYPED_VALUE, `${where} timestamp invalid`);
  if (key === 'stringValue' && (typeof v !== 'string' || byteLength(v) > LIMITS.stringBytes)) fail(typeof v === 'string' ? ISSUE.VALUE_SIZE_LIMIT : ISSUE.INVALID_TYPED_VALUE, `${where} string invalid or too large`);
  if (key === 'bytesValue' && !validBase64(v)) fail(ISSUE.INVALID_TYPED_VALUE, `${where} bytes invalid`);
  if (key === 'referenceValue' && !validReference(v)) fail(ISSUE.INVALID_TYPED_VALUE, `${where} reference invalid`);
  if (key === 'geoPointValue' && (!isObject(v) || Object.keys(v).length !== 2 || !Object.hasOwn(v, 'latitude') || !Object.hasOwn(v, 'longitude') || typeof v.latitude !== 'number' || typeof v.longitude !== 'number' || !Number.isFinite(v.latitude) || !Number.isFinite(v.longitude) || v.latitude < -90 || v.latitude > 90 || v.longitude < -180 || v.longitude > 180)) fail(ISSUE.INVALID_TYPED_VALUE, `${where} geo invalid`);
  if (key === 'arrayValue') { if (!isObject(v) || Object.keys(v).length !== 1 || !Array.isArray(v.values)) fail(ISSUE.INVALID_TYPED_VALUE, `${where} array invalid`); if (v.values.length > LIMITS.arrayItems) fail(ISSUE.VALUE_SIZE_LIMIT, `${where} array too large`); v.values.forEach((x, i) => typed(x, `${where}[${i}]`, depth + 1)); }
  if (key === 'mapValue') { if (!isObject(v) || Object.keys(v).length !== 1 || !isObject(v.fields)) fail(ISSUE.INVALID_TYPED_VALUE, `${where} map invalid`); if (Object.keys(v.fields).length > LIMITS.mapFields) fail(ISSUE.VALUE_SIZE_LIMIT, `${where} map too large`); Object.entries(v.fields).forEach(([k, x]) => { if (!/^[A-Za-z_][A-Za-z0-9_]*$/.test(k)) fail(ISSUE.INVALID_TYPED_VALUE, `${where} map key invalid`); typed(x, `${where}.field`, depth + 1); }); }
  return value;
}
function unwrap(v) { const k = Object.keys(v)[0], x = v[k]; if (k === 'integerValue' || k === 'doubleValue' || k === 'timestampValue' || k === 'stringValue' || k === 'booleanValue' || k === 'nullValue') return x; if (k === 'arrayValue') return (x.values || []).map(unwrap); if (k === 'mapValue') return Object.fromEntries(Object.entries(x.fields || {}).map(([a, b]) => [a, unwrap(b)])); return x; }
function readSnapshotFile(input) {
  if (!path.isAbsolute(input)) fail(ISSUE.INVALID_PATH, 'snapshot path must be absolute');
  let fd; try { fd = fs.openSync(input, fs.constants.O_RDONLY | fs.constants.O_NOFOLLOW); } catch { fail(ISSUE.INVALID_PATH, 'snapshot path is unavailable or symlinked'); }
  try {
    const opened = fs.fstatSync(fd); const named = fs.lstatSync(input);
    if (!opened.isFile() || named.isSymbolicLink() || opened.dev !== named.dev || opened.ino !== named.ino) fail(ISSUE.INVALID_PATH, 'snapshot changed or is not a regular file');
    if (opened.size > LIMITS.inputBytes) fail(ISSUE.INPUT_TOO_LARGE, 'snapshot exceeds byte limit');
    try { return JSON.parse(fs.readFileSync(fd, 'utf8')); } catch { fail(ISSUE.INVALID_SNAPSHOT_SHAPE, 'snapshot is not valid JSON'); }
  } finally { fs.closeSync(fd); }
}
function parseSnapshot(input) {
  const raw = typeof input === 'string' ? readSnapshotFile(input) : input;
  if (typeof input !== 'string') { let encoded; try { encoded = JSON.stringify(raw); } catch { fail(ISSUE.INPUT_TOO_LARGE, 'snapshot cannot be measured'); } if (byteLength(encoded) > LIMITS.inputBytes) fail(ISSUE.INPUT_TOO_LARGE, 'snapshot exceeds byte limit'); }
  if (!isObject(raw) || !Array.isArray(raw.documents)) fail(ISSUE.INVALID_SNAPSHOT_SHAPE, 'expected documents array');
  if (raw.documents.length > LIMITS.documents) fail(ISSUE.INPUT_TOO_LARGE, 'document count exceeds limit');
  const seen = new Set(); const documents = raw.documents.map((doc, i) => {
    if (!isObject(doc) || typeof doc.path !== 'string' || !isObject(doc.fields)) fail(ISSUE.INVALID_SNAPSHOT_SHAPE, `document ${i} is malformed`);
    const p = canonicalPath(doc.path); if (seen.has(p)) fail(ISSUE.INVALID_PATH, 'duplicate document path'); seen.add(p);
    if (Object.keys(doc.fields).length > LIMITS.fieldsPerDocument) fail(ISSUE.VALUE_SIZE_LIMIT, `document ${i} has too many fields`);
    const fields = Object.fromEntries(Object.keys(doc.fields).sort().map(k => { if (!/^[A-Za-z_][A-Za-z0-9_]*$/.test(k)) fail(ISSUE.INVALID_SNAPSHOT_SHAPE, 'invalid field key'); return [k, typed(doc.fields[k], 'field')]; }));
    return Object.freeze({ path: p, fields: Object.freeze(fields) });
  }).sort((a, b) => a.path.localeCompare(b.path));
  return Object.freeze({ documents: Object.freeze(documents), digest: sha256(stableJson(documents)) });
}
function field(doc, name) { return doc && doc.fields[name] ? unwrap(doc.fields[name]) : undefined; }
function integerFieldEquals(doc, name, expected) { const value = doc && doc.fields[name]; return Boolean(value && Object.hasOwn(value, 'integerValue') && value.integerValue === String(expected)); }
function hasOnlyFields(doc, required, optional = []) { const allowed = new Set([...required, ...optional]); return required.every(name => Object.hasOwn(doc.fields, name)) && Object.keys(doc.fields).every(name => allowed.has(name)); }
function stringLength(value) { let count = 0; for (const _ of value) count++; return count; }
function stringFieldWithin(doc, name, min, max) { const value = doc && doc.fields[name]; if (!value || !Object.hasOwn(value, 'stringValue')) return false; const length = stringLength(value.stringValue); return length >= min && length <= max; }
function timestampFieldIsValid(doc, name) { const value = doc && doc.fields[name]; return Boolean(value && Object.hasOwn(value, 'timestampValue') && validTimestamp(value.timestampValue)); }
function validLegacyMemberIds(doc) { const value = doc && doc.fields.memberIds; if (!value || !Object.hasOwn(value, 'arrayValue')) return false; const values = value.arrayValue.values; return values.length <= 50 && values.every(item => item && Object.hasOwn(item, 'stringValue') && stringLength(item.stringValue) <= 500); }
function validLegacyGroupShape(doc, generation, memberIdsValid) {
  const memberNames = doc.fields.memberNames;
  const memberNamesValid = Boolean(memberNames && Object.hasOwn(memberNames, 'mapValue') && Object.keys(memberNames.mapValue.fields).length <= 50);
  return hasOnlyFields(doc, ['name', 'inviteCode', 'createdBy', 'memberIds', 'memberNames', 'createdAt', 'updatedAt'], ['schemaVersion', 'generationId']) &&
    stringFieldWithin(doc, 'name', 1, 80) && stringFieldWithin(doc, 'inviteCode', 1, 32) &&
    stringFieldWithin(doc, 'createdBy', 1, 128) && memberIdsValid && memberNamesValid &&
    timestampFieldIsValid(doc, 'createdAt') && timestampFieldIsValid(doc, 'updatedAt') &&
    (!Object.hasOwn(doc.fields, 'schemaVersion') || integerFieldEquals(doc, 'schemaVersion', 1)) &&
    (!Object.hasOwn(doc.fields, 'generationId') || (stringFieldWithin(doc, 'generationId', 32, 32) && validGeneration(generation)));
}
function stringListFieldWithinRulesBounds(doc, name, maxItems, maxStringLength) {
  const value = doc && doc.fields[name];
  if (!value || !Object.hasOwn(value, 'arrayValue')) return false;
  const values = value.arrayValue.values;
  if (values.length > maxItems) return false;
  if (values.length === 0) return true;
  const validEndpoint = item => item && Object.hasOwn(item, 'stringValue') && stringLength(item.stringValue) <= maxStringLength;
  return validEndpoint(values[0]) && validEndpoint(values[values.length - 1]);
}
function integerFieldWithinFirestoreRange(doc, name, minimum = -(1n << 63n), maximum = (1n << 63n) - 1n) {
  const value = doc && doc.fields[name];
  if (!value || !Object.hasOwn(value, 'integerValue')) return false;
  try { const integer = BigInt(value.integerValue); return integer >= minimum && integer <= maximum; } catch { return false; }
}
function numericFieldIsFirestoreNumber(doc, name) {
  const value = doc && doc.fields[name];
  return Boolean(value && (Object.hasOwn(value, 'doubleValue') ? validDoubleString(value.doubleValue) : integerFieldWithinFirestoreRange(doc, name)));
}
function validOutingShape(doc) {
  const required = [
    'ownerId', 'groupId', 'title', 'location', 'meetingPoint', 'dateIso', 'time', 'status',
    'budgetPerPerson', 'kitItems', 'additionalInfo', 'placePhotoUrl', 'destLat', 'destLng',
    'meetLat', 'meetLng', 'rsvpYesCount', 'rsvpMaybeCount', 'rsvpNoCount', 'myRsvp',
    'albumPhotos', 'createdAt', 'updatedAt'
  ];
  const optional = ['groupGenerationId', 'rsvpByUser'];
  const rsvpByUser = doc.fields.rsvpByUser;
  const rsvpMapValid = !Object.hasOwn(doc.fields, 'rsvpByUser') || Boolean(rsvpByUser && Object.hasOwn(rsvpByUser, 'mapValue') && Object.keys(rsvpByUser.mapValue.fields).length <= 50);
  return hasOnlyFields(doc, required, optional) &&
    stringFieldWithin(doc, 'ownerId', 1, 128) && stringFieldWithin(doc, 'groupId', 1, 128) &&
    (!Object.hasOwn(doc.fields, 'groupGenerationId') || stringFieldWithin(doc, 'groupGenerationId', 32, 32)) &&
    stringFieldWithin(doc, 'title', 1, 120) && stringFieldWithin(doc, 'location', 1, 200) &&
    stringFieldWithin(doc, 'meetingPoint', 0, 200) && stringFieldWithin(doc, 'dateIso', 8, 20) &&
    stringFieldWithin(doc, 'time', 1, 20) && ['CONFIRMED', 'PLANNED', 'CANCELLED'].includes(field(doc, 'status')) &&
    stringFieldWithin(doc, 'budgetPerPerson', 0, 60) && stringFieldWithin(doc, 'kitItems', 0, 500) &&
    stringFieldWithin(doc, 'additionalInfo', 0, 1000) && stringFieldWithin(doc, 'placePhotoUrl', 0, 500) &&
    ['destLat', 'destLng', 'meetLat', 'meetLng'].every(name => numericFieldIsFirestoreNumber(doc, name)) &&
    ['rsvpYesCount', 'rsvpMaybeCount', 'rsvpNoCount'].every(name => integerFieldWithinFirestoreRange(doc, name, 0n)) &&
    ['YES', 'MAYBE', 'NO', 'NONE'].includes(field(doc, 'myRsvp')) && rsvpMapValid &&
    stringListFieldWithinRulesBounds(doc, 'albumPhotos', 20, 500) &&
    timestampFieldIsValid(doc, 'createdAt') && timestampFieldIsValid(doc, 'updatedAt');
}
function hasEmptyGroupOutingRsvpState(doc) {
  const rsvpByUser = doc.fields.rsvpByUser;
  return integerFieldEquals(doc, 'rsvpYesCount', 0) && integerFieldEquals(doc, 'rsvpMaybeCount', 0) &&
    integerFieldEquals(doc, 'rsvpNoCount', 0) && field(doc, 'myRsvp') === 'NONE' &&
    (!Object.hasOwn(doc.fields, 'rsvpByUser') || Boolean(rsvpByUser && Object.hasOwn(rsvpByUser, 'mapValue') && Object.keys(rsvpByUser.mapValue.fields).length === 0));
}
function isPersonalOutingScope(groupId) { return typeof groupId === 'string' && /^personal_[A-Za-z0-9_-]{1,128}$/.test(groupId); }
function hasCurrentGroupGeneration(groupId, generation, ix, groupRecordsById) {
  const group = ix.groups.get(groupId), registry = ix.registries.get(groupId), groupRecord = groupRecordsById.get(groupId);
  return validId(groupId) && group && registry && groupRecord && groupRecord.disposition === DISPOSITION.PRESERVE_UNTOUCHED &&
    validGeneration(generation) && field(group, 'generationId') === generation &&
    field(registry, 'groupId') === groupId && field(registry, 'generationId') === generation;
}
function isCurrentV2GroupMember(groupId, uid, generation, ix, groupRecordsById) {
  if (!validId(uid) || !hasCurrentGroupGeneration(groupId, generation, ix, groupRecordsById)) return false;
  const group = ix.groups.get(groupId), member = ix.docs.get(`/groups/${groupId}/members/${uid}`);
  return integerFieldEquals(group, 'schemaVersion', 2) && member &&
    field(member, 'groupId') === groupId && field(member, 'userId') === uid &&
    field(member, 'groupGenerationId') === generation && timestampFieldIsValid(member, 'joinedAt') &&
    timestampFieldIsValid(group, 'createdAt') && compareTimestamps(field(member, 'joinedAt'), field(group, 'createdAt')) >= 0;
}
function isCurrentGroupMemberForRsvp(groupId, uid, generation, ix, groupRecordsById) {
  if (!validId(uid) || !hasCurrentGroupGeneration(groupId, generation, ix, groupRecordsById)) return false;
  const group = ix.groups.get(groupId), member = ix.docs.get(`/groups/${groupId}/members/${uid}`);
  return member && field(member, 'groupId') === groupId &&
    field(member, 'groupGenerationId') === generation && timestampFieldIsValid(member, 'joinedAt') &&
    timestampFieldIsValid(group, 'createdAt') && compareTimestamps(field(member, 'joinedAt'), field(group, 'createdAt')) >= 0;
}
function isCurrentGroupContentOwner(outing, ix, groupRecordsById) {
  const groupId = field(outing, 'groupId'), ownerId = field(outing, 'ownerId'), group = ix.groups.get(groupId);
  if (!group || !hasCurrentGroupGeneration(groupId, field(group, 'generationId'), ix, groupRecordsById) ||
      field(outing, 'groupGenerationId') !== field(group, 'generationId') ||
      !timestampFieldIsValid(group, 'createdAt') || !timestampFieldIsValid(outing, 'createdAt') ||
      compareTimestamps(field(outing, 'createdAt'), field(group, 'createdAt')) < 0) return false;
  if (integerFieldEquals(group, 'schemaVersion', 2)) return isCurrentV2GroupMember(groupId, ownerId, field(group, 'generationId'), ix, groupRecordsById);
  const legacyIds = field(group, 'memberIds');
  return Array.isArray(legacyIds) && legacyIds.includes(ownerId);
}
function isCurrentGroupOutingForRsvp(outing, ix, groupRecordsById) {
  const groupId = field(outing, 'groupId'), group = ix.groups.get(groupId);
  return Boolean(group && hasCurrentGroupGeneration(groupId, field(outing, 'groupGenerationId'), ix, groupRecordsById));
}
function validRsvpShape(doc) {
  return hasOnlyFields(doc, ['outingId', 'userId', 'groupId', 'groupGenerationId', 'choice', 'createdAt', 'updatedAt']) &&
    validId(field(doc, 'outingId')) && validId(field(doc, 'userId')) && validId(field(doc, 'groupId')) &&
    validGeneration(field(doc, 'groupGenerationId')) && RSVP_CHOICES.has(field(doc, 'choice')) &&
    timestampFieldIsValid(doc, 'createdAt') && timestampFieldIsValid(doc, 'updatedAt');
}
function docsByPath(snapshot) { return new Map(snapshot.documents.map(d => [d.path, d])); }
function opaque(value, kind = 'id') { return `[${kind}:${sha256(value).slice(0, 16)}]`; }
function safeFieldName(k) { return SAFE_FIELDS.has(k) ? k : opaque(k, 'field'); }
function reportPath(p) { const parts = p.split('/').slice(1); return '/' + parts.map((part, i) => i % 2 === 0 && KNOWN_ROOTS.has(part) ? part : opaque(part, 'id')).join('/'); }
function evidence(p, fieldName) { return fieldName ? `${reportPath(p)}#${safeFieldName(fieldName)}` : reportPath(p); }
function addIssue(target, code, disposition, refs = [], detail = '') { target.push({ code, disposition, evidence: refs.slice().sort(), ...(detail ? { detail } : {}) }); }
function publicFields(doc) { return Object.fromEntries(Object.keys(doc.fields).sort().map(k => { const result = { type: Object.keys(doc.fields[k])[0] }; if (!PRIVATE_KEYS.test(k) && !CONTENT_KEYS.test(k)) result.digest = sha256(`${k}\0${stableJson(doc.fields[k])}`); return [safeFieldName(k), result]; })); }
function indexSnapshot(snapshot) { const docs = docsByPath(snapshot), groups = new Map(), registries = new Map(), members = new Map(); for (const d of snapshot.documents) { const p = d.path.split('/').slice(1); if (p[0] === 'groups' && p.length === 2) groups.set(p[1], d); else if (p[0] === 'groups_id_registry' && p.length === 2) registries.set(p[1], d); else if (p[0] === 'groups' && p.length === 4 && p[2] === 'members') { if (!members.has(p[1])) members.set(p[1], []); members.get(p[1]).push(d); } } return { docs, groups, registries, members }; }
function isKnownShape(parts) { const root = parts[0]; if (!KNOWN_ROOTS.has(root)) return false; if (parts.length === 2) return true; if (root === 'groups' && parts.length === 4 && parts[2] === 'members') return true; if (root === 'outings' && parts.length === 4 && parts[2] === 'rsvps') return true; if (root === 'group_posts' && ((parts.length === 4 && ['reactions', 'comments'].includes(parts[2])) || (parts.length === 6 && parts[2] === 'comments' && parts[4] === 'replies'))) return true; return false; }
function inventory(snapshotInput) {
  const snapshot = parseSnapshot(snapshotInput), ix = indexSnapshot(snapshot), records = [], globalIssues = [];
  const groupRecordsById = new Map(); let globalIncomplete = false;
  for (const d of snapshot.documents) {
    const parts = d.path.split('/').slice(1), root = parts[0], issues = [], known = isKnownShape(parts);
    if (!known) { addIssue(issues, ISSUE.UNKNOWN_DESCENDANT, DISPOSITION.QUARANTINE, [d.path], 'undeclared descendant quarantined'); const parentGroup = root === 'groups' && parts.length > 1 ? parts[1] : null; if (parentGroup && ix.groups.has(parentGroup)) { const g = records.find(r => r._groupId === parentGroup); if (g) { g.issueCodes.push(ISSUE.UNKNOWN_DESCENDANT); g.issues.push({ code: ISSUE.UNKNOWN_DESCENDANT, disposition: DISPOSITION.BLOCK_GROUP, evidence: [reportPath(d.path)], detail: 'unknown descendant blocks group' }); g.disposition = DISPOSITION.BLOCK_GROUP; g.classification = 'INCOMPLETE'; } } else globalIncomplete = true; }
    if (root === 'groups' && parts.length === 2) {
      const gid = parts[1], reg = ix.registries.get(gid), mems = ix.members.get(gid) || [], ids = field(d, 'memberIds'), gen = field(d, 'generationId'), rgen = reg && field(reg, 'generationId');
      const createdBy = field(d, 'createdBy'), createdByValid = stringFieldWithin(d, 'createdBy', 1, 128);
      const hasSchemaVersion = Object.hasOwn(d.fields, 'schemaVersion'), isV2 = integerFieldEquals(d, 'schemaVersion', 2), isLegacy = !hasSchemaVersion || integerFieldEquals(d, 'schemaVersion', 1);
      const legacyIdsValid = isLegacy && validLegacyMemberIds(d);
      if (!isV2 && !isLegacy) addIssue(issues, ISSUE.UNSUPPORTED_SHAPE, DISPOSITION.BLOCK_GROUP, [evidence(d.path, 'schemaVersion')], 'schemaVersion must be absent, integer 1, or integer 2');
      if (!validId(gid) || (isV2 && !validV2GroupId(gid)) || (field(d, 'groupId') !== undefined && field(d, 'groupId') !== gid)) addIssue(issues, ISSUE.INVALID_GROUP_ID, DISPOSITION.BLOCK_GROUP, [evidence(d.path, 'groupId')], 'group identity is invalid or missing');
      if (isV2 && ids !== undefined) addIssue(issues, ISSUE.UNSUPPORTED_SHAPE, DISPOSITION.BLOCK_GROUP, [evidence(d.path, 'memberIds')], 'v2 groups must not contain legacy memberIds');
      if (isLegacy && !validLegacyGroupShape(d, gen, legacyIdsValid)) addIssue(issues, ISSUE.UNSUPPORTED_SHAPE, DISPOSITION.BLOCK_GROUP, [d.path], 'legacy group fields do not match the supported Rules shape');
      if (!createdByValid) addIssue(issues, ISSUE.CREATED_BY_NOT_MEMBER, DISPOSITION.BLOCK_GROUP, [evidence(d.path, 'createdBy')], 'createdBy must be a string of 1 to 128 characters');
      if (isV2) {
        const groupShapeValid = hasOnlyFields(d, ['name', 'createdBy', 'schemaVersion', 'createdAt', 'updatedAt'], ['generationId']) &&
          stringFieldWithin(d, 'name', 1, 80) && createdByValid && integerFieldEquals(d, 'schemaVersion', 2) &&
          timestampFieldIsValid(d, 'createdAt') && timestampFieldIsValid(d, 'updatedAt') &&
          (!Object.hasOwn(d.fields, 'generationId') || (stringFieldWithin(d, 'generationId', 32, 32) && validGeneration(gen)));
        if (!groupShapeValid) addIssue(issues, ISSUE.UNSUPPORTED_SHAPE, DISPOSITION.BLOCK_GROUP, [d.path], 'v2 group fields do not match the supported Rules shape');
      }
      if (!reg) addIssue(issues, ISSUE.MISSING_REGISTRY, DISPOSITION.BLOCK_GROUP, [d.path]);
      if (gen === undefined || rgen === undefined) addIssue(issues, ISSUE.MISSING_GENERATION, DISPOSITION.BLOCK_GROUP, [evidence(d.path, 'generationId'), reg && evidence(reg.path, 'generationId')].filter(Boolean));
      const registryTimestampComparison = isV2 && reg && timestampFieldIsValid(reg, 'createdAt') && timestampFieldIsValid(d, 'createdAt') ? compareTimestamps(field(reg, 'createdAt'), field(d, 'createdAt')) : null;
      const registryLinkMismatch = isV2 && reg && (field(reg, 'createdBy') !== createdBy || registryTimestampComparison !== null && registryTimestampComparison !== 0);
      if ((gen !== undefined && !validGeneration(gen)) || (rgen !== undefined && !validGeneration(rgen)) || (reg && field(reg, 'groupId') !== gid) || (gen !== undefined && rgen !== undefined && gen !== rgen) || registryLinkMismatch) addIssue(issues, ISSUE.GENERATION_CONFLICT, DISPOSITION.BLOCK_GROUP, [evidence(d.path, 'generationId'), reg && evidence(reg.path, 'generationId'), ...(registryLinkMismatch ? [evidence(reg.path, 'createdBy'), evidence(reg.path, 'createdAt')] : [])].filter(Boolean));
      if (isV2 && reg) {
        const registryShapeValid = hasOnlyFields(reg, ['groupId', 'createdBy', 'schemaVersion', 'generationId', 'createdAt']) &&
          stringFieldWithin(reg, 'groupId', 1, 128) && stringFieldWithin(reg, 'createdBy', 1, 128) &&
          integerFieldEquals(reg, 'schemaVersion', 2) && stringFieldWithin(reg, 'generationId', 32, 32) && validGeneration(rgen) &&
          timestampFieldIsValid(reg, 'createdAt');
        if (!registryShapeValid) addIssue(issues, ISSUE.UNSUPPORTED_SHAPE, DISPOSITION.BLOCK_GROUP, [reg.path], 'v2 registry does not match the supported Rules shape');
      }
      if (legacyIdsValid) {
        const idCounts = new Map(); for (const id of ids) idCounts.set(id, (idCounts.get(id) || 0) + 1);
        if ([...idCounts.values()].some(count => count > 1)) addIssue(issues, ISSUE.MEMBERSHIP_DUPLICATE, DISPOSITION.BLOCK_GROUP, [evidence(d.path, 'memberIds')], 'memberIds contains duplicate identifiers');
      }
      const memberDocsByUser = new Map(); for (const m of mems) { const uid = field(m, 'userId'); if (validId(uid)) memberDocsByUser.set(uid, (memberDocsByUser.get(uid) || 0) + 1); }
      if (legacyIdsValid) {
        const extraDocs = [...memberDocsByUser].filter(([uid]) => !ids.includes(uid));
        const duplicateDocs = [...memberDocsByUser].filter(([, count]) => count > 1);
        if (extraDocs.length || duplicateDocs.length) addIssue(issues, ISSUE.MEMBERSHIP_EXTRA_DOC, DISPOSITION.BLOCK_GROUP, mems.map(m => evidence(m.path, 'userId')), 'member documents conflict with legacy memberIds');
      }
      if (createdByValid && isLegacy && legacyIdsValid && !ids.includes(createdBy)) addIssue(issues, ISSUE.CREATED_BY_NOT_MEMBER, DISPOSITION.BLOCK_GROUP, [evidence(d.path, 'createdBy'), evidence(d.path, 'memberIds')]);
      const roleByUid = new Map();
      for (const m of mems) {
        const mp = m.path.split('/').slice(1), uid = mp[3], userId = field(m, 'userId'), role = field(m, 'role'), memberGenerationId = field(m, 'groupGenerationId');
        if (!validId(uid) || uid !== userId || field(m, 'groupId') !== gid) addIssue(issues, ISSUE.MEMBER_PATH_MISMATCH, DISPOSITION.BLOCK_GROUP, [evidence(m.path, 'userId'), evidence(m.path, 'groupId')], 'member path identity does not match fields');
        if (!validId(userId)) addIssue(issues, ISSUE.INVALID_USER_ID, DISPOSITION.BLOCK_GROUP, [evidence(m.path, 'userId')]);
        if (!ROLES.has(role)) addIssue(issues, ISSUE.INVALID_ROLE, DISPOSITION.BLOCK_GROUP, [evidence(m.path, 'role')]);
        if (isV2) {
          const memberShapeValid = hasOnlyFields(m, ['userId', 'groupId', 'groupGenerationId', 'displayName', 'role', 'inviteToken', 'joinedAt', 'updatedAt']) &&
            stringFieldWithin(m, 'userId', 1, 128) && stringFieldWithin(m, 'groupId', 1, 128) &&
            stringFieldWithin(m, 'groupGenerationId', 32, 32) && validGeneration(memberGenerationId) &&
            stringFieldWithin(m, 'displayName', 1, 60) && stringFieldWithin(m, 'role', 1, 16) && ROLES.has(role) &&
            stringFieldWithin(m, 'inviteToken', 0, 64) && timestampFieldIsValid(m, 'joinedAt') && timestampFieldIsValid(m, 'updatedAt');
          if (!memberShapeValid) addIssue(issues, ISSUE.UNSUPPORTED_SHAPE, DISPOSITION.BLOCK_GROUP, [m.path], 'v2 member fields do not match the supported Rules shape');
          if (validGeneration(gen) && compareTimestamps(field(m, 'joinedAt'), field(d, 'createdAt')) === -1) addIssue(issues, ISSUE.INVALID_MEMBER_TIMESTAMP, DISPOSITION.BLOCK_GROUP, [evidence(m.path, 'joinedAt'), evidence(d.path, 'createdAt')], 'member joinedAt predates group creation');
          if (!validGeneration(memberGenerationId) || memberGenerationId !== gen) addIssue(issues, ISSUE.GENERATION_CONFLICT, DISPOSITION.BLOCK_GROUP, [evidence(m.path, 'groupGenerationId'), evidence(d.path, 'generationId')], 'v2 member must match the parent generation');
        }
        if (validId(userId)) { if (!roleByUid.has(userId)) roleByUid.set(userId, new Set()); roleByUid.get(userId).add(role); }
      }
      for (const [uid, roles] of roleByUid) if (roles.size > 1) addIssue(issues, ISSUE.ROLE_CONFLICT, DISPOSITION.BLOCK_GROUP, mems.filter(m => field(m, 'userId') === uid).map(m => evidence(m.path, 'role')));
      const owners = [...roleByUid].filter(([, rs]) => rs.has('OWNER')).map(([uid]) => uid);
      const legacyOwnerSupported = isLegacy && legacyIdsValid && createdByValid && ids.includes(createdBy) && !roleByUid.has(createdBy);
      if (owners.length !== 1 && !(legacyOwnerSupported && owners.length === 0)) addIssue(issues, owners.length ? ISSUE.OWNER_CONFLICT : ISSUE.MISSING_OWNER, DISPOSITION.BLOCK_GROUP, [d.path], 'exactly one owner is required or supported by legacy createdBy/memberIds');
      if (owners.length === 1 && owners[0] !== createdBy) addIssue(issues, ISSUE.OWNER_CONFLICT, DISPOSITION.BLOCK_GROUP, [d.path], 'owner must equal createdBy');
      const blocked = issues.some(x => x.disposition === DISPOSITION.BLOCK_GROUP);
      const rec = { _groupId: gid, path: reportPath(d.path), groupId: opaque(gid, 'group'), schema: isV2 ? 'v2' : isLegacy ? (gen || rgen ? 'generation-tagged' : 'legacy') : 'unsupported', fieldKeys: Object.keys(d.fields).map(safeFieldName), fields: publicFields(d), memberCounts: { legacyIds: legacyIdsValid ? ids.length : null, memberDocs: mems.length }, issueCodes: [...new Set(issues.map(x => x.code))].sort(), issues: issues.map(x => ({ ...x, evidence: x.evidence.map(reportPath) })).sort((a, b) => stableJson(a).localeCompare(stableJson(b))), disposition: blocked ? DISPOSITION.BLOCK_GROUP : DISPOSITION.PRESERVE_UNTOUCHED, classification: 'TENTATIVE', tentative: true, execution: 'NO_EXECUTION' };
      records.push(rec); groupRecordsById.set(gid, rec); continue;
    }
    if (root === 'groups_id_registry' && parts.length === 2 && !ix.groups.has(parts[1])) addIssue(issues, ISSUE.REGISTRY_ORPHAN, DISPOSITION.QUARANTINE, [d.path]);
    if (root === 'outings' && parts.length === 2) {
      const pathIdValid = validId(parts[1]), shapeValid = validOutingShape(d), groupId = field(d, 'groupId');
      const groupExists = ix.groups.has(groupId);
      const relationValid = groupExists
        ? isCurrentGroupContentOwner(d, ix, groupRecordsById)
        : isPersonalOutingScope(groupId) || hasEmptyGroupOutingRsvpState(d);
      if (!pathIdValid || !shapeValid) addIssue(issues, ISSUE.INVALID_OUTING, DISPOSITION.QUARANTINE, [evidence(d.path)], 'outing path or fields do not match the Rules contract');
      if (pathIdValid && shapeValid && !relationValid) addIssue(issues, ISSUE.OUTING_CONFLICT, DISPOSITION.QUARANTINE, [evidence(d.path, 'groupId'), evidence(d.path, 'groupGenerationId'), evidence(d.path, 'ownerId')], 'outing does not belong to the current group generation or allowed empty/personal scope');
    }
    if (root === 'outings' && parts.length === 4 && parts[2] === 'rsvps') {
      const outingPath = `/outings/${parts[1]}`, uid = parts[3], outing = ix.docs.get(outingPath);
      const shapeValid = validRsvpShape(d);
      if (!outing) addIssue(issues, ISSUE.ORPHAN_RSVP, DISPOSITION.QUARANTINE, [d.path]);
      if (!validId(parts[1]) || !validId(uid) || field(d, 'userId') !== uid || field(d, 'outingId') !== parts[1]) {
        addIssue(issues, ISSUE.RSV_PATH_MISMATCH, DISPOSITION.QUARANTINE, [evidence(d.path, 'outingId'), evidence(d.path, 'userId')]);
      }
      if (!shapeValid) addIssue(issues, ISSUE.INVALID_RSVP, DISPOSITION.QUARANTINE, [evidence(d.path)], 'RSVP fields do not match the exact Rules shape');
      if (outing) {
        const groupId = field(d, 'groupId'), generation = field(d, 'groupGenerationId');
        const linksMatch = groupId === field(outing, 'groupId') && generation === field(outing, 'groupGenerationId');
        const currentOuting = isCurrentGroupOutingForRsvp(outing, ix, groupRecordsById);
        const currentMember = isCurrentGroupMemberForRsvp(groupId, uid, generation, ix, groupRecordsById);
        if (!linksMatch || !currentOuting || !currentMember) addIssue(issues, ISSUE.RSVP_CONFLICT, DISPOSITION.QUARANTINE, [d.path, outingPath], 'RSVP is not linked to a current outing generation and member');
      }
    }
    const disposition = issues.length ? DISPOSITION.QUARANTINE : (known ? DISPOSITION.PRESERVE_UNTOUCHED : DISPOSITION.QUARANTINE); records.push({ path: reportPath(d.path), fieldKeys: Object.keys(d.fields).map(safeFieldName), fields: publicFields(d), issueCodes: [...new Set(issues.map(x => x.code))].sort(), issues: issues.map(x => ({ ...x, evidence: x.evidence.map(reportPath) })).sort((a, b) => stableJson(a).localeCompare(b)), disposition, tentative: true, execution: 'NO_EXECUTION' }); globalIssues.push(...issues);
  }
  for (const [gid, reg] of ix.registries) if (!ix.groups.has(gid)) { globalIssues.push({ code: ISSUE.REGISTRY_ORPHAN, disposition: DISPOSITION.QUARANTINE, evidence: [reportPath(reg.path)] }); globalIncomplete = true; }
  if (globalIncomplete) globalIssues.push({ code: ISSUE.INCOMPLETE_REPORT, disposition: DISPOSITION.BLOCK_GROUP, evidence: [], detail: 'unattached unknown descendants prevent complete group attribution' });
  for (const r of records) { delete r._groupId; }
  const report = { formatVersion: 2, toolVersion: TOOL_VERSION, mode: 'offline-read-only', sourceDigest: snapshot.digest, documentCount: snapshot.documents.length, documents: records.sort((a, b) => a.path.localeCompare(b.path)), issueCodes: [...new Set([...records.flatMap(r => r.issueCodes), ...globalIssues.map(x => x.code)])].sort(), redaction: { untrustedIdentifiers: 'opaque-hash', untrustedFieldNames: 'opaque-hash', rawValues: 'never emitted', safeSchemaKeys: [...SAFE_FIELDS].sort() }, complete: !globalIncomplete, execution: 'NO_EXECUTION' }; report.reportDigest = sha256(stableJson(report)); return report;
}
function plan(snapshotInput) { const snapshot = parseSnapshot(snapshotInput), inv = inventory(snapshot); const groups = inv.documents.filter(r => r.groupId).map(r => ({ groupId: r.groupId, classification: 'TENTATIVE', tentative: true, execution: 'NO_EXECUTION', disposition: inv.complete ? r.disposition : DISPOSITION.BLOCK_GROUP, issueCodes: r.issueCodes })).sort((a, b) => a.groupId.localeCompare(b.groupId)); const output = { formatVersion: 2, toolVersion: TOOL_VERSION, mode: 'analysis-only-unresolved', executable: false, sourceDigest: snapshot.digest, inventoryDigest: inv.reportDigest, groups, operations: [], conflicts: inv.documents.filter(r => r.issues.length).map(r => ({ path: r.path, issueCodes: r.issueCodes, disposition: r.disposition })), preconditions: { sourceDigest: snapshot.digest, noDeletes: true, noNetwork: true, noFirebaseAdminSdk: true, analysisOnly: true, operationsAreEmpty: true }, limitations: ['No mutation operation is emitted.', 'Every group is tentative and marked NO_EXECUTION.', 'Opaque hashes prevent identifiers, field names, path segments, and values from appearing in reports.', 'Node descriptor checks reduce but cannot eliminate TOCTOU races; this tool makes no race-proof security claim.'] }; output.planDigest = sha256(stableJson(output)); return output; }
function readPlanFile(input) {
  if (!path.isAbsolute(input)) fail(ISSUE.INVALID_PATH, 'plan path must be absolute');
  let fd; try { fd = fs.openSync(input, fs.constants.O_RDONLY | fs.constants.O_NOFOLLOW); } catch { fail(ISSUE.INVALID_PATH, 'plan path is unavailable or symlinked'); }
  try {
    const opened = fs.fstatSync(fd); const named = fs.lstatSync(input);
    if (!opened.isFile() || named.isSymbolicLink() || opened.dev !== named.dev || opened.ino !== named.ino) fail(ISSUE.INVALID_PATH, 'plan changed or is not a regular file');
    if (opened.size > LIMITS.planBytes) fail(ISSUE.PLAN_TOO_LARGE, 'plan exceeds byte limit');
    let raw; try { raw = JSON.parse(fs.readFileSync(fd, 'utf8')); } catch { fail(ISSUE.INVALID_PLAN, 'plan is not valid JSON'); }
    if (!isObject(raw) || Array.isArray(raw)) fail(ISSUE.INVALID_PLAN, 'plan must be a JSON object');
    return raw;
  } finally { fs.closeSync(fd); }
}
function verifyPlan(snapshotInput, planInput) {
  const supplied = typeof planInput === 'string' ? readPlanFile(planInput) : planInput;
  if (!isObject(supplied) || Array.isArray(supplied)) fail(ISSUE.INVALID_PLAN, 'plan must be a JSON object');
  if (supplied.executable !== false) fail(ISSUE.PLAN_EXECUTABLE, 'plan must explicitly be non-executable');
  if (!Array.isArray(supplied.operations)) fail(ISSUE.INVALID_PLAN, 'plan operations must be an array');
  if (supplied.operations.length !== 0) fail(ISSUE.PLAN_OPERATIONS, 'plan contains operations');
  const recomputed = plan(snapshotInput);
  if (stableJson(supplied) !== stableJson(recomputed)) fail(ISSUE.PLAN_MISMATCH, 'plan does not exactly match recomputation from supplied snapshot');
  const report = {
    formatVersion: 1,
    toolVersion: TOOL_VERSION,
    mode: 'offline-integrity-only',
    verified: true,
    integrityOnly: true,
    readinessEvaluated: false,
    approvalGranted: false,
    recomputedPlanDigest: recomputed.planDigest,
    sourceDigest: recomputed.sourceDigest,
    statement: 'This verifies analysis-plan integrity only; it does not verify migration readiness or grant approval. Recomputation is not authentication or provenance.',
    execution: 'NO_EXECUTION'
  };
  report.reportDigest = sha256(stableJson(report));
  return Object.freeze(report);
}
function parseCli(argv) {
  const mode = argv[0];
  if (!['inventory', 'plan', 'verify-plan'].includes(mode)) fail(ISSUE.CLI_CONTRACT, 'unsupported command');
  const allowed = mode === 'verify-plan' ? new Set(['--input', '--plan', '--output']) : new Set(['--input', '--output']);
  const values = {};
  for (let i = 1; i < argv.length; i += 2) {
    const flag = argv[i];
    if (!allowed.has(flag) || !argv[i + 1] || argv[i + 1].startsWith('--') || values[flag]) fail(ISSUE.CLI_CONTRACT, 'expected each option exactly once with a value');
    values[flag] = argv[i + 1];
  }
  for (const flag of allowed) if (!values[flag]) fail(ISSUE.CLI_CONTRACT, `missing ${flag}`);
  return { mode, input: values['--input'], plan: values['--plan'], output: values['--output'] };
}
function validateFsPath(file) { if (typeof file !== 'string' || !path.isAbsolute(file) || file.includes('\0')) fail(ISSUE.INVALID_PATH, 'output path must be absolute'); }
function ensurePrivateDirectory(dir) { validateFsPath(dir); let stat; try { stat = fs.lstatSync(dir); } catch (e) { if (e.code !== 'ENOENT') fail(ISSUE.INVALID_PATH, 'output directory unavailable'); const parent = path.dirname(dir); ensurePrivateDirectory(parent); try { fs.mkdirSync(dir, { mode: 0o700 }); } catch { fail(ISSUE.INVALID_PATH, 'output directory could not be created'); } stat = fs.lstatSync(dir); } if (stat.isSymbolicLink() || !stat.isDirectory() || stat.uid !== process.getuid() || (stat.mode & 0o077) !== 0) fail(ISSUE.INVALID_PATH, 'output directory must be an existing private directory'); }
function writeJsonRestricted(file, value, options = {}) { validateFsPath(file); ensurePrivateDirectory(path.dirname(file)); let existing; try { existing = fs.lstatSync(file); } catch (e) { if (e.code !== 'ENOENT') fail(ISSUE.INVALID_PATH, 'output path unavailable'); } if (existing) fail(existing.isSymbolicLink() ? ISSUE.OUTPUT_EXISTS : ISSUE.OUTPUT_EXISTS, 'refusing to overwrite existing output'); if (options.input && path.resolve(options.input) === path.resolve(file)) fail(ISSUE.INVALID_PATH, 'input and output must differ'); let fd; try { fd = fs.openSync(file, fs.constants.O_WRONLY | fs.constants.O_CREAT | fs.constants.O_EXCL | fs.constants.O_NOFOLLOW, 0o600); fs.writeFileSync(fd, JSON.stringify(value, null, 2) + '\n'); } catch (e) { fail(e.code === 'EEXIST' ? ISSUE.OUTPUT_EXISTS : ISSUE.INVALID_PATH, 'output could not be created safely'); } finally { if (fd !== undefined) try { fs.closeSync(fd); } catch {} } }
function main(argv) { try { const cli = parseCli(argv); const result = cli.mode === 'inventory' ? inventory(cli.input) : cli.mode === 'plan' ? plan(cli.input) : verifyPlan(cli.input, cli.plan); writeJsonRestricted(cli.output, result, { input: cli.input }); console.log(`${cli.mode} wrote report digest=${cli.mode === 'inventory' ? result.reportDigest : cli.mode === 'plan' ? result.planDigest : result.reportDigest}`); } catch (e) { console.error(e && e.code ? `${e.code}: operation failed` : 'operation failed'); process.exitCode = e && e.code === ISSUE.CLI_CONTRACT ? 2 : 1; } }
if (require.main === module) main(process.argv.slice(2));
module.exports = { TOOL_VERSION, ISSUE, DISPOSITION, canonicalPath, typed, parseSnapshot, inventory, plan, verifyPlan, parseCli, stableJson, sha256, writeJsonRestricted };
