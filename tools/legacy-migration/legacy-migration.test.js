'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { canonicalPath, parseSnapshot, inventory, plan, ISSUE, writeJsonRestricted } = require('./legacy-migration.js');
const forbiddenDisposition = 'MI' + 'GRATE';

const fixture = path.join(__dirname, 'fixtures', 'adversarial.json');
function stringValue(value) { return { stringValue: value }; }
function integerValue(value) { return { integerValue: String(value) }; }
function legacyGroupFields(overrides = {}) {
  return {
    name: stringValue('Legacy group'), inviteCode: stringValue('legacy-code'), createdBy: stringValue('user_owner'),
    memberIds: { arrayValue: { values: [stringValue('user_owner')] } },
    memberNames: { mapValue: { fields: { user_owner: stringValue('Owner') } } },
    createdAt: { timestampValue: '2026-12-08T00:00:00Z' }, updatedAt: { timestampValue: '2026-12-08T00:00:00Z' },
    ...overrides
  };
}
const clean = { documents: [
  { path: '/groups/clean-group', fields: legacyGroupFields({ generationId: stringValue('a'.repeat(32)) }) },
  { path: '/groups_id_registry/clean-group', fields: { groupId: stringValue('clean-group'), generationId: stringValue('a'.repeat(32)) } },
  { path: '/groups/clean-group/members/user_owner', fields: { groupId: stringValue('clean-group'), userId: stringValue('user_owner'), role: stringValue('OWNER') } }
] };
function privateTempDir() { return fs.mkdtempSync(path.join(os.tmpdir(), 'legacy-migration-')); }
function groupRecord(report, id) { return report.documents.find(x => x.groupId === `[group:${require('node:crypto').createHash('sha256').update(id).digest('hex').slice(0, 16)}]`); }
function v2Snapshot({ groupId = 'v2_abcdefghijklmnopqrst', ownerUid = '_', memberGenerationId = 'a'.repeat(32), groupOverrides = {} } = {}) {
  const generationId = 'a'.repeat(32), timestamp = { timestampValue: '2026-12-08T00:00:00Z' };
  return { documents: [
    { path: `/groups/${groupId}`, fields: { name: stringValue('Demo'), createdBy: stringValue(ownerUid), schemaVersion: integerValue(2), generationId: stringValue(generationId), createdAt: timestamp, updatedAt: timestamp, ...groupOverrides } },
    { path: `/groups_id_registry/${groupId}`, fields: { groupId: stringValue(groupId), createdBy: stringValue(ownerUid), schemaVersion: integerValue(2), generationId: stringValue(generationId), createdAt: timestamp } },
    { path: `/groups/${groupId}/members/${ownerUid}`, fields: { userId: stringValue(ownerUid), groupId: stringValue(groupId), groupGenerationId: stringValue(memberGenerationId), displayName: stringValue('Owner'), role: stringValue('OWNER'), inviteToken: stringValue(''), joinedAt: timestamp, updatedAt: timestamp } }
  ] };
}
function currentOutingSnapshot({ outingOverrides = {}, rsvpOverrides = null } = {}) {
  const groupId = 'v2_abcdefghijklmnopqrst', outingId = 'outing_1', uid = '_';
  const timestamp = { timestampValue: '2026-12-08T00:00:00Z' };
  const fields = {
    ownerId: stringValue(uid), groupId: stringValue(groupId), groupGenerationId: stringValue('a'.repeat(32)),
    title: stringValue('Plan'), location: stringValue('Madrid'), meetingPoint: stringValue('Centro'),
    dateIso: stringValue('2026-12-09'), time: stringValue('18:00'), status: stringValue('PLANNED'),
    budgetPerPerson: stringValue('10 €'), kitItems: stringValue(''), additionalInfo: stringValue(''), placePhotoUrl: stringValue(''),
    destLat: { doubleValue: '40.4168' }, destLng: { doubleValue: '-3.7038' },
    meetLat: { integerValue: '40' }, meetLng: { integerValue: '-3' },
    rsvpYesCount: integerValue(0), rsvpMaybeCount: integerValue(0), rsvpNoCount: integerValue(0),
    myRsvp: stringValue('NONE'), albumPhotos: { arrayValue: { values: [] } }, createdAt: timestamp, updatedAt: timestamp
  };
  Object.assign(fields, outingOverrides);
  const snapshot = v2Snapshot();
  snapshot.documents.push({ path: `/outings/${outingId}`, fields });
  if (rsvpOverrides !== null) {
    const rsvpFields = {
      outingId: stringValue(outingId), userId: stringValue(uid), groupId: stringValue(groupId),
      groupGenerationId: stringValue('a'.repeat(32)), choice: stringValue('YES'), createdAt: timestamp, updatedAt: timestamp
    };
    Object.assign(rsvpFields, rsvpOverrides);
    snapshot.documents.push({ path: `/outings/${outingId}/rsvps/${uid}`, fields: rsvpFields });
  }
  return snapshot;
}
function currentLegacyOutingSnapshot({ groupCreatedAt = '2026-12-08T00:00:00Z', outingCreatedAt = '2026-12-09T00:00:00Z' } = {}) {
  const groupId = 'legacy_group', uid = '_', generation = 'a'.repeat(32);
  const groupTimestamp = { timestampValue: groupCreatedAt }, outingTimestamp = { timestampValue: outingCreatedAt };
  const snapshot = currentOutingSnapshot({ rsvpOverrides: {} });
  snapshot.documents[0] = { path: `/groups/${groupId}`, fields: legacyGroupFields({
    createdBy: stringValue(uid), memberIds: { arrayValue: { values: [stringValue(uid)] } },
    memberNames: { mapValue: { fields: { [uid]: stringValue('Owner') } } },
    generationId: stringValue(generation), createdAt: groupTimestamp, updatedAt: groupTimestamp
  }) };
  snapshot.documents[1] = { path: `/groups_id_registry/${groupId}`, fields: { groupId: stringValue(groupId), generationId: stringValue(generation) } };
  snapshot.documents[2] = { path: `/groups/${groupId}/members/${uid}`, fields: {
    userId: stringValue(uid), groupId: stringValue(groupId), groupGenerationId: stringValue(generation),
    displayName: stringValue('Owner'), role: stringValue('OWNER'), inviteToken: stringValue(''),
    joinedAt: groupTimestamp, updatedAt: groupTimestamp
  } };
  const outing = snapshot.documents[3];
  outing.fields.groupId = stringValue(groupId);
  outing.fields.createdAt = outingTimestamp;
  outing.fields.updatedAt = outingTimestamp;
  const rsvp = snapshot.documents[4];
  rsvp.fields.groupId = stringValue(groupId);
  return snapshot;
}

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

