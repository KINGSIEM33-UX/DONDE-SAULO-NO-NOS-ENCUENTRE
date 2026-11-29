#!/usr/bin/env node
'use strict';

const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');

const TOOL_VERSION = '0.2.0-offline-analysis';
const ISSUE = Object.freeze({
  INVALID_PATH: 'INVALID_PATH', INVALID_SNAPSHOT_SHAPE: 'INVALID_SNAPSHOT_SHAPE', INVALID_TYPED_VALUE: 'INVALID_TYPED_VALUE',
  INPUT_TOO_LARGE: 'INPUT_TOO_LARGE', NESTING_LIMIT: 'NESTING_LIMIT', VALUE_SIZE_LIMIT: 'VALUE_SIZE_LIMIT',
  UNKNOWN_DESCENDANT: 'UNKNOWN_DESCENDANT', MISSING_REGISTRY: 'MISSING_REGISTRY', REGISTRY_ORPHAN: 'REGISTRY_ORPHAN',
  GENERATION_CONFLICT: 'GENERATION_CONFLICT', CREATED_BY_NOT_MEMBER: 'CREATED_BY_NOT_MEMBER', OWNER_CONFLICT: 'OWNER_CONFLICT',
  MISSING_OWNER: 'MISSING_OWNER', ROLE_CONFLICT: 'ROLE_CONFLICT', MEMBER_PATH_MISMATCH: 'MEMBER_PATH_MISMATCH',
  INVALID_ROLE: 'INVALID_ROLE', INVALID_GROUP_ID: 'INVALID_GROUP_ID', INVALID_USER_ID: 'INVALID_USER_ID',
  RSV_PATH_MISMATCH: 'RSVP_PATH_MISMATCH', ORPHAN_RSVP: 'ORPHAN_RSVP', RSVP_CONFLICT: 'RSVP_CONFLICT',
  INVALID_RSVP: 'INVALID_RSVP', UNSUPPORTED_SHAPE: 'UNSUPPORTED_SHAPE', MISSING_GENERATION: 'MISSING_GENERATION',
  MEMBERSHIP_DUPLICATE: 'MEMBERSHIP_DUPLICATE', MEMBERSHIP_MISSING_DOC: 'MEMBERSHIP_MISSING_DOC', MEMBERSHIP_EXTRA_DOC: 'MEMBERSHIP_EXTRA_DOC',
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
function validId(x) { return typeof x === 'string' && /^[A-Za-z0-9][A-Za-z0-9_.:-]{2,127}$/.test(x); }
function validGeneration(x) { return typeof x === 'string' && /^[a-f0-9]{32}$/.test(x); }
function validIntegerString(x) { return typeof x === 'string' && /^(?:0|-?[1-9][0-9]*)$/.test(x); }
function validTimestamp(x) { return typeof x === 'string' && /^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d+)?(?:Z|[+-]\d\d:\d\d)$/.test(x) && !Number.isNaN(Date.parse(x)); }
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
  const snapshot = parseSnapshot(snapshotInput), ix = indexSnapshot(snapshot), records = [], globalIssues = []; let globalIncomplete = false;
  for (const d of snapshot.documents) {
    const parts = d.path.split('/').slice(1), root = parts[0], issues = [], known = isKnownShape(parts);
    if (!known) { addIssue(issues, ISSUE.UNKNOWN_DESCENDANT, DISPOSITION.QUARANTINE, [d.path], 'undeclared descendant quarantined'); const parentGroup = root === 'groups' && parts.length > 1 ? parts[1] : null; if (parentGroup && ix.groups.has(parentGroup)) { const g = records.find(r => r._groupId === parentGroup); if (g) { g.issueCodes.push(ISSUE.UNKNOWN_DESCENDANT); g.issues.push({ code: ISSUE.UNKNOWN_DESCENDANT, disposition: DISPOSITION.BLOCK_GROUP, evidence: [reportPath(d.path)], detail: 'unknown descendant blocks group' }); g.disposition = DISPOSITION.BLOCK_GROUP; g.classification = 'INCOMPLETE'; } } else globalIncomplete = true; }
    if (root === 'groups' && parts.length === 2) {
      const gid = parts[1], reg = ix.registries.get(gid), mems = ix.members.get(gid) || [], ids = field(d, 'memberIds'), gen = field(d, 'generationId'), rgen = reg && field(reg, 'generationId');
      if (!validId(gid) || (field(d, 'groupId') !== undefined && field(d, 'groupId') !== gid)) addIssue(issues, ISSUE.INVALID_GROUP_ID, DISPOSITION.BLOCK_GROUP, [evidence(d.path, 'groupId')], 'group identity is invalid or missing');
      if (!Array.isArray(ids) || ids.some(x => !validId(x))) addIssue(issues, ISSUE.UNSUPPORTED_SHAPE, DISPOSITION.BLOCK_GROUP, [evidence(d.path, 'memberIds')], 'memberIds must contain valid identifiers');
      if (!reg) addIssue(issues, ISSUE.MISSING_REGISTRY, DISPOSITION.BLOCK_GROUP, [d.path]);
      if (gen === undefined || rgen === undefined) addIssue(issues, ISSUE.MISSING_GENERATION, DISPOSITION.BLOCK_GROUP, [evidence(d.path, 'generationId'), reg && evidence(reg.path, 'generationId')].filter(Boolean));
      if ((gen !== undefined && !validGeneration(gen)) || (rgen !== undefined && !validGeneration(rgen)) || (reg && field(reg, 'groupId') !== gid) || (gen !== undefined && rgen !== undefined && gen !== rgen)) addIssue(issues, ISSUE.GENERATION_CONFLICT, DISPOSITION.BLOCK_GROUP, [evidence(d.path, 'generationId'), reg && evidence(reg.path, 'generationId')].filter(Boolean));
      if (Array.isArray(ids)) {
        const idCounts = new Map(); for (const id of ids) idCounts.set(id, (idCounts.get(id) || 0) + 1);
        const duplicateIds = [...idCounts].filter(([, count]) => count > 1).map(([id]) => id);
        if (duplicateIds.length) addIssue(issues, ISSUE.MEMBERSHIP_DUPLICATE, DISPOSITION.BLOCK_GROUP, [evidence(d.path, 'memberIds')], 'memberIds contains duplicate identifiers');
      }
      const memberDocsByUser = new Map(); for (const m of mems) { const uid = field(m, 'userId'); if (validId(uid)) memberDocsByUser.set(uid, (memberDocsByUser.get(uid) || 0) + 1); }
      if (Array.isArray(ids)) {
        const missingDocs = ids.filter(id => !memberDocsByUser.has(id));
        const extraDocs = [...memberDocsByUser].filter(([uid]) => !ids.includes(uid)).map(([uid]) => uid);
        const duplicateDocs = [...memberDocsByUser].filter(([, count]) => count > 1).map(([uid]) => uid);
        if (missingDocs.length) addIssue(issues, ISSUE.MEMBERSHIP_MISSING_DOC, DISPOSITION.BLOCK_GROUP, [evidence(d.path, 'memberIds')], 'memberIds has no corresponding member document');
        if (extraDocs.length || duplicateDocs.length) addIssue(issues, ISSUE.MEMBERSHIP_EXTRA_DOC, DISPOSITION.BLOCK_GROUP, mems.map(m => evidence(m.path, 'userId')), 'member documents do not match memberIds exactly');
      }
      const createdBy = field(d, 'createdBy'); if (!validId(createdBy)) addIssue(issues, ISSUE.CREATED_BY_NOT_MEMBER, DISPOSITION.BLOCK_GROUP, [evidence(d.path, 'createdBy')], 'createdBy is missing or invalid');
      if (validId(createdBy) && Array.isArray(ids) && !ids.includes(createdBy) && !mems.some(m => field(m, 'userId') === createdBy)) addIssue(issues, ISSUE.CREATED_BY_NOT_MEMBER, DISPOSITION.BLOCK_GROUP, [evidence(d.path, 'createdBy'), evidence(d.path, 'memberIds')]);
      const roleByUid = new Map(); for (const m of mems) { const mp = m.path.split('/').slice(1), uid = mp[3], userId = field(m, 'userId'), role = field(m, 'role'); if (!validId(uid) || uid !== userId || field(m, 'groupId') !== gid) addIssue(issues, ISSUE.MEMBER_PATH_MISMATCH, DISPOSITION.BLOCK_GROUP, [evidence(m.path, 'userId'), evidence(m.path, 'groupId')], 'member path identity does not match fields'); if (!validId(userId)) addIssue(issues, ISSUE.INVALID_USER_ID, DISPOSITION.BLOCK_GROUP, [evidence(m.path, 'userId')]); if (!ROLES.has(role)) addIssue(issues, ISSUE.INVALID_ROLE, DISPOSITION.BLOCK_GROUP, [evidence(m.path, 'role')]); if (validId(userId)) { if (!roleByUid.has(userId)) roleByUid.set(userId, new Set()); roleByUid.get(userId).add(role); } }
      for (const [uid, roles] of roleByUid) if (roles.size > 1) addIssue(issues, ISSUE.ROLE_CONFLICT, DISPOSITION.BLOCK_GROUP, mems.filter(m => field(m, 'userId') === uid).map(m => evidence(m.path, 'role')));
      const owners = [...roleByUid].filter(([, rs]) => rs.has('OWNER')).map(([uid]) => uid); if (owners.length !== 1) addIssue(issues, owners.length ? ISSUE.OWNER_CONFLICT : ISSUE.MISSING_OWNER, DISPOSITION.BLOCK_GROUP, [d.path], 'exactly one owner is required'); if (owners.length === 1 && owners[0] !== createdBy) addIssue(issues, ISSUE.OWNER_CONFLICT, DISPOSITION.BLOCK_GROUP, [d.path], 'owner must equal createdBy');
      const blocked = issues.some(x => x.disposition === DISPOSITION.BLOCK_GROUP); const rec = { _groupId: gid, path: reportPath(d.path), groupId: opaque(gid, 'group'), schema: gen || rgen ? 'generation-tagged' : 'legacy', fieldKeys: Object.keys(d.fields).map(safeFieldName), fields: publicFields(d), memberCounts: { legacyIds: Array.isArray(ids) ? ids.length : null, memberDocs: mems.length }, issueCodes: [...new Set(issues.map(x => x.code))].sort(), issues: issues.map(x => ({ ...x, evidence: x.evidence.map(reportPath) })).sort((a, b) => stableJson(a).localeCompare(stableJson(b))), disposition: blocked ? DISPOSITION.BLOCK_GROUP : DISPOSITION.PRESERVE_UNTOUCHED, classification: 'TENTATIVE', tentative: true, execution: 'NO_EXECUTION' }; records.push(rec); continue;
    }
    if (root === 'groups_id_registry' && parts.length === 2 && !ix.groups.has(parts[1])) addIssue(issues, ISSUE.REGISTRY_ORPHAN, DISPOSITION.QUARANTINE, [d.path]);
    if (root === 'outings' && parts.length === 4 && parts[2] === 'rsvps') { const outingPath = `/outings/${parts[1]}`, uid = parts[3], outing = ix.docs.get(outingPath), choice = field(d, 'choice'); if (!outing) addIssue(issues, ISSUE.ORPHAN_RSVP, DISPOSITION.QUARANTINE, [d.path]); if (!validId(uid) || field(d, 'userId') !== uid || field(d, 'outingId') !== parts[1]) addIssue(issues, ISSUE.RSV_PATH_MISMATCH, DISPOSITION.QUARANTINE, [evidence(d.path, 'outingId'), evidence(d.path, 'userId')]); if (!validId(field(d, 'groupId')) || !validGeneration(field(d, 'groupGenerationId')) || !RSVP_CHOICES.has(choice)) addIssue(issues, ISSUE.INVALID_RSVP, DISPOSITION.QUARANTINE, [evidence(d.path, 'groupId'), evidence(d.path, 'groupGenerationId'), evidence(d.path, 'choice')], 'required RSVP fields or enum invalid'); if (outing && (field(d, 'groupId') !== field(outing, 'groupId') || field(d, 'groupGenerationId') !== field(outing, 'groupGenerationId'))) addIssue(issues, ISSUE.RSVP_CONFLICT, DISPOSITION.QUARANTINE, [d.path, outingPath]); }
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
