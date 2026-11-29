'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { canonicalPath, parseSnapshot, inventory, plan, ISSUE, writeJsonRestricted } = require('./legacy-migration.js');
const forbiddenDisposition = 'MI' + 'GRATE';

const fixture = path.join(__dirname, 'fixtures', 'adversarial.json');
const clean = { documents: [
  { path: '/groups/clean-group', fields: { groupId: { stringValue: 'clean-group' }, createdBy: { stringValue: 'user_owner' }, memberIds: { arrayValue: { values: [{ stringValue: 'user_owner' }] } }, generationId: { stringValue: 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa' } } },
  { path: '/groups_id_registry/clean-group', fields: { groupId: { stringValue: 'clean-group' }, generationId: { stringValue: 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa' } } },
  { path: '/groups/clean-group/members/user_owner', fields: { groupId: { stringValue: 'clean-group' }, userId: { stringValue: 'user_owner' }, role: { stringValue: 'OWNER' } } }
] };
function privateTempDir() { return fs.mkdtempSync(path.join(os.tmpdir(), 'legacy-migration-')); }
function groupRecord(report, id) { return report.documents.find(x => x.groupId === `[group:${require('node:crypto').createHash('sha256').update(id).digest('hex').slice(0, 16)}]`); }

test('canonical paths reject traversal and normalize only safe absolute paths', () => {
  assert.equal(canonicalPath('/groups/g1'), '/groups/g1');
  for (const p of ['groups/g1', '/groups/../secret', '/groups//g1', '/groups/g1/', '/groups/a\\b']) assert.throws(() => canonicalPath(p), /INVALID_PATH/);
});

test('clean synthetic group is tentative, no-execution, and not migration-dispositioned', () => {
  const report = inventory(clean); const group = groupRecord(report, 'clean-group');
  assert.equal(group.disposition, 'PRESERVE_UNTOUCHED'); assert.equal(group.classification, 'TENTATIVE'); assert.equal(group.execution, 'NO_EXECUTION');
  assert.equal(group.issueCodes.length, 0); assert.equal(report.complete, true); assert.equal(JSON.stringify(report).includes(forbiddenDisposition), false);
  const p = plan(clean); assert.deepEqual(p.operations, []); assert.ok(p.groups.every(g => g.tentative && g.execution === 'NO_EXECUTION')); assert.equal(JSON.stringify(p).includes(forbiddenDisposition), false);
});

test('inventory is byte-stable and does not expose invite tokens, private content, or raw identifiers', () => {
  const a = inventory(fixture); assert.deepEqual(a, inventory(fixture)); const serialized = JSON.stringify(a);
  for (const secret of ['INV-secret-token', 'private synthetic text', 'legacy-good', 'user_owner']) assert.equal(serialized.includes(secret), false);
  assert.ok(a.issueCodes.includes(ISSUE.MISSING_REGISTRY)); assert.ok(a.issueCodes.includes(ISSUE.ORPHAN_RSVP)); assert.ok(a.issueCodes.includes(ISSUE.UNKNOWN_DESCENDANT));
});

test('untrusted field names are opaque and nested raw values never appear', () => {
  const report = inventory({ documents: [{ path: '/groups_id_registry/g', fields: { harmless: { mapValue: { fields: { innocent: { stringValue: 'nested-secret-value' }, token: { stringValue: 'raw-token' } } } }, values: { arrayValue: { values: [{ stringValue: 'private-array-value' }] } } } }] });
  const serialized = JSON.stringify(report); for (const secret of ['nested-secret-value', 'raw-token', 'private-array-value', 'harmless', 'innocent']) assert.equal(serialized.includes(secret), false);
  const fields = report.documents[0].fields; assert.equal(Object.keys(fields).some(k => k.startsWith('[field:')), true);
});

test('invite identifiers are opaque in records and evidence', () => {
  const report = inventory({ documents: [{ path: '/group_invites/INV-secret-token', fields: { token: { stringValue: 'INV-secret-token' }, groupId: { stringValue: 'g' } } }] });
  const serialized = JSON.stringify(report); assert.equal(serialized.includes('INV-secret-token'), false); assert.match(report.documents[0].path, /^\/group_invites\/\[id:[a-f0-9]{16}\]$/);
});

test('missing generation, owner, invalid child evidence, and unknown descendants block groups', () => {
  const report = inventory({ documents: [
    { path: '/groups/g', fields: { createdBy: { stringValue: 'user_owner' }, memberIds: { arrayValue: { values: [{ stringValue: 'user_owner' }] } } } },
    { path: '/groups_id_registry/g', fields: { groupId: { stringValue: 'g' } } },
    { path: '/groups/g/members/user_owner', fields: { groupId: { stringValue: 'g' }, userId: { stringValue: 'other_user' }, role: { stringValue: 'INVALID' } } },
    { path: '/groups/g/unknown/item', fields: {} }
  ] });
  const group = groupRecord(report, 'g'); assert.equal(group.disposition, 'BLOCK_GROUP'); assert.equal(group.classification, 'INCOMPLETE'); assert.equal(group.tentative, true);
  assert.ok(group.issueCodes.includes(ISSUE.MISSING_GENERATION)); assert.ok(group.issueCodes.includes(ISSUE.MEMBER_PATH_MISMATCH)); assert.ok(group.issueCodes.includes(ISSUE.UNKNOWN_DESCENDANT));
});

test('malformed registry, group IDs, roles, and exact member path all fail closed', () => {
  const report = inventory({ documents: [
    { path: '/groups/blocked-conflict', fields: { groupId: { stringValue: 'other' }, createdBy: { stringValue: 'user_owner' }, memberIds: { arrayValue: { values: [{ stringValue: 'user_owner' }] } }, generationId: { stringValue: 'not-generation' } } },
    { path: '/groups_id_registry/blocked-conflict', fields: { groupId: { stringValue: 'other' }, generationId: { stringValue: 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa' } } },
    { path: '/groups/blocked-conflict/members/user_owner', fields: { groupId: { stringValue: 'blocked-conflict' }, userId: { stringValue: 'user_owner' }, role: { stringValue: 'INVALID' } } }
  ] });
  const group = groupRecord(report, 'blocked-conflict'); assert.equal(group.disposition, 'BLOCK_GROUP'); assert.ok(group.issueCodes.includes(ISSUE.GENERATION_CONFLICT)); assert.ok(group.issueCodes.includes(ISSUE.INVALID_ROLE));
});

test('typed numeric, timestamp, bytes, reference, geo, and integer precision validation is strict', () => {
  const huge = '900719925474099312345678901234567890';
  const parsed = parseSnapshot({ documents: [{ path: '/groups/g', fields: { n: { integerValue: huge } } }] }); assert.equal(parsed.documents[0].fields.n.integerValue, huge);
  for (const value of [{ integerValue: '01' }, { timestampValue: 'not-time' }, { bytesValue: '%%%=' }, { referenceValue: 'not/ref' }, { geoPointValue: { latitude: 91, longitude: 0 } }]) assert.throws(() => parseSnapshot({ documents: [{ path: '/groups/g', fields: { x: value } }] }), /INVALID_TYPED_VALUE/);
});

test('double values require canonical decimal/scientific spelling and reject non-finite lexical forms', () => {
  for (const value of ['', ' ', '\t', '0x10', 'NaN', 'Infinity', '-Infinity', '01', '+1']) {
    assert.throws(() => parseSnapshot({ documents: [{ path: '/groups/g', fields: { x: { doubleValue: value } } }] }), /INVALID_TYPED_VALUE/);
  }
  for (const value of ['0', '-0', '1.25', '-12.5e+3', '6E-2']) {
    assert.doesNotThrow(() => parseSnapshot({ documents: [{ path: '/groups/g', fields: { x: { doubleValue: value } } }] }));
  }
});

test('nested typed values reject schema-extra keys and unsafe references', () => {
  const invalid = [
    { geoPointValue: { latitude: 0, longitude: 0, extra: 1 } },
    { arrayValue: { values: [], extra: true } },
    { mapValue: { fields: {}, extra: true } },
    { referenceValue: '/groups/a/../b/c' },
    { referenceValue: '/groups/a\\members/b' },
    { referenceValue: '/groups/a/\u0001/b' },
    { referenceValue: '/groups//members/b' }
  ];
  for (const value of invalid) assert.throws(() => parseSnapshot({ documents: [{ path: '/groups/g', fields: { x: value } }] }), /INVALID_TYPED_VALUE/);
});

test('membership duplicate, missing, and extra member documents block the group', () => {
  const report = inventory({ documents: [
    { path: '/groups/membership-check', fields: { createdBy: { stringValue: 'user_owner' }, memberIds: { arrayValue: { values: [{ stringValue: 'user_owner' }, { stringValue: 'user_owner' }, { stringValue: 'user_missing' }] } }, generationId: { stringValue: 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa' } } },
    { path: '/groups_id_registry/membership-check', fields: { groupId: { stringValue: 'membership-check' }, generationId: { stringValue: 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa' } } },
    { path: '/groups/membership-check/members/user_owner', fields: { groupId: { stringValue: 'membership-check' }, userId: { stringValue: 'user_owner' }, role: { stringValue: 'OWNER' } } },
    { path: '/groups/membership-check/members/user_extra', fields: { groupId: { stringValue: 'membership-check' }, userId: { stringValue: 'user_extra' }, role: { stringValue: 'MEMBER' } } }
  ] });
  const group = groupRecord(report, 'membership-check');
  assert.equal(group.disposition, 'BLOCK_GROUP');
  assert.ok(group.issueCodes.includes(ISSUE.MEMBERSHIP_DUPLICATE));
  assert.ok(group.issueCodes.includes(ISSUE.MEMBERSHIP_MISSING_DOC));
  assert.ok(group.issueCodes.includes(ISSUE.MEMBERSHIP_EXTRA_DOC));
});

test('parser enforces controlled input, nesting, and value-size limits', () => {
  assert.throws(() => parseSnapshot({ documents: Array.from({ length: 100001 }, (_, i) => ({ path: `/groups/g${i}`, fields: {} })) }), /INPUT_TOO_LARGE/);
  let nested = { stringValue: 'x' }; for (let i = 0; i < 65; i++) nested = { arrayValue: { values: [nested] } };
  assert.throws(() => parseSnapshot({ documents: [{ path: '/groups/g', fields: { x: nested } }] }), /NESTING_LIMIT/);
  assert.throws(() => parseSnapshot({ documents: [{ path: '/groups/g', fields: { x: { stringValue: 'x'.repeat(1024 * 1024 + 1) } } }] }), /VALUE_SIZE_LIMIT/);
});

test('RSVP required fields, enum, relationships, and orphan references quarantine', () => {
  const report = inventory({ documents: [{ path: '/outings/o/rsvps/u', fields: { outingId: { stringValue: 'wrong' }, userId: { stringValue: 'other' }, choice: { stringValue: 'MAYBE' } } }] });
  const rsvp = report.documents[0]; assert.equal(rsvp.disposition, 'QUARANTINE'); assert.ok(rsvp.issueCodes.includes(ISSUE.ORPHAN_RSVP)); assert.ok(rsvp.issueCodes.includes(ISSUE.RSV_PATH_MISMATCH)); assert.ok(rsvp.issueCodes.includes(ISSUE.INVALID_RSVP));
});

test('unknown descendants under a group block it; unattached unknown roots make the report incomplete and block all groups', () => {
  const report = inventory({ documents: [...clean.documents, { path: '/groups/clean-group/private/token/deeper', fields: {} }, { path: '/untrusted-root/a/b', fields: {} }] });
  assert.equal(report.complete, false); assert.ok(report.issueCodes.includes(ISSUE.INCOMPLETE_REPORT)); assert.equal(groupRecord(report, 'clean-group').disposition, 'BLOCK_GROUP'); assert.equal(plan({ documents: [...clean.documents, { path: '/untrusted-root/a/b', fields: {} }] }).groups[0].disposition, 'BLOCK_GROUP');
});

test('parser refuses ambiguous/untyped shapes without echoing malformed input', () => {
  assert.throws(() => parseSnapshot({ documents: [{ path: '/groups/g', fields: { name: 'plain secret string' } }] }), /INVALID_TYPED_VALUE/);
  assert.throws(() => parseSnapshot({ documents: [{ path: '/groups/g', fields: { a: { stringValue: 'x' }, a2: { vectorValue: [] } } }] }), /INVALID_TYPED_VALUE/);
  assert.throws(() => parseSnapshot({ documents: [{ path: '/groups/g', fields: {} }, { path: '/groups/g', fields: {} }] }), /INVALID_PATH/);
});

test('restricted writer refuses existing parents that are not private, existing outputs, symlinks, and input overwrite', () => {
  const root = privateTempDir(); const publicParent = path.join(root, 'public'); fs.mkdirSync(publicParent, { mode: 0o700 }); fs.chmodSync(publicParent, 0o755);
  assert.throws(() => writeJsonRestricted(path.join(publicParent, 'out.json'), { ok: true }), /INVALID_PATH/);
  const out = path.join(root, 'out.json'); writeJsonRestricted(out, { ok: true }); assert.equal(fs.statSync(out).mode & 0o777, 0o600); assert.throws(() => writeJsonRestricted(out, { changed: true }), /OUTPUT_EXISTS/);
  const target = path.join(root, 'target.json'); fs.writeFileSync(target, 'do-not-touch'); const link = path.join(root, 'link.json'); fs.symlinkSync(target, link);
  assert.throws(() => writeJsonRestricted(link, { changed: true }), /OUTPUT_EXISTS/); assert.throws(() => writeJsonRestricted(target, { changed: true }, { input: target }), /OUTPUT_EXISTS/); assert.equal(fs.readFileSync(target, 'utf8'), 'do-not-touch'); assert.equal(fs.statSync(root).mode & 0o777, 0o700);
});

test('source has no Firebase/Admin SDK, network, mutation, or migration disposition surface', () => {
  const source = fs.readFileSync(path.join(__dirname, 'legacy-migration.js'), 'utf8'); const forbiddenDependencies = new RegExp(['firebase', 'admin'].join('-') + '|@google-cloud/' + 'firestore|fetch\\s*\\(|' + 'http' + 's?:\\/\\/'); const forbiddenMutation = new RegExp('apply-emulator|confirm-emulator-write|firestore\\.(set|update|create|delete)\\s*\\('); assert.doesNotMatch(source, forbiddenDependencies); assert.doesNotMatch(source, forbiddenMutation); assert.equal(source.includes(forbiddenDisposition), false);
});