test('legacy group documents must satisfy the required Rules fields, types, bounds, and allowlist', () => {
  const cases = [
    { name: 'missing inviteCode', mutate: fields => { delete fields.inviteCode; } },
    { name: 'missing memberNames', mutate: fields => { delete fields.memberNames; } },
    { name: 'invalid createdAt type', mutate: fields => { fields.createdAt = stringValue('not-a-timestamp'); } },
    { name: 'oversized memberNames map', mutate: fields => { fields.memberNames = { mapValue: { fields: Object.fromEntries(Array.from({ length: 51 }, (_, i) => [`member_${i}`, stringValue('Member')])) } }; } },
    { name: 'extra group field', mutate: fields => { fields.unrecognized = stringValue('extra'); } }
  ];
  for (const item of cases) {
    const snapshot = JSON.parse(JSON.stringify(clean)); item.mutate(snapshot.documents[0].fields);
    const group = groupRecord(inventory(snapshot), 'clean-group');
    assert.equal(group.disposition, 'BLOCK_GROUP', item.name);
    assert.ok(group.issueCodes.includes(ISSUE.UNSUPPORTED_SHAPE), `${item.name}: ${group.issueCodes.join(', ')}`);
  }
  const schemaVersionOne = JSON.parse(JSON.stringify(clean)); schemaVersionOne.documents[0].fields.schemaVersion = integerValue(1);
  assert.ok(!groupRecord(inventory(schemaVersionOne), 'clean-group').issueCodes.includes(ISSUE.UNSUPPORTED_SHAPE));
});

test('v2 groups use generation-bound member documents and do not require legacy memberIds', () => {
  const report = inventory(v2Snapshot()), group = groupRecord(report, 'v2_abcdefghijklmnopqrst');
  assert.equal(group.disposition, 'PRESERVE_UNTOUCHED');
  assert.equal(group.schema, 'v2');
  assert.deepEqual(group.memberCounts, { legacyIds: null, memberDocs: 1 });
  assert.deepEqual(group.issueCodes, []);
  assert.equal(report.complete, true);
});

test('v2 inventory rejects legacy memberIds, unsupported schema typing, and invalid v2 IDs', () => {
  const cases = [
    { snapshot: v2Snapshot({ groupOverrides: { memberIds: { arrayValue: { values: [stringValue('_')] } } } }), issue: ISSUE.UNSUPPORTED_SHAPE },
    { snapshot: v2Snapshot({ groupOverrides: { schemaVersion: stringValue('2') } }), issue: ISSUE.UNSUPPORTED_SHAPE },
    { snapshot: v2Snapshot({ groupId: 'v2_too_short' }), issue: ISSUE.INVALID_GROUP_ID }
  ];
  for (const { snapshot, issue } of cases) {
    const report = inventory(snapshot), group = report.documents.find(x => x.groupId);
    assert.equal(group.disposition, 'BLOCK_GROUP');
    assert.ok(group.issueCodes.includes(issue), `expected ${issue}, got ${group.issueCodes.join(', ')}`);
  }
});

test('v2 member generation must exactly match the parent generation', () => {
  const report = inventory(v2Snapshot({ memberGenerationId: 'b'.repeat(32) }));
  const group = groupRecord(report, 'v2_abcdefghijklmnopqrst');
  assert.equal(group.disposition, 'BLOCK_GROUP');
  assert.ok(group.issueCodes.includes(ISSUE.GENERATION_CONFLICT));
});

test('v2 group, registry, and member fields must match the supported Rules shapes', () => {
  const cases = [
    { name: 'missing group timestamp', mutate: snapshot => { delete snapshot.documents[0].fields.createdAt; }, issue: ISSUE.UNSUPPORTED_SHAPE },
    { name: 'extra group field', mutate: snapshot => { snapshot.documents[0].fields.memberIds = { arrayValue: { values: [] } }; }, issue: ISSUE.UNSUPPORTED_SHAPE },
    { name: 'registry schema type', mutate: snapshot => { snapshot.documents[1].fields.schemaVersion = stringValue('2'); }, issue: ISSUE.UNSUPPORTED_SHAPE },
    { name: 'registry creator mismatch', mutate: snapshot => { snapshot.documents[1].fields.createdBy = stringValue('other'); }, issue: ISSUE.GENERATION_CONFLICT },
    { name: 'registry timestamp mismatch below millisecond precision', mutate: snapshot => { snapshot.documents[1].fields.createdAt = { timestampValue: '2026-12-08T00:00:00.000000001Z' }; }, issue: ISSUE.GENERATION_CONFLICT },
    { name: 'missing member joinedAt', mutate: snapshot => { delete snapshot.documents[2].fields.joinedAt; }, issue: ISSUE.UNSUPPORTED_SHAPE },
    { name: 'member joined before group', mutate: snapshot => { snapshot.documents[2].fields.joinedAt = { timestampValue: '2025-12-08T00:00:00Z' }; }, issue: ISSUE.INVALID_MEMBER_TIMESTAMP },
    { name: 'member joined one nanosecond before group', mutate: snapshot => { const timestamp = { timestampValue: '2026-12-08T00:00:00.000000002Z' }; snapshot.documents[0].fields.createdAt = timestamp; snapshot.documents[1].fields.createdAt = timestamp; snapshot.documents[2].fields.joinedAt = { timestampValue: '2026-12-08T00:00:00.000000001Z' }; }, issue: ISSUE.INVALID_MEMBER_TIMESTAMP },
    { name: 'extra member field', mutate: snapshot => { snapshot.documents[2].fields.ownerUid = stringValue('_'); }, issue: ISSUE.UNSUPPORTED_SHAPE }
  ];
  for (const item of cases) {
    const snapshot = v2Snapshot(); item.mutate(snapshot);
    const group = groupRecord(inventory(snapshot), 'v2_abcdefghijklmnopqrst');
    assert.equal(group.disposition, 'BLOCK_GROUP', item.name);
    assert.ok(group.issueCodes.includes(item.issue), `${item.name}: expected ${item.issue}, got ${group.issueCodes.join(', ')}`);
  }
});

test('nanosecond ordering remains correct across a second boundary', () => {
  const before = v2Snapshot();
  const groupTime = { timestampValue: '2026-12-08T00:00:01.000000000Z' };
  before.documents[0].fields.createdAt = groupTime;
  before.documents[1].fields.createdAt = groupTime;
  before.documents[2].fields.joinedAt = { timestampValue: '2026-12-08T00:00:00.999999999Z' };
  const beforeGroup = groupRecord(inventory(before), 'v2_abcdefghijklmnopqrst');
  assert.equal(beforeGroup.disposition, 'BLOCK_GROUP');
  assert.ok(beforeGroup.issueCodes.includes(ISSUE.INVALID_MEMBER_TIMESTAMP));

  const after = v2Snapshot();
  after.documents[0].fields.createdAt = groupTime;
  after.documents[1].fields.createdAt = groupTime;
  after.documents[2].fields.joinedAt = { timestampValue: '2026-12-08T00:00:01.000000001Z' };
  const afterGroup = groupRecord(inventory(after), 'v2_abcdefghijklmnopqrst');
  assert.equal(afterGroup.disposition, 'PRESERVE_UNTOUCHED');
  assert.ok(!afterGroup.issueCodes.includes(ISSUE.INVALID_MEMBER_TIMESTAMP));
});

test('exact current v2 outing and RSVP shapes remain tentative and no-execution', () => {
  const report = inventory(currentOutingSnapshot({ rsvpOverrides: {} }));
  const outing = report.documents.find(x => x.path.startsWith('/outings/') && x.path.split('/').length === 3);
  const rsvp = report.documents.find(x => x.path.startsWith('/outings/') && x.path.split('/').length === 5);
  assert.equal(outing.disposition, 'PRESERVE_UNTOUCHED');
  assert.deepEqual(outing.issueCodes, []);
  assert.equal(rsvp.disposition, 'PRESERVE_UNTOUCHED');
  assert.deepEqual(rsvp.issueCodes, []);
  assert.equal(rsvp.execution, 'NO_EXECUTION');
});

test('RSVP membership follows Rules for a current legacy group with a generation-tagged member doc', () => {
  const report = inventory(currentLegacyOutingSnapshot());
  const outing = report.documents.find(x => x.path.startsWith('/outings/') && x.path.split('/').length === 3);
  const rsvp = report.documents.find(x => x.path.startsWith('/outings/') && x.path.split('/').length === 5);
  assert.equal(outing.disposition, 'PRESERVE_UNTOUCHED');
  assert.deepEqual(outing.issueCodes, []);
  assert.equal(rsvp.disposition, 'PRESERVE_UNTOUCHED');
  assert.deepEqual(rsvp.issueCodes, []);
});

test('RSVP generation linkage does not inherit the outing-create timestamp restriction', () => {
  const report = inventory(currentLegacyOutingSnapshot({ outingCreatedAt: '2025-12-08T00:00:00Z' }));
  const outing = report.documents.find(x => x.path.startsWith('/outings/') && x.path.split('/').length === 3);
  const rsvp = report.documents.find(x => x.path.startsWith('/outings/') && x.path.split('/').length === 5);
  assert.ok(outing.issueCodes.includes(ISSUE.OUTING_CONFLICT));
  assert.equal(rsvp.disposition, 'PRESERVE_UNTOUCHED');
  assert.ok(!rsvp.issueCodes.includes(ISSUE.RSVP_CONFLICT));
});

test('RSVPs missing timestamps or carrying extra fields are quarantined', () => {
  const missingTimestamp = currentOutingSnapshot({ rsvpOverrides: {} });
  delete missingTimestamp.documents[4].fields.updatedAt;
  const wrongTimestampType = currentOutingSnapshot({ rsvpOverrides: { createdAt: stringValue('2026-12-08T00:00:00Z') } });
  const extraField = currentOutingSnapshot({ rsvpOverrides: { unexpected: stringValue('x') } });
  for (const snapshot of [missingTimestamp, wrongTimestampType, extraField]) {
    const report = inventory(snapshot);
    const rsvp = report.documents.find(x => x.path.startsWith('/outings/') && x.path.split('/').length === 5);
    assert.equal(rsvp.disposition, 'QUARANTINE');
    assert.ok(rsvp.issueCodes.includes(ISSUE.INVALID_RSVP));
  }
});

test('outings require the exact Rules field shape and current group membership generation', () => {
  const missingField = currentOutingSnapshot();
  delete missingField.documents[3].fields.meetLng;
  const extraField = currentOutingSnapshot({ outingOverrides: { unexpected: stringValue('x') } });
  const wrongCountType = currentOutingSnapshot({ outingOverrides: { rsvpYesCount: { doubleValue: '1' } } });
  const negativeCount = currentOutingSnapshot({ outingOverrides: { rsvpNoCount: integerValue(-1) } });
  const invalidStatus = currentOutingSnapshot({ outingOverrides: { status: stringValue('ARCHIVED') } });
  const invalidPathId = currentOutingSnapshot();
  invalidPathId.documents[3].path = '/outings/outing.bad';
  const staleGeneration = currentOutingSnapshot({ outingOverrides: { groupGenerationId: stringValue('b'.repeat(32)) }, rsvpOverrides: { groupGenerationId: stringValue('b'.repeat(32)) } });
  const missingOwnerMembership = currentOutingSnapshot({ outingOverrides: { ownerId: stringValue('not_a_member') } });
  for (const snapshot of [missingField, extraField, wrongCountType, negativeCount, invalidStatus, invalidPathId]) {
    const report = inventory(snapshot);
    const outing = report.documents.find(x => x.path.startsWith('/outings/') && x.path.split('/').length === 3);
    assert.equal(outing.disposition, 'QUARANTINE');
    assert.ok(outing.issueCodes.includes(ISSUE.INVALID_OUTING));
  }
  const staleReport = inventory(staleGeneration);
  const staleOuting = staleReport.documents.find(x => x.path.startsWith('/outings/') && x.path.split('/').length === 3);
  const staleRsvp = staleReport.documents.find(x => x.path.startsWith('/outings/') && x.path.split('/').length === 5);
  assert.ok(staleOuting.issueCodes.includes(ISSUE.OUTING_CONFLICT));
  assert.ok(staleRsvp.issueCodes.includes(ISSUE.RSVP_CONFLICT));
  const ownerReport = inventory(missingOwnerMembership);
  const ownerOuting = ownerReport.documents.find(x => x.path.startsWith('/outings/') && x.path.split('/').length === 3);
  assert.ok(ownerOuting.issueCodes.includes(ISSUE.OUTING_CONFLICT));
});

test('absent-group and personal outings follow their distinct Rules RSVP conditions', () => {
  const absentGroup = currentOutingSnapshot({ outingOverrides: { groupId: stringValue('unregistered_group') } });
  absentGroup.documents.splice(0, 3);
  const absentReport = inventory(absentGroup);
  const absentOuting = absentReport.documents.find(x => x.path.startsWith('/outings/') && x.path.split('/').length === 3);
  assert.equal(absentOuting.disposition, 'PRESERVE_UNTOUCHED');

  const nonEmptyAbsent = currentOutingSnapshot({ outingOverrides: { groupId: stringValue('unregistered_group'), rsvpYesCount: integerValue(1) } });
  nonEmptyAbsent.documents.splice(0, 3);
  const nonEmptyReport = inventory(nonEmptyAbsent);
  const nonEmptyOuting = nonEmptyReport.documents.find(x => x.path.startsWith('/outings/') && x.path.split('/').length === 3);
  assert.ok(nonEmptyOuting.issueCodes.includes(ISSUE.OUTING_CONFLICT));

  const personal = currentOutingSnapshot({ outingOverrides: { groupId: stringValue('personal_yeshu'), rsvpYesCount: integerValue(1) } });
  personal.documents.splice(0, 3);
  const personalReport = inventory(personal);
  const personalOuting = personalReport.documents.find(x => x.path.startsWith('/outings/') && x.path.split('/').length === 3);
  assert.equal(personalOuting.disposition, 'PRESERVE_UNTOUCHED');
});

test('legacy memberIds remain authoritative when member documents are absent', () => {
  const report = inventory({ documents: [
    { path: '/groups/legacy-group', fields: { createdBy: stringValue('owner'), memberIds: { arrayValue: { values: [stringValue('owner'), stringValue('member')] } } } }
  ] });
  const group = groupRecord(report, 'legacy-group');
  assert.equal(group.disposition, 'BLOCK_GROUP');
  assert.ok(group.issueCodes.includes(ISSUE.MISSING_REGISTRY));
  assert.ok(group.issueCodes.includes(ISSUE.MISSING_GENERATION));
  assert.ok(!group.issueCodes.includes('MEMBERSHIP_MISSING_DOC'));
  assert.ok(!group.issueCodes.includes(ISSUE.MISSING_OWNER));
});

test('group path IDs follow isValidId while legacy memberIds follow the legacy string-list contract', () => {
  const legacyDotFields = legacyGroupFields({ createdBy: stringValue('owner.name'), memberIds: { arrayValue: { values: [stringValue('owner.name')] } } });
  const report = inventory({ documents: [
    { path: '/groups/g', fields: { createdBy: stringValue('u'), memberIds: { arrayValue: { values: [stringValue('u')] } } } },
    { path: '/groups/g/members/u', fields: { groupId: stringValue('g'), userId: stringValue('u'), role: stringValue('OWNER') } },
    { path: '/groups/a.b', fields: { createdBy: stringValue('owner'), memberIds: { arrayValue: { values: [stringValue('owner')] } } } },
    { path: '/groups/legacy-dot', fields: legacyDotFields }
  ] });
  const shortIds = groupRecord(report, 'g'), dottedId = groupRecord(report, 'a.b'), legacyDot = groupRecord(report, 'legacy-dot');
  assert.ok(!shortIds.issueCodes.includes(ISSUE.INVALID_GROUP_ID));
  assert.ok(!shortIds.issueCodes.includes(ISSUE.INVALID_USER_ID));
  assert.ok(dottedId.issueCodes.includes(ISSUE.INVALID_GROUP_ID));
  assert.ok(!legacyDot.issueCodes.includes(ISSUE.UNSUPPORTED_SHAPE));
  assert.ok(!legacyDot.issueCodes.includes(ISSUE.CREATED_BY_NOT_MEMBER));
  assert.ok(!legacyDot.issueCodes.includes(ISSUE.MISSING_OWNER));
});

test('legacy memberIds follow string-list limits and createdBy follows its independent string contract', () => {
  const tooLongMember = { documents: [{ path: '/groups/long-member', fields: legacyGroupFields({ createdBy: stringValue('owner'), memberIds: { arrayValue: { values: [stringValue('owner'), stringValue('x'.repeat(501))] } } }) }] };
  const tooManyMembers = { documents: [{ path: '/groups/too-many', fields: legacyGroupFields({ createdBy: stringValue('owner'), memberIds: { arrayValue: { values: Array.from({ length: 51 }, (_, i) => stringValue(`u${i}`)) } } }) }] };
  const unicodeBoundary = { documents: [{ path: '/groups/unicode-boundary', fields: legacyGroupFields({ createdBy: stringValue('owner'), memberIds: { arrayValue: { values: [stringValue('owner'), stringValue('😀'.repeat(500))] } } }) }] };
  const tooLongCreator = { documents: [{ path: '/groups/long-creator', fields: legacyGroupFields({ createdBy: stringValue('x'.repeat(129)), memberIds: { arrayValue: { values: [stringValue('x'.repeat(129))] } } }) }] };
  const longMemberGroup = groupRecord(inventory(tooLongMember), 'long-member');
  const tooManyGroup = groupRecord(inventory(tooManyMembers), 'too-many');
  const unicodeGroup = groupRecord(inventory(unicodeBoundary), 'unicode-boundary');
  const longCreatorGroup = groupRecord(inventory(tooLongCreator), 'long-creator');
  assert.ok(longMemberGroup.issueCodes.includes(ISSUE.UNSUPPORTED_SHAPE));
  assert.ok(tooManyGroup.issueCodes.includes(ISSUE.UNSUPPORTED_SHAPE));
  assert.ok(!unicodeGroup.issueCodes.includes(ISSUE.UNSUPPORTED_SHAPE));
  assert.ok(longCreatorGroup.issueCodes.includes(ISSUE.CREATED_BY_NOT_MEMBER));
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
  for (const value of [{ integerValue: '01' }, { timestampValue: 'not-time' }, { timestampValue: '2026-12-08T00:00:00.1234567890Z' }, { bytesValue: '%%%=' }, { referenceValue: 'not/ref' }, { geoPointValue: { latitude: 91, longitude: 0 } }]) assert.throws(() => parseSnapshot({ documents: [{ path: '/groups/g', fields: { x: value } }] }), /INVALID_TYPED_VALUE/);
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

test('duplicate legacy membership IDs and contradictory extra member documents block the group', () => {
  const report = inventory({ documents: [
    { path: '/groups/membership-check', fields: { createdBy: { stringValue: 'user_owner' }, memberIds: { arrayValue: { values: [{ stringValue: 'user_owner' }, { stringValue: 'user_owner' }, { stringValue: 'user_missing' }] } }, generationId: { stringValue: 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa' } } },
    { path: '/groups_id_registry/membership-check', fields: { groupId: { stringValue: 'membership-check' }, generationId: { stringValue: 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa' } } },
    { path: '/groups/membership-check/members/user_owner', fields: { groupId: { stringValue: 'membership-check' }, userId: { stringValue: 'user_owner' }, role: { stringValue: 'OWNER' } } },
    { path: '/groups/membership-check/members/user_extra', fields: { groupId: { stringValue: 'membership-check' }, userId: { stringValue: 'user_extra' }, role: { stringValue: 'MEMBER' } } }
  ] });
  const group = groupRecord(report, 'membership-check');
  assert.equal(group.disposition, 'BLOCK_GROUP');
  assert.ok(group.issueCodes.includes(ISSUE.MEMBERSHIP_DUPLICATE));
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

test('restricted writer preserves a competing file when O_EXCL loses an injected race', () => {
  const root = privateTempDir(); const out = path.join(root, 'raced.json'); const competingBytes = '{\"owner\":\"other\"}\n';
  const originalOpenSync = fs.openSync;
  let injected = false;
  fs.openSync = function (...args) {
    if (!injected && args[0] === out && (args[1] & fs.constants.O_EXCL)) {
      injected = true;
      fs.writeFileSync(out, competingBytes, { mode: 0o600, flag: 'wx' });
      const error = new Error('injected EEXIST race'); error.code = 'EEXIST'; throw error;
    }
    return originalOpenSync.apply(this, args);
  };
  try {
    assert.throws(() => writeJsonRestricted(out, { owner: 'this invocation' }), /OUTPUT_EXISTS/);
  } finally {
    fs.openSync = originalOpenSync;
  }
  assert.equal(injected, true);
  assert.equal(fs.readFileSync(out, 'utf8'), competingBytes);
});

test('restricted writer does not delete a replacement after a failed write', () => {
  const root = privateTempDir(); const out = path.join(root, 'report.json'); const moved = path.join(root, 'partial.json');
  const originalWrite = fs.writeFileSync;
  let injected = false;
  fs.writeFileSync = function (...args) {
    if (!injected && typeof args[0] === 'number') {
      injected = true;
      fs.renameSync(out, moved);
      originalWrite.call(fs, out, 'other-owner', { mode: 0o600, flag: 'wx' });
      throw new Error('injected write failure');
    }
    return originalWrite.apply(this, args);
  };
  try {
    assert.throws(() => writeJsonRestricted(out, { ok: true }), /INVALID_PATH/);
  } finally {
    fs.writeFileSync = originalWrite;
  }
  assert.equal(injected, true);
  assert.equal(fs.readFileSync(out, 'utf8'), 'other-owner');
});

test('source has no Firebase/Admin SDK, network, mutation, or migration disposition surface', () => {
  const source = fs.readFileSync(path.join(__dirname, 'legacy-migration.js'), 'utf8'); const forbiddenDependencies = new RegExp(['firebase', 'admin'].join('-') + '|@google-cloud/' + 'firestore|fetch\\s*\\(|' + 'http' + 's?:\\/\\/'); const forbiddenMutation = new RegExp('apply-emulator|confirm-emulator-write|firestore\\.(set|update|create|delete)\\s*\\('); assert.doesNotMatch(source, forbiddenDependencies); assert.doesNotMatch(source, forbiddenMutation); assert.equal(source.includes(forbiddenDisposition), false);
});

const { verifyPlan, parseCli } = require('./legacy-migration.js');
const childProcess = require('node:child_process');

function writeTempJson(dir, name, value) {
  const file = path.join(dir, name);
  fs.writeFileSync(file, JSON.stringify(value));
  return file;
}

test('verify-plan accepts only the exact recomputed non-executable zero-operation plan', () => {
  const dir = privateTempDir();
  const snapshotFile = writeTempJson(dir, 'snapshot.json', clean);
  const planValue = plan(clean);
  const planFile = writeTempJson(dir, 'plan.json', planValue);
  const report = verifyPlan(snapshotFile, planFile);
  assert.equal(report.verified, true);
  assert.equal(report.integrityOnly, true);
  assert.equal(report.readinessEvaluated, false);
  assert.equal(report.approvalGranted, false);
  assert.equal(report.recomputedPlanDigest, planValue.planDigest);
  assert.match(report.statement, /integrity only/);
  assert.match(report.statement, /not authentication/);
  assert.equal(Object.isFrozen(report), true);
});

test('verify-plan rejects stale snapshots, changed issues, tampering, executable plans, and operations', () => {
  const dir = privateTempDir();
  const snapshotFile = writeTempJson(dir, 'snapshot.json', clean);
  const original = plan(clean);
  const cases = [
    { name: 'stale', value: { ...original, sourceDigest: '0'.repeat(64) }, code: ISSUE.PLAN_MISMATCH },
    { name: 'issue-change', value: { ...original, issueCodes: ['TAMPERED'] }, code: ISSUE.PLAN_MISMATCH },
    { name: 'tampered-digest', value: { ...original, planDigest: 'f'.repeat(64) }, code: ISSUE.PLAN_MISMATCH },
    { name: 'executable', value: { ...original, executable: true }, code: ISSUE.PLAN_EXECUTABLE },
    { name: 'operation', value: { ...original, operations: [{ operation: 'delete', path: '/groups/x' }] }, code: ISSUE.PLAN_OPERATIONS },
    { name: 'malformed', value: { executable: false, operations: [] }, code: ISSUE.PLAN_MISMATCH }
  ];
  for (const item of cases) {
    const file = writeTempJson(dir, `${item.name}.json`, item.value);
    assert.throws(() => verifyPlan(snapshotFile, file), new RegExp(item.code));
  }
});

test('verify-plan rejects malformed, oversized, and symlinked plan inputs without following links', () => {
  const dir = privateTempDir();
  const snapshotFile = writeTempJson(dir, 'snapshot.json', clean);
  const malformed = path.join(dir, 'malformed.json'); fs.writeFileSync(malformed, '{not-json');
  assert.throws(() => verifyPlan(snapshotFile, malformed), /INVALID_PLAN/);
  const oversized = path.join(dir, 'oversized.json'); fs.writeFileSync(oversized, '{"x":"' + 'x'.repeat(8 * 1024 * 1024) + '"}');
  assert.throws(() => verifyPlan(snapshotFile, oversized), /PLAN_TOO_LARGE/);
  const real = writeTempJson(dir, 'real.json', plan(clean));
  const link = path.join(dir, 'plan-link.json'); fs.symlinkSync(real, link);
  assert.throws(() => verifyPlan(snapshotFile, link), /INVALID_PATH/);
});

test('CLI contract is strict and verify-plan writes a private immutable integrity report', () => {
  assert.throws(() => parseCli(['verify-plan', '--input', '/tmp/a', '--output', '/tmp/b']), /CLI_CONTRACT/);
  assert.throws(() => parseCli(['plan', '--input', '/tmp/a', '--output', '/tmp/b', '--extra', 'x']), /CLI_CONTRACT/);
  assert.throws(() => parseCli(['verify-plan', '--input', '/tmp/a', '--plan', '/tmp/p', '--plan', '/tmp/q', '--output', '/tmp/b']), /CLI_CONTRACT/);
  const dir = privateTempDir();
  const snapshot = writeTempJson(dir, 'snapshot.json', clean);
  const planFile = writeTempJson(dir, 'plan.json', plan(clean));
  const output = path.join(dir, 'verification.json');
  const result = childProcess.spawnSync(process.execPath, [path.join(__dirname, 'legacy-migration.js'), 'verify-plan', '--input', snapshot, '--plan', planFile, '--output', output], { encoding: 'utf8' });
  assert.equal(result.status, 0, result.stderr);
  const written = JSON.parse(fs.readFileSync(output, 'utf8'));
  assert.equal(written.mode, 'offline-integrity-only');
  assert.equal(fs.statSync(output).mode & 0o777, 0o600);
  const bad = childProcess.spawnSync(process.execPath, [path.join(__dirname, 'legacy-migration.js'), 'verify-plan', '--input', snapshot, '--plan', planFile, '--output', path.join(dir, 'bad.json'), '--unexpected'], { encoding: 'utf8' });
  assert.equal(bad.status, 2);
  assert.match(bad.stderr, /CLI_CONTRACT/);
});
