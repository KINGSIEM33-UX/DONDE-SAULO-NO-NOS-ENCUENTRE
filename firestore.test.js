const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const firebase = require("firebase/compat/app");
require("firebase/compat/firestore");
const { test, before, after, beforeEach } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const crypto = require("node:crypto");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const groupGenerationIds = new Map();
const ALICE_UID = "alice_123";
const BOB_UID = "bob_456";
const CAROL_UID = "carol_789";
const EVE_UID = "eve_attacker";
const DAVE_UID = "dave_1011";
const PUBLIC_POST_ID = "public_post_" + "a".repeat(32);
const MALFORMED_PUBLIC_POST_ID = "public_post_" + "b".repeat(32);
const PRIVATE_FIELD_PUBLIC_POST_ID = "public_post_" + "c".repeat(32);
const TOKENIZED_AVATAR_PUBLIC_POST_ID = "public_post_" + "d".repeat(32);

const HIGH_ENTROPY_GROUP_ID = "v2_grp_K7M9P2Q4R6T8V3W5X7Y9Z2A4B6";
const TOKEN_SINGLE = "INV-A2B3C4D5-E6F7G8H9-J2K3L4M5-N6P7Q8R9";
const TOKEN_MULTI = "INV-M2N3P4Q5-R6S7T8U9-V2W3X4Y5-Z6A7B8C9";
const TOKEN_REVOKED = "INV-R2E3V4O5-K6E7D8T9-O2K3E4N5-X6Y7Z8A9";
const TOKEN_EXPIRED = "INV-E2X3P4I5-R6E7D8T9-O2K3E4N5-B6C7D8E9";
const TOKEN_LEGACY_NEW = "INV-L2E3G4A5-C6Y7G8R9-O2U3P4T5-K6N7A8B9";

const emulatorAddress = process.env.FIRESTORE_EMULATOR_HOST;
if (!emulatorAddress) {
  throw new Error(
    "FIRESTORE_EMULATOR_HOST must be set explicitly; the test suite clears Firestore before each case."
  );
}
const [emulatorHost, emulatorPortStr] = emulatorAddress.split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
  groupGenerationIds.clear();
});

function validOutingPayload(ownerId, groupId, ts, generationId = groupGenerationIds.get(groupId)) {
  const isPersonal = groupId.startsWith("personal_");
  const payload = {
    ownerId,
    groupId,
    title: "Cena y Bolera",
    location: "Centro Comercial Norte",
    meetingPoint: "Entrada Principal",
    dateIso: "2026-11-10",
    time: "20:30",
    status: "CONFIRMED",
    budgetPerPerson: "15 EUR",
    kitItems: "Chaqueta, entradas",
    additionalInfo: "Llegar 10 minutos antes",
    placePhotoUrl: "preset_bowling",
    destLat: 40.4168,
    destLng: -3.7038,
    meetLat: 40.4175,
    meetLng: -3.7042,
    rsvpYesCount: isPersonal ? 1 : 0,
    rsvpMaybeCount: 0,
    rsvpNoCount: 0,
    myRsvp: isPersonal ? "YES" : "NONE",
    albumPhotos: ["photo_1"],
    createdAt: ts,
    updatedAt: ts,
  };
  if (generationId) payload.groupGenerationId = generationId;
  return payload;
}

function validGroupOutingRsvpPayload({
  outingId,
  userId,
  groupId,
  generationId = groupGenerationIds.get(groupId),
  choice = "YES",
  ...overrides
}) {
  return {
    outingId,
    userId,
    groupId,
    groupGenerationId: generationId,
    choice,
    createdAt: firebase.firestore.FieldValue.serverTimestamp(),
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
    ...overrides,
  };
}

async function writeGroupOutingRsvpTransactionally(db, {
  outingId,
  userId,
  groupId,
  generationId,
  choice,
}) {
  const responseRef = db.collection("outings").doc(outingId).collection("rsvps").doc(userId);
  return db.runTransaction(async (transaction) => {
    const response = await transaction.get(responseRef);
    if (response.exists) {
      transaction.update(responseRef, {
        choice,
        updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
      });
    } else {
      transaction.set(responseRef, validGroupOutingRsvpPayload({
        outingId,
        userId,
        groupId,
        generationId,
        choice,
      }));
    }
  });
}

function validChatPayload(senderId, groupId, ts, generationId = groupGenerationIds.get(groupId)) {
  const payload = {
    senderId,
    senderName: senderId === ALICE_UID ? "Alice" : "Bob",
    groupId,
    text: "Hola grupo",
    messageType: "TEXT",
    audioDurationSec: 0,
    audioUrl: "",
    transcription: "",
    sharedOutingId: "",
    sharedOutingTitle: "",
    reactions: [],
    createdAt: ts,
    updatedAt: ts,
  };
  if (generationId) payload.groupGenerationId = generationId;
  return payload;
}

function validStoryPayload(authorId, ts, groupId = null, generationId = groupGenerationIds.get(groupId)) {
  const story = {
    authorId,
    authorName: authorId === ALICE_UID ? "Alice" : "Bob",
    caption: "Una salida genial",
    filterStyle: "NEON_VIBES",
    mediaUri: "story_sunset",
    outingTitle: "Cena y Bolera",
    likesCount: 0,
    createdAt: ts,
    updatedAt: ts,
  };
  if (groupId) {
    story.groupId = groupId;
    if (generationId) story.groupGenerationId = generationId;
  }
  return story;
}

async function createV2GroupAtomically(db, groupId, ownerUid, ownerName, groupName = "Grupo Seguro") {
  const now = new Date();
  const generationId = crypto.randomBytes(16).toString("hex");
  groupGenerationIds.set(groupId, generationId);
  const batch = db.batch();
  batch.set(db.collection("groups_id_registry").doc(groupId), {
    groupId,
    createdBy: ownerUid,
    schemaVersion: 2,
    generationId,
    createdAt: now,
  });
  batch.set(db.collection("groups").doc(groupId), {
    name: groupName,
    createdBy: ownerUid,
    schemaVersion: 2,
    generationId,
    createdAt: now,
    updatedAt: now,
  });
  batch.set(db.collection("groups").doc(groupId).collection("members").doc(ownerUid), {
    userId: ownerUid,
    groupId,
    groupGenerationId: generationId,
    displayName: ownerName,
    role: "OWNER",
    inviteToken: "",
    joinedAt: now,
    updatedAt: now,
  });
  await batch.commit();
  return generationId;
}

async function createInviteDoc(db, { token, groupId, creatorUid, maxUses = 1, expiresInMs = 3600_000 }) {
  const now = new Date();
  const expiresAt = new Date(now.getTime() + expiresInMs);
  const invite = {
    token,
    groupId,
    groupNamePreview: "Grupo Seguro",
    createdBy: creatorUid,
    revoked: false,
    expiresAt,
    maxUses,
    useCount: 0,
    lastRedeemedBy: "",
    createdAt: now,
    updatedAt: now,
  };
  const generationId = groupGenerationIds.get(groupId);
  if (generationId) invite.groupGenerationId = generationId;
  await db.collection("group_invites").doc(token).set(invite);
}

async function redeemInviteTransactionally(db, token, uid, displayName) {
  const invitePreview = await db.collection("group_invites").doc(token).get();
  if (invitePreview.exists) {
    const preview = invitePreview.data();
    const previewMemberRef = db.collection("groups").doc(preview.groupId).collection("members").doc(uid);
    const previewMember = await previewMemberRef.get();
    if (previewMember.exists && (previewMember.data().groupGenerationId || "") !== (preview.groupGenerationId || "")) {
      await previewMemberRef.delete();
    }
  }

  return db.runTransaction(async (tx) => {
    const inviteRef = db.collection("group_invites").doc(token);
    const inviteSnap = await tx.get(inviteRef);
    if (!inviteSnap.exists) {
      throw new Error("INVITE_NOT_FOUND");
    }
    const data = inviteSnap.data();
    const memberRef = db.collection("groups").doc(data.groupId).collection("members").doc(uid);
    const memberSnap = await tx.get(memberRef);
    if (memberSnap.exists && memberSnap.data().groupGenerationId === data.groupGenerationId) {
      return { alreadyMember: true, groupId: data.groupId };
    }
    const serverNow = firebase.firestore.FieldValue.serverTimestamp();
    tx.update(inviteRef, {
      useCount: firebase.firestore.FieldValue.increment(1),
      lastRedeemedBy: uid,
      updatedAt: serverNow,
    });
    tx.set(memberRef, {
      userId: uid,
      groupId: data.groupId,
      ...(data.groupGenerationId ? { groupGenerationId: data.groupGenerationId } : {}),
      displayName,
      role: "MEMBER",
      inviteToken: token,
      joinedAt: serverNow,
      updatedAt: serverNow,
    });
    return { alreadyMember: false, groupId: data.groupId };
  });
}

// --- Baseline Outings Security Tests ---

test("Unauthenticated user: cannot read outings or groups", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("outings").get());
  await assertFails(unauthDb.collection("groups").doc(HIGH_ENTROPY_GROUP_ID).get());
  await assertFails(unauthDb.collection("group_invites").doc(TOKEN_SINGLE).get());
});

test("Authenticated user: cannot read another user's private outing", async () => {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();
    await db
      .collection("outings")
      .doc("bob_outing_1")
      .set(validOutingPayload(BOB_UID, "personal_bob_456", new Date()));
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  await assertFails(aliceDb.collection("outings").doc("bob_outing_1").get());
});

test("Authenticated user: can create and query own outings, rejects shadow fields", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const now = new Date();
  await assertSucceeds(
    aliceDb
      .collection("outings")
      .doc("alice_outing_1")
      .set(validOutingPayload(ALICE_UID, "personal_alice_123", now))
  );
  await assertSucceeds(
    aliceDb.collection("outings").where("ownerId", "==", ALICE_UID).get()
  );
  await assertFails(
    aliceDb.collection("outings").doc("alice_outing_1").update({
      title: "Cena Editada",
      isAdminHack: true,
      updatedAt: new Date(),
    })
  );
  await assertSucceeds(
    aliceDb.collection("outings").doc("alice_outing_1").update({
      rsvpByUser: { [ALICE_UID]: "MAYBE" },
      rsvpYesCount: 0,
      rsvpMaybeCount: 1,
      myRsvp: "MAYBE",
      updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
    })
  );
  await assertSucceeds(aliceDb.collection("outings").doc("alice_outing_1").delete());
});

test("Group outing RSVP is private to the current group, per-user writable, and never stored on the parent", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const groupId = HIGH_ENTROPY_GROUP_ID;
  const generationId = await createV2GroupAtomically(aliceDb, groupId, ALICE_UID, "Alice");
  await assertSucceeds(createInviteDoc(aliceDb, {
    token: TOKEN_MULTI, groupId, creatorUid: ALICE_UID, maxUses: 3,
  }));
  await assertSucceeds(redeemInviteTransactionally(bobDb, TOKEN_MULTI, BOB_UID, "Bob"));

  const outingId = "group_rsvp_outing";
  const outingRef = aliceDb.collection("outings").doc(outingId);
  await assertSucceeds(outingRef.set(validOutingPayload(ALICE_UID, groupId, new Date(), generationId)));
  await assertFails(outingRef.delete());
  assert.equal((await assertSucceeds(outingRef.get())).exists, true);
  const aliceRsvpRef = outingRef.collection("rsvps").doc(ALICE_UID);
  await assertSucceeds(aliceRsvpRef.set(validGroupOutingRsvpPayload({
    outingId, userId: ALICE_UID, groupId, generationId, choice: "YES",
  })));

  // A current v2 member can read another current member's response by its exact UID path.
  const bobReadsAlice = await assertSucceeds(
    bobDb.collection("outings").doc(outingId).collection("rsvps").doc(ALICE_UID).get()
  );
  assert.equal(bobReadsAlice.data().choice, "YES");
  const aliceReadsBobUnanswered = await assertSucceeds(
    aliceDb.collection("outings").doc(outingId).collection("rsvps").doc(BOB_UID).get()
  );
  assert.equal(aliceReadsBobUnanswered.exists, false);
  await assertFails(
    bobDb.collection("outings").doc(outingId).collection("rsvps").get()
  );

  // Bob can create, change, and remove only his own RSVP document.
  const bobRsvpRef = bobDb.collection("outings").doc(outingId).collection("rsvps").doc(BOB_UID);
  await assertSucceeds(bobRsvpRef.set(validGroupOutingRsvpPayload({
    outingId, userId: BOB_UID, groupId, generationId, choice: "MAYBE",
  })));
  await assertSucceeds(bobRsvpRef.update({
    choice: "NO",
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));
  await assertFails(aliceDb.collection("outings").doc(outingId).collection("rsvps").doc(BOB_UID).delete());
  await assertSucceeds(bobRsvpRef.delete());

  await assertSucceeds(bobRsvpRef.set(validGroupOutingRsvpPayload({
    outingId, userId: BOB_UID, groupId, generationId, choice: "YES",
  })));
  await assertSucceeds(
    aliceDb.collection("groups").doc(groupId).collection("members").doc(BOB_UID).delete()
  );
  await assertFails(aliceDb.collection("outings").doc(outingId).collection("rsvps").doc(BOB_UID).get());
  await assertFails(bobRsvpRef.get());

  // The outing owner may edit outing details, but cannot forge even their own group RSVP counts.
  await assertSucceeds(outingRef.update({
    title: "Cena actualizada",
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));
  await assertFails(outingRef.update({ rsvpYesCount: 99, updatedAt: firebase.firestore.FieldValue.serverTimestamp() }));
  await assertFails(outingRef.update({ myRsvp: "NO", updatedAt: firebase.firestore.FieldValue.serverTimestamp() }));
  await assertFails(outingRef.update({ rsvpByUser: { [ALICE_UID]: "YES" }, updatedAt: firebase.firestore.FieldValue.serverTimestamp() }));
});

test("Group outing RSVP rejects non-members, cross-user paths, stale generations, and malformed payloads", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const groupId = HIGH_ENTROPY_GROUP_ID;
  const generationId = await createV2GroupAtomically(aliceDb, groupId, ALICE_UID, "Alice");
  const outingId = "group_rsvp_adversarial";
  const outingRef = aliceDb.collection("outings").doc(outingId);
  await assertSucceeds(outingRef.set(validOutingPayload(ALICE_UID, groupId, new Date(), generationId)));
  const aliceRsvpRef = outingRef.collection("rsvps").doc(ALICE_UID);
  await assertSucceeds(aliceRsvpRef.set(validGroupOutingRsvpPayload({
    outingId, userId: ALICE_UID, groupId, generationId,
  })));

  await assertFails(eveDb.collection("outings").doc(outingId).collection("rsvps").doc(ALICE_UID).get());
  await assertFails(eveDb.collection("outings").doc(outingId).collection("rsvps").doc(EVE_UID).get());
  await assertFails(
    eveDb.collection("outings").doc(outingId).collection("rsvps").get()
  );
  await assertFails(
    eveDb.collection("outings").doc(outingId).collection("rsvps").doc(EVE_UID).set(
      validGroupOutingRsvpPayload({ outingId, userId: EVE_UID, groupId, generationId })
    )
  );

  const wrongPathRef = outingRef.collection("rsvps").doc(BOB_UID);
  await assertFails(wrongPathRef.set(validGroupOutingRsvpPayload({
    outingId, userId: BOB_UID, groupId, generationId,
  })));

  const wrongGeneration = crypto.randomBytes(16).toString("hex");
  await assertFails(aliceRsvpRef.set(validGroupOutingRsvpPayload({
    outingId, userId: ALICE_UID, groupId, generationId: wrongGeneration,
  })));
  await assertFails(aliceRsvpRef.set(validGroupOutingRsvpPayload({
    outingId: "different_outing", userId: ALICE_UID, groupId, generationId,
  })));
  await assertFails(aliceRsvpRef.set(validGroupOutingRsvpPayload({
    outingId, userId: ALICE_UID, groupId: "other_v2_group", generationId,
  })));
  await assertFails(aliceRsvpRef.set(validGroupOutingRsvpPayload({
    outingId, userId: ALICE_UID, groupId, generationId, choice: "ATTENDING",
  })));
  await assertFails(aliceRsvpRef.set({
    ...validGroupOutingRsvpPayload({ outingId, userId: ALICE_UID, groupId, generationId }),
    admin: true,
  }));
  const missingUserId = validGroupOutingRsvpPayload({ outingId, userId: ALICE_UID, groupId, generationId });
  delete missingUserId.userId;
  await assertFails(aliceRsvpRef.set(missingUserId));
});

test("Direct RSVP reads reject orphaned and path-inconsistent documents", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const groupId = HIGH_ENTROPY_GROUP_ID;
  const generationId = await createV2GroupAtomically(aliceDb, groupId, ALICE_UID, "Alice");
  const outingId = "group_rsvp_path_audit";
  const outingRef = aliceDb.collection("outings").doc(outingId);
  await assertSucceeds(outingRef.set(validOutingPayload(ALICE_UID, groupId, new Date(), generationId)));

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    const now = new Date();
    await db.collection("outings").doc(outingId).collection("rsvps").doc(ALICE_UID).set(
      validGroupOutingRsvpPayload({ outingId, userId: ALICE_UID, groupId, generationId })
    );
    // Data claims a valid outing, but the document actually lives under another parent path.
    await db.collection("outings").doc("wrong_rsvp_parent").collection("rsvps").doc(BOB_UID).set({
      outingId,
      userId: BOB_UID,
      groupId,
      groupGenerationId: generationId,
      choice: "YES",
      createdAt: now,
      updatedAt: now,
    });
    // Correct path shape, but there is no parent outing document to authorize.
    await db.collection("outings").doc("missing_rsvp_parent").collection("rsvps").doc(CAROL_UID).set({
      outingId: "missing_rsvp_parent",
      userId: CAROL_UID,
      groupId,
      groupGenerationId: generationId,
      choice: "MAYBE",
      createdAt: now,
      updatedAt: now,
    });
    // Parent exists, but the UID in the document does not match the RSVP document ID.
    await db.collection("outings").doc(outingId).collection("rsvps").doc(BOB_UID).set({
      outingId,
      userId: ALICE_UID,
      groupId,
      groupGenerationId: generationId,
      choice: "NO",
      createdAt: now,
      updatedAt: now,
    });
  });

  const validAliceRsvpRef = outingRef.collection("rsvps").doc(ALICE_UID);
  await assertSucceeds(validAliceRsvpRef.get());
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("outings").doc(outingId).collection("rsvps").doc(ALICE_UID)
      .update({ privateNote: "must-not-be-readable" });
  });
  await assertFails(validAliceRsvpRef.get());
  await assertFails(outingRef.collection("rsvps").doc(BOB_UID).get());
  await assertFails(outingRef.collection("rsvps").get());
  await assertFails(
    aliceDb.collection("outings").doc("wrong_rsvp_parent").collection("rsvps").doc(BOB_UID).get()
  );
  await assertFails(
    aliceDb.collection("outings").doc("missing_rsvp_parent").collection("rsvps").doc(CAROL_UID).get()
  );
});

test("Concurrent RSVP transactions preserve each member's response and serialize same-user changes", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const groupId = HIGH_ENTROPY_GROUP_ID;
  const generationId = await createV2GroupAtomically(aliceDb, groupId, ALICE_UID, "Alice");
  await assertSucceeds(createInviteDoc(aliceDb, {
    token: TOKEN_MULTI, groupId, creatorUid: ALICE_UID, maxUses: 2,
  }));
  await assertSucceeds(redeemInviteTransactionally(bobDb, TOKEN_MULTI, BOB_UID, "Bob"));

  const outingId = "group_rsvp_concurrent";
  await assertSucceeds(aliceDb.collection("outings").doc(outingId).set(
    validOutingPayload(ALICE_UID, groupId, new Date(), generationId)
  ));

  await Promise.all([
    writeGroupOutingRsvpTransactionally(aliceDb, {
      outingId, userId: ALICE_UID, groupId, generationId, choice: "YES",
    }),
    writeGroupOutingRsvpTransactionally(bobDb, {
      outingId, userId: BOB_UID, groupId, generationId, choice: "MAYBE",
    }),
  ]);

  const aliceUpdates = await Promise.allSettled([
    writeGroupOutingRsvpTransactionally(aliceDb, {
      outingId, userId: ALICE_UID, groupId, generationId, choice: "NO",
    }),
    writeGroupOutingRsvpTransactionally(aliceDb, {
      outingId, userId: ALICE_UID, groupId, generationId, choice: "MAYBE",
    }),
  ]);
  assert.equal(aliceUpdates.filter((result) => result.status === "fulfilled").length, 2);

  const aliceFinal = await assertSucceeds(
    aliceDb.collection("outings").doc(outingId).collection("rsvps").doc(ALICE_UID).get()
  );
  const bobFinal = await assertSucceeds(
    aliceDb.collection("outings").doc(outingId).collection("rsvps").doc(BOB_UID).get()
  );
  assert.ok(["NO", "MAYBE"].includes(aliceFinal.data().choice));
  assert.equal(bobFinal.data().choice, "MAYBE");
  await assertFails(aliceDb.collection("outings").doc(outingId).collection("rsvps").get());
});

// --- Adversarial Group & High-Entropy Invite Security Tests ---

test("Non-member who knows exact groupId CANNOT read group, members, outings, or self-join", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();

  await assertSucceeds(createV2GroupAtomically(aliceDb, HIGH_ENTROPY_GROUP_ID, ALICE_UID, "Alice"));
  await assertSucceeds(
    aliceDb
      .collection("outings")
      .doc("grp_outing_1")
      .set(validOutingPayload(ALICE_UID, HIGH_ENTROPY_GROUP_ID, new Date()))
  );

  // Eve knows exact groupId: ZERO access to group doc, other members, member list, or outings
  await assertFails(eveDb.collection("groups").doc(HIGH_ENTROPY_GROUP_ID).get());
  await assertFails(eveDb.collection("groups").doc(HIGH_ENTROPY_GROUP_ID).collection("members").get());
  await assertFails(eveDb.collection("groups").doc(HIGH_ENTROPY_GROUP_ID).collection("members").doc(ALICE_UID).get());
  await assertFails(eveDb.collection("outings").doc("grp_outing_1").get());
  await assertFails(eveDb.collection("group_invites").get());

  // Eve checking her own non-existent member slot gets exists=false identically to a non-existent groupId (zero leak)
  const eveOwnExistingGroup = await assertSucceeds(
    eveDb.collection("groups").doc(HIGH_ENTROPY_GROUP_ID).collection("members").doc(EVE_UID).get()
  );
  const eveOwnMissingGroup = await assertSucceeds(
    eveDb.collection("groups").doc("grp_NONEXISTENT00000000000000").collection("members").doc(EVE_UID).get()
  );
  assert.equal(eveOwnExistingGroup.exists, false);
  assert.equal(eveOwnMissingGroup.exists, false);

  // Eve tries to self-join via direct member creation without valid invite
  const now = new Date();
  await assertFails(
    eveDb.collection("groups").doc(HIGH_ENTROPY_GROUP_ID).collection("members").doc(EVE_UID).set({
      userId: EVE_UID,
      groupId: HIGH_ENTROPY_GROUP_ID,
      displayName: "Eve",
      role: "MEMBER",
      inviteToken: "",
      joinedAt: now,
      updatedAt: now,
    })
  );

  // Eve tries to self-join via old group document update
  await assertFails(
    eveDb.collection("groups").doc(HIGH_ENTROPY_GROUP_ID).update({
      name: "Hacked",
      updatedAt: now,
    })
  );
});

test("Forged, wrong-group, short, revoked, expired, and reused single-use tokens are ALL rejected", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const carolDb = testEnv.authenticatedContext(CAROL_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();

  await assertSucceeds(createV2GroupAtomically(aliceDb, HIGH_ENTROPY_GROUP_ID, ALICE_UID, "Alice"));
  const otherGroupId = "v2_grp_OTHER9P2Q4R6T8V3W5X7Y9Z2A4";
  await assertSucceeds(createV2GroupAtomically(carolDb, otherGroupId, CAROL_UID, "Carol", "Otro Grupo"));

  // 1. Short/low-entropy token rejected even by owner
  await assertFails(
    createInviteDoc(aliceDb, { token: "QUEDA-2026", groupId: HIGH_ENTROPY_GROUP_ID, creatorUid: ALICE_UID })
  );

  // 2. Forged non-existent token rejected
  await assertFails(
    redeemInviteTransactionally(eveDb, "INV-FAKEFAKE-FAKEFAKE-FAKEFAKE-FAKEFAKE", EVE_UID, "Eve")
  );

  // 3. Single-use token: Bob succeeds, Carol reuse fails & cannot even read exhausted token
  await assertSucceeds(
    createInviteDoc(aliceDb, { token: TOKEN_SINGLE, groupId: HIGH_ENTROPY_GROUP_ID, creatorUid: ALICE_UID, maxUses: 1 })
  );
  await assertSucceeds(redeemInviteTransactionally(bobDb, TOKEN_SINGLE, BOB_UID, "Bob"));
  await assertFails(carolDb.collection("group_invites").doc(TOKEN_SINGLE).get());
  await assertFails(redeemInviteTransactionally(carolDb, TOKEN_SINGLE, CAROL_UID, "Carol"));

  // 4. Token belonging to otherGroupId CANNOT be used to join HIGH_ENTROPY_GROUP_ID
  const otherToken = "INV-O2T3H4E5-R6G7R8O9-U2P3T4O5-K6E7N8A9";
  await assertSucceeds(
    createInviteDoc(carolDb, { token: otherToken, groupId: otherGroupId, creatorUid: CAROL_UID, maxUses: 5 })
  );
  const now = new Date();
  await assertFails(
    eveDb.runTransaction(async (tx) => {
      const invRef = eveDb.collection("group_invites").doc(otherToken);
      const inv = await tx.get(invRef);
      tx.update(invRef, { useCount: inv.data().useCount + 1, lastRedeemedBy: EVE_UID, updatedAt: now });
      tx.set(eveDb.collection("groups").doc(HIGH_ENTROPY_GROUP_ID).collection("members").doc(EVE_UID), {
        userId: EVE_UID,
        groupId: HIGH_ENTROPY_GROUP_ID,
        displayName: "Eve",
        role: "MEMBER",
        inviteToken: otherToken,
        joinedAt: now,
        updatedAt: now,
      });
    })
  );

  // 5. Revoked token: owner revokes -> Eve cannot read or redeem
  await assertSucceeds(
    createInviteDoc(aliceDb, { token: TOKEN_REVOKED, groupId: HIGH_ENTROPY_GROUP_ID, creatorUid: ALICE_UID, maxUses: 5 })
  );
  await assertSucceeds(
    aliceDb.collection("group_invites").doc(TOKEN_REVOKED).update({ revoked: true, updatedAt: new Date() })
  );
  await assertFails(eveDb.collection("group_invites").doc(TOKEN_REVOKED).get());
  await assertFails(redeemInviteTransactionally(eveDb, TOKEN_REVOKED, EVE_UID, "Eve"));

  // 6. Expired token (seeded with past expiresAt) -> Eve cannot read or redeem
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const past = new Date(Date.now() - 60_000);
    await ctx.firestore().collection("group_invites").doc(TOKEN_EXPIRED).set({
      token: TOKEN_EXPIRED,
      groupId: HIGH_ENTROPY_GROUP_ID,
      groupGenerationId: groupGenerationIds.get(HIGH_ENTROPY_GROUP_ID),
      groupNamePreview: "Grupo Seguro",
      createdBy: ALICE_UID,
      revoked: false,
      expiresAt: past,
      maxUses: 5,
      useCount: 0,
      lastRedeemedBy: "",
      createdAt: past,
      updatedAt: past,
    });
  });
  await assertFails(eveDb.collection("group_invites").doc(TOKEN_EXPIRED).get());
  await assertFails(redeemInviteTransactionally(eveDb, TOKEN_EXPIRED, EVE_UID, "Eve"));
});

test("Member CANNOT add/kick third parties, escalate own role, or burn invites; self-update and self-leave work", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const carolDb = testEnv.authenticatedContext(CAROL_UID).firestore();

  await assertSucceeds(createV2GroupAtomically(aliceDb, HIGH_ENTROPY_GROUP_ID, ALICE_UID, "Alice"));
  await assertSucceeds(
    createInviteDoc(aliceDb, { token: TOKEN_MULTI, groupId: HIGH_ENTROPY_GROUP_ID, creatorUid: ALICE_UID, maxUses: 5 })
  );
  await assertSucceeds(redeemInviteTransactionally(bobDb, TOKEN_MULTI, BOB_UID, "Bob"));
  await assertSucceeds(redeemInviteTransactionally(carolDb, TOKEN_MULTI, CAROL_UID, "Carol"));

  // Bob (regular MEMBER) tries to escalate own role to ADMIN or OWNER -> DENIED
  await assertFails(
    bobDb.collection("groups").doc(HIGH_ENTROPY_GROUP_ID).collection("members").doc(BOB_UID).update({
      role: "ADMIN",
      updatedAt: new Date(),
    })
  );

  // Bob tries to kick Carol -> DENIED
  await assertFails(
    bobDb.collection("groups").doc(HIGH_ENTROPY_GROUP_ID).collection("members").doc(CAROL_UID).delete()
  );

  // Bob tries to add Eve directly -> DENIED
  const now = new Date();
  await assertFails(
    bobDb.collection("groups").doc(HIGH_ENTROPY_GROUP_ID).collection("members").doc(EVE_UID).set({
      userId: EVE_UID,
      groupId: HIGH_ENTROPY_GROUP_ID,
      displayName: "Eve",
      role: "MEMBER",
      inviteToken: TOKEN_MULTI,
      joinedAt: now,
      updatedAt: now,
    })
  );

  // Bob tries to create or revoke an invite -> DENIED (only OWNER/ADMIN)
  await assertFails(
    bobDb.collection("group_invites").doc(TOKEN_MULTI).update({ revoked: true, updatedAt: new Date() })
  );

  // Bob tries to burn an invite use without creating a new member doc -> DENIED
  await assertFails(
    bobDb.collection("group_invites").doc(TOKEN_MULTI).update({
      useCount: 3,
      lastRedeemedBy: BOB_UID,
      updatedAt: new Date(),
    })
  );

  // Bob CAN update ONLY his own displayName
  await assertSucceeds(
    bobDb.collection("groups").doc(HIGH_ENTROPY_GROUP_ID).collection("members").doc(BOB_UID).update({
      displayName: "Bob Actualizado",
      updatedAt: new Date(),
    })
  );

  // Alice (OWNER) promotes Bob to ADMIN -> ALLOWED; Admin Bob still CANNOT kick OWNER Alice -> DENIED
  await assertSucceeds(
    aliceDb.collection("groups").doc(HIGH_ENTROPY_GROUP_ID).collection("members").doc(BOB_UID).update({
      role: "ADMIN",
      updatedAt: new Date(),
    })
  );
  await assertFails(
    bobDb.collection("groups").doc(HIGH_ENTROPY_GROUP_ID).collection("members").doc(ALICE_UID).delete()
  );

  // Carol CAN leave the group herself -> ALLOWED
  await assertSucceeds(
    carolDb.collection("groups").doc(HIGH_ENTROPY_GROUP_ID).collection("members").doc(CAROL_UID).delete()
  );
  // After leaving, Carol can no longer read the group
  await assertFails(carolDb.collection("groups").doc(HIGH_ENTROPY_GROUP_ID).get());
});

test("Group owners can remove members/admins; admins can remove members only", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const carolDb = testEnv.authenticatedContext(CAROL_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const daveDb = testEnv.authenticatedContext(DAVE_UID).firestore();

  await assertSucceeds(createV2GroupAtomically(aliceDb, HIGH_ENTROPY_GROUP_ID, ALICE_UID, "Alice"));
  await assertSucceeds(createInviteDoc(aliceDb, {
    token: TOKEN_MULTI, groupId: HIGH_ENTROPY_GROUP_ID, creatorUid: ALICE_UID, maxUses: 4,
  }));
  await assertSucceeds(redeemInviteTransactionally(bobDb, TOKEN_MULTI, BOB_UID, "Bob"));
  await assertSucceeds(redeemInviteTransactionally(carolDb, TOKEN_MULTI, CAROL_UID, "Carol"));
  await assertSucceeds(redeemInviteTransactionally(eveDb, TOKEN_MULTI, EVE_UID, "Eve"));
  await assertSucceeds(redeemInviteTransactionally(daveDb, TOKEN_MULTI, DAVE_UID, "Dave"));

  for (const uid of [BOB_UID, EVE_UID]) {
    await assertSucceeds(
      aliceDb.collection("groups").doc(HIGH_ENTROPY_GROUP_ID).collection("members").doc(uid).update({
        role: "ADMIN", updatedAt: new Date(),
      })
    );
  }

  const memberRef = (db, uid) => db.collection("groups").doc(HIGH_ENTROPY_GROUP_ID)
    .collection("members").doc(uid);
  await assertFails(memberRef(bobDb, EVE_UID).delete()); // admin cannot remove another admin
  await assertFails(memberRef(bobDb, ALICE_UID).delete()); // admin cannot remove owner
  await assertSucceeds(memberRef(bobDb, CAROL_UID).delete()); // admin may remove member
  await assertSucceeds(memberRef(aliceDb, DAVE_UID).delete()); // owner may remove member
  await assertSucceeds(memberRef(aliceDb, EVE_UID).delete()); // owner may remove admin
  await assertSucceeds(memberRef(aliceDb, BOB_UID).delete()); // owner may remove admin
});

test("Two concurrent joins on a multi-use invite BOTH succeed without losing either member", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const carolDb = testEnv.authenticatedContext(CAROL_UID).firestore();

  await assertSucceeds(createV2GroupAtomically(aliceDb, HIGH_ENTROPY_GROUP_ID, ALICE_UID, "Alice"));
  await assertSucceeds(
    createInviteDoc(aliceDb, { token: TOKEN_MULTI, groupId: HIGH_ENTROPY_GROUP_ID, creatorUid: ALICE_UID, maxUses: 5 })
  );

  const [bobRes, carolRes] = await Promise.all([
    redeemInviteTransactionally(bobDb, TOKEN_MULTI, BOB_UID, "Bob"),
    redeemInviteTransactionally(carolDb, TOKEN_MULTI, CAROL_UID, "Carol"),
  ]);

  assert.equal(bobRes.alreadyMember, false);
  assert.equal(carolRes.alreadyMember, false);

  const inviteSnap = await aliceDb.collection("group_invites").doc(TOKEN_MULTI).get();
  assert.equal(inviteSnap.data().useCount, 2);

  const membersSnap = await aliceDb.collection("groups").doc(HIGH_ENTROPY_GROUP_ID)
    .collection("members")
    .where("groupGenerationId", "==", groupGenerationIds.get(HIGH_ENTROPY_GROUP_ID))
    .get();
  const memberIds = membersSnap.docs.map((d) => d.id).sort();
  assert.deepEqual(memberIds, [ALICE_UID, BOB_UID, CAROL_UID].sort());

  // Idempotent re-join by Bob does NOT increment useCount
  const bobAgain = await redeemInviteTransactionally(bobDb, TOKEN_MULTI, BOB_UID, "Bob");
  assert.equal(bobAgain.alreadyMember, true);
  const inviteAfter = await aliceDb.collection("group_invites").doc(TOKEN_MULTI).get();
  assert.equal(inviteAfter.data().useCount, 2);
});

test("Two concurrent joins racing on a single-use invite: EXACTLY ONE succeeds, ONE fails", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const carolDb = testEnv.authenticatedContext(CAROL_UID).firestore();

  await assertSucceeds(createV2GroupAtomically(aliceDb, HIGH_ENTROPY_GROUP_ID, ALICE_UID, "Alice"));
  await assertSucceeds(
    createInviteDoc(aliceDb, { token: TOKEN_SINGLE, groupId: HIGH_ENTROPY_GROUP_ID, creatorUid: ALICE_UID, maxUses: 1 })
  );

  const results = await Promise.allSettled([
    redeemInviteTransactionally(bobDb, TOKEN_SINGLE, BOB_UID, "Bob"),
    redeemInviteTransactionally(carolDb, TOKEN_SINGLE, CAROL_UID, "Carol"),
  ]);

  const fulfilled = results.filter((r) => r.status === "fulfilled");
  const rejected = results.filter((r) => r.status === "rejected");
  assert.equal(fulfilled.length, 1);
  assert.equal(rejected.length, 1);

  const inviteSnap = await aliceDb.collection("group_invites").doc(TOKEN_SINGLE).get();
  assert.equal(inviteSnap.data().useCount, 1);
});

test("ALTO-4: group delete is denied and stale members/invites cannot cross a same-ID recreation", async () => {
  const oldAliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const newOwnerDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const freshBobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const staleToken = "INV-S7A8L9E0-G1R2E3S4-T5T6S7S8-M9E0N1T2";
  const oldGenerationId = crypto.randomBytes(16).toString("hex");
  const oldCreatedAt = new Date(Date.now() - 120_000);

  // Model a complete, already-orphaned old subtree without deleting application data.
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("groups").doc(HIGH_ENTROPY_GROUP_ID).collection("members").doc(ALICE_UID).set({
      userId: ALICE_UID,
      groupId: HIGH_ENTROPY_GROUP_ID,
      groupGenerationId: oldGenerationId,
      displayName: "Alice antigua",
      role: "OWNER",
      inviteToken: "",
      joinedAt: oldCreatedAt,
      updatedAt: oldCreatedAt,
    });
    await db.collection("group_invites").doc(staleToken).set({
      token: staleToken,
      groupId: HIGH_ENTROPY_GROUP_ID,
      groupGenerationId: oldGenerationId,
      groupNamePreview: "Grupo antiguo",
      createdBy: ALICE_UID,
      revoked: false,
      expiresAt: new Date(Date.now() + 3_600_000),
      maxUses: 3,
      useCount: 0,
      lastRedeemedBy: "",
      createdAt: oldCreatedAt,
      updatedAt: oldCreatedAt,
    });
    await db.collection("outings").doc("stale_group_outing").set(
      validOutingPayload(ALICE_UID, HIGH_ENTROPY_GROUP_ID, oldCreatedAt, oldGenerationId)
    );
    await db.collection("outings").doc("stale_third_party_outing").set(
      validOutingPayload(BOB_UID, HIGH_ENTROPY_GROUP_ID, oldCreatedAt, oldGenerationId)
    );
    await db.collection("chat_messages").doc("stale_group_chat").set(
      validChatPayload(ALICE_UID, HIGH_ENTROPY_GROUP_ID, oldCreatedAt, oldGenerationId)
    );
    await db.collection("stories").doc("stale_group_story").set(
      validStoryPayload(ALICE_UID, oldCreatedAt, HIGH_ENTROPY_GROUP_ID, oldGenerationId)
    );
    await db.collection("group_posts").doc("stale_group_post").set(
      validGroupPost(ALICE_UID, "Alice antigua", HIGH_ENTROPY_GROUP_ID, oldCreatedAt, "Post antiguo", oldGenerationId)
    );
  });

  // Recreating the same ID with a fresh creation timestamp is a normal route for the new owner.
  await assertSucceeds(createV2GroupAtomically(newOwnerDb, HIGH_ENTROPY_GROUP_ID, EVE_UID, "Eve", "Grupo nuevo"));

  // The old OWNER is not a member/owner of the new generation, despite the parent existing.
  await assertFails(oldAliceDb.collection("groups").doc(HIGH_ENTROPY_GROUP_ID).get());
  // Owner-scoped access is intentionally independent of current group membership: Alice may
  // still read her own historical document, but not another user's historical document.
  const oldAliceOuting = await assertSucceeds(
    oldAliceDb.collection("outings").doc("stale_group_outing").get()
  );
  assert.equal(oldAliceOuting.data().ownerId, ALICE_UID);
  await assertFails(oldAliceDb.collection("outings").doc("stale_group_outing").delete());
  await assertFails(oldAliceDb.collection("outings").doc("stale_third_party_outing").get());
  const oldOwnMember = await assertSucceeds(
    oldAliceDb.collection("groups").doc(HIGH_ENTROPY_GROUP_ID).collection("members").doc(ALICE_UID).get()
  );
  assert.equal(oldOwnMember.data().groupGenerationId, oldGenerationId);
  await assertFails(oldAliceDb.collection("group_invites").doc(staleToken).get());
  await assertFails(
    oldAliceDb.collection("group_invites").doc(staleToken).update({ revoked: true, updatedAt: new Date() })
  );
  await assertFails(
    oldAliceDb.collection("group_invites").doc("INV-N1E2W3-4T5R6E7S8-T9T0-OLD-STALE-TOKEN").set({
      token: "INV-N1E2W3-4T5R6E7S8-T9T0-OLD-STALE-TOKEN",
      groupId: HIGH_ENTROPY_GROUP_ID,
      groupNamePreview: "Intento antiguo",
      createdBy: ALICE_UID,
      revoked: false,
      expiresAt: new Date(Date.now() + 3_600_000),
      maxUses: 1,
      useCount: 0,
      lastRedeemedBy: "",
      createdAt: new Date(),
      updatedAt: new Date(),
    })
  );

  // Client deletion is fail-closed, so no new orphan set can be created through Rules.
  await assertFails(newOwnerDb.collection("groups").doc(HIGH_ENTROPY_GROUP_ID).delete());

  // New-generation members cannot read old group content, even when they know its document ID.
  await assertFails(freshBobDb.collection("outings").doc("stale_group_outing").get());
  await assertFails(freshBobDb.collection("outings").doc("stale_third_party_outing").get());
  await assertFails(freshBobDb.collection("chat_messages").doc("stale_group_chat").get());
  await assertFails(freshBobDb.collection("stories").doc("stale_group_story").get());
  await assertFails(freshBobDb.collection("group_posts").doc("stale_group_post").get());
  await assertFails(
    freshBobDb.collection("groups").doc(HIGH_ENTROPY_GROUP_ID).collection("members").doc(ALICE_UID).get()
  );
  await assertFails(
    freshBobDb.collection("groups").doc(HIGH_ENTROPY_GROUP_ID).collection("members").doc(ALICE_UID).delete()
  );

  // A client cannot create new group content with a forged pre-generation timestamp.
  await assertFails(
    oldAliceDb.collection("outings").doc("forged_old_generation_outing").set(
      validOutingPayload(ALICE_UID, HIGH_ENTROPY_GROUP_ID, oldCreatedAt)
    )
  );
  await assertFails(
    oldAliceDb.collection("outings").doc("unauthorized_new_generation_outing").set(
      validOutingPayload(ALICE_UID, HIGH_ENTROPY_GROUP_ID, new Date())
    )
  );

  // Positive normal path remains available for a fresh invite in the recreated group.
  const freshToken = "INV-F9R8E7S6-H5G4R3O2-U1P0N9E8-W7X6Y5Z4";
  await assertSucceeds(createInviteDoc(newOwnerDb, {
    token: freshToken,
    groupId: HIGH_ENTROPY_GROUP_ID,
    creatorUid: EVE_UID,
    maxUses: 1,
  }));
  await assertSucceeds(redeemInviteTransactionally(freshBobDb, freshToken, BOB_UID, "Bob nuevo"));
  await assertSucceeds(
    newOwnerDb.collection("outings").doc("fresh_group_outing").set(
      validOutingPayload(EVE_UID, HIGH_ENTROPY_GROUP_ID, new Date())
    )
  );
  await assertSucceeds(freshBobDb.collection("outings").doc("fresh_group_outing").get());

  const currentGenerationId = groupGenerationIds.get(HIGH_ENTROPY_GROUP_ID);
  await assertSucceeds(
    freshBobDb.collection("chat_messages").doc("fresh_group_chat").set(
      validChatPayload(BOB_UID, HIGH_ENTROPY_GROUP_ID, new Date())
    )
  );
  await assertSucceeds(
    freshBobDb.collection("stories").doc("fresh_group_story").set(
      validStoryPayload(BOB_UID, new Date(), HIGH_ENTROPY_GROUP_ID)
    )
  );
  await assertSucceeds(
    freshBobDb.collection("group_posts").doc("fresh_group_post").set(
      validGroupPost(BOB_UID, "Bob nuevo", HIGH_ENTROPY_GROUP_ID, new Date())
    )
  );

  const currentMembers = await assertSucceeds(
    freshBobDb.collection("groups").doc(HIGH_ENTROPY_GROUP_ID).collection("members")
      .where("groupGenerationId", "==", currentGenerationId)
      .get()
  );
  assert.deepEqual(currentMembers.docs.map((doc) => doc.id).sort(), [BOB_UID, EVE_UID].sort());
  await assertFails(
    freshBobDb.collection("groups").doc(HIGH_ENTROPY_GROUP_ID).collection("members")
      .where("groupId", "==", HIGH_ENTROPY_GROUP_ID)
      .get()
  );

  for (const collection of ["outings", "chat_messages", "stories", "group_posts"]) {
    const scopedQuery = freshBobDb.collection(collection)
      .where("groupId", "==", HIGH_ENTROPY_GROUP_ID)
      .where("groupGenerationId", "==", currentGenerationId);
    const scoped = await assertSucceeds(
      (collection === "group_posts" ? scopedQuery.limit(21) : scopedQuery).get()
    );
    assert.equal(scoped.size, 1, `${collection} should return only the current generation`);
    await assertFails(
      freshBobDb.collection(collection).where("groupId", "==", HIGH_ENTROPY_GROUP_ID).get()
    );
  }

  const currentInvites = await assertSucceeds(
    newOwnerDb.collection("group_invites")
      .where("groupId", "==", HIGH_ENTROPY_GROUP_ID)
      .where("groupGenerationId", "==", currentGenerationId)
      .get()
  );
  assert.equal(currentInvites.size, 1);
  await assertFails(
    newOwnerDb.collection("group_invites").where("groupId", "==", HIGH_ENTROPY_GROUP_ID).get()
  );

  // Personal owner/sender/author queries remain usable and do not need a generation filter.
  const aliceOwnOutings = await assertSucceeds(
    oldAliceDb.collection("outings").where("ownerId", "==", ALICE_UID).get()
  );
  assert.equal(aliceOwnOutings.size, 1);
  const aliceOwnChats = await assertSucceeds(
    oldAliceDb.collection("chat_messages").where("senderId", "==", ALICE_UID).get()
  );
  assert.equal(aliceOwnChats.size, 1);
  const aliceOwnStories = await assertSucceeds(
    oldAliceDb.collection("stories").where("authorId", "==", ALICE_UID).get()
  );
  assert.equal(aliceOwnStories.size, 1);

  // An old member may rejoin, but only by consuming an invite for the new generation.
  const rejoinToken = "INV-R3J4O5I6-N7M8E9M0-B1E2R3S4-H5A6R7E8";
  await assertSucceeds(createInviteDoc(newOwnerDb, {
    token: rejoinToken,
    groupId: HIGH_ENTROPY_GROUP_ID,
    creatorUid: EVE_UID,
    maxUses: 3,
  }));
  await assertSucceeds(redeemInviteTransactionally(oldAliceDb, rejoinToken, ALICE_UID, "Alice nueva"));
  const rejoinedMember = await assertSucceeds(
    oldAliceDb.collection("groups").doc(HIGH_ENTROPY_GROUP_ID).collection("members").doc(ALICE_UID).get()
  );
  assert.equal(rejoinedMember.data().groupGenerationId, currentGenerationId);
  assert.equal(rejoinedMember.data().role, "MEMBER");
  await assertSucceeds(oldAliceDb.collection("groups").doc(HIGH_ENTROPY_GROUP_ID).get());
});

test("Legacy group (QUEDA-2026): preserves existing members & outings, closes self-join door, supports reversible backfill & v2 invites", async () => {
  const now = new Date();
  const generationId = crypto.randomBytes(16).toString("hex");
  groupGenerationIds.set("QUEDA-2026", generationId);
  // Seed legacy v1 group & outing as they already exist in production
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("groups_id_registry").doc("QUEDA-2026").set({
      groupId: "QUEDA-2026",
      createdBy: ALICE_UID,
      schemaVersion: 2,
      generationId,
      createdAt: now,
    });
    await db.collection("groups").doc("QUEDA-2026").set({
      name: "Grupo Legacy",
      inviteCode: "QUEDA-2026",
      createdBy: ALICE_UID,
      generationId,
      memberIds: [ALICE_UID, BOB_UID],
      memberNames: { [ALICE_UID]: "Alice", [BOB_UID]: "Bob" },
      createdAt: now,
      updatedAt: now,
    });
    await db
      .collection("outings")
      .doc("legacy_outing_1")
      .set(validOutingPayload(ALICE_UID, "QUEDA-2026", now, generationId));
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const carolDb = testEnv.authenticatedContext(CAROL_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();

  // 1. Existing legacy member Bob keeps reading and querying group outings with ZERO disruption
  await assertSucceeds(bobDb.collection("groups").doc("QUEDA-2026").get());
  await assertSucceeds(bobDb.collection("outings").doc("legacy_outing_1").get());
  const legacyOutings = await assertSucceeds(
    bobDb.collection("outings")
      .where("groupId", "==", "QUEDA-2026")
      .where("groupGenerationId", "==", generationId)
      .get()
  );
  assert.equal(legacyOutings.size, 1);
  await assertFails(
    bobDb.collection("outings").doc("legacy_outing_1").collection("rsvps").doc(BOB_UID).set(
      validGroupOutingRsvpPayload({
        outingId: "legacy_outing_1", userId: BOB_UID, groupId: "QUEDA-2026", generationId,
      })
    )
  );
  await assertFails(
    aliceDb.collection("outings").doc("legacy_outing_1").collection("rsvps").doc(ALICE_UID).set(
      validGroupOutingRsvpPayload({
        outingId: "legacy_outing_1", userId: ALICE_UID, groupId: "QUEDA-2026", generationId,
      })
    )
  );

  // 2. Outsider Eve knowing QUEDA-2026 CANNOT read group, CANNOT read legacy outing, and CANNOT self-join!
  await assertFails(eveDb.collection("groups").doc("QUEDA-2026").get());
  await assertFails(eveDb.collection("outings").doc("legacy_outing_1").get());
  await assertFails(
    eveDb.collection("groups").doc("QUEDA-2026").update({
      memberIds: [ALICE_UID, BOB_UID, EVE_UID],
      memberNames: { [ALICE_UID]: "Alice", [BOB_UID]: "Bob", [EVE_UID]: "Eve" },
      updatedAt: new Date(),
    })
  );

  // 3. Legacy member Bob CANNOT backfill himself as OWNER, but CAN backfill himself as MEMBER
  await assertFails(
    bobDb.collection("groups").doc("QUEDA-2026").collection("members").doc(BOB_UID).set({
      userId: BOB_UID,
      groupId: "QUEDA-2026",
      groupGenerationId: generationId,
      displayName: "Bob",
      role: "OWNER",
      inviteToken: "",
      joinedAt: new Date(),
      updatedAt: new Date(),
    })
  );
  await assertSucceeds(
    bobDb.collection("groups").doc("QUEDA-2026").collection("members").doc(BOB_UID).set({
      userId: BOB_UID,
      groupId: "QUEDA-2026",
      groupGenerationId: generationId,
      displayName: "Bob",
      role: "MEMBER",
      inviteToken: "",
      joinedAt: new Date(),
      updatedAt: new Date(),
    })
  );
  await assertSucceeds(
    bobDb.collection("outings").doc("legacy_outing_1").collection("rsvps").doc(BOB_UID).set(
      validGroupOutingRsvpPayload({
        outingId: "legacy_outing_1", userId: BOB_UID, groupId: "QUEDA-2026", generationId,
      })
    )
  );

  // 4. Legacy owner Alice issues a new high-entropy v2 invite for QUEDA-2026 -> Carol joins & reads legacy outing!
  await assertSucceeds(
    createInviteDoc(aliceDb, { token: TOKEN_LEGACY_NEW, groupId: "QUEDA-2026", creatorUid: ALICE_UID, maxUses: 3 })
  );
  await assertSucceeds(redeemInviteTransactionally(carolDb, TOKEN_LEGACY_NEW, CAROL_UID, "Carol"));
  await assertSucceeds(carolDb.collection("groups").doc("QUEDA-2026").get());
  await assertSucceeds(carolDb.collection("outings").doc("legacy_outing_1").get());
  await assertSucceeds(
    carolDb.collection("outings").doc("legacy_outing_1").collection("rsvps").doc(CAROL_UID).set(
      validGroupOutingRsvpPayload({
        outingId: "legacy_outing_1", userId: CAROL_UID, groupId: "QUEDA-2026", generationId,
      })
    )
  );
  const carolOutings = await assertSucceeds(
    carolDb.collection("outings")
      .where("groupId", "==", "QUEDA-2026")
      .where("groupGenerationId", "==", generationId)
      .get()
  );
  assert.equal(carolOutings.size, 1);
});

test("Older v2 groups without generationId or registry fail closed until a trusted migration", async () => {
  const now = new Date();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const groupId = "v2_grp_OLDER8P4R6T8V3W5X7Y9Z2A4B6";

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("groups").doc(groupId).set({
      name: "Grupo v2 anterior",
      createdBy: ALICE_UID,
      schemaVersion: 2,
      createdAt: now,
      updatedAt: now,
    });
    await db.collection("groups").doc(groupId).collection("members").doc(ALICE_UID).set({
      userId: ALICE_UID,
      groupId,
      displayName: "Alice",
      role: "OWNER",
      inviteToken: "",
      joinedAt: now,
      updatedAt: now,
    });
  });

  await assertFails(aliceDb.collection("groups").doc(groupId).get());
  await assertFails(aliceDb.collection("groups").doc(groupId).collection("members").get());
  await assertFails(aliceDb.collection("groups").doc(groupId).update({ name: "Grupo actualizado", updatedAt: new Date() }));
  await assertFails(createInviteDoc(aliceDb, {
    token: TOKEN_LEGACY_NEW,
    groupId,
    creatorUid: ALICE_UID,
  }));
  await assertFails(redeemInviteTransactionally(bobDb, TOKEN_LEGACY_NEW, BOB_UID, "Bob"));
  await assertFails(bobDb.collection("groups").doc(groupId).get());
  await assertFails(
    bobDb.collection("groups").doc(groupId).collection("members")
      .where("groupId", "==", groupId)
      .get()
  );

  const outingRef = aliceDb.collection("outings").doc("older_v2_outing");
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("outings").doc("older_v2_outing").set(
      validOutingPayload(ALICE_UID, groupId, new Date())
    );
  });
  await assertFails(outingRef.get());
  await assertFails(bobDb.collection("outings").where("groupId", "==", groupId).get());
});

test("Generationless descendants stay inaccessible after the same groupId is recreated", async () => {
  const groupId = "v2_grp_RECREATED7P4R6T8V3W5X7Y9Z2A4B6";
  const staleInvite = "INV-O1L2D3G4-E5N6R7O8-U9P0N1O2-S3T4A5L6";
  const oldCreatedAt = new Date(Date.now() - 120_000);
  const newCreatedAt = new Date();
  const generationId = crypto.randomBytes(16).toString("hex");
  const oldOwnerDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const newOwnerDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const newMemberDb = testEnv.authenticatedContext(BOB_UID).firestore();
  groupGenerationIds.delete(groupId);

  // Preserve old children, remove the unsealed parent, and model a trusted migration
  // recreating the same ID with a new registry generation and OWNER membership.
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("groups").doc(groupId).set({
      name: "Grupo anterior", createdBy: ALICE_UID, schemaVersion: 2,
      createdAt: oldCreatedAt, updatedAt: oldCreatedAt,
    });
    for (const [uid, role] of [[ALICE_UID, "OWNER"], [BOB_UID, "MEMBER"]]) {
      await db.collection("groups").doc(groupId).collection("members").doc(uid).set({
        userId: uid, groupId, displayName: "Antiguo", role, inviteToken: "",
        joinedAt: oldCreatedAt, updatedAt: oldCreatedAt,
      });
    }
    await db.collection("group_invites").doc(staleInvite).set({
      token: staleInvite, groupId, groupNamePreview: "Grupo anterior", createdBy: ALICE_UID,
      revoked: false, expiresAt: new Date(Date.now() + 3_600_000), maxUses: 4,
      useCount: 0, lastRedeemedBy: "", createdAt: oldCreatedAt, updatedAt: oldCreatedAt,
    });
    await db.collection("outings").doc("generationless_old_outing").set(
      validOutingPayload(ALICE_UID, groupId, oldCreatedAt)
    );
    await db.collection("chat_messages").doc("generationless_old_chat").set(
      validChatPayload(ALICE_UID, groupId, oldCreatedAt)
    );
    await db.collection("stories").doc("generationless_old_story").set(
      validStoryPayload(ALICE_UID, oldCreatedAt, groupId)
    );
    await db.collection("group_posts").doc("generationless_old_post").set(
      validGroupPost(ALICE_UID, "Antiguo", groupId, oldCreatedAt, "Post viejo")
    );
    await db.collection("groups").doc(groupId).delete();
    await db.collection("groups_id_registry").doc(groupId).set({
      groupId, createdBy: EVE_UID, schemaVersion: 2, generationId, createdAt: newCreatedAt,
    });
    await db.collection("groups").doc(groupId).set({
      name: "Grupo nuevo", createdBy: EVE_UID, schemaVersion: 2,
      generationId, createdAt: newCreatedAt, updatedAt: newCreatedAt,
    });
    await db.collection("groups").doc(groupId).collection("members").doc(EVE_UID).set({
      userId: EVE_UID, groupId, groupGenerationId: generationId, displayName: "Eve",
      role: "OWNER", inviteToken: "", joinedAt: newCreatedAt, updatedAt: newCreatedAt,
    });
  });
  groupGenerationIds.set(groupId, generationId);

  await assertFails(oldOwnerDb.collection("groups").doc(groupId).get());
  const newGroup = await assertSucceeds(newOwnerDb.collection("groups").doc(groupId).get());
  assert.equal(newGroup.data().generationId, generationId);
  await assertFails(newMemberDb.collection("group_invites").doc(staleInvite).get());
  await assertFails(newMemberDb.collection("outings").doc("generationless_old_outing").get());
  await assertFails(newMemberDb.collection("chat_messages").doc("generationless_old_chat").get());
  await assertFails(newMemberDb.collection("stories").doc("generationless_old_story").get());
  await assertFails(newMemberDb.collection("group_posts").doc("generationless_old_post").get());

  const freshInvite = "INV-N3E4W5G6-E7N8E9R0-A1T2I3O4-N5B6O7B8";
  await assertSucceeds(createInviteDoc(newOwnerDb, {
    token: freshInvite, groupId, creatorUid: EVE_UID, maxUses: 2,
  }));
  await assertSucceeds(redeemInviteTransactionally(newMemberDb, freshInvite, BOB_UID, "Bob nuevo"));
  const currentMemberIds = await assertSucceeds(
    newMemberDb.collection("groups").doc(groupId).collection("members")
      .where("groupGenerationId", "==", generationId).get()
  );
  assert.deepEqual(currentMemberIds.docs.map((doc) => doc.id).sort(), [BOB_UID, EVE_UID].sort());
  await assertFails(
    newMemberDb.collection("groups").doc(groupId).collection("members")
      .where("groupId", "==", groupId).get()
  );

  await assertSucceeds(newMemberDb.collection("outings").doc("fresh_generation_outing").set(
    validOutingPayload(BOB_UID, groupId, new Date())
  ));
  await assertSucceeds(newMemberDb.collection("chat_messages").doc("fresh_generation_chat").set(
    validChatPayload(BOB_UID, groupId, new Date())
  ));
  await assertSucceeds(newMemberDb.collection("stories").doc("fresh_generation_story").set(
    validStoryPayload(BOB_UID, new Date(), groupId)
  ));
  await assertSucceeds(newMemberDb.collection("group_posts").doc("fresh_generation_post").set(
    validGroupPost(BOB_UID, "Bob nuevo", groupId, new Date())
  ));

  for (const collection of ["outings", "chat_messages", "stories", "group_posts"]) {
    const freshDocsQuery = newMemberDb.collection(collection)
      .where("groupId", "==", groupId)
      .where("groupGenerationId", "==", generationId);
    const freshDocs = await assertSucceeds(
      (collection === "group_posts" ? freshDocsQuery.limit(21) : freshDocsQuery).get()
    );
    assert.equal(freshDocs.size, 1, `${collection} must return only current-generation data`);
    await assertFails(newMemberDb.collection(collection).where("groupId", "==", groupId).get());
  }

  const freshInvites = await assertSucceeds(
    newOwnerDb.collection("group_invites")
      .where("groupId", "==", groupId)
      .where("groupGenerationId", "==", generationId)
      .get()
  );
  assert.equal(freshInvites.size, 1);
  await assertFails(newOwnerDb.collection("group_invites").where("groupId", "==", groupId).get());
});

// --- ALTO-4 v2 namespace + immutable registry adversarial tests ---
test("ALTO-4: v2 creation requires one atomic registry + group + OWNER batch; legacy IDs fail closed", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const v2Id = "v2_grp_ATOMIC7P4R6T8V3W5X7Y9Z2A4B6";
  const legacyId = "QUEDA-9999";
  const now = new Date();
  const generationId = crypto.randomBytes(16).toString("hex");
  const groupPayload = {
    name: "Atómico", createdBy: ALICE_UID, schemaVersion: 2,
    generationId,
    createdAt: now, updatedAt: now,
  };
  const ownerPayload = {
    userId: ALICE_UID, groupId: v2Id, groupGenerationId: generationId,
    displayName: "Alice", role: "OWNER",
    inviteToken: "", joinedAt: now, updatedAt: now,
  };

  await assertFails(aliceDb.collection("groups").doc(v2Id).set(groupPayload));
  await assertFails(aliceDb.collection("groups_id_registry").doc(v2Id).set({
    groupId: v2Id, createdBy: ALICE_UID, schemaVersion: 2, createdAt: now,
  }));
  await assertFails(aliceDb.collection("groups").doc(legacyId).set({
    name: "Legacy nuevo", createdBy: ALICE_UID, schemaVersion: 2,
    createdAt: now, updatedAt: now,
  }));

  const batch = aliceDb.batch();
  batch.set(aliceDb.collection("groups_id_registry").doc(v2Id), {
    groupId: v2Id, createdBy: ALICE_UID, schemaVersion: 2, generationId, createdAt: now,
  });
  batch.set(aliceDb.collection("groups").doc(v2Id), groupPayload);
  batch.set(aliceDb.collection("groups").doc(v2Id).collection("members").doc(ALICE_UID), ownerPayload);
  await assertSucceeds(batch.commit());
});

test("ALTO-4: registry cannot be forged, read, listed, updated, deleted, or bypassed by a batch", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const v2Id = "v2_grp_REGISTRY7P4R6T8V3W5X7Y9Z2A4B6";
  await assertSucceeds(createV2GroupAtomically(aliceDb, v2Id, ALICE_UID, "Alice"));
  const registry = aliceDb.collection("groups_id_registry").doc(v2Id);

  await assertFails(eveDb.collection("groups_id_registry").doc(v2Id).get());
  await assertFails(eveDb.collection("groups_id_registry").get());
  await assertFails(eveDb.collection("groups_id_registry").doc(v2Id).set({
    groupId: v2Id, createdBy: EVE_UID, schemaVersion: 2, createdAt: new Date(),
  }));
  await assertFails(aliceDb.collection("groups_id_registry").doc(v2Id).update({ createdBy: EVE_UID }));
  await assertFails(aliceDb.collection("groups_id_registry").doc(v2Id).delete());

  // A batch cannot create a registry entry for a missing group or spoof its owner.
  const orphanId = "v2_grp_ORPHAN7P4R6T8V3W5X7Y9Z2A4B6";
  const orphanBatch = eveDb.batch();
  orphanBatch.set(eveDb.collection("groups_id_registry").doc(orphanId), {
    groupId: orphanId, createdBy: EVE_UID, schemaVersion: 2, createdAt: new Date(),
  });
  await assertFails(orphanBatch.commit());
  assert.ok(registry.path.endsWith(v2Id));
});

test("ALTO-4: delete/recreate is permanently blocked by the tombstone, including simultaneous attempts", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const v2Id = "v2_grp_TOMBSTONE7P4R6T8V3W5X7Y9Z2A4B6";
  await assertSucceeds(createV2GroupAtomically(aliceDb, v2Id, ALICE_UID, "Alice"));
  await assertFails(aliceDb.collection("groups").doc(v2Id).delete());

  // Even if a privileged migration removes the parent, the client cannot reuse the ID.
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("groups").doc(v2Id).delete();
  });
  const results = await Promise.allSettled([
    createV2GroupAtomically(aliceDb, v2Id, ALICE_UID, "Alice otra"),
    createV2GroupAtomically(eveDb, v2Id, EVE_UID, "Eve"),
  ]);
  assert.equal(results.filter((r) => r.status === "fulfilled").length, 0);
  assert.equal(results.filter((r) => r.status === "rejected").length, 2);
  await assertFails(aliceDb.collection("groups_id_registry").doc(v2Id).delete());
});

test("Group outings cannot move between groups and require current membership for edits", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const carolDb = testEnv.authenticatedContext(CAROL_UID).firestore();
  const groupId = "v2_grp_FEED7P4R6T8V3W5X7Y9Z2A4B6";
  const otherGroupId = "v2_grp_PRIVATE7P4R6T8V3W5X7Y9Z2A4B6";
  await assertSucceeds(createV2GroupAtomically(aliceDb, groupId, ALICE_UID, "Alice"));
  await assertSucceeds(createV2GroupAtomically(carolDb, otherGroupId, CAROL_UID, "Carol"));
  await assertSucceeds(createInviteDoc(aliceDb, {
    token: TOKEN_MULTI,
    groupId,
    creatorUid: ALICE_UID,
    maxUses: 5,
  }));
  await assertSucceeds(redeemInviteTransactionally(bobDb, TOKEN_MULTI, BOB_UID, "Bob"));

  const outingRef = bobDb.collection("outings").doc("bob_group_outing");
  await assertSucceeds(outingRef.set(validOutingPayload(BOB_UID, groupId, new Date())));
  await assertSucceeds(outingRef.update({ title: "Actualizada", updatedAt: new Date() }));
  const generationId = groupGenerationIds.get(groupId);
  await assertFails(outingRef.update({
    groupGenerationId: crypto.randomBytes(16).toString("hex"),
    updatedAt: new Date(),
  }));
  await assertFails(outingRef.update({
    groupGenerationId: firebase.firestore.FieldValue.delete(),
    updatedAt: new Date(),
  }));
  const outingAfterRejectedGenerationChanges = await assertSucceeds(outingRef.get());
  assert.equal(outingAfterRejectedGenerationChanges.data().groupGenerationId, generationId);
  await assertFails(outingRef.update({ groupId: otherGroupId, updatedAt: new Date() }));

  await assertSucceeds(bobDb.collection("groups").doc(groupId).collection("members").doc(BOB_UID).delete());
  await assertFails(outingRef.update({ title: "Sin membresía", updatedAt: new Date() }));
  await assertFails(outingRef.get());
  await assertFails(outingRef.delete());
});

test("Group outing queries are available to current members, but never to non-members", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const carolDb = testEnv.authenticatedContext(CAROL_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const groupId = "v2_grp_OUTING7P4R6T8V3W5X7Y9Z2A4B6";
  const otherGroupId = "v2_grp_PRIVATE7P4R6T8V3W5X7Y9Z2A4B6";
  await assertSucceeds(createV2GroupAtomically(aliceDb, groupId, ALICE_UID, "Alice"));
  await assertSucceeds(createV2GroupAtomically(carolDb, otherGroupId, CAROL_UID, "Carol"));
  await assertSucceeds(createInviteDoc(aliceDb, {
    token: TOKEN_MULTI,
    groupId,
    creatorUid: ALICE_UID,
    maxUses: 5,
  }));
  await assertSucceeds(redeemInviteTransactionally(bobDb, TOKEN_MULTI, BOB_UID, "Bob"));

  const outingRef = bobDb.collection("outings").doc("bob_group_outing");
  await assertSucceeds(outingRef.set(validOutingPayload(BOB_UID, groupId, new Date())));
  const generationId = groupGenerationIds.get(groupId);
  const memberOutings = await assertSucceeds(
    aliceDb.collection("outings")
      .where("groupId", "==", groupId)
      .where("groupGenerationId", "==", generationId)
      .get()
  );
  assert.equal(memberOutings.size, 1);
  assert.equal(memberOutings.docs[0].data().ownerId, BOB_UID);
  await assertFails(
    aliceDb.collection("outings").where("groupId", "==", groupId).get()
  );
  await assertFails(
    eveDb.collection("outings")
      .where("groupId", "==", groupId)
      .where("groupGenerationId", "==", generationId)
      .get()
  );
  const otherGenerationId = groupGenerationIds.get(otherGroupId);
  await assertFails(
    aliceDb.collection("outings")
      .where("groupId", "==", otherGroupId)
      .where("groupGenerationId", "==", otherGenerationId)
      .get()
  );
});

test("Chat messages keep their group, and group stories differ from personal stories", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const groupId = "v2_grp_NAMECHECK7P4R6T8V3W5X7Y9Z2A4B6";
  await assertSucceeds(createV2GroupAtomically(aliceDb, groupId, ALICE_UID, "Alice"));
  await assertSucceeds(createInviteDoc(aliceDb, {
    token: TOKEN_MULTI,
    groupId,
    creatorUid: ALICE_UID,
    maxUses: 5,
  }));
  await assertSucceeds(redeemInviteTransactionally(bobDb, TOKEN_MULTI, BOB_UID, "Bob"));

  const now = new Date();
  const chatRef = bobDb.collection("chat_messages").doc("bob_group_chat");
  await assertSucceeds(chatRef.set(validChatPayload(BOB_UID, groupId, now)));
  await assertSucceeds(chatRef.update({ text: "Editado", updatedAt: new Date() }));
  await assertFails(chatRef.update({ groupId: "v2_grp_WRONGSEC7P4R6T8V3W5X7Y9Z2A4B6", updatedAt: new Date() }));
  await assertFails(chatRef.update({ senderId: ALICE_UID, updatedAt: new Date() }));
  await assertFails(chatRef.update({ createdAt: new Date(), updatedAt: new Date() }));

  const groupStoryRef = bobDb.collection("stories").doc("bob_group_story");
  await assertSucceeds(groupStoryRef.set(validStoryPayload(BOB_UID, new Date(), groupId)));
  await assertFails(groupStoryRef.update({ caption: "Edición no permitida", updatedAt: new Date() }));
  await assertSucceeds(aliceDb.collection("stories").doc("bob_group_story").update({ likesCount: 1, updatedAt: new Date() }));
  const generationId = groupGenerationIds.get(groupId);
  const groupMessages = await assertSucceeds(
    aliceDb.collection("chat_messages")
      .where("groupId", "==", groupId)
      .where("groupGenerationId", "==", generationId)
      .get()
  );
  assert.equal(groupMessages.size, 1);
  await assertFails(aliceDb.collection("chat_messages").get());
  const groupStories = await assertSucceeds(
    aliceDb.collection("stories")
      .where("groupId", "==", groupId)
      .where("groupGenerationId", "==", generationId)
      .get()
  );
  assert.equal(groupStories.size, 1);
  await assertFails(aliceDb.collection("stories").get());
  await assertFails(
    aliceDb.collection("chat_messages").where("groupId", "==", groupId).get()
  );
  await assertFails(
    aliceDb.collection("stories").where("groupId", "==", groupId).get()
  );
  await assertSucceeds(bobDb.collection("groups").doc(groupId).collection("members").doc(BOB_UID).delete());
  await assertFails(groupStoryRef.update({ likesCount: 2, updatedAt: new Date() }));

  const personalChatRef = bobDb.collection("chat_messages").doc("bob_personal_chat");
  const personalChatPayload = validChatPayload(BOB_UID, "personal_ignored", new Date());
  delete personalChatPayload.groupId;
  await assertSucceeds(personalChatRef.set(personalChatPayload));
  await assertSucceeds(personalChatRef.update({ text: "Mensaje personal", updatedAt: new Date() }));
  await assertSucceeds(bobDb.collection("chat_messages").where("senderId", "==", BOB_UID).get());
  await assertFails(aliceDb.collection("chat_messages").doc("bob_personal_chat").get());

  const personalStoryRef = bobDb.collection("stories").doc("bob_personal_story");
  await assertSucceeds(personalStoryRef.set(validStoryPayload(BOB_UID, new Date())));
  await assertSucceeds(personalStoryRef.update({ caption: "Historia personal", updatedAt: new Date() }));
  await assertFails(aliceDb.collection("stories").doc("bob_personal_story").get());
});

function validGroupPost(authorId, authorName, groupId, ts, text = "Mensaje privado", generationId = groupGenerationIds.get(groupId)) {
  const post = {
    authorId,
    authorName,
    groupId,
    text,
    createdAt: ts,
    updatedAt: ts,
  };
  if (generationId) post.groupGenerationId = generationId;
  return post;
}

function validGroupPostReaction({
  userId,
  postId,
  groupId,
  generationId = groupGenerationIds.get(groupId),
  ...overrides
}) {
  return {
    userId,
    postId,
    groupId,
    groupGenerationId: generationId,
    type: "LIKE",
    createdAt: firebase.firestore.FieldValue.serverTimestamp(),
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
    ...overrides,
  };
}

function validGroupPostComment({
  postId,
  groupId,
  generationId = groupGenerationIds.get(groupId),
  authorId,
  authorName,
  parentCommentId = "",
  text = "Comentario privado",
  isDeleted = false,
  ...overrides
}) {
  return {
    schemaVersion: 1,
    postId,
    groupId,
    groupGenerationId: generationId,
    authorId,
    authorName,
    text: isDeleted ? "" : text,
    parentCommentId,
    isDeleted,
    createdAt: firebase.firestore.FieldValue.serverTimestamp(),
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
    ...overrides,
  };
}

test("Private group feed: v2 member can create, query, read and delete own post", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const anonymousDb = testEnv.unauthenticatedContext().firestore();
  const groupId = "v2_grp_FEED7P4R6T8V3W5X7Y9Z2A4B6";
  await assertSucceeds(createV2GroupAtomically(aliceDb, groupId, ALICE_UID, "Alice"));

  const postId = "post_alice_001";
  const postRef = aliceDb.collection("group_posts").doc(postId);
  await assertSucceeds(postRef.set(validGroupPost(ALICE_UID, "Alice", groupId, new Date())));
  await assertSucceeds(postRef.get());
  const generationId = groupGenerationIds.get(groupId);
  const groupPosts = await assertSucceeds(
    aliceDb.collection("group_posts")
      .where("groupId", "==", groupId)
      .where("groupGenerationId", "==", generationId)
      .limit(21)
      .get()
  );
  assert.equal(groupPosts.size, 1);
  await assertFails(
    aliceDb.collection("group_posts")
      .where("groupId", "==", groupId)
      .where("groupGenerationId", "==", generationId)
      .limit(22)
      .get()
  );
  await assertFails(
    aliceDb.collection("group_posts")
      .where("groupId", "==", groupId)
      .where("groupGenerationId", "==", generationId)
      .get()
  );
  await assertFails(aliceDb.collection("group_posts").where("groupId", "==", groupId).get());
  await assertFails(aliceDb.collection("group_posts").get());
  await assertFails(postRef.update({ text: "Editado", updatedAt: new Date() }));
  const beforeEdit = await assertSucceeds(postRef.get());
  await assertSucceeds(postRef.update({
    text: "Texto corregido por Alice",
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));
  const afterEdit = await assertSucceeds(postRef.get());
  assert.equal(afterEdit.get("text"), "Texto corregido por Alice");
  for (const field of ["authorId", "authorName", "groupId", "groupGenerationId", "createdAt"]) {
    assert.deepEqual(afterEdit.get(field), beforeEdit.get(field));
  }
  assert.ok(afterEdit.get("updatedAt").toMillis() >= beforeEdit.get("updatedAt").toMillis());

  const edit = (db, changes = {}) => db.collection("group_posts").doc(postId).update({
    text: "Texto corregido por otra cuenta",
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
    ...changes,
  });
  await assertFails(edit(bobDb));
  await assertFails(edit(eveDb));
  await assertFails(edit(anonymousDb));
  await assertFails(postRef.update({
    text: "Intento de cambiar autor",
    authorId: BOB_UID,
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));
  await assertFails(postRef.update({
    text: "Intento de cambiar nombre",
    authorName: "Nombre falsificado",
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));
  await assertFails(postRef.update({
    text: "Intento de cambiar grupo",
    groupId: "v2_grp_OTHER7P4R6T8V3W5X7Y9Z2A4B6",
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));
  await assertFails(postRef.update({
    text: "Intento de cambiar generación",
    groupGenerationId: "0".repeat(32),
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));
  await assertFails(postRef.update({
    text: "Intento de cambiar fecha de creación",
    createdAt: firebase.firestore.FieldValue.serverTimestamp(),
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));
  await assertFails(postRef.update({ text: "   ", updatedAt: firebase.firestore.FieldValue.serverTimestamp() }));
  await assertFails(postRef.update({ text: "x".repeat(2001), updatedAt: firebase.firestore.FieldValue.serverTimestamp() }));
  await assertFails(postRef.update({ text: "Marca falsa", updatedAt: new Date(0) }));
  await assertFails(postRef.update({
    text: "Campo adicional",
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
    unexpectedField: true,
  }));
  await assertSucceeds(postRef.delete());
});

test("Private group post edit: an old group generation cannot be edited", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const groupId = "v2_grp_OLDEDIT7P4R6T8V3W5X7Y9Z2A4B6";
  await assertSucceeds(createV2GroupAtomically(aliceDb, groupId, ALICE_UID, "Alice"));
  const currentGeneration = groupGenerationIds.get(groupId);
  const staleGeneration = currentGeneration === "0".repeat(32) ? "1".repeat(32) : "0".repeat(32);
  const postId = "post_old_generation_001";
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("group_posts").doc(postId).set(
      validGroupPost(ALICE_UID, "Alice", groupId, new Date(), "Historical post", staleGeneration)
    );
  });

  await assertFails(aliceDb.collection("group_posts").doc(postId).update({
    text: "Attempt to edit old generation",
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));
});

test("Private group feed: non-member cannot read, query, create or delete posts", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const groupId = "v2_grp_PRIVATE7P4R6T8V3W5X7Y9Z2A4B6";
  await assertSucceeds(createV2GroupAtomically(aliceDb, groupId, ALICE_UID, "Alice"));
  const postRef = aliceDb.collection("group_posts").doc("post_private_001");
  await assertSucceeds(postRef.set(validGroupPost(ALICE_UID, "Alice", groupId, new Date())));

  await assertFails(eveDb.collection("group_posts").doc("post_private_001").get());
  await assertFails(
    eveDb.collection("group_posts")
      .where("groupId", "==", groupId)
      .where("groupGenerationId", "==", groupGenerationIds.get(groupId))
      .limit(21)
      .get()
  );
  await assertFails(
    eveDb.collection("group_posts").doc("post_eve_001").set(
      validGroupPost(EVE_UID, "Eve", groupId, new Date())
    )
  );
  await assertFails(eveDb.collection("group_posts").doc("post_private_001").update({
    text: "Intento de edición de miembro ajeno",
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));
  await assertFails(eveDb.collection("group_posts").doc("post_private_001").delete());
});

test("Private group post likes: current members can access only their own reaction document", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const groupId = "v2_grp_LIKES7P4R6T8V3W5X7Y9Z2A4B6";
  await assertSucceeds(createV2GroupAtomically(aliceDb, groupId, ALICE_UID, "Alice"));
  const generationId = groupGenerationIds.get(groupId);
  const groupStart = (await aliceDb.collection("groups").doc(groupId).get()).data().createdAt;
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("groups").doc(groupId).collection("members").doc(BOB_UID).set({
      userId: BOB_UID,
      groupId,
      groupGenerationId: generationId,
      displayName: "Bob",
      role: "MEMBER",
      inviteToken: "",
      joinedAt: groupStart,
      updatedAt: groupStart,
    });
  });

  const postId = "post_likes_001";
  const postRef = aliceDb.collection("group_posts").doc(postId);
  await assertSucceeds(postRef.set(validGroupPost(ALICE_UID, "Alice", groupId, new Date())));
  const aliceReaction = postRef.collection("reactions").doc(ALICE_UID);
  const bobReaction = bobDb.collection("group_posts").doc(postId).collection("reactions").doc(BOB_UID);

  const missingOwnReaction = await assertSucceeds(aliceReaction.get());
  assert.equal(missingOwnReaction.exists, false);
  await assertSucceeds(aliceReaction.set(validGroupPostReaction({
    userId: ALICE_UID,
    postId,
    groupId,
  })));
  assert.equal((await assertSucceeds(aliceReaction.get())).data().type, "LIKE");
  await assertFails(aliceReaction.update({ type: "NONE", updatedAt: new Date() }));

  await assertFails(bobDb.collection("group_posts").doc(postId).collection("reactions").doc(ALICE_UID).get());
  await assertFails(bobDb.collection("group_posts").doc(postId).collection("reactions").doc(ALICE_UID).set(
    validGroupPostReaction({ userId: BOB_UID, postId, groupId })
  ));
  await assertSucceeds(bobReaction.set(validGroupPostReaction({ userId: BOB_UID, postId, groupId })));
  await assertFails(aliceDb.collection("group_posts").doc(postId).collection("reactions").doc(BOB_UID).get());
  await assertFails(postRef.collection("reactions").get());
  await assertFails(eveDb.collection("group_posts").doc(postId).collection("reactions").doc(EVE_UID).get());
  await assertFails(eveDb.collection("group_posts").doc(postId).collection("reactions").doc(EVE_UID).set(
    validGroupPostReaction({ userId: EVE_UID, postId, groupId })
  ));

  assert.equal((await assertSucceeds(postRef.get())).data().likesCount, undefined);
  await assertFails(postRef.update({ likesCount: 1, updatedAt: new Date() }));
  await assertSucceeds(aliceReaction.delete());
  await assertSucceeds(bobReaction.delete());
});

test("Private group post likes: reject invalid payloads, missing posts, and stale generations", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const groupId = "v2_grp_LIKEFENCE7P4R6T8V3W5X7Y9Z";
  await assertSucceeds(createV2GroupAtomically(aliceDb, groupId, ALICE_UID, "Alice"));
  const generationId = groupGenerationIds.get(groupId);
  const postId = "post_like_fence";
  const postRef = aliceDb.collection("group_posts").doc(postId);
  await assertSucceeds(postRef.set(validGroupPost(ALICE_UID, "Alice", groupId, new Date())));

  const ownReactionRef = postRef.collection("reactions").doc(ALICE_UID);
  const validPayload = validGroupPostReaction({ userId: ALICE_UID, postId, groupId });
  await assertFails(ownReactionRef.set({ ...validPayload, groupGenerationId: "0".repeat(32) }));
  await assertFails(ownReactionRef.set({ ...validPayload, unapproved: true }));
  await assertFails(ownReactionRef.set({
    ...validGroupPostReaction({ userId: ALICE_UID, postId, groupId }),
    createdAt: new Date(),
  }));
  await assertFails(ownReactionRef.set(validGroupPostReaction({ userId: BOB_UID, postId, groupId })));
  await assertFails(
    aliceDb.collection("group_posts").doc("missing-post").collection("reactions").doc(ALICE_UID).get()
  );
  await assertFails(
    aliceDb.collection("group_posts").doc("missing-post").collection("reactions").doc(ALICE_UID).set(
      validGroupPostReaction({ userId: ALICE_UID, postId: "missing-post", groupId })
    )
  );

  const groupStart = (await aliceDb.collection("groups").doc(groupId).get()).data().createdAt;
  const staleGeneration = generationId === "0".repeat(32) ? "1".repeat(32) : "0".repeat(32);
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("group_posts").doc("post_stale_like").set(
      validGroupPost(
        ALICE_UID,
        "Alice",
        groupId,
        new Date(groupStart.toMillis() - 60_000),
        "Publicación de generación anterior",
        staleGeneration
      )
    );
  });
  const staleReaction = aliceDb.collection("group_posts").doc("post_stale_like").collection("reactions").doc(ALICE_UID);
  await assertFails(staleReaction.get());
  await assertFails(staleReaction.set(validGroupPostReaction({
    userId: ALICE_UID,
    postId: "post_stale_like",
    groupId,
    generationId,
  })));
});

test("Private group post comments: current members can read bounded pages and reply only once", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const groupId = "v2_grp_COMMENTS7P4R6T8V3W5X7Y9Z";
  const generationId = await createV2GroupAtomically(aliceDb, groupId, ALICE_UID, "Alice");
  const groupStart = (await aliceDb.collection("groups").doc(groupId).get()).data().createdAt;
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("groups").doc(groupId).collection("members").doc(BOB_UID).set({
      userId: BOB_UID,
      groupId,
      groupGenerationId: generationId,
      displayName: "Bob",
      role: "MEMBER",
      inviteToken: "",
      joinedAt: groupStart,
      updatedAt: groupStart,
    });
  });

  const postId = "post_comments_private";
  const postRef = aliceDb.collection("group_posts").doc(postId);
  await assertSucceeds(postRef.set(validGroupPost(ALICE_UID, "Alice", groupId, new Date())));
  const commentsRef = postRef.collection("comments");
  const rootId = "comment_root_001";
  const rootRef = commentsRef.doc(rootId);
  await assertSucceeds(rootRef.set(validGroupPostComment({
    postId, groupId, authorId: ALICE_UID, authorName: "Alice",
  })));
  assert.equal((await assertSucceeds(bobDb.collection("group_posts").doc(postId).collection("comments").doc(rootId).get())).data().text,
    "Comentario privado");

  const rootQuery = commentsRef
    .where("schemaVersion", "==", 1)
    .where("postId", "==", postId)
    .where("groupId", "==", groupId)
    .where("groupGenerationId", "==", generationId)
    .where("parentCommentId", "==", "");
  const rootPage = await assertSucceeds(rootQuery.limit(21).get());
  assert.equal(rootPage.size, 1);
  await assertFails(rootQuery.limit(22).get());
  await assertFails(rootQuery.get());
  await assertFails(commentsRef.limit(21).get());
  await assertFails(aliceDb.collectionGroup("comments").get());

  const replyId = "comment_bob_reply_001";
  const bobCommentsRef = bobDb.collection("group_posts").doc(postId).collection("comments");
  const replyCollectionRef = bobCommentsRef.doc(rootId).collection("replies");
  const replyRef = replyCollectionRef.doc(replyId);
  await assertSucceeds(replyRef.set(validGroupPostComment({
    postId,
    groupId,
    authorId: BOB_UID,
    authorName: "Bob",
    parentCommentId: rootId,
    text: "Respuesta válida",
  })));
  assert.equal((await assertSucceeds(replyRef.get())).data().text, "Respuesta válida");
  const replyPage = await assertSucceeds(
    replyCollectionRef
      .where("postId", "==", postId)
      .where("groupId", "==", groupId)
      .where("groupGenerationId", "==", generationId)
      .where("parentCommentId", "==", rootId)
      .where("schemaVersion", "==", 1)
      .limit(21)
      .get()
  );
  assert.equal(replyPage.size, 1);
  await assertFails(replyCollectionRef.limit(21).get());
  await assertFails(bobDb.collectionGroup("replies").get());
  await assertFails(replyRef.collection("replies").doc("comment_nested_reply").set(validGroupPostComment({
    postId,
    groupId,
    authorId: BOB_UID,
    authorName: "Bob",
    parentCommentId: replyId,
    text: "No se permite responder a una respuesta",
  })));

  await assertFails(eveDb.collection("group_posts").doc(postId).collection("comments").doc(rootId).get());
  await assertFails(eveDb.collection("group_posts").doc(postId).collection("comments")
    .doc(rootId).collection("replies").doc(replyId).get());
  await assertFails(eveDb.collection("group_posts").doc(postId).collection("comments").doc("eve_comment").set(
    validGroupPostComment({ postId, groupId, authorId: EVE_UID, authorName: "Eve" })
  ));
});

test("Private group post comment pages reject wrong-group and stale-generation roots", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const groupId = "v2_grp_COMMENTLISTBIND7P4R6T8V3W5X7Y9Z";
  const generationId = await createV2GroupAtomically(aliceDb, groupId, ALICE_UID, "Alice");
  const postId = "post_comment_list_binding";
  const commentsRef = aliceDb.collection("group_posts").doc(postId).collection("comments");
  await assertSucceeds(
    aliceDb.collection("group_posts").doc(postId).set(validGroupPost(ALICE_UID, "Alice", groupId, new Date()))
  );
  await assertSucceeds(commentsRef.doc("valid_root").set(validGroupPostComment({
    postId, groupId, authorId: ALICE_UID, authorName: "Alice",
  })));

  const otherGroupId = "v2_grp_OTHERCOMMENT7P4R6T8V3W5X7Y9Z";
  const staleGenerationId = generationId === "0".repeat(32) ? "1".repeat(32) : "0".repeat(32);
  const importedAt = new Date();
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const adminComments = ctx.firestore().collection("group_posts").doc(postId).collection("comments");
    await adminComments.doc("imported_wrong_group").set(validGroupPostComment({
      postId,
      groupId: otherGroupId,
      generationId,
      authorId: ALICE_UID,
      authorName: "Alice",
      createdAt: importedAt,
      updatedAt: importedAt,
    }));
    await adminComments.doc("imported_stale_generation").set(validGroupPostComment({
      postId,
      groupId,
      generationId: staleGenerationId,
      authorId: ALICE_UID,
      authorName: "Alice",
      createdAt: importedAt,
      updatedAt: importedAt,
    }));
  });

  // The schema/post/thread filters alone cannot safely list imported v1 documents.
  await assertFails(commentsRef
    .where("schemaVersion", "==", 1)
    .where("postId", "==", postId)
    .where("parentCommentId", "==", "")
    .limit(21)
    .get());

  // Current scope filters both prove authorization and keep malformed imported records out of pages.
  const currentPage = await assertSucceeds(commentsRef
    .where("schemaVersion", "==", 1)
    .where("postId", "==", postId)
    .where("groupId", "==", groupId)
    .where("groupGenerationId", "==", generationId)
    .where("parentCommentId", "==", "")
    .limit(21)
    .get());
  assert.deepEqual(currentPage.docs.map((document) => document.id), ["valid_root"]);
});

test("Private group post comments: validate payloads, bind generations, and allow only author edits/soft deletion", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const groupId = "v2_grp_COMMENTFENCE7P4R6T8V3W5X7Y9Z";
  const generationId = await createV2GroupAtomically(aliceDb, groupId, ALICE_UID, "Alice");
  const groupStart = (await aliceDb.collection("groups").doc(groupId).get()).data().createdAt;
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("groups").doc(groupId).collection("members").doc(BOB_UID).set({
      userId: BOB_UID,
      groupId,
      groupGenerationId: generationId,
      displayName: "Bob",
      role: "MEMBER",
      inviteToken: "",
      joinedAt: groupStart,
      updatedAt: groupStart,
    });
  });

  const postId = "post_comment_fence";
  const postRef = aliceDb.collection("group_posts").doc(postId);
  await assertSucceeds(postRef.set(validGroupPost(ALICE_UID, "Alice", groupId, new Date())));
  const commentsRef = postRef.collection("comments");
  const basePayload = validGroupPostComment({
    postId, groupId, authorId: ALICE_UID, authorName: "Alice",
  });
  await assertFails(commentsRef.doc("comment_extra_field").set({ ...basePayload, isAdmin: true }));
  await assertFails(commentsRef.doc("comment_wrong_author").set({ ...basePayload, authorId: BOB_UID }));
  await assertFails(commentsRef.doc("comment_name_spoof").set({ ...basePayload, authorName: "Bob" }));
  await assertFails(commentsRef.doc("comment_wrong_post").set({ ...basePayload, postId: "other_post" }));
  await assertFails(commentsRef.doc("comment_wrong_generation").set({
    ...basePayload,
    groupGenerationId: generationId === "0".repeat(32) ? "1".repeat(32) : "0".repeat(32),
  }));
  await assertFails(commentsRef.doc("comment_bad_parent").set({ ...basePayload, parentCommentId: "bad/path" }));
  await assertFails(commentsRef.doc("comment_oversize").set({ ...basePayload, text: "x".repeat(1001) }));
  await assertFails(commentsRef.doc("comment_client_time").set({
    ...basePayload,
    createdAt: new Date(),
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));
  await assertFails(
    aliceDb.collection("group_posts").doc("missing_comment_post").collection("comments").doc("orphan_comment").get()
  );
  await assertFails(
    aliceDb.collection("group_posts").doc("missing_comment_post").collection("comments").doc("orphan_comment").set(
      validGroupPostComment({ postId: "missing_comment_post", groupId, authorId: ALICE_UID, authorName: "Alice" })
    )
  );

  const rootRef = commentsRef.doc("comment_edit_delete");
  await assertSucceeds(rootRef.set(basePayload));
  const malformedRootRef = commentsRef.doc("comment_malformed_read");
  const malformedReplyRef = rootRef.collection("replies").doc("reply_malformed_read");
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const adminComments = ctx.firestore().collection("group_posts").doc(postId).collection("comments");
    await adminComments.doc("comment_malformed_read").set({ ...basePayload, authorName: "", schemaVersion: 0 });
    await adminComments.doc("comment_edit_delete").collection("replies").doc("reply_malformed_read").set({
      ...basePayload,
      authorName: "",
      schemaVersion: 0,
      parentCommentId: "comment_edit_delete",
    });
  });
  await assertFails(malformedRootRef.get());
  await assertFails(commentsRef
    .where("postId", "==", postId)
    .where("groupId", "==", groupId)
    .where("groupGenerationId", "==", generationId)
    .where("parentCommentId", "==", "")
    .limit(21)
    .get());
  const safeRootPage = await assertSucceeds(commentsRef
    .where("schemaVersion", "==", 1)
    .where("postId", "==", postId)
    .where("groupId", "==", groupId)
    .where("groupGenerationId", "==", generationId)
    .where("parentCommentId", "==", "")
    .limit(21)
    .get());
  assert.deepEqual(safeRootPage.docs.map((document) => document.id), ["comment_edit_delete"]);
  await assertFails(malformedReplyRef.get());
  const safeReplyPage = await assertSucceeds(rootRef.collection("replies")
    .where("schemaVersion", "==", 1)
    .where("postId", "==", postId)
    .where("groupId", "==", groupId)
    .where("groupGenerationId", "==", generationId)
    .where("parentCommentId", "==", rootRef.id)
    .limit(21)
    .get());
  assert.equal(safeReplyPage.size, 0);
  await assertFails(rootRef.delete());
  await assertFails(bobDb.collection("group_posts").doc(postId).collection("comments").doc("comment_edit_delete")
    .update({ text: "Bob no puede editar", updatedAt: firebase.firestore.FieldValue.serverTimestamp() }));
  await assertSucceeds(rootRef.update({ text: "Comentario editado", updatedAt: firebase.firestore.FieldValue.serverTimestamp() }));
  assert.equal((await assertSucceeds(rootRef.get())).data().text, "Comentario editado");
  await assertFails(rootRef.update({ authorId: BOB_UID, updatedAt: firebase.firestore.FieldValue.serverTimestamp() }));
  await assertFails(rootRef.update({ parentCommentId: "other_root", updatedAt: firebase.firestore.FieldValue.serverTimestamp() }));
  await assertSucceeds(rootRef.update({
    text: "",
    isDeleted: true,
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));
  const deletedRoot = (await assertSucceeds(rootRef.get())).data();
  assert.equal(deletedRoot.isDeleted, true);
  assert.equal(deletedRoot.text, "");
  await assertFails(rootRef.update({
    text: "Restaurado",
    isDeleted: false,
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));
  await assertFails(commentsRef.doc("comment_edit_delete").collection("replies").doc("reply_to_deleted").set(validGroupPostComment({
    postId,
    groupId,
    authorId: BOB_UID,
    authorName: "Bob",
    parentCommentId: "comment_edit_delete",
  })));

  const staleGeneration = generationId === "0".repeat(32) ? "1".repeat(32) : "0".repeat(32);
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    const stalePostId = "post_stale_comment_generation";
    const stalePostRef = db.collection("group_posts").doc(stalePostId);
    const oldTimestamp = new Date(groupStart.toMillis() - 60_000);
    await stalePostRef.set(validGroupPost(ALICE_UID, "Alice", groupId, oldTimestamp, "Antigua", staleGeneration));
    await stalePostRef.collection("comments").doc("stale_comment").set({
      schemaVersion: 1,
      postId: stalePostId,
      groupId,
      groupGenerationId: staleGeneration,
      authorId: ALICE_UID,
      authorName: "Alice",
      text: "Comentario antiguo",
      parentCommentId: "",
      isDeleted: false,
      createdAt: oldTimestamp,
      updatedAt: oldTimestamp,
    });
  });
  await assertFails(
    aliceDb.collection("group_posts").doc("post_stale_comment_generation").collection("comments").doc("stale_comment").get()
  );
  await assertFails(
    aliceDb.collection("group_posts").doc("post_stale_comment_generation").collection("comments")
      .where("schemaVersion", "==", 1)
      .where("postId", "==", "post_stale_comment_generation")
      .where("groupId", "==", groupId)
      .where("groupGenerationId", "==", staleGeneration)
      .where("parentCommentId", "==", "")
      .limit(21)
      .get()
  );
});

test("Private group feed: legacy member arrays alone do not grant feed access or allow name spoofing", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const groupId = "LEGACY-FEED-001";
  const now = new Date();
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("groups").doc(groupId).set({
      name: "Legacy",
      inviteCode: "LEGACY-FEED-001",
      createdBy: ALICE_UID,
      memberIds: [ALICE_UID],
      memberNames: { [ALICE_UID]: "Alice" },
      createdAt: now,
      updatedAt: now,
    });
  });

  await assertFails(
    aliceDb.collection("group_posts").doc("legacy_post").set(
      validGroupPost(ALICE_UID, "Alice", groupId, new Date())
    )
  );
  await assertFails(
    aliceDb.collection("group_posts")
      .where("groupId", "==", groupId)
      .where("groupGenerationId", "==", "0".repeat(32))
      .limit(21)
      .get()
  );

  const v2GroupId = "v2_grp_NAMECHECK7P4R6T8V3W5X7Y9Z2A4B6";
  await assertSucceeds(createV2GroupAtomically(aliceDb, v2GroupId, ALICE_UID, "Alice"));
  await assertFails(
    aliceDb.collection("group_posts").doc("post_spoofed_name").set(
      validGroupPost(ALICE_UID, "Bob", v2GroupId, new Date())
    )
  );
});

test("Private group feed: queries stay in-group and fence stale generations", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const carolDb = testEnv.authenticatedContext(CAROL_UID).firestore();
  const groupId = "v2_grp_FEED7P4R6T8V3W5X7Y9Z2A4B6";
  const otherGroupId = "v2_grp_PRIVATE7P4R6T8V3W5X7Y9Z2A4B6";
  await assertSucceeds(createV2GroupAtomically(aliceDb, groupId, ALICE_UID, "Alice"));
  await assertSucceeds(createV2GroupAtomically(carolDb, otherGroupId, CAROL_UID, "Carol"));
  const groupStart = (await aliceDb.collection("groups").doc(groupId).get()).data().createdAt;
  const groupGenerationId = groupGenerationIds.get(groupId);
  const otherGroupGenerationId = groupGenerationIds.get(otherGroupId);

  await assertSucceeds(
    aliceDb.collection("group_posts").doc("post_alice_fresh")
      .set(validGroupPost(ALICE_UID, "Alice", groupId, new Date()))
  );
  await assertSucceeds(
    carolDb.collection("group_posts").doc("post_carol_other")
      .set(validGroupPost(CAROL_UID, "Carol", otherGroupId, new Date()))
  );

  const ownPosts = await assertSucceeds(
    aliceDb.collection("group_posts")
      .where("groupId", "==", groupId)
      .where("groupGenerationId", "==", groupGenerationId)
      .limit(21)
      .get()
  );
  assert.equal(ownPosts.size, 1);
  await assertFails(
    aliceDb.collection("group_posts")
      .where("groupId", "==", otherGroupId)
      .where("groupGenerationId", "==", otherGroupGenerationId)
      .limit(21)
      .get()
  );
  await assertFails(aliceDb.collection("group_posts").get());
  await assertFails(aliceDb.collection("group_posts").where("groupId", "==", groupId).get());

  const staleCreatedAt = new Date(groupStart.toMillis() - 60_000);
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("group_posts").doc("post_stale_generation").set(
      validGroupPost(ALICE_UID, "Alice", groupId, staleCreatedAt, "Mensaje antiguo", "0".repeat(32))
    );
  });
  await assertFails(aliceDb.collection("group_posts").doc("post_stale_generation").get());
  await assertFails(aliceDb.collection("group_posts").doc("post_stale_generation").delete());
  await assertFails(
    aliceDb.collection("group_posts")
      .where("groupId", "==", groupId)
      .where("groupGenerationId", "==", "0".repeat(32))
      .limit(21)
      .get()
  );
  const currentPosts = await assertSucceeds(
    aliceDb.collection("group_posts")
      .where("groupId", "==", groupId)
      .where("groupGenerationId", "==", groupGenerationId)
      .limit(21)
      .get()
  );
  assert.equal(currentPosts.size, 1);

  await assertFails(
    aliceDb.collection("group_posts").doc("post_forged_stale_timestamp").set(
      validGroupPost(ALICE_UID, "Alice", groupId, staleCreatedAt, "Mensaje antiguo", groupGenerationId)
    )
  );
});

function validPublicProfilePayload(userId, username, overrides = {}) {
  return {
    schemaVersion: 1,
    userId,
    username,
    usernameLower: username.toLowerCase(),
    bio: "Public bio",
    avatarUrl: "",
    discoverable: true,
    createdAt: firebase.firestore.FieldValue.serverTimestamp(),
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
    ...overrides,
  };
}

function validPublicProfileHandlePayload(userId, username) {
  return {
    schemaVersion: 1,
    usernameLower: username.toLowerCase(),
    userId,
  };
}

async function seedPublicCommentUser(db, userId, username) {
  await assertSucceeds(db.collection("users").doc(userId).set(
    validPrivateUserProfilePayload(userId, username)
  ));
  const batch = db.batch();
  batch.set(db.collection("public_profiles").doc(userId), validPublicProfilePayload(userId, username));
  batch.set(
    db.collection("public_profile_handles").doc(username.toLowerCase()),
    validPublicProfileHandlePayload(userId, username)
  );
  await assertSucceeds(batch.commit());
}

function validPrivateUserProfilePayload(userId, username) {
  return {
    userId,
    username,
    bio: "Private bio",
    avatarUrl: "",
    curiosities: [],
    groupId: "",
    groupInviteCode: "",
    groupName: "",
    gamesHighScore: 0,
    createdAt: firebase.firestore.FieldValue.serverTimestamp(),
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
  };
}

function validPublicFeedIndexPayload(authorId, postIds = []) {
  return {
    authorId,
    postIds,
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
  };
}

function validPublicPostPayload(authorId, authorName, overrides = {}) {
  return {
    schemaVersion: 1,
    authorId,
    authorName,
    authorAvatarUrl: "",
    text: "A public Adora post",
    visibility: "PUBLIC",
    createdAt: firebase.firestore.FieldValue.serverTimestamp(),
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
    ...overrides,
  };
}

function validPublicStorySharePayload(authorId, authorName, postId, overrides = {}) {
  return {
    schemaVersion: 1,
    authorId,
    authorName,
    authorAvatarUrl: "",
    postId,
    createdAt: firebase.firestore.FieldValue.serverTimestamp(),
    ...overrides,
  };
}

function validPublicTextStoryPayload(authorId, authorName, text, overrides = {}) {
  return {
    schemaVersion: 2,
    authorId,
    authorName,
    authorAvatarUrl: "",
    text,
    createdAt: firebase.firestore.FieldValue.serverTimestamp(),
    ...overrides,
  };
}

function validPublicMediaStoryPayload(
  authorId,
  authorName,
  mediaId,
  mediaType = "IMAGE",
  videoDurationMillis = 0,
  overrides = {}
) {
  const assetName = mediaType === "IMAGE" ? "image" : "video";
  return {
    schemaVersion: 3,
    authorId,
    authorName,
    authorAvatarUrl: "",
    mediaId,
    mediaType,
    mediaPath: `public-stories/${authorId}/${mediaId}/${assetName}`,
    videoDurationMillis,
    createdAt: firebase.firestore.FieldValue.serverTimestamp(),
    ...overrides,
  };
}

function validPublicPostLikePayload(userId, postId, overrides = {}) {
  return {
    schemaVersion: 1,
    userId,
    postId,
    createdAt: firebase.firestore.FieldValue.serverTimestamp(),
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
    ...overrides,
  };
}

function validPublicPostTombstonePayload(postId, overrides = {}) {
  return { postId, ...overrides };
}

function validPrivatePublicPostSavePayload(userId, postId, overrides = {}) {
  return {
    schemaVersion: 1,
    userId,
    postId,
    savedAt: firebase.firestore.FieldValue.serverTimestamp(),
    ...overrides,
  };
}

function validPublicPostCommentPayload({
  postId,
  parentCommentId = "",
  authorId,
  authorName,
  authorAvatarUrl = "",
  text = "Comentario público",
  isDeleted = false,
  ...overrides
}) {
  return {
    schemaVersion: 1,
    postId,
    parentCommentId,
    authorId,
    authorName,
    authorAvatarUrl,
    text: isDeleted ? "" : text,
    isDeleted,
    createdAt: firebase.firestore.FieldValue.serverTimestamp(),
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
    ...overrides,
  };
}

function publicPostCommentIndexCollection(db, postId, parentCommentId = "") {
  const conversationId = parentCommentId || "root";
  return db.collection("public_posts").doc(postId)
    .collection("public_comment_indexes").doc(conversationId).collection("comments");
}

function publicPostCommentLocation(commentRef) {
  const path = commentRef.path.split("/");
  if (path[0] !== "public_posts" || path[2] !== "public_comments") {
    throw new Error(`Unexpected public comment path: ${commentRef.path}`);
  }
  if (path.length === 4) return { postId: path[1], parentCommentId: "" };
  if (path.length === 6 && path[4] === "public_replies") {
    return { postId: path[1], parentCommentId: path[3] };
  }
  throw new Error(`Unexpected public comment path: ${commentRef.path}`);
}

function publicPostCommentIndexRef(db, postId, parentCommentId, commentId) {
  return publicPostCommentIndexCollection(db, postId, parentCommentId).doc(commentId);
}

function validPublicPostCommentIndexPayload(postId, parentCommentId = "") {
  return {
    schemaVersion: 1,
    postId,
    parentCommentId,
    createdAt: firebase.firestore.FieldValue.serverTimestamp(),
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
  };
}

function createPublicPostCommentWithIndex(db, commentRef, payload) {
  const { postId, parentCommentId } = publicPostCommentLocation(commentRef);
  const indexRef = publicPostCommentIndexRef(
    db, postId, parentCommentId, commentRef.id
  );
  const batch = db.batch();
  batch.set(commentRef, payload);
  batch.set(indexRef, validPublicPostCommentIndexPayload(postId, parentCommentId));
  return batch.commit();
}

function publicSocialActivityRef(db, recipientId, activityId) {
  return db.collection("social_notifications").doc(recipientId)
    .collection("items").doc(activityId);
}

function validPublicSocialActivityPayload({
  targetId,
  actorId,
  actorName,
  type,
  postAuthorId,
  postId,
  commentId,
  parentCommentId = "",
  ...overrides
}) {
  return {
    schemaVersion: 1,
    targetId,
    actorId,
    actorName,
    type,
    postAuthorId,
    postId,
    commentId,
    parentCommentId,
    createdAt: firebase.firestore.FieldValue.serverTimestamp(),
    readAt: null,
    ...overrides,
  };
}

function validPublicSocialActivityDedupePayload({
  actorId,
  type,
  targetId,
  postId = "",
  activityId,
  ...overrides
}) {
  return {
    schemaVersion: 1,
    actorId,
    type,
    targetId,
    postId,
    activityId,
    createdAt: firebase.firestore.FieldValue.serverTimestamp(),
    ...overrides,
  };
}

function createPublicPostCommentWithActivity(db, commentRef, commentPayload, activity) {
  const { postId, parentCommentId } = publicPostCommentLocation(commentRef);
  const indexRef = publicPostCommentIndexRef(db, postId, parentCommentId, commentRef.id);
  const activityId = activity.type === "COMMENT"
    ? `public_activity_comment_${commentRef.id}`
    : `public_activity_reply_${parentCommentId}_${commentRef.id}`;
  const batch = db.batch();
  batch.set(commentRef, commentPayload);
  batch.set(indexRef, validPublicPostCommentIndexPayload(postId, parentCommentId));
  batch.set(
    publicSocialActivityRef(db, activity.targetId, activityId),
    validPublicSocialActivityPayload({
      ...activity,
      postId,
      commentId: commentRef.id,
      parentCommentId,
    })
  );
  return batch.commit();
}

function createPublicPostCommentInTransaction(transaction, db, commentRef, payload) {
  const { postId, parentCommentId } = publicPostCommentLocation(commentRef);
  const indexRef = publicPostCommentIndexRef(
    db, postId, parentCommentId, commentRef.id
  );
  transaction.set(commentRef, payload);
  transaction.set(indexRef, validPublicPostCommentIndexPayload(postId, parentCommentId));
}

function updatePublicPostCommentWithIndex(db, postId, parentCommentId, commentId, commentRef, fields) {
  const batch = db.batch();
  batch.update(commentRef, {
    ...fields,
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
  });
  batch.update(publicPostCommentIndexRef(db, postId, parentCommentId, commentId), {
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
  });
  return batch.commit();
}

function validPublicContentReportPayload(reporterId, reason = "SPAM", overrides = {}) {
  return {
    schemaVersion: 1,
    reporterId,
    reason,
    createdAt: firebase.firestore.FieldValue.serverTimestamp(),
    ...overrides,
  };
}

function validPublicAccountBlockPayload(blockerId, blockedUserId, blockedUsername = "Blocked", overrides = {}) {
  return {
    schemaVersion: 1,
    blockerId,
    blockedUserId,
    blockedUsername,
    blockedAvatarUrl: "",
    createdAt: firebase.firestore.FieldValue.serverTimestamp(),
    ...overrides,
  };
}

test("Public profile projection is opt-in, allowlisted, searchable only when public, and never opens private /users", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const anonymousDb = testEnv.unauthenticatedContext().firestore();
  const now = new Date();

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      username: "Alice",
      bio: "Private profile source",
      avatarUrl: "file:///private/avatar.jpg",
      curiosities: ["private interest"],
      groupId: "group_private_123",
      groupInviteCode: "INV-PRIVATE-SECRET",
      groupName: "Private group",
      gamesHighScore: 999,
      createdAt: now,
      updatedAt: now,
    });
  });

  const publicProfileRef = aliceDb.collection("public_profiles").doc(ALICE_UID);
  const publicHandleRef = aliceDb.collection("public_profile_handles").doc("alice");
  const ownMissingProfile = await assertSucceeds(publicProfileRef.get());
  assert.equal(ownMissingProfile.exists, false);
  await assertFails(
    eveDb.collection("public_profiles").doc(EVE_UID).set(validPublicProfilePayload(EVE_UID, "Eve"))
  );
  const createProfileBatch = aliceDb.batch();
  createProfileBatch.set(publicProfileRef, validPublicProfilePayload(ALICE_UID, "Alice", {
    bio: "Only this selected bio is public",
    avatarUrl: "",
  }));
  createProfileBatch.set(publicHandleRef, validPublicProfileHandlePayload(ALICE_UID, "Alice"));
  await assertSucceeds(createProfileBatch.commit());
  await assertSucceeds(bobDb.collection("public_profiles").doc(ALICE_UID).get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).get());
  await assertFails(anonymousDb.collection("public_profiles").doc(ALICE_UID).get());

  const searchResult = await assertSucceeds(bobDb.collection("public_profile_handles").doc("alice").get());
  assert.equal(searchResult.get("userId"), ALICE_UID);
  const missingHandle = await assertSucceeds(bobDb.collection("public_profile_handles").doc("available_name").get());
  assert.equal(missingHandle.exists, false);
  await assertFails(bobDb.collection("public_profiles").get());
  await assertFails(bobDb.collection("public_profile_handles").get());

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("public_profiles").doc("malformed_user").set(
      validPublicProfilePayload("malformed_user", "Aaron", { usernameLower: "aaron", extraPrivateField: "secret" })
    );
  });
  await assertFails(bobDb.collection("public_profiles").doc("malformed_user").get());
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("public_profile_handles").doc("malformed_handle").set({
      ...validPublicProfileHandlePayload("malformed_user", "malformed_handle"),
      extraPrivateField: "secret",
    });
  });
  await assertFails(bobDb.collection("public_profile_handles").doc("malformed_handle").get());
  await assertFails(
    aliceDb.collection("public_profiles").doc(ALICE_UID).set(validPublicProfilePayload(ALICE_UID, "Alice", {
      groupInviteCode: "INV-PRIVATE-SECRET",
    }))
  );
  await assertFails(
    bobDb.collection("public_profiles").doc(ALICE_UID).set(validPublicProfilePayload(ALICE_UID, "Impersonated"))
  );
  await assertFails(
    publicProfileRef.set(validPublicProfilePayload(ALICE_UID, "Alice", {
      avatarUrl: "https://cdn.example/avatar.jpg?token=secret",
    }))
  );
  await assertFails(
    publicProfileRef.set(validPublicProfilePayload(ALICE_UID, "Alice", {
      avatarUrl: "https://user:secret@cdn.example/avatar.jpg",
    }))
  );
  await assertFails(publicProfileRef.update({
    usernameLower: "alice2",
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));
  await assertFails(publicProfileRef.update({
    username: "Alicia",
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));
  await assertFails(publicHandleRef.delete());
  await assertFails(publicProfileRef.delete());

  const removeProfileBatch = aliceDb.batch();
  removeProfileBatch.delete(publicProfileRef);
  removeProfileBatch.delete(publicHandleRef);
  await assertSucceeds(removeProfileBatch.commit());
  await assertFails(bobDb.collection("public_profiles").doc(ALICE_UID).get({ source: "server" }));
  const removedHandle = await assertSucceeds(
    bobDb.collection("public_profile_handles").doc("alice").get({ source: "server" })
  );
  assert.equal(removedHandle.exists, false);
  await assertFails(publicProfileRef.set(validPublicProfilePayload(ALICE_UID, "Alice", { discoverable: false })));
});

test("Concurrent exact-handle claims leave one matching public profile and no orphan profile", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await Promise.all([ALICE_UID, BOB_UID].map((uid) =>
      db.collection("users").doc(uid).set(validPrivateUserProfilePayload(uid, "Private"))
    ));
  });

  const claimBatch = (db, userId) => {
    const batch = db.batch();
    batch.set(
      db.collection("public_profiles").doc(userId),
      validPublicProfilePayload(userId, "SharedName")
    );
    batch.set(
      db.collection("public_profile_handles").doc("sharedname"),
      validPublicProfileHandlePayload(userId, "sharedname")
    );
    return batch.commit();
  };
  const outcomes = await Promise.allSettled([
    claimBatch(aliceDb, ALICE_UID),
    claimBatch(bobDb, BOB_UID),
  ]);
  assert.equal(outcomes.filter((outcome) => outcome.status === "fulfilled").length, 1);
  assert.equal(outcomes.filter((outcome) => outcome.status === "rejected").length, 1);

  const handle = await assertSucceeds(
    aliceDb.collection("public_profile_handles").doc("sharedname").get()
  );
  assert.equal(handle.exists, true);
  const winnerId = handle.get("userId");
  assert.ok([ALICE_UID, BOB_UID].includes(winnerId));
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    const [aliceProfile, bobProfile] = await Promise.all([
      db.collection("public_profiles").doc(ALICE_UID).get(),
      db.collection("public_profiles").doc(BOB_UID).get(),
    ]);
    assert.equal(aliceProfile.exists, winnerId === ALICE_UID);
    assert.equal(bobProfile.exists, winnerId === BOB_UID);
    const winnerProfile = winnerId === ALICE_UID ? aliceProfile : bobProfile;
    assert.equal(winnerProfile.get("usernameLower"), "sharedname");
    assert.equal(winnerProfile.get("userId"), winnerId);
  });
});

test("Following edges are private to the follower and require an active different public profile", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const now = new Date();

  await assertSucceeds(
    bobDb.collection("users").doc(BOB_UID).set(validPrivateUserProfilePayload(BOB_UID, "Bob"))
  );
  const bobProfileBatch = bobDb.batch();
  bobProfileBatch.set(
    bobDb.collection("public_profiles").doc(BOB_UID),
    validPublicProfilePayload(BOB_UID, "Bob")
  );
  bobProfileBatch.set(
    bobDb.collection("public_profile_handles").doc("bob"),
    validPublicProfileHandlePayload(BOB_UID, "Bob")
  );
  await assertSucceeds(bobProfileBatch.commit());
  const bobFollowing = bobDb.collection("social_graph").doc(BOB_UID).collection("following");
  const aliceFollowing = aliceDb.collection("social_graph").doc(ALICE_UID).collection("following");
  await assertSucceeds(aliceFollowing.doc(BOB_UID).get());
  await assertFails(
    aliceFollowing.doc(BOB_UID).set({
      followerId: ALICE_UID,
      followedId: BOB_UID,
      followedUsername: "Bob",
      followedAvatarUrl: "",
      createdAt: now,
      extraPrivateField: "not allowed",
    })
  );
  await assertSucceeds(aliceFollowing.doc(BOB_UID).set({
    followerId: ALICE_UID,
    followedId: BOB_UID,
    followedUsername: "Bob",
    followedAvatarUrl: "",
    createdAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));
  await assertSucceeds(aliceFollowing.limit(20).get());
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("social_graph").doc(ALICE_UID)
      .collection("following").doc(CAROL_UID).set({
        followerId: ALICE_UID,
        followedId: CAROL_UID,
        followedUsername: "Carol",
        followedAvatarUrl: "",
        createdAt: now,
        unexpectedField: "not public edge data",
      });
  });
  await assertFails(aliceFollowing.doc(CAROL_UID).get());
  const ownFollowingList = await assertSucceeds(aliceFollowing.get());
  assert.equal(ownFollowingList.size, 2);
  await assertFails(bobDb.collection("social_graph").doc(ALICE_UID).collection("following").get());
  await assertFails(bobDb.collection("social_graph").doc(ALICE_UID).collection("following").doc(CAROL_UID).get());
  await assertFails(eveDb.collection("social_graph").doc(ALICE_UID).collection("following").doc(BOB_UID).get());
  await assertFails(
    bobFollowing.doc(ALICE_UID).set({
      followerId: BOB_UID,
      followedId: ALICE_UID,
      followedUsername: "Alice",
      followedAvatarUrl: "",
      createdAt: now,
    })
  );
  await assertFails(
    aliceFollowing.doc(ALICE_UID).set({
      followerId: ALICE_UID,
      followedId: ALICE_UID,
      followedUsername: "Alice",
      followedAvatarUrl: "",
      createdAt: now,
    })
  );
  await assertFails(
    aliceFollowing.doc(CAROL_UID).set({
      followerId: ALICE_UID,
      followedId: CAROL_UID,
      followedUsername: "Carol",
      followedAvatarUrl: "",
      createdAt: now,
    })
  );
  await assertFails(eveDb.collection("social_graph").doc(ALICE_UID).collection("following").doc(BOB_UID).delete());
  await assertSucceeds(aliceFollowing.doc(BOB_UID).delete());
  await assertFails(bobFollowing.doc(BOB_UID).set({
    followerId: BOB_UID,
    followedId: BOB_UID,
    followedUsername: "Bob",
    followedAvatarUrl: "",
    createdAt: now,
  }));
});

test("Public feed preferences are private, owner-only, exact, and non-deletable", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const anonymousDb = testEnv.unauthenticatedContext().firestore();
  const alicePreferences = aliceDb.collection("social_graph").doc(ALICE_UID)
    .collection("feed_preferences").doc("public");
  const bobPreferences = bobDb.collection("social_graph").doc(ALICE_UID)
    .collection("feed_preferences").doc("public");
  const anonymousPreferences = anonymousDb.collection("social_graph").doc(ALICE_UID)
    .collection("feed_preferences").doc("public");
  const makePayload = (viewerId, mutedAuthorIds = [], overrides = {}) => ({
    schemaVersion: 1,
    viewerId,
    mutedAuthorIds,
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
    ...overrides,
  });

  await assertSucceeds(alicePreferences.get());
  await assertFails(bobPreferences.get());
  await assertFails(eveDb.collection("social_graph").doc(ALICE_UID)
    .collection("feed_preferences").doc("public").get());
  await assertFails(anonymousPreferences.get());
  await assertFails(aliceDb.collection("social_graph").doc(ALICE_UID)
    .collection("feed_preferences").doc("other").get());
  await assertFails(aliceDb.collection("social_graph").doc(ALICE_UID)
    .collection("feed_preferences").get());

  await assertSucceeds(alicePreferences.set(makePayload(ALICE_UID)));
  await assertSucceeds(alicePreferences.set(makePayload(ALICE_UID, [BOB_UID, CAROL_UID])));
  const stored = await assertSucceeds(alicePreferences.get());
  assert.deepEqual(stored.get("mutedAuthorIds"), [BOB_UID, CAROL_UID]);
  const maximumAllowedAuthors = Array.from({ length: 20 }, (_, index) => `author_${index}`);
  await assertSucceeds(alicePreferences.set(makePayload(ALICE_UID, maximumAllowedAuthors)));
  await assertSucceeds(alicePreferences.set(makePayload(ALICE_UID, [BOB_UID, CAROL_UID])));

  await assertFails(alicePreferences.set(makePayload(ALICE_UID, [ALICE_UID])));
  await assertFails(alicePreferences.set(makePayload(ALICE_UID, [BOB_UID, BOB_UID])));
  await assertFails(alicePreferences.set(makePayload(ALICE_UID, ["bad/id"])));
  await assertFails(alicePreferences.set(makePayload(ALICE_UID, [42])));
  await assertFails(alicePreferences.set(makePayload(ALICE_UID, [BOB_UID, 42, CAROL_UID])));
  await assertFails(alicePreferences.set(makePayload(ALICE_UID, "not-a-list")));
  const tooManyAuthors = Array.from({ length: 21 }, (_, index) => `author_${index}`);
  await assertFails(alicePreferences.set(makePayload(ALICE_UID, tooManyAuthors)));
  await assertFails(alicePreferences.set(makePayload(ALICE_UID, [BOB_UID], { extra: "private" })));
  await assertFails(alicePreferences.set(makePayload(BOB_UID, [CAROL_UID])));
  await assertFails(alicePreferences.set(makePayload(ALICE_UID, [BOB_UID], { schemaVersion: 2 })));
  await assertFails(alicePreferences.set({
    ...makePayload(ALICE_UID, [BOB_UID]),
    updatedAt: new Date("2020-01-01T00:00:00.000Z"),
  }));
  await assertFails(alicePreferences.delete());

  await assertFails(bobDb.collection("social_graph").doc(ALICE_UID)
    .collection("feed_preferences").doc("public").set(makePayload(ALICE_UID, [CAROL_UID])));
  await assertFails(eveDb.collection("social_graph").doc(ALICE_UID)
    .collection("feed_preferences").doc("public").set(makePayload(ALICE_UID)));

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("social_graph").doc(ALICE_UID)
      .collection("feed_preferences").doc("public").set({
        schemaVersion: 1,
        viewerId: ALICE_UID,
        mutedAuthorIds: [BOB_UID],
        updatedAt: new Date(),
        unexpected: true,
      });
  });
  await assertFails(alicePreferences.get());
});

test("Public account block records are private, strict, bounded, and malformed rows are recoverable", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const carolDb = testEnv.authenticatedContext(CAROL_UID).firestore();
  const anonymousDb = testEnv.unauthenticatedContext().firestore();
  const aliceBlocks = aliceDb.collection("social_graph").doc(ALICE_UID).collection("blocked");
  const bobCannotReadAliceBlocks = bobDb.collection("social_graph").doc(ALICE_UID).collection("blocked");
  const bobBlock = aliceBlocks.doc(BOB_UID);
  await seedPublicCommentUser(carolDb, CAROL_UID, "Carol");

  assert.equal((await assertSucceeds(bobBlock.get())).exists, false);
  await assertSucceeds(bobBlock.set(validPublicAccountBlockPayload(ALICE_UID, BOB_UID, "Bob")));
  assert.equal((await assertSucceeds(bobBlock.get())).get("blockedUserId"), BOB_UID);
  assert.equal((await assertSucceeds(aliceBlocks.limit(201).get())).size, 1);
  await assertFails(aliceBlocks.limit(202).get());
  await assertFails(bobCannotReadAliceBlocks.doc(BOB_UID).get());
  await assertFails(bobCannotReadAliceBlocks.limit(201).get());
  await assertFails(eveDb.collection("social_graph").doc(ALICE_UID).collection("blocked")
    .doc(CAROL_UID).set(validPublicAccountBlockPayload(ALICE_UID, CAROL_UID, "Carol")));
  await assertFails(anonymousDb.collection("social_graph").doc(ALICE_UID).collection("blocked")
    .limit(201).get());
  await assertFails(bobBlock.update({ blockedUsername: "Changed", createdAt: firebase.firestore.FieldValue.serverTimestamp() }));
  await assertFails(bobDb.collection("social_graph").doc(ALICE_UID).collection("blocked").doc(BOB_UID).delete());

  const malformedCases = [
    [CAROL_UID, validPublicAccountBlockPayload(ALICE_UID, CAROL_UID, "Carol", { extra: true })],
    [DAVE_UID, validPublicAccountBlockPayload(ALICE_UID, DAVE_UID, "?bad")],
    [EVE_UID, validPublicAccountBlockPayload(ALICE_UID, EVE_UID, "Eve", { blockedAvatarUrl: "https://cdn.example/a.jpg?token=private" })],
    ["dave_1012", validPublicAccountBlockPayload(ALICE_UID, "dave_1012", "Dave", { schemaVersion: 2 })],
    ["dave_1013", validPublicAccountBlockPayload(ALICE_UID, "dave_1013", "Dave", { createdAt: new Date(0) })],
    ["dave_1014", validPublicAccountBlockPayload(ALICE_UID, "dave_1015", "Dave")],
  ];
  for (const [targetId, payload] of malformedCases) {
    await assertFails(aliceBlocks.doc(targetId).set(payload));
  }
  await assertFails(aliceBlocks.doc(ALICE_UID).set(validPublicAccountBlockPayload(ALICE_UID, ALICE_UID, "Alice")));

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("social_graph").doc(ALICE_UID).collection("blocked").doc(CAROL_UID).set({
      ...validPublicAccountBlockPayload(ALICE_UID, CAROL_UID, "Carol"), privateField: "never exposed",
    });
  });
  await assertFails(aliceDb.collection("public_profiles").doc(CAROL_UID).get());
  const ownerRows = await assertSucceeds(aliceBlocks.limit(201).get());
  assert.equal(ownerRows.size, 2);
  assert.ok(ownerRows.docs.some((document) => document.id === CAROL_UID));
  const malformedOwnerRead = await assertSucceeds(aliceBlocks.doc(CAROL_UID).get());
  assert.equal(malformedOwnerRead.get("privateField"), "never exposed");
  await assertSucceeds(aliceBlocks.doc(CAROL_UID).delete());
  await assertSucceeds(aliceDb.collection("public_profiles").doc(CAROL_UID).get());
  assert.equal((await assertSucceeds(aliceBlocks.doc(CAROL_UID).get())).exists, false);
  await assertSucceeds(aliceBlocks.doc(BOB_UID).delete());
});

test("Blocking is symmetric for public visibility and atomically removes both follow directions", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const daveDb = testEnv.authenticatedContext(DAVE_UID).firestore();
  await seedPublicCommentUser(aliceDb, ALICE_UID, "Alice");
  await seedPublicCommentUser(bobDb, BOB_UID, "Bob");
  await seedPublicCommentUser(daveDb, DAVE_UID, "Dave");

  const alicePostId = PUBLIC_POST_ID;
  const bobPostId = "public_post_" + "2".repeat(32);
  await assertSucceeds(aliceDb.collection("public_posts").doc(alicePostId).set(validPublicPostPayload(ALICE_UID, "Alice")));
  await assertSucceeds(bobDb.collection("public_posts").doc(bobPostId).set(validPublicPostPayload(BOB_UID, "Bob")));
  await assertSucceeds(aliceDb.collection("public_feed_indexes").doc(ALICE_UID)
    .set(validPublicFeedIndexPayload(ALICE_UID, [alicePostId])));
  await assertSucceeds(bobDb.collection("public_feed_indexes").doc(BOB_UID)
    .set(validPublicFeedIndexPayload(BOB_UID, [bobPostId])));

  const aliceFollowing = aliceDb.collection("social_graph").doc(ALICE_UID).collection("following");
  const bobFollowing = bobDb.collection("social_graph").doc(BOB_UID).collection("following");
  await assertSucceeds(aliceFollowing.doc(BOB_UID).set({
    followerId: ALICE_UID, followedId: BOB_UID, followedUsername: "Bob", followedAvatarUrl: "",
    createdAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));
  await assertSucceeds(bobFollowing.doc(ALICE_UID).set({
    followerId: BOB_UID, followedId: ALICE_UID, followedUsername: "Alice", followedAvatarUrl: "",
    createdAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));
  const aliceBlockRef = aliceDb.collection("social_graph").doc(ALICE_UID).collection("blocked").doc(BOB_UID);
  const forwardEdgeRef = aliceFollowing.doc(BOB_UID);
  const reverseEdgeRef = bobFollowing.doc(ALICE_UID);
  const reverseEdgeRefForAlice = aliceDb.collection("social_graph").doc(BOB_UID)
    .collection("following").doc(ALICE_UID);
  await assertSucceeds(aliceDb.runTransaction(async (transaction) => {
    const [existingBlock, forwardEdge] = await Promise.all([
      transaction.get(aliceBlockRef),
      transaction.get(forwardEdgeRef),
    ]);
    if (!existingBlock.exists) {
      transaction.set(aliceBlockRef, validPublicAccountBlockPayload(ALICE_UID, BOB_UID, "Bob"));
    }
    if (forwardEdge.exists) transaction.delete(forwardEdgeRef);
    transaction.delete(reverseEdgeRefForAlice);
  }));
  assert.equal((await assertSucceeds(forwardEdgeRef.get())).exists, false);
  assert.equal((await assertSucceeds(reverseEdgeRef.get())).exists, false);
  const aliceViewOfReverseEdge = aliceDb.collection("social_graph").doc(BOB_UID)
    .collection("following").doc(ALICE_UID);
  await assertSucceeds(aliceViewOfReverseEdge.delete());

  // Owners retain access to their own public projection and content.
  await assertSucceeds(aliceDb.collection("public_profiles").doc(ALICE_UID).get());
  await assertSucceeds(aliceDb.collection("public_posts").doc(alicePostId).get());
  await assertSucceeds(bobDb.collection("public_profiles").doc(BOB_UID).get());
  await assertSucceeds(bobDb.collection("public_posts").doc(bobPostId).get());
  for (const db of [aliceDb, bobDb]) {
    const otherId = db === aliceDb ? BOB_UID : ALICE_UID;
    const otherHandle = db === aliceDb ? "bob" : "alice";
    const otherPostId = db === aliceDb ? bobPostId : alicePostId;
    await assertFails(db.collection("public_profiles").doc(otherId).get());
    await assertFails(db.collection("public_profile_handles").doc(otherHandle).get());
    await assertFails(db.collection("public_feed_indexes").doc(otherId).get());
    await assertFails(db.collection("public_posts").doc(otherPostId).get());
  }

  await assertFails(aliceFollowing.doc(BOB_UID).set({
    followerId: ALICE_UID, followedId: BOB_UID, followedUsername: "Bob", followedAvatarUrl: "",
    createdAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));
  await assertFails(bobFollowing.doc(ALICE_UID).set({
    followerId: BOB_UID, followedId: ALICE_UID, followedUsername: "Alice", followedAvatarUrl: "",
    createdAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));

  // A block for Bob cannot authorize deleting Dave's reverse edge; failure is atomic.
  const daveFollowing = daveDb.collection("social_graph").doc(DAVE_UID).collection("following");
  const aliceViewOfDavesFollowing = aliceDb.collection("social_graph").doc(DAVE_UID)
    .collection("following");
  await assertSucceeds(daveFollowing.doc(ALICE_UID).set({
    followerId: DAVE_UID, followedId: ALICE_UID, followedUsername: "Alice", followedAvatarUrl: "",
    createdAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));
  await assertFails(aliceDb.batch().delete(aliceViewOfDavesFollowing.doc(ALICE_UID)).commit());
  const carolBlockRef = aliceDb.collection("social_graph").doc(ALICE_UID).collection("blocked").doc(CAROL_UID);
  const failedBatch = aliceDb.batch();
  failedBatch.set(carolBlockRef, validPublicAccountBlockPayload(ALICE_UID, CAROL_UID, "Carol"));
  failedBatch.delete(aliceViewOfDavesFollowing.doc(ALICE_UID));
  await assertFails(failedBatch.commit());
  assert.equal((await assertSucceeds(aliceDb.collection("social_graph").doc(ALICE_UID)
    .collection("blocked").doc(CAROL_UID).get())).exists, false);
  assert.equal((await assertSucceeds(daveFollowing.doc(ALICE_UID).get())).exists, true);

  await assertSucceeds(aliceBlockRef.delete());
  assert.equal((await assertSucceeds(aliceFollowing.doc(BOB_UID).get())).exists, false);
  assert.equal((await assertSucceeds(bobFollowing.doc(ALICE_UID).get())).exists, false);
  await assertSucceeds(aliceDb.collection("public_profiles").doc(BOB_UID).get());
  await assertSucceeds(bobDb.collection("public_posts").doc(alicePostId).get());
  await assertFails(aliceViewOfReverseEdge.delete());
  await assertSucceeds(bobFollowing.doc(ALICE_UID).set({
    followerId: BOB_UID, followedId: ALICE_UID, followedUsername: "Alice", followedAvatarUrl: "",
    createdAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));
  await assertFails(aliceDb.collection("social_graph").doc(BOB_UID).collection("following")
    .doc(ALICE_UID).delete());
});

test("Public story shares are author-scoped, short-lived, post-bound, profile-bound and block-aware", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const carolDb = testEnv.authenticatedContext(CAROL_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const daveDb = testEnv.authenticatedContext(DAVE_UID).firestore();
  const anonymousDb = testEnv.unauthenticatedContext().firestore();
  const alicePostId = PUBLIC_POST_ID;
  const aliceReplacementPostId = "public_post_" + "e".repeat(32);
  const unicodeAuthorPostId = "public_post_" + "d".repeat(32);
  const bobPostId = "public_post_" + "f".repeat(32);
  const carolPostId = "public_post_" + "1".repeat(32);
  const orphanedPostId = "public_post_" + "2".repeat(32);

  await testEnv.withSecurityRulesDisabled(async (context) => {
    const adminDb = context.firestore();
    await adminDb.collection("public_profiles").doc(ALICE_UID)
      .set(validPublicProfilePayload(ALICE_UID, "Alice"));
    await adminDb.collection("public_profiles").doc(DAVE_UID)
      .set(validPublicProfilePayload(DAVE_UID, "Dave"));
    await adminDb.collection("public_posts").doc(alicePostId)
      .set(validPublicPostPayload(ALICE_UID, "Alice"));
    await adminDb.collection("public_posts").doc(aliceReplacementPostId)
      .set(validPublicPostPayload(ALICE_UID, "Alice"));
    await adminDb.collection("public_posts").doc(unicodeAuthorPostId)
      .set(validPublicPostPayload(ALICE_UID, "É"));
    await adminDb.collection("public_posts").doc(bobPostId)
      .set(validPublicPostPayload(BOB_UID, "Bob"));
    await adminDb.collection("public_posts").doc(carolPostId)
      .set(validPublicPostPayload(CAROL_UID, "Carol"));
    await adminDb.collection("public_story_shares").doc(CAROL_UID).set(
      validPublicStorySharePayload(CAROL_UID, "Carol", carolPostId, {
        createdAt: new Date(Date.now() - 25 * 60 * 60 * 1000),
      })
    );
    await adminDb.collection("public_story_shares").doc(EVE_UID).set(
      validPublicStorySharePayload(EVE_UID, "Eve", orphanedPostId)
    );
    await adminDb.collection("public_story_shares").doc(DAVE_UID).set(
      validPublicTextStoryPayload(DAVE_UID, "Dave", "Historia caducada", {
        createdAt: new Date(Date.now() - 25 * 60 * 60 * 1000),
      })
    );
  });

  const aliceStory = aliceDb.collection("public_story_shares").doc(ALICE_UID);
  const bobViewOfAliceStory = bobDb.collection("public_story_shares").doc(ALICE_UID);
  const carolStory = carolDb.collection("public_story_shares").doc(CAROL_UID);
  const bobViewOfCarolStory = bobDb.collection("public_story_shares").doc(CAROL_UID);
  const eveStory = eveDb.collection("public_story_shares").doc(EVE_UID);
  const daveStory = daveDb.collection("public_story_shares").doc(DAVE_UID);
  const bobViewOfDaveStory = bobDb.collection("public_story_shares").doc(DAVE_UID);
  const setAlicePublicProfile = async (username, avatarUrl = "") => {
    const timestamp = new Date(Date.now() - 60 * 1000);
    await testEnv.withSecurityRulesDisabled(async (context) => {
      await context.firestore().collection("public_profiles").doc(ALICE_UID)
        .set(validPublicProfilePayload(ALICE_UID, username, {
          avatarUrl,
          createdAt: timestamp,
          updatedAt: timestamp,
        }));
    });
  };
  await assertSucceeds(aliceStory.set(validPublicStorySharePayload(ALICE_UID, "Alice", alicePostId)));
  assert.equal((await assertSucceeds(bobViewOfAliceStory.get())).get("postId"), alicePostId);
  await assertSucceeds(aliceStory.set(
    validPublicStorySharePayload(ALICE_UID, "É", unicodeAuthorPostId)
  ));
  assert.equal((await assertSucceeds(bobViewOfAliceStory.get())).get("authorName"), "É");
  await assertFails(bobDb.collection("public_story_shares").get());
  await assertFails(anonymousDb.collection("public_story_shares").doc(ALICE_UID).get());
  await assertFails(bobDb.collection("public_story_shares").doc(ALICE_UID)
    .set(validPublicStorySharePayload(BOB_UID, "Bob", alicePostId)));
  await assertFails(bobViewOfAliceStory.update({ postId: bobPostId }));
  await assertFails(bobViewOfAliceStory.delete());
  await assertFails(aliceStory.set(validPublicStorySharePayload(ALICE_UID, "Alice", bobPostId)));
  await assertFails(aliceStory.set(validPublicStorySharePayload(ALICE_UID, "Alice", orphanedPostId)));
  await assertFails(aliceStory.set(validPublicStorySharePayload(ALICE_UID, "Alice", alicePostId, {
    privateField: "not allowed",
  })));
  await assertFails(aliceStory.set(validPublicStorySharePayload(ALICE_UID, "Alice", alicePostId, {
    expiresAt: new Date(Date.now() + 60 * 60 * 1000),
  })));
  await assertFails(aliceStory.set(validPublicStorySharePayload(ALICE_UID, "Alice", alicePostId, {
    createdAt: new Date(Date.now() - 25 * 60 * 60 * 1000),
  })));

  const textStoryPayload = validPublicTextStoryPayload(ALICE_UID, "Alice", "Mi historia independiente");
  await assertSucceeds(aliceStory.set(textStoryPayload));
  assert.equal((await assertSucceeds(bobViewOfAliceStory.get())).get("text"), "Mi historia independiente");
  await assertSucceeds(aliceStory.set(validPublicTextStoryPayload(ALICE_UID, "Alice", "x".repeat(500))));
  await assertFails(aliceStory.set(validPublicTextStoryPayload(ALICE_UID, "Alice", "x".repeat(501))));
  await assertFails(aliceStory.set(validPublicTextStoryPayload(ALICE_UID, "Alice", "")));
  await assertFails(aliceStory.set(validPublicTextStoryPayload(ALICE_UID, "Alice", " texto")));
  await assertFails(aliceStory.set(validPublicTextStoryPayload(ALICE_UID, "Alice", "texto ")));
  await assertFails(aliceStory.set(validPublicTextStoryPayload(ALICE_UID, "Impersonated", "Texto")));
  await assertFails(aliceStory.set(validPublicTextStoryPayload(ALICE_UID, "Alice", "Texto", {
    authorAvatarUrl: "https://avatars.example.test/alice.png",
  })));
  await assertFails(aliceStory.set(validPublicTextStoryPayload(ALICE_UID, "Alice", "Texto", {
    postId: alicePostId,
  })));
  await assertFails(aliceStory.set(validPublicTextStoryPayload(ALICE_UID, "Alice", "Texto", {
    privateField: "not allowed",
  })));
  await assertFails(aliceStory.set(validPublicTextStoryPayload(ALICE_UID, "Alice", "Texto", {
    schemaVersion: 3,
  })));
  await assertFails(aliceStory.set(validPublicTextStoryPayload(ALICE_UID, "Alice", "Texto", {
    createdAt: new Date(Date.now() - 25 * 60 * 60 * 1000),
  })));
  await assertFails(bobViewOfAliceStory.update({ text: "Texto editado por otra persona" }));
  await assertFails(bobViewOfAliceStory.delete());

  const imageMediaId = `public_story_${"a".repeat(32)}`;
  const videoMediaId = `public_story_${"b".repeat(32)}`;
  const validImageStory = validPublicMediaStoryPayload(ALICE_UID, "Alice", imageMediaId);
  await assertSucceeds(aliceStory.set(validImageStory));
  const bobImageStory = await assertSucceeds(bobViewOfAliceStory.get());
  assert.equal(bobImageStory.get("schemaVersion"), 3);
  assert.equal(bobImageStory.get("mediaType"), "IMAGE");
  assert.equal(bobImageStory.get("mediaPath"), `public-stories/${ALICE_UID}/${imageMediaId}/image`);
  await assertFails(aliceStory.set(validPublicMediaStoryPayload(ALICE_UID, "Alice", "bad-media-id")));
  await assertFails(aliceStory.set(validPublicMediaStoryPayload(ALICE_UID, "Alice", imageMediaId, "image")));
  await assertFails(aliceStory.set(validPublicMediaStoryPayload(ALICE_UID, "Alice", imageMediaId, "IMAGE", 1)));
  await assertFails(aliceStory.set(validPublicMediaStoryPayload(ALICE_UID, "Impersonated", imageMediaId)));
  await assertFails(aliceStory.set(validPublicMediaStoryPayload(ALICE_UID, "Alice", imageMediaId, "IMAGE", 0, {
    mediaPath: `public-stories/${ALICE_UID}/${imageMediaId}/video`,
  })));
  await assertFails(aliceStory.set(validPublicMediaStoryPayload(ALICE_UID, "Alice", imageMediaId, "IMAGE", 0, {
    privateField: "not allowed",
  })));
  await assertFails(aliceStory.set(validPublicMediaStoryPayload(ALICE_UID, "Alice", imageMediaId, "IMAGE", 0, {
    createdAt: new Date(Date.now() - 25 * 60 * 60 * 1000),
  })));

  await assertSucceeds(aliceStory.set(
    validPublicMediaStoryPayload(ALICE_UID, "Alice", videoMediaId, "VIDEO", 1000)
  ));
  assert.equal((await assertSucceeds(bobViewOfAliceStory.get())).get("videoDurationMillis"), 1000);
  await assertFails(aliceStory.set(
    validPublicMediaStoryPayload(ALICE_UID, "Alice", videoMediaId, "VIDEO", 999)
  ));
  await assertFails(aliceStory.set(
    validPublicMediaStoryPayload(ALICE_UID, "Alice", videoMediaId, "VIDEO", 60001)
  ));
  await assertFails(aliceStory.set(
    validPublicMediaStoryPayload(ALICE_UID, "Alice", videoMediaId, "VIDEO", 0)
  ));
  await assertFails(bobViewOfAliceStory.update({ mediaPath: "another/path" }));
  await assertFails(bobViewOfAliceStory.delete());

  await setAlicePublicProfile("AliceUpdated");
  await assertFails(bobViewOfAliceStory.get());
  await assertSucceeds(aliceStory.get());
  await setAlicePublicProfile("Alice", "https://avatars.example.test/alice.png");
  await assertFails(bobViewOfAliceStory.get());
  await assertSucceeds(aliceStory.get());
  await setAlicePublicProfile("Alice");
  await assertSucceeds(bobViewOfAliceStory.get());

  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context.firestore().collection("public_profiles").doc(ALICE_UID).delete();
  });
  await assertFails(bobViewOfAliceStory.get());
  await assertSucceeds(aliceStory.get());
  await setAlicePublicProfile("Alice");
  await assertSucceeds(bobViewOfAliceStory.get());

  await assertSucceeds(aliceDb.collection("social_graph").doc(ALICE_UID).collection("blocked").doc(BOB_UID)
    .set(validPublicAccountBlockPayload(ALICE_UID, BOB_UID, "Bob")));
  await assertFails(bobViewOfAliceStory.get());
  await assertSucceeds(aliceDb.collection("social_graph").doc(ALICE_UID).collection("blocked").doc(BOB_UID)
    .delete());
  await assertSucceeds(bobDb.collection("social_graph").doc(BOB_UID).collection("blocked").doc(ALICE_UID)
    .set(validPublicAccountBlockPayload(BOB_UID, ALICE_UID, "Alice")));
  await assertFails(bobViewOfAliceStory.get());
  await assertSucceeds(bobDb.collection("social_graph").doc(BOB_UID).collection("blocked").doc(ALICE_UID)
    .delete());
  await assertFails(bobViewOfDaveStory.get());
  await assertSucceeds(daveStory.get());

  await assertSucceeds(aliceStory.set(
    validPublicStorySharePayload(ALICE_UID, "Alice", aliceReplacementPostId)
  ));
  assert.equal((await assertSucceeds(bobViewOfAliceStory.get())).get("postId"), aliceReplacementPostId);

  await assertSucceeds(aliceDb.collection("social_graph").doc(ALICE_UID).collection("blocked").doc(BOB_UID)
    .set(validPublicAccountBlockPayload(ALICE_UID, BOB_UID, "Bob")));
  await assertFails(bobViewOfAliceStory.get());
  await assertSucceeds(aliceStory.get());
  await assertSucceeds(aliceDb.collection("social_graph").doc(ALICE_UID).collection("blocked").doc(BOB_UID)
    .delete());
  await assertSucceeds(bobDb.collection("social_graph").doc(BOB_UID).collection("blocked").doc(ALICE_UID)
    .set(validPublicAccountBlockPayload(BOB_UID, ALICE_UID, "Alice")));
  await assertFails(bobViewOfAliceStory.get());
  await assertSucceeds(bobDb.collection("social_graph").doc(BOB_UID).collection("blocked").doc(ALICE_UID)
    .delete());
  await assertFails(bobViewOfCarolStory.get());
  await assertSucceeds(carolStory.get());
  await assertSucceeds(carolStory.delete());
  await assertSucceeds(aliceStory.delete());

  await assertSucceeds(aliceStory.set(validPublicStorySharePayload(ALICE_UID, "Alice", alicePostId)));
  await assertFails(bobDb.collection("public_story_shares").doc(EVE_UID).get());
  await assertSucceeds(eveStory.get());
  await assertSucceeds(eveStory.delete());
  await assertFails(bobDb.collection("public_posts").doc(orphanedPostId).get());
});

test("Blocking stops new public interactions but preserves broad comment queries, private cleanup, and reports", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  await seedPublicCommentUser(aliceDb, ALICE_UID, "Alice");
  await seedPublicCommentUser(bobDb, BOB_UID, "Bob");
  const alicePostId = PUBLIC_POST_ID;
  const bobPostId = "public_post_" + "3".repeat(32);
  const alicePost = aliceDb.collection("public_posts").doc(alicePostId);
  const bobPost = bobDb.collection("public_posts").doc(bobPostId);
  await assertSucceeds(alicePost.set(validPublicPostPayload(ALICE_UID, "Alice")));
  await assertSucceeds(bobPost.set(validPublicPostPayload(BOB_UID, "Bob")));
  const aliceComments = alicePost.collection("public_comments");
  const bobComments = bobPost.collection("public_comments");
  const bobViewOfAlicePost = bobDb.collection("public_posts").doc(alicePostId);
  const aliceViewOfBobPost = aliceDb.collection("public_posts").doc(bobPostId);
  const bobRootId = "public_comment_" + "1".repeat(32);
  const aliceRootId = "public_comment_" + "2".repeat(32);
  const aliceReplyId = "public_comment_" + "3".repeat(32);
  const bobReplyId = "public_comment_" + "4".repeat(32);
  const bobRoot = bobViewOfAlicePost.collection("public_comments").doc(bobRootId);
  const aliceRoot = aliceComments.doc(aliceRootId);
  const aliceReply = aliceComments.doc(bobRootId).collection("public_replies").doc(aliceReplyId);
  const bobReply = bobViewOfAlicePost.collection("public_comments").doc(aliceRootId)
    .collection("public_replies").doc(bobReplyId);
  const aliceRootOnBobPost = aliceViewOfBobPost.collection("public_comments")
    .doc("public_comment_" + "9".repeat(32));
  await assertSucceeds(createPublicPostCommentWithIndex(bobDb, bobRoot, validPublicPostCommentPayload({
    postId: alicePostId, authorId: BOB_UID, authorName: "Bob",
  })));
  await assertSucceeds(createPublicPostCommentWithIndex(aliceDb, aliceRoot, validPublicPostCommentPayload({
    postId: alicePostId, authorId: ALICE_UID, authorName: "Alice",
  })));
  await assertSucceeds(createPublicPostCommentWithIndex(aliceDb, aliceReply, validPublicPostCommentPayload({
    postId: alicePostId, parentCommentId: bobRootId, authorId: ALICE_UID, authorName: "Alice",
  })));
  await assertSucceeds(createPublicPostCommentWithIndex(bobDb, bobReply, validPublicPostCommentPayload({
    postId: alicePostId, parentCommentId: aliceRootId, authorId: BOB_UID, authorName: "Bob",
  })));
  await assertSucceeds(createPublicPostCommentWithIndex(aliceDb, aliceRootOnBobPost, validPublicPostCommentPayload({
    postId: bobPostId, authorId: ALICE_UID, authorName: "Alice",
  })));

  const bobLikeOnAlice = bobDb.collection("public_posts").doc(alicePostId).collection("likes").doc(BOB_UID);
  const aliceLikeOnBob = aliceDb.collection("public_posts").doc(bobPostId).collection("likes").doc(ALICE_UID);
  await assertSucceeds(bobLikeOnAlice.set(validPublicPostLikePayload(BOB_UID, alicePostId)));
  await assertSucceeds(aliceLikeOnBob.set(validPublicPostLikePayload(ALICE_UID, bobPostId)));
  const bobSaveOnAlice = bobDb.collection("private_saves").doc(BOB_UID).collection("public_posts").doc(alicePostId);
  const aliceSaveOnBob = aliceDb.collection("private_saves").doc(ALICE_UID).collection("public_posts").doc(bobPostId);
  await assertSucceeds(bobSaveOnAlice.set(validPrivatePublicPostSavePayload(BOB_UID, alicePostId)));
  await assertSucceeds(aliceSaveOnBob.set(validPrivatePublicPostSavePayload(ALICE_UID, bobPostId)));

  const aliceBlock = aliceDb.collection("social_graph").doc(ALICE_UID).collection("blocked").doc(BOB_UID);
  await assertSucceeds(aliceBlock.set(validPublicAccountBlockPayload(ALICE_UID, BOB_UID, "Bob")));
  await assertFails(aliceDb.collection("public_posts").doc(bobPostId).get());
  await assertFails(bobDb.collection("public_posts").doc(alicePostId).get());
  await assertSucceeds(aliceDb.collection("public_posts").doc(alicePostId).get());
  await assertSucceeds(bobDb.collection("public_posts").doc(bobPostId).get());

  const rootList = await assertSucceeds(publicPostCommentIndexCollection(aliceDb, alicePostId)
    .where("schemaVersion", "==", 1)
    .where("postId", "==", alicePostId)
    .where("parentCommentId", "==", "")
    .orderBy("createdAt", "desc")
    .limit(21)
    .get());
  assert.equal(rootList.size, 2);
  assert.ok(rootList.docs.some((document) => document.id === bobRootId));
  assert.equal(rootList.docs.find((document) => document.id === bobRootId).get("text"), undefined);
  assert.equal(rootList.docs.find((document) => document.id === bobRootId).get("authorId"), undefined);
  await assertFails(bobRoot.get());
  await assertFails(aliceComments.doc(bobRootId).get());
  await assertFails(aliceComments.doc(aliceRootId).collection("public_replies").doc(bobReplyId).get());
  await assertFails(bobRoot.collection("public_replies").limit(21).get());
  await assertFails(publicPostCommentIndexCollection(aliceDb, bobPostId).where("schemaVersion", "==", 1)
    .where("postId", "==", bobPostId).where("parentCommentId", "==", "").limit(21).get());
  await assertFails(createPublicPostCommentWithIndex(aliceDb,
    aliceViewOfBobPost.collection("public_comments").doc("public_comment_" + "5".repeat(32)),
    validPublicPostCommentPayload({ postId: bobPostId, authorId: ALICE_UID, authorName: "Alice" })
  ));
  await assertFails(createPublicPostCommentWithIndex(bobDb,
    bobViewOfAlicePost.collection("public_comments").doc("public_comment_" + "6".repeat(32)),
    validPublicPostCommentPayload({ postId: alicePostId, authorId: BOB_UID, authorName: "Bob" })
  ));
  await assertFails(createPublicPostCommentWithIndex(bobDb,
    bobRoot.collection("public_replies").doc("public_comment_" + "7".repeat(32)),
    validPublicPostCommentPayload({
      postId: alicePostId, parentCommentId: bobRootId, authorId: BOB_UID, authorName: "Bob",
    })
  ));
  await assertFails(createPublicPostCommentWithIndex(bobDb,
    bobPost.collection("public_comments").doc(aliceRootOnBobPost.id).collection("public_replies")
      .doc("public_comment_" + "8".repeat(32)),
    validPublicPostCommentPayload({
      postId: bobPostId, parentCommentId: aliceRootOnBobPost.id, authorId: BOB_UID, authorName: "Bob",
    })
  ));
  await assertFails(aliceDb.collection("public_posts").doc(bobPostId).collection("likes").doc(ALICE_UID)
    .set(validPublicPostLikePayload(ALICE_UID, bobPostId)));
  await assertFails(bobDb.collection("public_posts").doc(alicePostId).collection("likes").doc(BOB_UID)
    .set(validPublicPostLikePayload(BOB_UID, alicePostId)));
  await assertFails(aliceSaveOnBob.set(validPrivatePublicPostSavePayload(ALICE_UID, bobPostId)));
  await assertFails(bobDb.collection("private_saves").doc(BOB_UID).collection("public_posts").doc(alicePostId)
    .set(validPrivatePublicPostSavePayload(BOB_UID, alicePostId)));

  // Private markers remain private and cleanable even when their public parent is blocked.
  await assertFails(bobLikeOnAlice.get());
  await assertSucceeds(bobLikeOnAlice.delete());
  await assertFails(aliceLikeOnBob.get());
  await assertSucceeds(aliceLikeOnBob.delete());
  assert.equal((await assertSucceeds(bobSaveOnAlice.get())).exists, true);
  assert.equal((await assertSucceeds(aliceSaveOnBob.get())).exists, true);
  await assertSucceeds(bobSaveOnAlice.delete());
  await assertSucceeds(aliceSaveOnBob.delete());

  // Blocking does not disable report intake for known live content.
  await assertSucceeds(bobDb.collection("moderation_reports").doc(BOB_UID).collection("posts").doc(alicePostId)
    .set(validPublicContentReportPayload(BOB_UID, "HARASSMENT")));
  await assertSucceeds(bobDb.collection("moderation_reports").doc(BOB_UID).collection("posts").doc(alicePostId)
    .collection("comments").doc(aliceRootId).set(validPublicContentReportPayload(BOB_UID, "OTHER")));
  await assertSucceeds(bobDb.collection("moderation_reports").doc(BOB_UID).collection("posts").doc(alicePostId)
    .collection("comments").doc(bobRootId).collection("replies").doc(aliceReplyId)
    .set(validPublicContentReportPayload(BOB_UID, "OTHER")));
  await assertFails(bobDb.collection("moderation_reports").doc(BOB_UID).collection("posts").get());
});

test("Public text posts use an independent public collection with strict author and payload boundaries", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const anonymousDb = testEnv.unauthenticatedContext().firestore();

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set(validPrivateUserProfilePayload(ALICE_UID, "Alice"))
  );
  const aliceProfileBatch = aliceDb.batch();
  aliceProfileBatch.set(
    aliceDb.collection("public_profiles").doc(ALICE_UID),
    validPublicProfilePayload(ALICE_UID, "Alice")
  );
  aliceProfileBatch.set(
    aliceDb.collection("public_profile_handles").doc("alice"),
    validPublicProfileHandlePayload(ALICE_UID, "Alice")
  );
  await assertSucceeds(aliceProfileBatch.commit());
  const publicPosts = aliceDb.collection("public_posts");
  const postRef = publicPosts.doc(PUBLIC_POST_ID);
  await assertSucceeds(postRef.set(validPublicPostPayload(ALICE_UID, "Alice")));
  const imagePostId = "public_post_" + "2".repeat(32);
  const imagePostPath = `public-posts/${ALICE_UID}/${imagePostId}/image`;
  const imagePostRef = publicPosts.doc(imagePostId);
  await assertSucceeds(imagePostRef.set(validPublicPostPayload(ALICE_UID, "Alice", {
    text: "",
    imagePath: imagePostPath,
  })));
  await assertSucceeds(bobDb.collection("public_posts").doc(imagePostId).get());
  await assertSucceeds(imagePostRef.update({
    text: "",
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));
  await assertFails(imagePostRef.update({
    imagePath: `public-posts/${ALICE_UID}/${"public_post_" + "9".repeat(32)}/image`,
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));
  await assertFails(publicPosts.doc("public_post_" + "3".repeat(32)).set(
    validPublicPostPayload(ALICE_UID, "Alice", {
      text: "Imagen sin ruta perteneciente a esta publicación",
      imagePath: imagePostPath,
    })
  ));
  await assertFails(publicPosts.doc("public_post_" + "4".repeat(32)).set(
    validPublicPostPayload(ALICE_UID, "Alice", {
      text: "Ruta de otra cuenta",
      imagePath: `public-posts/${BOB_UID}/${"public_post_" + "4".repeat(32)}/image`,
    })
  ));
  await assertFails(publicPosts.doc("public_post_" + "5".repeat(32)).set(
    validPublicPostPayload(ALICE_UID, "Alice", { text: "" })
  ));
  const videoPostId = "public_post_" + "6".repeat(32);
  const videoPostPath = `public-posts/${ALICE_UID}/${videoPostId}/video`;
  const videoPostRef = publicPosts.doc(videoPostId);
  await assertSucceeds(videoPostRef.set(validPublicPostPayload(ALICE_UID, "Alice", {
    text: "",
    videoPath: videoPostPath,
    videoDurationMillis: 60000,
  })));
  await assertSucceeds(bobDb.collection("public_posts").doc(videoPostId).get());
  await assertFails(publicPosts.doc("public_post_" + "7".repeat(32)).set(
    validPublicPostPayload(ALICE_UID, "Alice", {
      text: "",
      videoPath: videoPostPath,
      videoDurationMillis: 1000,
    })
  ));
  await assertFails(publicPosts.doc("public_post_" + "8".repeat(32)).set(
    validPublicPostPayload(ALICE_UID, "Alice", {
      text: "",
      videoPath: `public-posts/${ALICE_UID}/${"public_post_" + "8".repeat(32)}/video`,
      videoDurationMillis: 60001,
    })
  ));
  await assertFails(publicPosts.doc("public_post_" + "9".repeat(32)).set(
    validPublicPostPayload(ALICE_UID, "Alice", {
      text: "",
      videoPath: `public-posts/${ALICE_UID}/${"public_post_" + "9".repeat(32)}/video`,
    })
  ));
  await assertFails(publicPosts.doc("public_post_" + "a".repeat(32)).set(
    validPublicPostPayload(ALICE_UID, "Alice", { text: "", videoDurationMillis: 1000 })
  ));
  await assertFails(publicPosts.doc("public_post_" + "b".repeat(32)).set(
    validPublicPostPayload(ALICE_UID, "Alice", {
      imagePath: `public-posts/${ALICE_UID}/${"public_post_" + "b".repeat(32)}/image`,
      videoPath: `public-posts/${ALICE_UID}/${"public_post_" + "b".repeat(32)}/video`,
      videoDurationMillis: 1000,
    })
  ));
  const feedIndexRef = aliceDb.collection("public_feed_indexes").doc(ALICE_UID);
  await assertSucceeds(feedIndexRef.set(validPublicFeedIndexPayload(ALICE_UID, [PUBLIC_POST_ID])));
  const feedIndex = await assertSucceeds(bobDb.collection("public_feed_indexes").doc(ALICE_UID).get());
  assert.deepEqual(feedIndex.get("postIds"), [PUBLIC_POST_ID]);
  const initialFeedUpdatedAt = feedIndex.get("updatedAt");
  await assertSucceeds(feedIndexRef.update({ accessGeneration: 1 }));
  const versionedFeedIndex = await assertSucceeds(
    bobDb.collection("public_feed_indexes").doc(ALICE_UID).get()
  );
  assert.equal(versionedFeedIndex.get("accessGeneration"), 1);
  assert.equal(versionedFeedIndex.get("updatedAt").toMillis(), initialFeedUpdatedAt.toMillis());
  await assertFails(feedIndexRef.update({ accessGeneration: 3 }));
  await assertFails(feedIndexRef.update({
    accessGeneration: 2,
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));
  await assertFails(
    bobDb.collection("public_feed_indexes").doc(ALICE_UID).update({ accessGeneration: 2 })
  );
  await assertSucceeds(bobDb.collection("public_posts").doc(PUBLIC_POST_ID).get());
  const missingFeedIndex = await assertSucceeds(bobDb.collection("public_feed_indexes").doc(BOB_UID).get());
  assert.equal(missingFeedIndex.exists, false);
  await assertSucceeds(
    bobDb.collection("public_feed_indexes").doc(BOB_UID).set(validPublicFeedIndexPayload(BOB_UID, []))
  );
  await assertFails(anonymousDb.collection("public_posts").doc(PUBLIC_POST_ID).get());
  await assertFails(anonymousDb.collection("public_feed_indexes").doc(ALICE_UID).get());
  await assertFails(bobDb.collection("public_posts").get());
  await assertFails(bobDb.collection("public_feed_indexes").get());
  await assertFails(bobDb.collection("public_feed_indexes").doc(ALICE_UID).set(validPublicFeedIndexPayload(ALICE_UID)));
  await assertFails(feedIndexRef.set(validPublicFeedIndexPayload(ALICE_UID, ["group_post_private_123"])));
  await assertFails(feedIndexRef.set(validPublicFeedIndexPayload(ALICE_UID, ["outing_private_456"])));
  await assertFails(feedIndexRef.set(validPublicFeedIndexPayload(ALICE_UID, [PUBLIC_POST_ID, 42])));
  await assertFails(feedIndexRef.set(validPublicFeedIndexPayload(ALICE_UID, [PUBLIC_POST_ID, PUBLIC_POST_ID])));
  const oversizedPostIds = Array.from({ length: 61 }, (_, index) =>
    `public_post_${index.toString(16).padStart(32, "0")}`
  );
  await assertFails(feedIndexRef.set(validPublicFeedIndexPayload(ALICE_UID, oversizedPostIds)));

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("public_posts").doc(MALFORMED_PUBLIC_POST_ID).set(
      validPublicPostPayload(ALICE_UID, "Alice", { extraPrivateField: "secret" })
    );
  });
  await assertFails(bobDb.collection("public_posts").doc(MALFORMED_PUBLIC_POST_ID).get());
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("public_feed_indexes").doc("malformed_author").set(
      { ...validPublicFeedIndexPayload("malformed_author", [PUBLIC_POST_ID]), extraPrivateField: "secret" }
    );
  });
  await assertFails(bobDb.collection("public_feed_indexes").doc("malformed_author").get());
  await assertFails(
    aliceDb.collection("public_posts").doc(PRIVATE_FIELD_PUBLIC_POST_ID).set(
      validPublicPostPayload(ALICE_UID, "Alice", { groupId: "secret_group", groupGenerationId: "a".repeat(32) })
    )
  );
  await assertFails(
    aliceDb.collection("public_posts").doc(TOKENIZED_AVATAR_PUBLIC_POST_ID).set(
      validPublicPostPayload(ALICE_UID, "Alice", { authorAvatarUrl: "https://cdn.example/avatar.jpg?token=secret" })
    )
  );
  await assertFails(
    bobDb.collection("public_posts").doc("public_post_" + "e".repeat(32)).set(validPublicPostPayload(ALICE_UID, "Alice"))
  );
  await assertFails(
    eveDb.collection("public_posts").doc("public_post_" + "f".repeat(32)).set(validPublicPostPayload(EVE_UID, "Eve"))
  );
  await assertFails(bobDb.collection("public_posts").doc(PUBLIC_POST_ID).update({ text: "edited by another user" }));
  await assertFails(eveDb.collection("public_posts").doc(PUBLIC_POST_ID).delete());
  const tombstoneRef = aliceDb.collection("public_post_tombstones").doc(PUBLIC_POST_ID);
  await assertFails(tombstoneRef.get());
  await assertFails(tombstoneRef.set(validPublicPostTombstonePayload(PUBLIC_POST_ID)));
  await assertFails(
    bobDb.collection("public_post_tombstones").doc(PUBLIC_POST_ID).set(
      validPublicPostTombstonePayload(PUBLIC_POST_ID)
    )
  );
  await assertFails(
    aliceDb.collection("public_post_tombstones").doc("public_post_" + "0".repeat(32)).set(
      validPublicPostTombstonePayload("public_post_" + "0".repeat(32))
    )
  );
  await assertFails(
    aliceDb.collection("public_post_tombstones").doc(PUBLIC_POST_ID).set(
      validPublicPostTombstonePayload(PUBLIC_POST_ID, { forged: true })
    )
  );
  await assertFails(tombstoneRef.update({ postId: PUBLIC_POST_ID }));
  await assertFails(tombstoneRef.delete());
  await assertFails(postRef.delete());

  const deleteBatch = aliceDb.batch();
  deleteBatch.delete(postRef);
  deleteBatch.set(tombstoneRef, validPublicPostTombstonePayload(PUBLIC_POST_ID));
  await assertSucceeds(deleteBatch.commit());
  await assertFails(postRef.set(validPublicPostPayload(ALICE_UID, "Alice")));
  const newPostId = "public_post_" + "1".repeat(32);
  await assertSucceeds(
    aliceDb.collection("public_posts").doc(newPostId).set(validPublicPostPayload(ALICE_UID, "Alice"))
  );
});

test("A live public-feed listener stays authorized when its missing index is created", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const indexRef = aliceDb.collection("public_feed_indexes").doc(ALICE_UID);
  let resolveMissing;
  let resolveCreated;
  let listenerError = null;
  const missingSnapshotPromise = new Promise((resolve) => { resolveMissing = resolve; });
  const createdSnapshotPromise = new Promise((resolve) => { resolveCreated = resolve; });
  const unsubscribe = indexRef.onSnapshot(
    { includeMetadataChanges: true },
    (snapshot) => {
      if (!snapshot.exists && !snapshot.metadata.fromCache) resolveMissing(snapshot);
      if (snapshot.exists && !snapshot.metadata.fromCache && !snapshot.metadata.hasPendingWrites) {
        resolveCreated(snapshot);
      }
    },
    (error) => {
      listenerError = error;
      resolveMissing(null);
      resolveCreated(null);
    }
  );
  const waitFor = async (promise, description) => {
    let timeout;
    try {
      return await Promise.race([
        promise,
        new Promise((_, reject) => {
          timeout = setTimeout(() => reject(new Error(description)), 5000);
        }),
      ]);
    } finally {
      clearTimeout(timeout);
    }
  };

  try {
    const missingSnapshot = await waitFor(missingSnapshotPromise, "The missing-index snapshot did not arrive");
    assert.ok(missingSnapshot);
    assert.equal(missingSnapshot.exists, false);

    await assertSucceeds(indexRef.set(validPublicFeedIndexPayload(ALICE_UID, [PUBLIC_POST_ID])));
    const createdSnapshot = await waitFor(createdSnapshotPromise, "The created-index snapshot did not arrive");
    assert.ok(createdSnapshot);
    assert.equal(listenerError, null);
    assert.deepEqual(createdSnapshot.get("postIds"), [PUBLIC_POST_ID]);
    assert.ok(createdSnapshot.get("updatedAt") instanceof firebase.firestore.Timestamp);
  } finally {
    unsubscribe();
  }
});

test("Public post edits are author-only, text-only, bounded, server-timestamped and preserve feed identity", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const anonymousDb = testEnv.unauthenticatedContext().firestore();
  const postRef = aliceDb.collection("public_posts").doc(PUBLIC_POST_ID);
  const feedIndexRef = aliceDb.collection("public_feed_indexes").doc(ALICE_UID);

  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).set(validPrivateUserProfilePayload(ALICE_UID, "Alice")));
  const profileBatch = aliceDb.batch();
  profileBatch.set(aliceDb.collection("public_profiles").doc(ALICE_UID), validPublicProfilePayload(ALICE_UID, "Alice"));
  profileBatch.set(aliceDb.collection("public_profile_handles").doc("alice"), validPublicProfileHandlePayload(ALICE_UID, "Alice"));
  await assertSucceeds(profileBatch.commit());
  await assertSucceeds(postRef.set(validPublicPostPayload(ALICE_UID, "Alice")));
  await assertSucceeds(feedIndexRef.set(validPublicFeedIndexPayload(ALICE_UID, [PUBLIC_POST_ID])));

  const before = await assertSucceeds(postRef.get());
  const beforeIndex = await assertSucceeds(bobDb.collection("public_feed_indexes").doc(ALICE_UID).get());
  await assertSucceeds(postRef.update({
    text: "  Texto corregido por su autora  ",
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));
  const after = await assertSucceeds(bobDb.collection("public_posts").doc(PUBLIC_POST_ID).get());
  assert.equal(after.get("text"), "  Texto corregido por su autora  ");
  for (const field of ["schemaVersion", "authorId", "authorName", "authorAvatarUrl", "visibility", "createdAt"]) {
    assert.deepEqual(after.get(field), before.get(field));
  }
  assert.ok(after.get("updatedAt").toMillis() >= before.get("updatedAt").toMillis());
  const afterIndex = await assertSucceeds(bobDb.collection("public_feed_indexes").doc(ALICE_UID).get());
  assert.deepEqual(afterIndex.get("postIds"), beforeIndex.get("postIds"));
  assert.equal(afterIndex.get("updatedAt").toMillis(), beforeIndex.get("updatedAt").toMillis());

  const validEdit = { text: "No soy la autora", updatedAt: firebase.firestore.FieldValue.serverTimestamp() };
  await assertFails(bobDb.collection("public_posts").doc(PUBLIC_POST_ID).update(validEdit));
  await assertFails(eveDb.collection("public_posts").doc(PUBLIC_POST_ID).update(validEdit));
  await assertFails(anonymousDb.collection("public_posts").doc(PUBLIC_POST_ID).update(validEdit));
  const immutableChanges = {
    authorId: BOB_UID,
    authorName: "Falsificado",
    authorAvatarUrl: "https://cdn.example/avatar.jpg",
    visibility: "PRIVATE",
    schemaVersion: 2,
    createdAt: firebase.firestore.FieldValue.serverTimestamp(),
  };
  for (const [field, value] of Object.entries(immutableChanges)) {
    await assertFails(postRef.update({
      text: `Intento de alterar ${field}`,
      updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
      [field]: value,
    }));
  }
  await assertFails(postRef.update({ text: "   ", updatedAt: firebase.firestore.FieldValue.serverTimestamp() }));
  await assertFails(postRef.update({ text: "\n \t", updatedAt: firebase.firestore.FieldValue.serverTimestamp() }));
  await assertFails(postRef.update({ text: "x".repeat(2001), updatedAt: firebase.firestore.FieldValue.serverTimestamp() }));
  await assertSucceeds(postRef.update({ text: "x".repeat(2000), updatedAt: firebase.firestore.FieldValue.serverTimestamp() }));
  await assertFails(postRef.update({ text: "Forged time", updatedAt: new Date(0) }));
  await assertFails(postRef.update({
    text: "Extra private data",
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
    groupId: "private_group",
  }));
  await assertFails(postRef.update({
    authorName: firebase.firestore.FieldValue.delete(),
    text: "Missing required field",
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));
  await assertFails(aliceDb.collection("public_posts").doc("not-a-public-post-id").update(validEdit));

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("public_posts").doc(MALFORMED_PUBLIC_POST_ID).set(
      validPublicPostPayload(ALICE_UID, "Alice", { extraPrivateField: "cannot be repaired by clients" })
    );
  });
  await assertFails(aliceDb.collection("public_posts").doc(MALFORMED_PUBLIC_POST_ID).update({
    text: "Attempted repair",
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));

  const deletedPostId = "public_post_" + "9".repeat(32);
  const deletedPostRef = aliceDb.collection("public_posts").doc(deletedPostId);
  const tombstoneRef = aliceDb.collection("public_post_tombstones").doc(deletedPostId);
  await assertSucceeds(deletedPostRef.set(validPublicPostPayload(ALICE_UID, "Alice")));
  const deleteBatch = aliceDb.batch();
  deleteBatch.delete(deletedPostRef);
  deleteBatch.set(tombstoneRef, validPublicPostTombstonePayload(deletedPostId));
  await assertSucceeds(deleteBatch.commit());
  await assertFails(deletedPostRef.update({ text: "Resurrected", updatedAt: firebase.firestore.FieldValue.serverTimestamp() }));
  await assertFails(deletedPostRef.set(validPublicPostPayload(ALICE_UID, "Alice")));
  await assertFails(aliceDb.collection("public_posts").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());
});

test("Public post likes are exact, owner-only markers bound to a valid live parent", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const anonymousDb = testEnv.unauthenticatedContext().firestore();
  const postRef = aliceDb.collection("public_posts").doc(PUBLIC_POST_ID);
  const aliceLikeRef = postRef.collection("likes").doc(ALICE_UID);
  const bobLikeRef = bobDb.collection("public_posts").doc(PUBLIC_POST_ID)
    .collection("likes").doc(BOB_UID);

  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).set(
    validPrivateUserProfilePayload(ALICE_UID, "Alice")
  ));
  const profileBatch = aliceDb.batch();
  profileBatch.set(
    aliceDb.collection("public_profiles").doc(ALICE_UID),
    validPublicProfilePayload(ALICE_UID, "Alice")
  );
  profileBatch.set(
    aliceDb.collection("public_profile_handles").doc("alice"),
    validPublicProfileHandlePayload(ALICE_UID, "Alice")
  );
  await assertSucceeds(profileBatch.commit());
  await assertSucceeds(postRef.set(validPublicPostPayload(ALICE_UID, "Alice")));

  const missingAliceLike = await assertSucceeds(aliceLikeRef.get());
  assert.equal(missingAliceLike.exists, false);
  const missingBobLike = await assertSucceeds(bobLikeRef.get());
  assert.equal(missingBobLike.exists, false);
  await assertFails(anonymousDb.collection("public_posts").doc(PUBLIC_POST_ID)
    .collection("likes").doc(ALICE_UID).get());
  await assertFails(bobDb.collection("public_posts").doc(PUBLIC_POST_ID)
    .collection("likes").doc(ALICE_UID).get());
  await assertFails(postRef.collection("likes").get());

  await assertSucceeds(aliceLikeRef.set(validPublicPostLikePayload(ALICE_UID, PUBLIC_POST_ID)));
  await assertSucceeds(aliceLikeRef.get());
  await assertFails(bobDb.collection("public_posts").doc(PUBLIC_POST_ID)
    .collection("likes").doc(ALICE_UID).get());
  await assertFails(aliceLikeRef.update({ updatedAt: firebase.firestore.FieldValue.serverTimestamp() }));
  await assertFails(bobLikeRef.set(validPublicPostLikePayload(BOB_UID, PUBLIC_POST_ID, {
    postId: "public_post_" + "f".repeat(32),
  })));
  await assertSucceeds(bobLikeRef.set(validPublicPostLikePayload(BOB_UID, PUBLIC_POST_ID)));
  await assertSucceeds(bobLikeRef.delete());
  await assertSucceeds(aliceLikeRef.delete());

  const malformedLikeAttempts = [
    { ...validPublicPostLikePayload(ALICE_UID, PUBLIC_POST_ID), extraPrivateField: "secret" },
    { ...validPublicPostLikePayload(ALICE_UID, PUBLIC_POST_ID), userId: BOB_UID },
    { ...validPublicPostLikePayload(ALICE_UID, PUBLIC_POST_ID), postId: "not-a-public-post" },
    { ...validPublicPostLikePayload(ALICE_UID, PUBLIC_POST_ID), schemaVersion: 2 },
    { ...validPublicPostLikePayload(ALICE_UID, PUBLIC_POST_ID), createdAt: new Date(0) },
    { ...validPublicPostLikePayload(ALICE_UID, PUBLIC_POST_ID), updatedAt: new Date(0) },
  ];
  for (const payload of malformedLikeAttempts) {
    await assertFails(aliceLikeRef.set(payload));
  }
  await assertFails(
    aliceDb.collection("public_posts").doc(PUBLIC_POST_ID).collection("likes")
      .doc("not a uid").set(validPublicPostLikePayload(ALICE_UID, PUBLIC_POST_ID))
  );
  await assertFails(
    eveDb.collection("public_posts").doc(PUBLIC_POST_ID).collection("likes")
      .doc(ALICE_UID).set(validPublicPostLikePayload(ALICE_UID, PUBLIC_POST_ID))
  );

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("public_posts").doc(MALFORMED_PUBLIC_POST_ID).set(
      validPublicPostPayload(ALICE_UID, "Alice", { extraPrivateField: "not public" })
    );
    await db.collection("public_posts").doc(MALFORMED_PUBLIC_POST_ID).collection("likes")
      .doc(ALICE_UID).set({
        ...validPublicPostLikePayload(ALICE_UID, MALFORMED_PUBLIC_POST_ID),
        createdAt: new Date(0),
        updatedAt: new Date(0),
      });
  });
  await assertFails(aliceDb.collection("public_posts").doc(MALFORMED_PUBLIC_POST_ID)
    .collection("likes").doc(ALICE_UID).set(validPublicPostLikePayload(ALICE_UID, MALFORMED_PUBLIC_POST_ID)));

  await assertSucceeds(aliceLikeRef.set(validPublicPostLikePayload(ALICE_UID, PUBLIC_POST_ID)));
  const tombstoneRef = aliceDb.collection("public_post_tombstones").doc(PUBLIC_POST_ID);
  const deleteBatch = aliceDb.batch();
  deleteBatch.delete(postRef);
  deleteBatch.set(tombstoneRef, validPublicPostTombstonePayload(PUBLIC_POST_ID));
  await assertSucceeds(deleteBatch.commit());
  await assertFails(aliceLikeRef.get());
  await assertSucceeds(aliceLikeRef.delete());
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const orphan = await ctx.firestore().collection("public_posts").doc(PUBLIC_POST_ID)
      .collection("likes").doc(ALICE_UID).get();
    assert.equal(orphan.exists, false);
  });
});

test("Private public-post saves are owner-only, exact, bounded, and cleanable after deletion", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const anonymousDb = testEnv.unauthenticatedContext().firestore();
  const saves = aliceDb.collection("private_saves").doc(ALICE_UID).collection("public_posts");
  const saveRef = saves.doc(PUBLIC_POST_ID);
  const otherPostId = "public_post_" + "1".repeat(32);

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("public_posts").doc(PUBLIC_POST_ID).set(validPublicPostPayload(ALICE_UID, "Alice"));
    await db.collection("public_posts").doc(otherPostId).set(validPublicPostPayload(BOB_UID, "Bob"));
    await db.collection("public_posts").doc(MALFORMED_PUBLIC_POST_ID).set(
      validPublicPostPayload(ALICE_UID, "Alice", { extraPrivateField: "secret" })
    );
  });

  assert.equal((await assertSucceeds(saveRef.get())).exists, false);
  await assertFails(anonymousDb.collection("private_saves").doc(ALICE_UID).collection("public_posts").doc(PUBLIC_POST_ID).get());
  await assertFails(bobDb.collection("private_saves").doc(ALICE_UID).collection("public_posts").doc(PUBLIC_POST_ID).get());
  await assertSucceeds(saveRef.set(validPrivatePublicPostSavePayload(ALICE_UID, PUBLIC_POST_ID)));
  const saved = await assertSucceeds(saveRef.get());
  assert.equal(saved.data().schemaVersion, 1);
  assert.equal(saved.data().userId, ALICE_UID);
  assert.equal(saved.data().postId, PUBLIC_POST_ID);
  assert.equal(typeof saved.data().savedAt.toMillis, "function");
  await assertFails(saveRef.update({ savedAt: firebase.firestore.FieldValue.serverTimestamp() }));
  await assertFails(saveRef.set({ ...validPrivatePublicPostSavePayload(ALICE_UID, PUBLIC_POST_ID), extra: true }));
  await assertFails(bobDb.collection("private_saves").doc(ALICE_UID).collection("public_posts").doc(PUBLIC_POST_ID)
    .set(validPrivatePublicPostSavePayload(BOB_UID, PUBLIC_POST_ID)));
  await assertFails(anonymousDb.collection("private_saves").doc(ALICE_UID).collection("public_posts").doc(PUBLIC_POST_ID)
    .set(validPrivatePublicPostSavePayload(ALICE_UID, PUBLIC_POST_ID)));

  await assertSucceeds(saves.doc(otherPostId).set(validPrivatePublicPostSavePayload(ALICE_UID, otherPostId)));
  await assertFails(saves.doc(MALFORMED_PUBLIC_POST_ID).set(
    validPrivatePublicPostSavePayload(ALICE_UID, MALFORMED_PUBLIC_POST_ID)
  ));
  await assertFails(saves.limit(22).get());
  assert.equal((await assertSucceeds(saves.orderBy("savedAt", "desc").limit(21).get())).size, 2);
  await assertFails(bobDb.collection("private_saves").doc(ALICE_UID).collection("public_posts").get());

  const tombstoneRef = aliceDb.collection("public_post_tombstones").doc(PUBLIC_POST_ID);
  const deleteBatch = aliceDb.batch();
  deleteBatch.delete(aliceDb.collection("public_posts").doc(PUBLIC_POST_ID));
  deleteBatch.set(tombstoneRef, validPublicPostTombstonePayload(PUBLIC_POST_ID));
  await assertSucceeds(deleteBatch.commit());
  const orphanedSave = await assertSucceeds(saveRef.get());
  assert.equal(orphanedSave.data().userId, ALICE_UID);
  await assertFails(aliceDb.collection("public_posts").doc(PUBLIC_POST_ID).get());
  await assertSucceeds(saveRef.delete());
  await assertFails(saveRef.set(validPrivatePublicPostSavePayload(ALICE_UID, PUBLIC_POST_ID)));
  await assertFails(tombstoneRef.get());
});

test("Public social activity is private, linked to comments, and only owners may mark it read", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const anonymousDb = testEnv.unauthenticatedContext().firestore();
  await seedPublicCommentUser(aliceDb, ALICE_UID, "Alice");
  await seedPublicCommentUser(bobDb, BOB_UID, "Bob");
  await seedPublicCommentUser(eveDb, EVE_UID, "Eve");

  const postRef = aliceDb.collection("public_posts").doc(PUBLIC_POST_ID);
  await assertSucceeds(postRef.set(validPublicPostPayload(ALICE_UID, "Alice")));
  const rootId = "public_comment_" + "1".repeat(32);
  const rootRef = bobDb.collection("public_posts").doc(PUBLIC_POST_ID)
    .collection("public_comments").doc(rootId);
  const rootActivityId = `public_activity_comment_${rootId}`;
  const aliceActivityRef = publicSocialActivityRef(aliceDb, ALICE_UID, rootActivityId);
  await assertSucceeds(createPublicPostCommentWithActivity(
    bobDb,
    rootRef,
    validPublicPostCommentPayload({
      postId: PUBLIC_POST_ID,
      authorId: BOB_UID,
      authorName: "Bob",
      text: "Comentario público",
    }),
    {
      targetId: ALICE_UID,
      actorId: BOB_UID,
      actorName: "Bob",
      type: "COMMENT",
      postAuthorId: ALICE_UID,
    }
  ));

  const aliceActivities = aliceDb.collection("social_notifications").doc(ALICE_UID).collection("items");
  const alicePage = await assertSucceeds(aliceActivities.orderBy("createdAt", "desc").limit(50).get());
  assert.equal(alicePage.size, 1);
  assert.equal(alicePage.docs[0].id, rootActivityId);
  assert.equal(alicePage.docs[0].get("targetId"), ALICE_UID);
  assert.equal(alicePage.docs[0].get("actorId"), BOB_UID);
  assert.equal(alicePage.docs[0].get("type"), "COMMENT");
  assert.equal((await assertSucceeds(aliceActivityRef.get())).get("readAt"), null);
  await assertFails(bobDb.collection("social_notifications").doc(ALICE_UID)
    .collection("items").doc(rootActivityId).get());
  await assertFails(eveDb.collection("social_notifications").doc(ALICE_UID)
    .collection("items").get());
  await assertFails(anonymousDb.collection("social_notifications").doc(ALICE_UID)
    .collection("items").doc(rootActivityId).get());
  assert.equal((await assertSucceeds(bobDb.collection("social_notifications").doc(BOB_UID)
    .collection("items").orderBy("createdAt", "desc").limit(50).get())).size, 0);
  await assertFails(aliceActivities.orderBy("createdAt", "desc").limit(51).get());

  const selfReplyId = "public_comment_" + "5".repeat(32);
  const selfReplyRef = bobDb.collection("public_posts").doc(PUBLIC_POST_ID)
    .collection("public_comments").doc(rootId).collection("public_replies").doc(selfReplyId);
  await assertSucceeds(createPublicPostCommentWithIndex(
    bobDb,
    selfReplyRef,
    validPublicPostCommentPayload({
      postId: PUBLIC_POST_ID,
      parentCommentId: rootId,
      authorId: BOB_UID,
      authorName: "Bob",
      text: "Respuesta a mi propio comentario",
    })
  ));
  assert.equal((await assertSucceeds(bobDb.collection("social_notifications").doc(BOB_UID)
    .collection("items").orderBy("createdAt", "desc").limit(50).get())).size, 0);

  await assertSucceeds(aliceActivityRef.update({
    readAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));
  assert.ok((await assertSucceeds(aliceActivityRef.get())).get("readAt") instanceof firebase.firestore.Timestamp);
  await assertFails(aliceActivityRef.update({ actorName: "Mallory" }));
  await assertFails(aliceActivityRef.update({ readAt: null }));
  await assertFails(aliceActivityRef.delete());
  await assertFails(bobDb.collection("social_notifications").doc(ALICE_UID)
    .collection("items").doc(rootActivityId).update({
      readAt: firebase.firestore.FieldValue.serverTimestamp(),
    }));

  const replyId = "public_comment_" + "2".repeat(32);
  const replyRef = eveDb.collection("public_posts").doc(PUBLIC_POST_ID)
    .collection("public_comments").doc(rootId).collection("public_replies").doc(replyId);
  const replyActivityId = `public_activity_reply_${rootId}_${replyId}`;
  await assertSucceeds(createPublicPostCommentWithActivity(
    eveDb,
    replyRef,
    validPublicPostCommentPayload({
      postId: PUBLIC_POST_ID,
      parentCommentId: rootId,
      authorId: EVE_UID,
      authorName: "Eve",
      text: "Respuesta pública",
    }),
    {
      targetId: BOB_UID,
      actorId: EVE_UID,
      actorName: "Eve",
      type: "REPLY",
      postAuthorId: ALICE_UID,
    }
  ));
  const bobPage = await assertSucceeds(bobDb.collection("social_notifications").doc(BOB_UID)
    .collection("items").orderBy("createdAt", "desc").limit(50).get());
  assert.equal(bobPage.size, 1);
  assert.equal(bobPage.docs[0].id, replyActivityId);
  assert.equal(bobPage.docs[0].get("postAuthorId"), ALICE_UID);

  const forgedCommentId = "public_comment_" + "3".repeat(32);
  const forgedEventId = `public_activity_comment_${forgedCommentId}`;
  const forgedEventRef = publicSocialActivityRef(aliceDb, ALICE_UID, forgedEventId);
  await assertFails(forgedEventRef.set(validPublicSocialActivityPayload({
    targetId: ALICE_UID,
    actorId: EVE_UID,
    actorName: "Eve",
    type: "COMMENT",
    postAuthorId: ALICE_UID,
    postId: PUBLIC_POST_ID,
    commentId: forgedCommentId,
  })));
  const mismatchedCommentId = "public_comment_" + "4".repeat(32);
  const mismatchedCommentRef = eveDb.collection("public_posts").doc(PUBLIC_POST_ID)
    .collection("public_comments").doc(mismatchedCommentId);
  await assertFails(createPublicPostCommentWithActivity(
    eveDb,
    mismatchedCommentRef,
    validPublicPostCommentPayload({
      postId: PUBLIC_POST_ID,
      authorId: EVE_UID,
      authorName: "Eve",
    }),
    {
      targetId: BOB_UID,
      actorId: EVE_UID,
      actorName: "Eve",
      type: "COMMENT",
      postAuthorId: ALICE_UID,
    }
  ));
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const missingComment = await ctx.firestore().collection("public_posts").doc(PUBLIC_POST_ID)
      .collection("public_comments").doc(mismatchedCommentId).get();
    assert.equal(missingComment.exists, false);
  });
});

test("Private follow/like activity is atomic, deduplicated, block-aware, and actor-scoped", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const anonymousDb = testEnv.unauthenticatedContext().firestore();
  await seedPublicCommentUser(aliceDb, ALICE_UID, "Alice");
  const postRef = aliceDb.collection("public_posts").doc(PUBLIC_POST_ID);
  await assertSucceeds(postRef.set(validPublicPostPayload(ALICE_UID, "Alice")));

  const followRef = bobDb.collection("social_graph").doc(BOB_UID)
    .collection("following").doc(ALICE_UID);
  const followId = `public_activity_follow_${crypto.randomBytes(16).toString("hex")}`;
  const followKey = `follow_${ALICE_UID}`;
  const followDedupeRef = bobDb.collection("social_activity_dedupes").doc(BOB_UID)
    .collection("events").doc(followKey);
  const followBatch = bobDb.batch();
  followBatch.set(followRef, {
    followerId: BOB_UID,
    followedId: ALICE_UID,
    followedUsername: "Alice",
    followedAvatarUrl: "",
    createdAt: firebase.firestore.FieldValue.serverTimestamp(),
  });
  followBatch.set(publicSocialActivityRef(bobDb, ALICE_UID, followId), validPublicSocialActivityPayload({
    targetId: ALICE_UID,
    actorId: BOB_UID,
    actorName: "alguien",
    type: "FOLLOW",
    postAuthorId: ALICE_UID,
    postId: "",
    commentId: "",
  }));
  followBatch.set(followDedupeRef, validPublicSocialActivityDedupePayload({
    actorId: BOB_UID,
    type: "FOLLOW",
    targetId: ALICE_UID,
    activityId: followId,
  }));
  await assertSucceeds(followBatch.commit());
  assert.equal((await assertSucceeds(followDedupeRef.get())).get("activityId"), followId);
  await assertFails(aliceDb.collection("social_activity_dedupes").doc(BOB_UID)
    .collection("events").doc(followKey).get());
  await assertFails(bobDb.collection("social_activity_dedupes").doc(BOB_UID)
    .collection("events").get());
  await assertFails(anonymousDb.collection("social_activity_dedupes").doc(BOB_UID)
    .collection("events").doc(followKey).get());
  await assertFails(followDedupeRef.update({ activityId: "forged" }));
  await assertFails(followDedupeRef.delete());
  assert.equal((await assertSucceeds(aliceDb.collection("social_notifications").doc(ALICE_UID)
    .collection("items").orderBy("createdAt", "desc").limit(50).get())).size, 1);
  await assertFails(bobDb.collection("social_notifications").doc(ALICE_UID)
    .collection("items").orderBy("createdAt", "desc").limit(50).get());

  await assertSucceeds(followRef.delete());
  const repeatedFollowId = `public_activity_follow_${crypto.randomBytes(16).toString("hex")}`;
  const repeatedFollow = bobDb.batch();
  repeatedFollow.set(followRef, {
    followerId: BOB_UID,
    followedId: ALICE_UID,
    followedUsername: "Alice",
    followedAvatarUrl: "",
    createdAt: firebase.firestore.FieldValue.serverTimestamp(),
  });
  repeatedFollow.set(publicSocialActivityRef(bobDb, ALICE_UID, repeatedFollowId), validPublicSocialActivityPayload({
    targetId: ALICE_UID,
    actorId: BOB_UID,
    actorName: "alguien",
    type: "FOLLOW",
    postAuthorId: ALICE_UID,
    postId: "",
    commentId: "",
  }));
  repeatedFollow.set(followDedupeRef, validPublicSocialActivityDedupePayload({
    actorId: BOB_UID,
    type: "FOLLOW",
    targetId: ALICE_UID,
    activityId: repeatedFollowId,
  }));
  await assertFails(repeatedFollow.commit());
  assert.equal((await assertSucceeds(followRef.get())).exists, false);

  const blockRef = bobDb.collection("social_graph").doc(BOB_UID)
    .collection("blocked").doc(ALICE_UID);
  await assertSucceeds(blockRef.set(validPublicAccountBlockPayload(BOB_UID, ALICE_UID, "Alice")));
  const bobLikeRef = bobDb.collection("public_posts").doc(PUBLIC_POST_ID).collection("likes").doc(BOB_UID);
  const likeKey = `like_${PUBLIC_POST_ID}`;
  const likeDedupeRef = bobDb.collection("social_activity_dedupes").doc(BOB_UID)
    .collection("events").doc(likeKey);
  const likeId = `public_activity_like_${crypto.randomBytes(16).toString("hex")}`;
  const blockedLike = bobDb.batch();
  blockedLike.set(bobLikeRef, validPublicPostLikePayload(BOB_UID, PUBLIC_POST_ID));
  blockedLike.set(publicSocialActivityRef(bobDb, ALICE_UID, likeId), validPublicSocialActivityPayload({
    targetId: ALICE_UID,
    actorId: BOB_UID,
    actorName: "alguien",
    type: "LIKE",
    postAuthorId: ALICE_UID,
    postId: PUBLIC_POST_ID,
    commentId: "",
  }));
  blockedLike.set(likeDedupeRef, validPublicSocialActivityDedupePayload({
    actorId: BOB_UID,
    type: "LIKE",
    targetId: ALICE_UID,
    postId: PUBLIC_POST_ID,
    activityId: likeId,
  }));
  await assertFails(blockedLike.commit());
  await assertSucceeds(blockRef.delete());

  const forgedNameId = `public_activity_like_${crypto.randomBytes(16).toString("hex")}`;
  const forgedNameBatch = bobDb.batch();
  forgedNameBatch.set(bobLikeRef, validPublicPostLikePayload(BOB_UID, PUBLIC_POST_ID));
  forgedNameBatch.set(publicSocialActivityRef(bobDb, ALICE_UID, forgedNameId), validPublicSocialActivityPayload({
    targetId: ALICE_UID,
    actorId: BOB_UID,
    actorName: "Bob",
    type: "LIKE",
    postAuthorId: ALICE_UID,
    postId: PUBLIC_POST_ID,
    commentId: "",
  }));
  forgedNameBatch.set(likeDedupeRef, validPublicSocialActivityDedupePayload({
    actorId: BOB_UID,
    type: "LIKE",
    targetId: ALICE_UID,
    postId: PUBLIC_POST_ID,
    activityId: forgedNameId,
  }));
  await assertFails(forgedNameBatch.commit());

  const likeBatch = bobDb.batch();
  likeBatch.set(bobLikeRef, validPublicPostLikePayload(BOB_UID, PUBLIC_POST_ID));
  likeBatch.set(publicSocialActivityRef(bobDb, ALICE_UID, likeId), validPublicSocialActivityPayload({
    targetId: ALICE_UID,
    actorId: BOB_UID,
    actorName: "alguien",
    type: "LIKE",
    postAuthorId: ALICE_UID,
    postId: PUBLIC_POST_ID,
    commentId: "",
  }));
  likeBatch.set(likeDedupeRef, validPublicSocialActivityDedupePayload({
    actorId: BOB_UID,
    type: "LIKE",
    targetId: ALICE_UID,
    postId: PUBLIC_POST_ID,
    activityId: likeId,
  }));
  await assertSucceeds(likeBatch.commit());
  assert.equal((await assertSucceeds(aliceDb.collection("social_notifications").doc(ALICE_UID)
    .collection("items").orderBy("createdAt", "desc").limit(50).get())).size, 2);
  const aliceOwnLikeRef = aliceDb.collection("public_posts").doc(PUBLIC_POST_ID).collection("likes").doc(ALICE_UID);
  await assertSucceeds(aliceOwnLikeRef.set(validPublicPostLikePayload(ALICE_UID, PUBLIC_POST_ID)));
  assert.equal((await assertSucceeds(aliceDb.collection("social_notifications").doc(ALICE_UID)
    .collection("items").orderBy("createdAt", "desc").limit(50).get())).size, 2);

  const forgedId = `public_activity_like_${crypto.randomBytes(16).toString("hex")}`;
  await assertFails(publicSocialActivityRef(eveDb, ALICE_UID, forgedId).set(validPublicSocialActivityPayload({
    targetId: ALICE_UID,
    actorId: EVE_UID,
    actorName: "alguien",
    type: "LIKE",
    postAuthorId: ALICE_UID,
    postId: PUBLIC_POST_ID,
    commentId: "",
  })));
  await assertFails(aliceDb.collection("social_activity_dedupes").doc(BOB_UID)
    .collection("events").doc(likeKey).get());
});

test("Public post comment indexes expose only metadata and protect individual bodies and author-only edits", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const anonymousDb = testEnv.unauthenticatedContext().firestore();
  await seedPublicCommentUser(aliceDb, ALICE_UID, "Alice");
  await seedPublicCommentUser(bobDb, BOB_UID, "Bob");

  const postRef = aliceDb.collection("public_posts").doc(PUBLIC_POST_ID);
  await assertSucceeds(postRef.set(validPublicPostPayload(ALICE_UID, "Alice")));
  const commentsRef = postRef.collection("public_comments");
  const rootId = "public_comment_" + "1".repeat(32);
  const bobRootId = "public_comment_" + "2".repeat(32);
  const replyId = "public_comment_" + "3".repeat(32);
  const rootRef = commentsRef.doc(rootId);
  const bobPostCommentsRef = bobDb.collection("public_posts").doc(PUBLIC_POST_ID).collection("public_comments");
  const bobRootRef = bobPostCommentsRef.doc(bobRootId);
  const replyRef = bobPostCommentsRef.doc(rootId).collection("public_replies").doc(replyId);

  await assertSucceeds(createPublicPostCommentWithIndex(aliceDb, rootRef, validPublicPostCommentPayload({
    postId: PUBLIC_POST_ID,
    authorId: ALICE_UID,
    authorName: "Alice",
  })));
  const missingCommentId = "public_comment_" + "4".repeat(32);
  const missingBody = await assertSucceeds(bobPostCommentsRef.doc(missingCommentId).get());
  const missingIndex = await assertSucceeds(
    publicPostCommentIndexRef(bobDb, PUBLIC_POST_ID, "", missingCommentId).get()
  );
  assert.equal(missingBody.exists, false);
  assert.equal(missingIndex.exists, false);
  const missingReply = await assertSucceeds(
    bobRootRef.collection("public_replies").doc(missingCommentId).get()
  );
  assert.equal(missingReply.exists, false);
  await assertFails(bobPostCommentsRef.doc("malformed_comment_id").get());
  await assertFails(publicPostCommentIndexRef(bobDb, PUBLIC_POST_ID, "", rootId).get());
  const ownIndex = await assertSucceeds(publicPostCommentIndexRef(aliceDb, PUBLIC_POST_ID, "", rootId).get());
  assert.equal(ownIndex.exists, true);
  await assertSucceeds(bobDb.collection("public_posts").doc(PUBLIC_POST_ID)
    .collection("public_comments").doc(rootId).get());
  await assertFails(anonymousDb.collection("public_posts").doc(PUBLIC_POST_ID)
    .collection("public_comments").doc(rootId).get());

  await assertFails(commentsRef.limit(21).get());
  await assertFails(publicPostCommentIndexCollection(bobDb, PUBLIC_POST_ID).limit(21).get());
  const rootsQuery = publicPostCommentIndexCollection(bobDb, PUBLIC_POST_ID)
    .where("schemaVersion", "==", 1)
    .where("postId", "==", PUBLIC_POST_ID)
    .where("parentCommentId", "==", "")
    .orderBy("createdAt", "desc")
    .limit(21);
  const roots = await assertSucceeds(rootsQuery.get());
  assert.equal(roots.size, 1);
  await assertFails(publicPostCommentIndexCollection(bobDb, PUBLIC_POST_ID)
    .where("schemaVersion", "==", 1)
    .where("postId", "==", PUBLIC_POST_ID)
    .where("parentCommentId", "==", "")
    .limit(22)
    .get());
  await assertFails(bobDb.collectionGroup("public_comments").limit(21).get());
  await assertFails(bobDb.collection("public_posts").doc("public_post_" + "f".repeat(32))
    .collection("public_comments").doc(rootId).get());

  await assertSucceeds(createPublicPostCommentWithIndex(bobDb, bobRootRef, validPublicPostCommentPayload({
    postId: PUBLIC_POST_ID,
    authorId: BOB_UID,
    authorName: "Bob",
  })));
  await assertSucceeds(createPublicPostCommentWithIndex(bobDb, replyRef, validPublicPostCommentPayload({
    postId: PUBLIC_POST_ID,
    parentCommentId: rootId,
    authorId: BOB_UID,
    authorName: "Bob",
    text: "Respuesta pública",
  })));
  const replies = await assertSucceeds(publicPostCommentIndexCollection(bobDb, PUBLIC_POST_ID, rootId)
    .where("schemaVersion", "==", 1)
    .where("postId", "==", PUBLIC_POST_ID)
    .where("parentCommentId", "==", rootId)
    .orderBy("createdAt", "desc")
    .limit(21)
    .get());
  assert.equal(replies.size, 1);

  await assertSucceeds(bobDb.collection("social_graph").doc(BOB_UID).collection("blocked").doc(EVE_UID)
    .set(validPublicAccountBlockPayload(BOB_UID, EVE_UID, "Eve")));
  const evePostCommentsRef = eveDb.collection("public_posts").doc(PUBLIC_POST_ID).collection("public_comments");
  const eveRootIndexes = await assertSucceeds(publicPostCommentIndexCollection(eveDb, PUBLIC_POST_ID)
    .where("schemaVersion", "==", 1)
    .where("postId", "==", PUBLIC_POST_ID)
    .where("parentCommentId", "==", "")
    .orderBy("createdAt", "desc")
    .limit(21)
    .get());
  assert.equal(eveRootIndexes.size, 2);
  assert.equal(eveRootIndexes.docs.find((document) => document.id === bobRootId).get("text"), undefined);
  await assertFails(evePostCommentsRef.doc(bobRootId).get());
  const eveReplyIndexes = await assertSucceeds(publicPostCommentIndexCollection(eveDb, PUBLIC_POST_ID, rootId)
    .where("schemaVersion", "==", 1)
    .where("postId", "==", PUBLIC_POST_ID)
    .where("parentCommentId", "==", rootId)
    .orderBy("createdAt", "desc")
    .limit(21)
    .get());
  assert.equal(eveReplyIndexes.size, 1);
  await assertFails(evePostCommentsRef.doc(rootId).collection("public_replies").doc(replyId).get());

  await assertFails(replyRef.collection("public_replies").doc("public_comment_" + "4".repeat(32)).set(
    validPublicPostCommentPayload({
      postId: PUBLIC_POST_ID,
      parentCommentId: replyId,
      authorId: BOB_UID,
      authorName: "Bob",
    })
  ));

  await assertSucceeds(updatePublicPostCommentWithIndex(
    aliceDb, PUBLIC_POST_ID, "", rootId, rootRef, { text: "Editado por Alice" }
  ));
    await assertFails(bobDb.collection("public_posts").doc(PUBLIC_POST_ID)
      .collection("public_comments").doc(rootId).update({
      text: "Editado por otra cuenta",
      updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
    }));
  await assertFails(publicPostCommentIndexRef(bobDb, PUBLIC_POST_ID, "", rootId).update({
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));
  await assertFails(rootRef.delete());
  await assertSucceeds(updatePublicPostCommentWithIndex(
    aliceDb, PUBLIC_POST_ID, "", rootId, rootRef, { text: "", isDeleted: true, removedBy: ALICE_UID }
  ));
  await assertFails(updatePublicPostCommentWithIndex(
    aliceDb, PUBLIC_POST_ID, "", rootId, rootRef, { text: "Restaurado", isDeleted: false }
  ));
  await assertSucceeds(bobDb.collection("public_posts").doc(PUBLIC_POST_ID)
    .collection("public_comments").doc(rootId).get());
  await assertSucceeds(bobDb.collection("public_posts").doc(PUBLIC_POST_ID)
    .collection("public_comments").doc(rootId).collection("public_replies").doc(replyId).get());
  await assertFails(rootRef.collection("public_replies").doc("public_comment_" + "5".repeat(32)).set(
    validPublicPostCommentPayload({
      postId: PUBLIC_POST_ID,
      parentCommentId: rootId,
      authorId: BOB_UID,
      authorName: "Bob",
    })
  ));

  const malformedAttempts = [
    { ...validPublicPostCommentPayload({ postId: PUBLIC_POST_ID, authorId: ALICE_UID, authorName: "Alice" }), extraPrivateField: "secret" },
    { ...validPublicPostCommentPayload({ postId: PUBLIC_POST_ID, authorId: ALICE_UID, authorName: "Alice" }), schemaVersion: 2 },
    { ...validPublicPostCommentPayload({ postId: PUBLIC_POST_ID, authorId: ALICE_UID, authorName: "Bob" }) },
    { ...validPublicPostCommentPayload({ postId: PUBLIC_POST_ID, authorId: BOB_UID, authorName: "Alice" }) },
    { ...validPublicPostCommentPayload({ postId: PUBLIC_POST_ID, authorId: ALICE_UID, authorName: "Alice" }), authorAvatarUrl: "https://cdn.example/avatar.jpg?token=secret" },
    { ...validPublicPostCommentPayload({ postId: PUBLIC_POST_ID, authorId: ALICE_UID, authorName: "Alice" }), removedBy: ALICE_UID },
    { ...validPublicPostCommentPayload({ postId: PUBLIC_POST_ID, authorId: ALICE_UID, authorName: "Alice" }), createdAt: new Date(0) },
    { ...validPublicPostCommentPayload({ postId: PUBLIC_POST_ID, authorId: ALICE_UID, authorName: "Alice" }), updatedAt: new Date(Date.now() + 60_000) },
    validPublicPostCommentPayload({ postId: "public_post_" + "f".repeat(32), authorId: ALICE_UID, authorName: "Alice" }),
    validPublicPostCommentPayload({ postId: PUBLIC_POST_ID, parentCommentId: bobRootId, authorId: ALICE_UID, authorName: "Alice" }),
    validPublicPostCommentPayload({ postId: PUBLIC_POST_ID, authorId: ALICE_UID, authorName: "Alice", text: "x".repeat(1001) }),
    validPublicPostCommentPayload({ postId: PUBLIC_POST_ID, authorId: ALICE_UID, authorName: "Alice", text: "" }),
  ];
  for (let index = 0; index < malformedAttempts.length; index += 1) {
    await assertFails(createPublicPostCommentWithIndex(aliceDb,
      commentsRef.doc(`public_comment_${(index + 6).toString(16).padStart(32, "0")}`),
      malformedAttempts[index]
    ));
  }
  await assertFails(createPublicPostCommentWithIndex(eveDb,
    eveDb.collection("public_posts").doc(PUBLIC_POST_ID).collection("public_comments")
      .doc("public_comment_" + "8".repeat(32)),
    validPublicPostCommentPayload({
      postId: PUBLIC_POST_ID,
      authorId: EVE_UID,
      authorName: "Eve",
    })
  ));

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("public_posts").doc(PUBLIC_POST_ID).collection("public_comments")
      .doc("public_comment_" + "9".repeat(32)).set({
        ...validPublicPostCommentPayload({ postId: PUBLIC_POST_ID, authorId: ALICE_UID, authorName: "Alice" }),
        schemaVersion: 2,
        extraPrivateField: "malformed legacy row",
      });
    await db.collection("public_profiles").doc(ALICE_UID).update({
      username: "AliceNew",
      usernameLower: "alicenew",
    });
  });
  const safePageAfterProfileRename = await assertSucceeds(rootsQuery.get());
  assert.equal(safePageAfterProfileRename.size, 2);
  await assertFails(commentsRef.doc("public_comment_" + "9".repeat(32)).get());
  const storedSnapshot = await assertSucceeds(bobDb.collection("public_posts").doc(PUBLIC_POST_ID)
    .collection("public_comments").doc(rootId).get());
  assert.equal(storedSnapshot.get("authorName"), "Alice");
  await assertFails(commentsRef.doc("public_comment_" + "a".repeat(32)).set(
    validPublicPostCommentPayload({ postId: PUBLIC_POST_ID, authorId: ALICE_UID, authorName: "Alice" })
  ));
});

test("Public post authors can remove visible foreign comments and replies with immutable attribution", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const carolDb = testEnv.authenticatedContext(CAROL_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  await seedPublicCommentUser(aliceDb, ALICE_UID, "Alice");
  await seedPublicCommentUser(bobDb, BOB_UID, "Bob");
  await seedPublicCommentUser(carolDb, CAROL_UID, "Carol");
  await seedPublicCommentUser(eveDb, EVE_UID, "Eve");

  const alicePostRef = aliceDb.collection("public_posts").doc(PUBLIC_POST_ID);
  const evePostId = "public_post_" + "e".repeat(32);
  const evePostRef = eveDb.collection("public_posts").doc(evePostId);
  await assertSucceeds(alicePostRef.set(validPublicPostPayload(ALICE_UID, "Alice")));
  await assertSucceeds(evePostRef.set(validPublicPostPayload(EVE_UID, "Eve")));

  const rootId = "public_comment_" + "a".repeat(32);
  const replyId = "public_comment_" + "b".repeat(32);
  const blockedCommentId = "public_comment_" + "c".repeat(32);
  const otherPostCommentId = "public_comment_" + "d".repeat(32);
  const ownerCommentId = "public_comment_" + "f".repeat(32);
  const aliceComments = alicePostRef.collection("public_comments");
  const rootRef = aliceComments.doc(rootId);
  const replyRef = rootRef.collection("public_replies").doc(replyId);
  const ownerCommentRef = aliceComments.doc(ownerCommentId);
  const bobRootRef = bobDb.collection("public_posts").doc(PUBLIC_POST_ID)
    .collection("public_comments").doc(rootId);
  const bobBlockedCommentRef = bobDb.collection("public_posts").doc(PUBLIC_POST_ID)
    .collection("public_comments").doc(blockedCommentId);
  const bobOwnerCommentRef = bobDb.collection("public_posts").doc(PUBLIC_POST_ID)
    .collection("public_comments").doc(ownerCommentId);
  const bobOtherPostCommentRef = bobDb.collection("public_posts").doc(evePostId)
    .collection("public_comments").doc(otherPostCommentId);
  const aliceOtherPostCommentRef = aliceDb.collection("public_posts").doc(evePostId)
    .collection("public_comments").doc(otherPostCommentId);
  const eveOtherPostCommentRef = eveDb.collection("public_posts").doc(evePostId)
    .collection("public_comments").doc(otherPostCommentId);

  await assertSucceeds(createPublicPostCommentWithIndex(bobDb, bobRootRef, validPublicPostCommentPayload({
    postId: PUBLIC_POST_ID,
    authorId: BOB_UID,
    authorName: "Bob",
    text: "Comentario de Bob",
  })));
  // Seed a third-party reply so this test isolates update visibility from reply creation rules.
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const adminDb = ctx.firestore();
    const adminReplyRef = adminDb.collection("public_posts").doc(PUBLIC_POST_ID)
      .collection("public_comments").doc(rootId).collection("public_replies").doc(replyId);
    await createPublicPostCommentWithIndex(adminDb, adminReplyRef, validPublicPostCommentPayload({
      postId: PUBLIC_POST_ID,
      parentCommentId: rootId,
      authorId: CAROL_UID,
      authorName: "Carol",
      text: "Respuesta de Carol",
    }));
  });
  const blockedCommentRef = aliceComments.doc(blockedCommentId);
  await assertSucceeds(createPublicPostCommentWithIndex(bobDb, bobBlockedCommentRef, validPublicPostCommentPayload({
    postId: PUBLIC_POST_ID,
    authorId: BOB_UID,
    authorName: "Bob",
    text: "Comentario con bloqueo",
  })));
  await assertSucceeds(createPublicPostCommentWithIndex(bobDb, bobOtherPostCommentRef, validPublicPostCommentPayload({
    postId: evePostId,
    authorId: BOB_UID,
    authorName: "Bob",
    text: "Comentario en otro post",
  })));
  await assertSucceeds(createPublicPostCommentWithIndex(aliceDb, ownerCommentRef, validPublicPostCommentPayload({
    postId: PUBLIC_POST_ID,
    authorId: ALICE_UID,
    authorName: "Alice",
    text: "Comentario de la dueña del post",
  })));

  await assertFails(updatePublicPostCommentWithIndex(
    aliceDb, PUBLIC_POST_ID, "", rootId, rootRef,
    { text: "Edición ajena", updatedAt: firebase.firestore.FieldValue.serverTimestamp() }
  ));
  await assertFails(updatePublicPostCommentWithIndex(
    aliceDb, evePostId, "", otherPostCommentId, aliceOtherPostCommentRef,
    { text: "Retirada fuera del post propio", isDeleted: true, removedBy: ALICE_UID }
  ));
  await assertFails(updatePublicPostCommentWithIndex(
    bobDb, PUBLIC_POST_ID, "", ownerCommentId, bobOwnerCommentRef,
    { text: "", isDeleted: true, removedBy: BOB_UID }
  ));

  const bobBlockRef = bobDb.collection("social_graph").doc(BOB_UID)
    .collection("blocked").doc(ALICE_UID);
  await assertSucceeds(bobBlockRef.set(validPublicAccountBlockPayload(BOB_UID, ALICE_UID, "Alice")));
  await assertFails(rootRef.get());
  await assertFails(replyRef.get());
  await assertFails(updatePublicPostCommentWithIndex(
    aliceDb, PUBLIC_POST_ID, rootId, replyId, replyRef,
    { text: "", isDeleted: true, removedBy: ALICE_UID }
  ));
  await assertFails(updatePublicPostCommentWithIndex(
    aliceDb, PUBLIC_POST_ID, "", blockedCommentId, blockedCommentRef,
    { text: "", isDeleted: true, removedBy: ALICE_UID }
  ));
  await assertSucceeds(bobBlockRef.delete());

  await assertSucceeds(updatePublicPostCommentWithIndex(
    aliceDb, PUBLIC_POST_ID, "", rootId, rootRef,
    { text: "", isDeleted: true, removedBy: ALICE_UID }
  ));
  const removedRoot = await assertSucceeds(rootRef.get());
  assert.equal(removedRoot.get("text"), "");
  assert.equal(removedRoot.get("isDeleted"), true);
  assert.equal(removedRoot.get("removedBy"), ALICE_UID);
  assert.equal(removedRoot.get("authorId"), BOB_UID);
  await assertFails(updatePublicPostCommentWithIndex(
    bobDb, PUBLIC_POST_ID, "", rootId, bobRootRef,
    { text: "Restaurado", isDeleted: false, removedBy: "" }
  ));

  const replyAfterRootRemoval = await assertSucceeds(replyRef.get());
  assert.equal(replyAfterRootRemoval.get("text"), "Respuesta de Carol");
  await assertSucceeds(updatePublicPostCommentWithIndex(
    aliceDb, PUBLIC_POST_ID, rootId, replyId, replyRef,
    { text: "", isDeleted: true, removedBy: ALICE_UID }
  ));
  const removedReply = await assertSucceeds(replyRef.get());
  assert.equal(removedReply.get("removedBy"), ALICE_UID);
  assert.equal(removedReply.get("authorId"), CAROL_UID);

  await assertSucceeds(updatePublicPostCommentWithIndex(
    eveDb, evePostId, "", otherPostCommentId, eveOtherPostCommentRef,
    { text: "", isDeleted: true, removedBy: EVE_UID }
  ));
});

test("Replies are inaccessible when their public root projection is malformed", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const carolDb = testEnv.authenticatedContext(CAROL_UID).firestore();
  await seedPublicCommentUser(aliceDb, ALICE_UID, "Alice");
  await seedPublicCommentUser(bobDb, BOB_UID, "Bob");
  await seedPublicCommentUser(carolDb, CAROL_UID, "Carol");

  const rootId = "public_comment_" + "9".repeat(32);
  const replyId = "public_comment_" + "8".repeat(32);
  const postRef = aliceDb.collection("public_posts").doc(PUBLIC_POST_ID);
  const rootRef = postRef.collection("public_comments").doc(rootId);
  const replyRef = rootRef.collection("public_replies").doc(replyId);
  await assertSucceeds(postRef.set(validPublicPostPayload(ALICE_UID, "Alice")));
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const adminDb = ctx.firestore();
    const adminRootRef = adminDb.collection("public_posts").doc(PUBLIC_POST_ID)
      .collection("public_comments").doc(rootId);
    await adminRootRef.set({
      ...validPublicPostCommentPayload({
        postId: PUBLIC_POST_ID,
        authorId: BOB_UID,
        authorName: "Bob",
      }),
      privateNote: "Campo privilegiado no permitido en el esquema público",
    });
    const adminReplyRef = adminRootRef.collection("public_replies").doc(replyId);
    await createPublicPostCommentWithIndex(adminDb, adminReplyRef, validPublicPostCommentPayload({
      postId: PUBLIC_POST_ID,
      parentCommentId: rootId,
      authorId: CAROL_UID,
      authorName: "Carol",
    }));
  });

  await assertFails(rootRef.get());
  await assertFails(replyRef.get());
  await assertFails(updatePublicPostCommentWithIndex(
    aliceDb, PUBLIC_POST_ID, rootId, replyId, replyRef,
    { text: "", isDeleted: true, removedBy: ALICE_UID }
  ));

  const incompleteRootId = "public_comment_" + "7".repeat(32);
  const incompleteReplyId = "public_comment_" + "6".repeat(32);
  const incompleteRootRef = postRef.collection("public_comments").doc(incompleteRootId);
  const incompleteReplyRef = incompleteRootRef.collection("public_replies").doc(incompleteReplyId);
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const adminDb = ctx.firestore();
    const adminRootRef = adminDb.collection("public_posts").doc(PUBLIC_POST_ID)
      .collection("public_comments").doc(incompleteRootId);
    const incompleteRoot = validPublicPostCommentPayload({
      postId: PUBLIC_POST_ID,
      authorId: BOB_UID,
      authorName: "Bob",
    });
    delete incompleteRoot.authorAvatarUrl;
    await adminRootRef.set(incompleteRoot);
    const adminReplyRef = adminRootRef.collection("public_replies").doc(incompleteReplyId);
    await createPublicPostCommentWithIndex(adminDb, adminReplyRef, validPublicPostCommentPayload({
      postId: PUBLIC_POST_ID,
      parentCommentId: incompleteRootId,
      authorId: CAROL_UID,
      authorName: "Carol",
    }));
  });

  await assertFails(incompleteRootRef.get());
  await assertFails(incompleteReplyRef.get());
  await assertFails(updatePublicPostCommentWithIndex(
    aliceDb, PUBLIC_POST_ID, incompleteRootId, incompleteReplyId, incompleteReplyRef,
    { text: "", isDeleted: true, removedBy: ALICE_UID }
  ));

  const invalidValueRootId = "public_comment_" + "5".repeat(32);
  const invalidValueReplyId = "public_comment_" + "4".repeat(32);
  const invalidValueRootRef = postRef.collection("public_comments").doc(invalidValueRootId);
  const invalidValueReplyRef = invalidValueRootRef.collection("public_replies").doc(invalidValueReplyId);
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const adminDb = ctx.firestore();
    const adminRootRef = adminDb.collection("public_posts").doc(PUBLIC_POST_ID)
      .collection("public_comments").doc(invalidValueRootId);
    await adminRootRef.set({
      ...validPublicPostCommentPayload({
        postId: PUBLIC_POST_ID,
        authorId: BOB_UID,
        authorName: "Bob",
      }),
      text: 42,
    });
    const adminReplyRef = adminRootRef.collection("public_replies").doc(invalidValueReplyId);
    await createPublicPostCommentWithIndex(adminDb, adminReplyRef, validPublicPostCommentPayload({
      postId: PUBLIC_POST_ID,
      parentCommentId: invalidValueRootId,
      authorId: CAROL_UID,
      authorName: "Carol",
    }));
  });

  await assertFails(invalidValueRootRef.get());
  await assertFails(invalidValueReplyRef.get());
  await assertFails(updatePublicPostCommentWithIndex(
    aliceDb, PUBLIC_POST_ID, invalidValueRootId, invalidValueReplyId, invalidValueReplyRef,
    { text: "", isDeleted: true, removedBy: ALICE_UID }
  ));

  const malformedPrimitiveCases = [
    ["schemaVersion", "1"],
    ["postId", 42],
    ["parentCommentId", 42],
    ["authorId", 42],
    ["authorId", "bad/id"],
    ["authorName", 42],
    ["authorAvatarUrl", 42],
    ["isDeleted", "false"],
    ["createdAt", "not-a-timestamp"],
    ["updatedAt", "not-a-timestamp"],
    ["removedBy", 42],
  ];
  for (const [index, [field, value]] of malformedPrimitiveCases.entries()) {
    const caseRootId = `public_comment_${(index + 10).toString(16).padStart(32, "0")}`;
    const caseReplyId = `public_comment_${(index + 40).toString(16).padStart(32, "0")}`;
    const caseRootRef = postRef.collection("public_comments").doc(caseRootId);
    const caseReplyRef = caseRootRef.collection("public_replies").doc(caseReplyId);
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      const adminDb = ctx.firestore();
      const adminRootRef = adminDb.collection("public_posts").doc(PUBLIC_POST_ID)
        .collection("public_comments").doc(caseRootId);
      const malformedRoot = validPublicPostCommentPayload({
        postId: PUBLIC_POST_ID,
        authorId: BOB_UID,
        authorName: "Bob",
      });
      if (field === "removedBy") {
        malformedRoot.text = "";
        malformedRoot.isDeleted = true;
      }
      malformedRoot[field] = value;
      await adminRootRef.set(malformedRoot);
      const adminReplyRef = adminRootRef.collection("public_replies").doc(caseReplyId);
      await createPublicPostCommentWithIndex(adminDb, adminReplyRef, validPublicPostCommentPayload({
        postId: PUBLIC_POST_ID,
        parentCommentId: caseRootId,
        authorId: CAROL_UID,
        authorName: "Carol",
      }));
    });
    await assertFails(caseRootRef.get());
    await assertFails(caseReplyRef.get());
  }

  const orphanRootId = "public_comment_" + "3".repeat(32);
  const orphanReplyId = "public_comment_" + "2".repeat(32);
  const orphanReplyRef = postRef.collection("public_comments").doc(orphanRootId)
    .collection("public_replies").doc(orphanReplyId);
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("public_posts").doc(PUBLIC_POST_ID)
      .collection("public_comments").doc(orphanRootId)
      .collection("public_replies").doc(orphanReplyId)
      .set(validPublicPostCommentPayload({
        postId: PUBLIC_POST_ID,
        parentCommentId: orphanRootId,
        authorId: CAROL_UID,
        authorName: "Carol",
      }));
  });
  await assertFails(orphanReplyRef.get());
});

test("Public comment author snapshots still require the private user profile", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const commentId = "public_comment_" + "a".repeat(32);
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("public_profiles").doc(ALICE_UID).set(validPublicProfilePayload(ALICE_UID, "Alice"));
    await db.collection("public_posts").doc(PUBLIC_POST_ID).set(validPublicPostPayload(BOB_UID, "Bob"));
  });

  let privateUserExists;
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const privateUser = await ctx.firestore().collection("users").doc(ALICE_UID).get();
    privateUserExists = privateUser.exists;
  });
  assert.equal(privateUserExists, false);
  await assertFails(createPublicPostCommentWithIndex(aliceDb,
    aliceDb.collection("public_posts").doc(PUBLIC_POST_ID).collection("public_comments").doc(commentId),
    validPublicPostCommentPayload({
      postId: PUBLIC_POST_ID,
      authorId: ALICE_UID,
      authorName: "Alice",
    })
  ));
});

test("Public comment projections do not expose private or legacy comment paths", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  await seedPublicCommentUser(aliceDb, ALICE_UID, "Alice");
  const post = aliceDb.collection("public_posts").doc(PUBLIC_POST_ID);
  await assertSucceeds(post.set(validPublicPostPayload(ALICE_UID, "Alice")));
  const rootId = "public_comment_" + "1".repeat(32);
  const replyId = "public_comment_" + "2".repeat(32);
  await assertSucceeds(createPublicPostCommentWithIndex(aliceDb,
    post.collection("public_comments").doc(rootId),
    validPublicPostCommentPayload({ postId: PUBLIC_POST_ID, authorId: ALICE_UID, authorName: "Alice" })
  ));
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const adminPost = ctx.firestore().collection("public_posts").doc(PUBLIC_POST_ID);
    const privateRoot = adminPost.collection("comments").doc(rootId);
    await privateRoot.set({
      ...validPublicPostCommentPayload({ postId: PUBLIC_POST_ID, authorId: ALICE_UID, authorName: "Alice" }),
      privateNote: "private root",
    });
    await privateRoot.collection("replies").doc(replyId).set({
      ...validPublicPostCommentPayload({ postId: PUBLIC_POST_ID, parentCommentId: rootId, authorId: ALICE_UID, authorName: "Alice" }),
      privateNote: "private reply",
    });
  });
  const remotePost = bobDb.collection("public_posts").doc(PUBLIC_POST_ID);
  const privateRoot = remotePost.collection("comments").doc(rootId);
  await assertFails(privateRoot.get());
  await assertFails(remotePost.collection("comments").limit(21).get());
  await assertFails(privateRoot.collection("replies").doc(replyId).get());
  await assertFails(privateRoot.collection("replies").limit(21).get());
  const page = await assertSucceeds(publicPostCommentIndexCollection(bobDb, PUBLIC_POST_ID)
    .where("schemaVersion", "==", 1)
    .where("postId", "==", PUBLIC_POST_ID)
    .where("parentCommentId", "==", "")
    .orderBy("createdAt", "desc")
    .limit(21).get());
  assert.equal(page.size, 1);
  assert.equal(page.docs[0].get("privateNote"), undefined);
});

test("Public comment retirement racing a reply never permits replies to a retired root", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  await seedPublicCommentUser(aliceDb, ALICE_UID, "Alice");
  await seedPublicCommentUser(bobDb, BOB_UID, "Bob");
  const alicePost = aliceDb.collection("public_posts").doc(PUBLIC_POST_ID);
  await assertSucceeds(alicePost.set(validPublicPostPayload(ALICE_UID, "Alice")));
  const rootId = "public_comment_" + "3".repeat(32);
  const replyId = "public_comment_" + "4".repeat(32);
  const root = alicePost.collection("public_comments").doc(rootId);
  const bobRoot = bobDb.collection("public_posts").doc(PUBLIC_POST_ID).collection("public_comments").doc(rootId);
  const reply = bobRoot.collection("public_replies").doc(replyId);
  await assertSucceeds(createPublicPostCommentWithIndex(aliceDb, root, validPublicPostCommentPayload({
    postId: PUBLIC_POST_ID, authorId: ALICE_UID, authorName: "Alice",
  })));
  const [retirement, creation] = await Promise.allSettled([
    updatePublicPostCommentWithIndex(aliceDb, PUBLIC_POST_ID, "", rootId, root, {
      text: "", isDeleted: true, removedBy: ALICE_UID,
    }),
    bobDb.runTransaction(async (transaction) => {
      const parent = await transaction.get(bobRoot);
      if (parent.get("isDeleted")) throw new Error("Root was retired");
      createPublicPostCommentInTransaction(transaction, bobDb, reply, validPublicPostCommentPayload({
        postId: PUBLIC_POST_ID, parentCommentId: rootId, authorId: BOB_UID, authorName: "Bob",
      }));
    }),
  ]);
  assert.equal(retirement.status, "fulfilled");
  await assertFails(bobRoot.collection("public_replies").doc("public_comment_" + "5".repeat(32)).set(
    validPublicPostCommentPayload({
      postId: PUBLIC_POST_ID, parentCommentId: rootId, authorId: BOB_UID, authorName: "Bob",
    })
  ));
  if (creation.status === "fulfilled") await assertSucceeds(reply.get());
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const stored = await ctx.firestore().collection("public_posts").doc(PUBLIC_POST_ID)
      .collection("public_comments").doc(rootId).collection("public_replies").doc(replyId).get();
    assert.equal(stored.exists, creation.status === "fulfilled");
  });
});

test("Public post deletion hides orphan comments and blocks concurrent ID reuse", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  await seedPublicCommentUser(aliceDb, ALICE_UID, "Alice");
  await seedPublicCommentUser(bobDb, BOB_UID, "Bob");
  const postRef = aliceDb.collection("public_posts").doc(PUBLIC_POST_ID);
  const bobPostRef = bobDb.collection("public_posts").doc(PUBLIC_POST_ID);
  await assertSucceeds(postRef.set(validPublicPostPayload(ALICE_UID, "Alice")));
  const commentId = "public_comment_" + "b".repeat(32);
  const commentRef = postRef.collection("public_comments").doc(commentId);
  const replyRef = bobPostRef.collection("public_comments").doc(commentId)
    .collection("public_replies").doc("public_comment_" + "c".repeat(32));
  await assertSucceeds(createPublicPostCommentWithIndex(aliceDb, commentRef, validPublicPostCommentPayload({
    postId: PUBLIC_POST_ID,
    authorId: ALICE_UID,
    authorName: "Alice",
  })));
  await assertSucceeds(createPublicPostCommentWithIndex(bobDb, replyRef, validPublicPostCommentPayload({
    postId: PUBLIC_POST_ID,
    parentCommentId: commentId,
    authorId: BOB_UID,
    authorName: "Bob",
  })));

  const raceCommentRef = bobPostRef.collection("public_comments").doc("public_comment_" + "d".repeat(32));
  const deleteBatch = aliceDb.batch();
  deleteBatch.delete(postRef);
  deleteBatch.set(aliceDb.collection("public_post_tombstones").doc(PUBLIC_POST_ID),
    validPublicPostTombstonePayload(PUBLIC_POST_ID));
  const [deleteResult, commentResult] = await Promise.allSettled([
    deleteBatch.commit(),
    bobDb.runTransaction(async (transaction) => {
      const currentPost = await transaction.get(bobDb.collection("public_posts").doc(PUBLIC_POST_ID));
      assert.equal(currentPost.exists, true);
      createPublicPostCommentInTransaction(transaction, bobDb, raceCommentRef, validPublicPostCommentPayload({
        postId: PUBLIC_POST_ID,
        authorId: BOB_UID,
        authorName: "Bob",
      }));
    }),
  ]);
  assert.equal(deleteResult.status, "fulfilled");
  await assertFails(bobDb.collection("public_posts").doc(PUBLIC_POST_ID)
    .collection("public_comments").doc(commentId).get());
  await assertFails(bobDb.collection("public_posts").doc(PUBLIC_POST_ID)
    .collection("public_comments").doc(commentId).collection("public_replies").doc(replyRef.id).get());
  await assertFails(bobDb.collection("public_posts").doc(PUBLIC_POST_ID)
    .collection("public_comments").limit(21).get());
  await assertFails(postRef.set(validPublicPostPayload(ALICE_UID, "Alice")));

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const post = ctx.firestore().collection("public_posts").doc(PUBLIC_POST_ID);
    assert.equal((await post.get()).exists, false);
    assert.equal((await post.collection("public_comments").doc(commentId).get()).exists, true);
    assert.equal(
      (await post.collection("public_comments").doc(commentId).collection("public_replies").doc(replyRef.id).get()).exists,
      true
    );
    assert.equal((await post.collection("public_comments").doc("public_comment_" + "d".repeat(32)).get()).exists,
      commentResult.status === "fulfilled");
  });
});

test("Public post deletion racing a like leaves no readable orphan and permanently blocks concurrent ID reuse", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).set(
    validPrivateUserProfilePayload(ALICE_UID, "Alice")
  ));
  const profileBatch = aliceDb.batch();
  profileBatch.set(
    aliceDb.collection("public_profiles").doc(ALICE_UID),
    validPublicProfilePayload(ALICE_UID, "Alice")
  );
  profileBatch.set(
    aliceDb.collection("public_profile_handles").doc("alice"),
    validPublicProfileHandlePayload(ALICE_UID, "Alice")
  );
  await assertSucceeds(profileBatch.commit());

  const postRef = aliceDb.collection("public_posts").doc(PUBLIC_POST_ID);
  const bobPostRef = bobDb.collection("public_posts").doc(PUBLIC_POST_ID);
  const bobLikeRef = bobPostRef.collection("likes").doc(BOB_UID);
  const tombstoneRef = aliceDb.collection("public_post_tombstones").doc(PUBLIC_POST_ID);
  await assertSucceeds(postRef.set(validPublicPostPayload(ALICE_UID, "Alice")));
  const deleteBatch = aliceDb.batch();
  deleteBatch.delete(postRef);
  deleteBatch.set(tombstoneRef, validPublicPostTombstonePayload(PUBLIC_POST_ID));

  const [deleteResult, likeResult] = await Promise.allSettled([
    deleteBatch.commit(),
    bobDb.runTransaction(async (transaction) => {
      const currentPost = await transaction.get(bobPostRef);
      assert.equal(currentPost.exists, true, "The like transaction must read its live parent");
      transaction.set(bobLikeRef, validPublicPostLikePayload(BOB_UID, PUBLIC_POST_ID));
    }),
  ]);
  assert.equal(deleteResult.status, "fulfilled");

  const recreationResults = await Promise.allSettled([
    postRef.set(validPublicPostPayload(ALICE_UID, "Alice")),
    postRef.set(validPublicPostPayload(ALICE_UID, "Alice")),
  ]);
  assert.equal(recreationResults.filter((result) => result.status === "fulfilled").length, 0);
  assert.equal(recreationResults.filter((result) => result.status === "rejected").length, 2);
  await assertFails(bobLikeRef.get());
  await assertFails(bobLikeRef.delete());
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    assert.equal((await db.collection("public_posts").doc(PUBLIC_POST_ID).get()).exists, false);
    assert.equal((await db.collection("public_post_tombstones").doc(PUBLIC_POST_ID).get()).exists, true);
    const orphan = await db.collection("public_posts").doc(PUBLIC_POST_ID).collection("likes").doc(BOB_UID).get();
    assert.equal(orphan.exists, likeResult.status === "fulfilled");
  });
});

test("Public content reports are private, create-only, deduplicated per account and tied to live content", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const anonymousDb = testEnv.unauthenticatedContext().firestore();
  await seedPublicCommentUser(aliceDb, ALICE_UID, "Alice");
  await seedPublicCommentUser(bobDb, BOB_UID, "Bob");

  const postId = PUBLIC_POST_ID;
  const postRef = bobDb.collection("public_posts").doc(postId);
  await assertSucceeds(postRef.set(validPublicPostPayload(BOB_UID, "Bob")));
  const rootId = "public_comment_" + "1".repeat(32);
  const replyId = "public_comment_" + "2".repeat(32);
  const rootRef = postRef.collection("public_comments").doc(rootId);
  await assertSucceeds(createPublicPostCommentWithIndex(bobDb, rootRef, validPublicPostCommentPayload({
    postId,
    authorId: BOB_UID,
    authorName: "Bob",
  })));
  await assertSucceeds(createPublicPostCommentWithIndex(bobDb,
    rootRef.collection("public_replies").doc(replyId), validPublicPostCommentPayload({
    postId,
    parentCommentId: rootId,
    authorId: BOB_UID,
    authorName: "Bob",
  })));

  const aliceReports = aliceDb.collection("moderation_reports").doc(ALICE_UID);
  const alicePostReport = aliceReports.collection("posts").doc(postId);
  await assertSucceeds(alicePostReport.set(validPublicContentReportPayload(ALICE_UID, "SPAM")));
  const ownReport = await assertSucceeds(alicePostReport.get());
  assert.equal(ownReport.get("reporterId"), ALICE_UID);
  assert.equal(ownReport.get("reason"), "SPAM");
  assert.equal(Object.keys(ownReport.data()).sort().join(","), "createdAt,reason,reporterId,schemaVersion");
  await assertFails(bobDb.collection("moderation_reports").doc(ALICE_UID)
    .collection("posts").doc(postId).get());
  await assertFails(aliceReports.collection("posts").limit(10).get());
  await assertFails(aliceDb.collection("moderation_reports").get());
  await assertFails(alicePostReport.update({ reason: "HATE" }));
  await assertFails(alicePostReport.delete());
  await assertFails(alicePostReport.set(validPublicContentReportPayload(ALICE_UID, "SPAM")));

  const rootReport = alicePostReport.collection("comments").doc(rootId);
  const replyReport = rootReport.collection("replies").doc(replyId);
  await assertSucceeds(rootReport.set(validPublicContentReportPayload(ALICE_UID, "HARASSMENT")));
  await assertSucceeds(replyReport.set(validPublicContentReportPayload(ALICE_UID, "OTHER")));
  await assertSucceeds(rootReport.get());
  await assertSucceeds(replyReport.get());
  await assertFails(bobDb.collection("moderation_reports").doc(ALICE_UID)
    .collection("posts").doc(postId).collection("comments").doc(rootId).get());
  await assertFails(bobDb.collection("moderation_reports").doc(ALICE_UID)
    .collection("posts").doc(postId).collection("comments").doc(rootId)
    .collection("replies").doc(replyId).get());
  await assertFails(rootReport.collection("replies").get());
  await assertSucceeds(eveDb.collection("moderation_reports").doc(EVE_UID)
    .collection("posts").doc(postId).set(validPublicContentReportPayload(EVE_UID, "SPAM")));
  await assertFails(bobDb.collection("moderation_reports").doc(ALICE_UID)
    .collection("posts").doc(postId).set(validPublicContentReportPayload(BOB_UID, "SPAM")));
  await assertFails(anonymousDb.collection("moderation_reports").doc(ALICE_UID)
    .collection("posts").doc(postId).set(validPublicContentReportPayload(ALICE_UID, "SPAM")));
  await assertFails(bobDb.collection("moderation_reports").doc(BOB_UID)
    .collection("posts").doc(postId).set(validPublicContentReportPayload(BOB_UID, "SPAM")));
  await assertFails(bobDb.collection("moderation_reports").doc(BOB_UID)
    .collection("posts").doc(postId).collection("comments").doc(rootId)
    .set(validPublicContentReportPayload(BOB_UID, "HARASSMENT")));
  await assertFails(bobDb.collection("moderation_reports").doc(BOB_UID)
    .collection("posts").doc(postId).collection("comments").doc(rootId)
    .collection("replies").doc(replyId).set(validPublicContentReportPayload(BOB_UID, "OTHER")));

  const malformedPostIds = [
    "public_post_" + "3".repeat(32),
    "public_post_" + "4".repeat(32),
    "public_post_" + "5".repeat(32),
  ];
  const privilegedReportId = "public_post_" + "e".repeat(32);
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("moderation_reports").doc(ALICE_UID)
      .collection("posts").doc(privilegedReportId).set({
        schemaVersion: 1, reporterId: ALICE_UID, reason: "SPAM", createdAt: new Date(),
        reviewerNote: "must not leak to the client",
      });
  });
  await assertFails(aliceReports.collection("posts").doc(privilegedReportId).get());
  for (const malformedPostId of malformedPostIds) {
    await assertSucceeds(bobDb.collection("public_posts").doc(malformedPostId)
      .set(validPublicPostPayload(BOB_UID, "Bob")));
  }
  await assertFails(aliceReports.collection("posts").doc(malformedPostIds[0])
    .set(validPublicContentReportPayload(ALICE_UID, "SPAM", { privateNote: "must not be stored" })));
  await assertFails(aliceReports.collection("posts").doc(malformedPostIds[1])
    .set(validPublicContentReportPayload(ALICE_UID, "NOT_A_REASON")));
  await assertFails(aliceReports.collection("posts").doc(malformedPostIds[2])
    .set(validPublicContentReportPayload(ALICE_UID, "SPAM", { createdAt: new Date(Date.now() + 60_000) })));
  await assertFails(aliceReports.collection("posts").doc("not-a-public-post")
    .set(validPublicContentReportPayload(ALICE_UID, "SPAM")));
  await assertFails(aliceReports.collection("posts").doc("public_post_" + "6".repeat(32))
    .set(validPublicContentReportPayload(ALICE_UID, "SPAM")));

  const deletedPostId = "public_post_" + "7".repeat(32);
  const deletedPostRef = bobDb.collection("public_posts").doc(deletedPostId);
  await assertSucceeds(deletedPostRef.set(validPublicPostPayload(BOB_UID, "Bob")));
  const deleteBatch = bobDb.batch();
  deleteBatch.delete(deletedPostRef);
  deleteBatch.set(bobDb.collection("public_post_tombstones").doc(deletedPostId),
    validPublicPostTombstonePayload(deletedPostId));
  await assertSucceeds(deleteBatch.commit());
  await assertFails(aliceReports.collection("posts").doc(deletedPostId)
    .set(validPublicContentReportPayload(ALICE_UID, "SPAM")));

  const deletedRootId = "public_comment_" + "8".repeat(32);
  const liveReplyUnderDeletedRootId = "public_comment_" + "b".repeat(32);
  const deletedRootRef = postRef.collection("public_comments").doc(deletedRootId);
  await assertSucceeds(createPublicPostCommentWithIndex(bobDb, deletedRootRef, validPublicPostCommentPayload({
    postId,
    authorId: BOB_UID,
    authorName: "Bob",
  })));
  await assertSucceeds(createPublicPostCommentWithIndex(bobDb,
    deletedRootRef.collection("public_replies").doc(liveReplyUnderDeletedRootId),
    validPublicPostCommentPayload({
      postId,
      parentCommentId: deletedRootId,
      authorId: BOB_UID,
      authorName: "Bob",
    })));
  await assertSucceeds(updatePublicPostCommentWithIndex(
    bobDb, postId, "", deletedRootId, deletedRootRef,
    { text: "", isDeleted: true, removedBy: BOB_UID }
  ));
  await assertFails(alicePostReport.collection("comments").doc(deletedRootId)
    .set(validPublicContentReportPayload(ALICE_UID, "HARASSMENT")));
  await assertFails(alicePostReport.collection("comments").doc("public_comment_" + "9".repeat(32))
    .set(validPublicContentReportPayload(ALICE_UID, "OTHER")));
  await assertFails(alicePostReport.collection("comments").doc(rootId).collection("replies")
    .doc("public_comment_" + "a".repeat(32)).set(validPublicContentReportPayload(ALICE_UID, "OTHER")));
  await assertSucceeds(alicePostReport.collection("comments").doc(deletedRootId)
    .collection("replies").doc(liveReplyUnderDeletedRootId)
    .set(validPublicContentReportPayload(ALICE_UID, "OTHER")));
});

test("Public account reports are private, create-only, and tied to a different discoverable account", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const anonymousDb = testEnv.unauthenticatedContext().firestore();
  await seedPublicCommentUser(aliceDb, ALICE_UID, "ReportAlice");
  await seedPublicCommentUser(bobDb, BOB_UID, "ReportBob");
  await seedPublicCommentUser(eveDb, EVE_UID, "ReportEve");

  const aliceReports = aliceDb.collection("moderation_reports").doc(ALICE_UID).collection("accounts");
  const bobReport = aliceReports.doc(BOB_UID);
  await assertSucceeds(bobReport.set(validPublicContentReportPayload(ALICE_UID, "HARASSMENT")));
  const ownReport = await assertSucceeds(bobReport.get());
  assert.equal(ownReport.get("reporterId"), ALICE_UID);
  assert.equal(ownReport.get("reason"), "HARASSMENT");
  assert.equal(Object.keys(ownReport.data()).sort().join(","), "createdAt,reason,reporterId,schemaVersion");

  await assertFails(bobDb.collection("moderation_reports").doc(ALICE_UID)
    .collection("accounts").doc(BOB_UID).get());
  await assertFails(aliceReports.limit(10).get());
  await assertFails(aliceDb.collection("moderation_reports").get());
  await assertFails(bobReport.update({ reason: "HATE" }));
  await assertFails(bobReport.delete());
  await assertFails(bobReport.set(validPublicContentReportPayload(ALICE_UID, "SPAM")));

  await assertSucceeds(eveDb.collection("moderation_reports").doc(EVE_UID)
    .collection("accounts").doc(BOB_UID).set(validPublicContentReportPayload(EVE_UID, "SPAM")));
  await assertFails(aliceReports.doc(ALICE_UID).set(validPublicContentReportPayload(ALICE_UID, "SPAM")));
  await assertFails(aliceReports.doc("missing_account_1")
    .set(validPublicContentReportPayload(ALICE_UID, "SPAM")));
  await assertFails(aliceReports.doc(EVE_UID).set(validPublicContentReportPayload(
    ALICE_UID, "SPAM", { privateNote: "must not be stored" }
  )));
  await assertFails(aliceReports.doc(EVE_UID).set(validPublicContentReportPayload(ALICE_UID, "NOT_A_REASON")));
  await assertFails(aliceReports.doc(EVE_UID).set(validPublicContentReportPayload(
    ALICE_UID, "SPAM", { reporterId: BOB_UID }
  )));
  await assertFails(anonymousDb.collection("moderation_reports").doc(ALICE_UID)
    .collection("accounts").doc(EVE_UID).set(validPublicContentReportPayload(ALICE_UID, "SPAM")));

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("moderation_reports").doc(ALICE_UID)
      .collection("accounts").doc(EVE_UID).set({
        schemaVersion: 1, reporterId: ALICE_UID, reason: "SPAM", createdAt: new Date(),
        reviewerNote: "must not leak to the client",
      });
  });
  await assertFails(aliceReports.doc(EVE_UID).get());
});


function directConversationIdFor(firstUserId, secondUserId) {
  const [first, second] = [firstUserId, secondUserId].sort();
  return `dm_${first}~${second}`;
}

function validDirectConversationPayload(
  firstUserId = ALICE_UID,
  secondUserId = BOB_UID,
  firstUsername = "Alice",
  secondUsername = "Bob",
  overrides = {}
) {
  const participants = [firstUserId, secondUserId].sort();
  const names = {
    [firstUserId]: firstUsername,
    [secondUserId]: secondUsername,
  };
  return {
    schemaVersion: 1,
    participantIds: participants,
    participantNames: names,
    lastMessageId: "",
    lastMessageText: "",
    lastMessageSenderId: "",
    createdAt: firebase.firestore.FieldValue.serverTimestamp(),
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
    ...overrides,
  };
}

function validDirectMessagePayload(senderId, text, overrides = {}) {
  return {
    senderId,
    text,
    createdAt: firebase.firestore.FieldValue.serverTimestamp(),
    ...overrides,
  };
}

function directMessageInboxEntryPayload(ownerId, peerId, conversationId, updatedAt = firebase.firestore.FieldValue.serverTimestamp()) {
  return { conversationId, ownerId, peerId, updatedAt, lastReadMessageId: "" };
}

function createDirectConversationWithInbox(db, conversationRef, payload) {
  const [firstUserId, secondUserId] = payload.participantIds;
  const batch = db.batch();
  batch.set(conversationRef, payload);
  batch.set(
    db.collection("social_graph").doc(firstUserId).collection("direct_message_inbox").doc(conversationRef.id),
    directMessageInboxEntryPayload(firstUserId, secondUserId, conversationRef.id),
  );
  batch.set(
    db.collection("social_graph").doc(secondUserId).collection("direct_message_inbox").doc(conversationRef.id),
    directMessageInboxEntryPayload(secondUserId, firstUserId, conversationRef.id),
  );
  return batch.commit();
}

async function seedMutualDirectMessagePair(
  firstDb,
  secondDb,
  firstUserId = ALICE_UID,
  secondUserId = BOB_UID,
  firstUsername = "Alice",
  secondUsername = "Bob"
) {
  await seedPublicCommentUser(firstDb, firstUserId, firstUsername);
  await seedPublicCommentUser(secondDb, secondUserId, secondUsername);
  await assertSucceeds(firstDb.collection("social_graph").doc(firstUserId)
    .collection("following").doc(secondUserId).set({
      followerId: firstUserId,
      followedId: secondUserId,
      followedUsername: secondUsername,
      followedAvatarUrl: "",
      createdAt: firebase.firestore.FieldValue.serverTimestamp(),
    }));
  await assertSucceeds(secondDb.collection("social_graph").doc(secondUserId)
    .collection("following").doc(firstUserId).set({
      followerId: secondUserId,
      followedId: firstUserId,
      followedUsername: firstUsername,
      followedAvatarUrl: "",
      createdAt: firebase.firestore.FieldValue.serverTimestamp(),
    }));
}

test("Direct-message inbox creation by peer is only allowed with a new atomic conversation", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  await seedMutualDirectMessagePair(aliceDb, bobDb);

  const conversationId = directConversationIdFor(ALICE_UID, BOB_UID);
  const conversationRef = aliceDb.collection("direct_conversations").doc(conversationId);
  const bobInboxRef = bobDb.collection("social_graph").doc(BOB_UID)
    .collection("direct_message_inbox").doc(conversationId);

  await assertSucceeds(createDirectConversationWithInbox(
    aliceDb, conversationRef, validDirectConversationPayload()
  ));
  const updatedAt = (await assertSucceeds(conversationRef.get())).get("updatedAt");
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("social_graph").doc(BOB_UID)
      .collection("direct_message_inbox").doc(conversationId).delete();
  });

  const bobInboxEntry = directMessageInboxEntryPayload(
    BOB_UID, ALICE_UID, conversationId, updatedAt
  );
  await assertFails(aliceDb.collection("social_graph").doc(BOB_UID)
    .collection("direct_message_inbox").doc(conversationId).set(bobInboxEntry));
  await assertSucceeds(bobInboxRef.set(bobInboxEntry));
});

test("Direct-message first-open transaction may check missing conversation and private inbox paths", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  await seedMutualDirectMessagePair(aliceDb, bobDb);

  const conversationId = directConversationIdFor(ALICE_UID, BOB_UID);
  const conversationRef = aliceDb.collection("direct_conversations").doc(conversationId);
  const aliceInboxRef = aliceDb.collection("social_graph").doc(ALICE_UID)
    .collection("direct_message_inbox").doc(conversationId);
  const bobInboxRef = aliceDb.collection("social_graph").doc(BOB_UID)
    .collection("direct_message_inbox").doc(conversationId);
  const bobOwnInboxRef = bobDb.collection("social_graph").doc(BOB_UID)
    .collection("direct_message_inbox").doc(conversationId);

  const snapshot = await assertSucceeds(aliceDb.runTransaction(async (transaction) => {
    const conversation = await transaction.get(conversationRef);
    const aliceInbox = await transaction.get(aliceInboxRef);
    return { conversationExists: conversation.exists, aliceInboxExists: aliceInbox.exists };
  }));
  assert.deepEqual(snapshot, {
    conversationExists: false,
    aliceInboxExists: false,
  });
  const bobInbox = await assertSucceeds(bobDb.runTransaction(async (transaction) => {
    return transaction.get(bobOwnInboxRef);
  }));
  assert.equal(bobInbox.exists, false);
  await assertFails(aliceDb.runTransaction(async (transaction) => {
    return transaction.get(bobInboxRef);
  }));
  await assertFails(bobInboxRef.get());
  await assertFails(eveDb.collection("direct_conversations").doc(conversationId).get());
});

function batchDirectMessage(db, conversationRef, messageId, message, parentFields = {}) {
  const messageRef = conversationRef.collection("messages").doc(messageId);
  const [firstUserId, secondUserId] = conversationRef.id.slice(3).split("~");
  const batch = db.batch();
  batch.set(messageRef, message);
  batch.update(conversationRef, {
    lastMessageId: messageId,
    lastMessageText: message.text,
    lastMessageSenderId: message.senderId,
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
    ...parentFields,
  });
  batch.update(
    db.collection("social_graph").doc(firstUserId).collection("direct_message_inbox").doc(conversationRef.id),
    { updatedAt: firebase.firestore.FieldValue.serverTimestamp() },
  );
  batch.update(
    db.collection("social_graph").doc(secondUserId).collection("direct_message_inbox").doc(conversationRef.id),
    { updatedAt: firebase.firestore.FieldValue.serverTimestamp() },
  );
  return batch.commit();
}

test("Direct conversations require canonical reciprocal follows, exact snapshots, and symmetric live blocks", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const anonymousDb = testEnv.unauthenticatedContext().firestore();
  await seedPublicCommentUser(aliceDb, ALICE_UID, "Alice");
  await seedPublicCommentUser(bobDb, BOB_UID, "Bob");
  const aliceFollowing = aliceDb.collection("social_graph").doc(ALICE_UID).collection("following");
  const bobFollowing = bobDb.collection("social_graph").doc(BOB_UID).collection("following");
  await assertSucceeds(aliceFollowing.doc(BOB_UID).set({
    followerId: ALICE_UID,
    followedId: BOB_UID,
    followedUsername: "Bob",
    followedAvatarUrl: "",
    createdAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));

  const conversationId = directConversationIdFor(ALICE_UID, BOB_UID);
  const aliceConversation = aliceDb.collection("direct_conversations").doc(conversationId);
  const bobConversation = bobDb.collection("direct_conversations").doc(conversationId);
  await assertFails(aliceConversation.set(validDirectConversationPayload()));
  await assertFails(aliceDb.collection("direct_conversations").doc("dm_bob_456~alice_123")
    .set(validDirectConversationPayload()));
  await assertFails(aliceConversation.set(validDirectConversationPayload(
    ALICE_UID, BOB_UID, "Alice", "Mallory"
  )));

  await assertSucceeds(bobFollowing.doc(ALICE_UID).set({
    followerId: BOB_UID,
    followedId: ALICE_UID,
    followedUsername: "Alice",
    followedAvatarUrl: "",
    createdAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));
  const aliceBlock = aliceDb.collection("social_graph").doc(ALICE_UID)
    .collection("blocked").doc(BOB_UID);
  await assertSucceeds(aliceBlock.set(validPublicAccountBlockPayload(ALICE_UID, BOB_UID, "Bob")));
  await assertFails(aliceConversation.set(validDirectConversationPayload()));
  await assertSucceeds(aliceBlock.delete());

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("social_graph").doc(BOB_UID)
      .collection("following").doc(ALICE_UID).set({
        followerId: BOB_UID,
        followedId: ALICE_UID,
        followedUsername: "Alice",
        followedAvatarUrl: "",
        createdAt: new Date(),
        injectedPrivateField: true,
      });
  });
  await assertFails(aliceConversation.set(validDirectConversationPayload()));
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("social_graph").doc(BOB_UID)
      .collection("following").doc(ALICE_UID).set({
        followerId: BOB_UID,
        followedId: ALICE_UID,
        followedUsername: "Alice",
        followedAvatarUrl: "",
        createdAt: new Date(),
      });
  });

  await assertFails(aliceDb.collection("direct_conversations").doc(conversationId).set({
    ...validDirectConversationPayload(),
    participantIds: [ALICE_UID, BOB_UID],
    extraPrivateField: "must not be stored",
  }));
  await assertSucceeds(createDirectConversationWithInbox(
    aliceDb, aliceConversation, validDirectConversationPayload()
  ));
  await assertSucceeds(aliceConversation.get());
  await assertSucceeds(bobConversation.get());
  await assertFails(eveDb.collection("direct_conversations").doc(conversationId).get());
  await assertFails(anonymousDb.collection("direct_conversations").doc(conversationId).get());

  const safeInbox = aliceDb.collection("social_graph").doc(ALICE_UID)
    .collection("direct_message_inbox").orderBy("updatedAt", "desc").limit(50);
  assert.equal((await assertSucceeds(safeInbox.get())).size, 1);
  await assertSucceeds(aliceDb.collection("social_graph").doc(ALICE_UID)
    .collection("direct_message_inbox").doc(conversationId).get());
  await assertFails(aliceDb.collection("direct_conversations").get());
  await assertFails(aliceDb.collection("social_graph").doc(BOB_UID)
    .collection("direct_message_inbox").orderBy("updatedAt", "desc").limit(50).get());
  await assertFails(aliceDb.collection("social_graph").doc(ALICE_UID)
    .collection("direct_message_inbox").limit(51).get());

  await assertSucceeds(aliceBlock.set(validPublicAccountBlockPayload(ALICE_UID, BOB_UID, "Bob")));
  const stillMinimalIndex = (await assertSucceeds(safeInbox.get())).docs[0].data();
  assert.deepEqual(Object.keys(stillMinimalIndex).sort(), [
    "conversationId", "lastReadMessageId", "ownerId", "peerId", "updatedAt",
  ]);
  await assertFails(aliceConversation.get());
  await assertFails(bobConversation.get());
  await assertSucceeds(aliceBlock.delete());
  const bobBlock = bobDb.collection("social_graph").doc(BOB_UID)
    .collection("blocked").doc(ALICE_UID);
  await assertSucceeds(bobBlock.set(validPublicAccountBlockPayload(BOB_UID, ALICE_UID, "Alice")));
  await assertFails(aliceConversation.get());
  await assertFails(bobConversation.get());
  await assertSucceeds(bobBlock.delete());
  await assertFails(bobDb.collection("social_graph").doc(ALICE_UID)
    .collection("following").doc(BOB_UID).delete());
  await assertSucceeds(aliceDb.collection("social_graph").doc(ALICE_UID)
    .collection("following").doc(BOB_UID).delete());
  await assertSucceeds(aliceConversation.get());
  await assertSucceeds(bobConversation.get());

  const bobProfile = bobDb.collection("public_profiles").doc(BOB_UID);
  const bobHandle = bobDb.collection("public_profile_handles").doc("bob");
  const retireBatch = bobDb.batch();
  retireBatch.delete(bobProfile);
  retireBatch.delete(bobHandle);
  await assertSucceeds(retireBatch.commit());
  await assertSucceeds(aliceConversation.get());
  await assertFails(aliceDb.collection("direct_conversations").doc("dm_alice_123~carol_789")
    .set(validDirectConversationPayload(ALICE_UID, CAROL_UID, "Alice", "Carol")));

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("social_graph").doc(BOB_UID)
      .collection("direct_message_inbox").doc(conversationId).delete();
  });
  const bobOwnInboxRef = bobDb.collection("social_graph").doc(BOB_UID)
    .collection("direct_message_inbox").doc(conversationId);
  const missingBobInbox = await assertSucceeds(bobDb.runTransaction(async (transaction) => {
    return transaction.get(bobOwnInboxRef);
  }));
  assert.equal(missingBobInbox.exists, false);
});

test("Direct-message Rules link immutable child creation to bounded parent updates with exact text", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  await seedMutualDirectMessagePair(aliceDb, bobDb);
  const conversationId = directConversationIdFor(ALICE_UID, BOB_UID);
  const aliceConversation = aliceDb.collection("direct_conversations").doc(conversationId);
  const bobConversation = bobDb.collection("direct_conversations").doc(conversationId);
  await assertSucceeds(createDirectConversationWithInbox(
    aliceDb, aliceConversation, validDirectConversationPayload()
  ));

  const messageId = "m".repeat(20);
  const messageRef = aliceConversation.collection("messages").doc(messageId);
  const initialMessage = validDirectMessagePayload(ALICE_UID, "hello 😀");
  await assertFails(messageRef.set(initialMessage));
  await assertFails(aliceConversation.update({
    lastMessageId: messageId,
    lastMessageText: "forged preview",
    lastMessageSenderId: ALICE_UID,
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));
  await assertFails(batchDirectMessage(aliceDb, aliceConversation, messageId, initialMessage, {
    lastMessageText: "forged preview",
  }));
  await assertFails(batchDirectMessage(aliceDb, aliceConversation, messageId,
    validDirectMessagePayload(ALICE_UID, "   ")));
  await assertFails(batchDirectMessage(aliceDb, aliceConversation, messageId,
    validDirectMessagePayload(ALICE_UID, "x".repeat(2_001))));
  await assertFails(batchDirectMessage(aliceDb, aliceConversation, messageId,
    validDirectMessagePayload(BOB_UID, "spoofed sender")));
  await assertFails(batchDirectMessage(aliceDb, aliceConversation, messageId,
    validDirectMessagePayload(ALICE_UID, "extra field", { private: "not allowed" })));

  await assertSucceeds(batchDirectMessage(aliceDb, aliceConversation, messageId, initialMessage));
  const storedConversation = await assertSucceeds(aliceConversation.get());
  assert.equal(storedConversation.data().lastMessageText, "hello 😀");
  assert.equal(storedConversation.data().lastMessageId, messageId);
  const storedMessage = await assertSucceeds(messageRef.get());
  assert.equal(storedMessage.data().senderId, ALICE_UID);
  assert.equal(storedMessage.data().text, storedConversation.data().lastMessageText);
  await assertSucceeds(bobConversation.collection("messages").doc(messageId).get());
  await assertSucceeds(aliceConversation.collection("messages").orderBy("createdAt", "desc").limit(50).get());
  await assertFails(aliceConversation.collection("messages").get());
  await assertFails(aliceConversation.collection("messages").orderBy("createdAt", "desc").limit(51).get());

  const maximumTextId = "x".repeat(20);
  await assertSucceeds(batchDirectMessage(aliceDb, aliceConversation, maximumTextId,
    validDirectMessagePayload(ALICE_UID, "z".repeat(2_000))));
  assert.equal((await assertSucceeds(aliceConversation.collection("messages")
    .orderBy("createdAt", "desc").limit(50).get())).size, 2);
  await assertFails(messageRef.update({ text: "edited" }));
  await assertFails(messageRef.delete());
  await assertFails(aliceConversation.delete());

  const secondId = "n".repeat(20);
  const eveConversation = eveDb.collection("direct_conversations").doc(conversationId);
  const secondRef = eveConversation.collection("messages").doc(secondId);
  const unlinkedEveBatch = eveDb.batch();
  unlinkedEveBatch.set(secondRef, validDirectMessagePayload(EVE_UID, "not a participant"));
  unlinkedEveBatch.update(eveConversation, {
    lastMessageId: secondId,
    lastMessageText: "not a participant",
    lastMessageSenderId: EVE_UID,
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
  });
  await assertFails(unlinkedEveBatch.commit());
  assert.equal((await assertSucceeds(aliceConversation.collection("messages").doc(secondId).get())).exists, false);

  const bobBlock = bobDb.collection("social_graph").doc(BOB_UID)
    .collection("blocked").doc(ALICE_UID);
  await assertSucceeds(bobBlock.set(validPublicAccountBlockPayload(BOB_UID, ALICE_UID, "Alice")));
  await assertFails(messageRef.get());
  await assertFails(bobConversation.collection("messages").doc(messageId).get());
  await assertSucceeds(bobBlock.delete());
});

test("Direct-message public post shares require recipient visibility and both inbox updates", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const carolDb = testEnv.authenticatedContext(CAROL_UID).firestore();
  await seedMutualDirectMessagePair(aliceDb, bobDb);
  await seedPublicCommentUser(carolDb, CAROL_UID, "Carol");

  const conversationId = directConversationIdFor(ALICE_UID, BOB_UID);
  const aliceConversation = aliceDb.collection("direct_conversations").doc(conversationId);
  await assertSucceeds(createDirectConversationWithInbox(
    aliceDb, aliceConversation, validDirectConversationPayload()
  ));
  await assertSucceeds(bobDb.collection("public_posts").doc(PUBLIC_POST_ID)
    .set(validPublicPostPayload(BOB_UID, "Bob")));

  const shareId = "v".repeat(20);
  const sharedMessage = validDirectMessagePayload(ALICE_UID, "Publicación compartida", {
    sharedPostId: PUBLIC_POST_ID,
    sharedPostAuthorId: BOB_UID,
  });
  await assertFails(batchDirectMessage(aliceDb, aliceConversation, shareId, {
    ...sharedMessage,
    sharedPostAuthorId: CAROL_UID,
  }));
  await assertFails(batchDirectMessage(aliceDb, aliceConversation, shareId,
    validDirectMessagePayload(ALICE_UID, "Publicación compartida", {
      sharedPostId: MALFORMED_PUBLIC_POST_ID,
      sharedPostAuthorId: BOB_UID,
    })));
  await assertFails(batchDirectMessage(aliceDb, aliceConversation, shareId,
    validDirectMessagePayload(ALICE_UID, "Publicación compartida", {
      sharedPostId: "public_post_" + "f".repeat(32),
      sharedPostAuthorId: BOB_UID,
    })));
  await assertFails(batchDirectMessage(aliceDb, aliceConversation, shareId,
    validDirectMessagePayload(ALICE_UID, "Publicación compartida", {
      sharedPostId: PUBLIC_POST_ID,
    })));

  const privatePostId = "public_post_" + "c".repeat(32);
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("public_posts").doc(privatePostId).set(
      validPublicPostPayload(BOB_UID, "Bob", { visibility: "PRIVATE" })
    );
  });
  await assertFails(batchDirectMessage(aliceDb, aliceConversation, shareId,
    validDirectMessagePayload(ALICE_UID, "Publicación compartida", {
      sharedPostId: privatePostId,
      sharedPostAuthorId: BOB_UID,
    })));

  await assertSucceeds(batchDirectMessage(aliceDb, aliceConversation, shareId, sharedMessage));
  const storedShare = await assertSucceeds(aliceConversation.collection("messages").doc(shareId).get());
  assert.equal(storedShare.data().sharedPostId, PUBLIC_POST_ID);
  assert.equal(storedShare.data().sharedPostAuthorId, BOB_UID);
  const parentAfterShare = await assertSucceeds(aliceConversation.get());
  assert.equal(parentAfterShare.data().lastMessageText, "Publicación compartida");

  // Advancing a message and its parent without both refreshed inbox rows is rejected.
  const missingInboxBatch = aliceDb.batch();
  const missingInboxMessageId = "w".repeat(20);
  missingInboxBatch.set(
    aliceConversation.collection("messages").doc(missingInboxMessageId),
    validDirectMessagePayload(ALICE_UID, "Falta actualizar un inbox")
  );
  missingInboxBatch.update(aliceConversation, {
    lastMessageId: missingInboxMessageId,
    lastMessageText: "Falta actualizar un inbox",
    lastMessageSenderId: ALICE_UID,
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
  });
  missingInboxBatch.update(
    aliceDb.collection("social_graph").doc(ALICE_UID)
      .collection("direct_message_inbox").doc(conversationId),
    { updatedAt: firebase.firestore.FieldValue.serverTimestamp() }
  );
  await assertFails(missingInboxBatch.commit());

  // Alice can read Carol's post, but Bob cannot; a DM share must not deliver an unusable reference.
  const carolPostId = "public_post_" + "e".repeat(32);
  await assertSucceeds(carolDb.collection("public_posts").doc(carolPostId)
    .set(validPublicPostPayload(CAROL_UID, "Carol")));
  await assertSucceeds(carolDb.collection("social_graph").doc(CAROL_UID)
    .collection("blocked").doc(BOB_UID).set(validPublicAccountBlockPayload(CAROL_UID, BOB_UID, "Bob")));
  await assertFails(batchDirectMessage(aliceDb, aliceConversation, "x".repeat(20),
    validDirectMessagePayload(ALICE_UID, "Publicación compartida", {
      sharedPostId: carolPostId,
      sharedPostAuthorId: CAROL_UID,
    })));

  // A malformed document may be referenced, but its content remains unreadable to the recipient.
  const malformedPostId = "public_post_" + "d".repeat(32);
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("public_posts").doc(malformedPostId).set(
      validPublicPostPayload(BOB_UID, "Bob", { extraPrivateField: "secret" })
    );
  });
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("direct_conversations").doc(conversationId)
      .collection("messages").doc(shareId).update({ sharedPostId: malformedPostId });
  });
  const malformedShare = await assertSucceeds(
    bobDb.collection("direct_conversations").doc(conversationId)
      .collection("messages").doc(shareId).get()
  );
  assert.equal(malformedShare.data().sharedPostId, malformedPostId);
  assert.deepEqual(Object.keys(malformedShare.data()).sort(), [
    "createdAt", "senderId", "sharedPostAuthorId", "sharedPostId", "text",
  ]);
  await assertFails(bobDb.collection("public_posts").doc(malformedPostId).get());

  // A block in the sender→author direction is equivalent to a recipient-side block.
  await assertSucceeds(aliceDb.collection("social_graph").doc(ALICE_UID)
    .collection("blocked").doc(BOB_UID).set(validPublicAccountBlockPayload(ALICE_UID, BOB_UID, "Bob")));
  await assertFails(batchDirectMessage(aliceDb, aliceConversation, "z".repeat(20),
    validDirectMessagePayload(ALICE_UID, "Publicación compartida", {
      sharedPostId: PUBLIC_POST_ID,
      sharedPostAuthorId: BOB_UID,
    })));
});

test("Direct-message read markers are private, owner-only, and limited to the latest incoming message", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const anonymousDb = testEnv.unauthenticatedContext().firestore();
  await seedMutualDirectMessagePair(aliceDb, bobDb);

  const conversationId = directConversationIdFor(ALICE_UID, BOB_UID);
  const aliceConversation = aliceDb.collection("direct_conversations").doc(conversationId);
  const bobConversation = bobDb.collection("direct_conversations").doc(conversationId);
  await assertSucceeds(createDirectConversationWithInbox(
    aliceDb, aliceConversation, validDirectConversationPayload()
  ));
  const bobInbox = bobDb.collection("social_graph").doc(BOB_UID)
    .collection("direct_message_inbox").doc(conversationId);
  const aliceInbox = aliceDb.collection("social_graph").doc(ALICE_UID)
    .collection("direct_message_inbox").doc(conversationId);

  // Older inbox rows without a read marker stay readable and can acquire one on first read.
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("social_graph").doc(BOB_UID)
      .collection("direct_message_inbox").doc(conversationId)
      .update({ lastReadMessageId: firebase.firestore.FieldValue.delete() });
  });
  const legacyEntry = await assertSucceeds(bobInbox.get());
  assert.equal("lastReadMessageId" in legacyEntry.data(), false);
  await assertFails(aliceDb.collection("social_graph").doc(BOB_UID)
    .collection("direct_message_inbox").doc(conversationId).get());
  await assertFails(eveDb.collection("social_graph").doc(BOB_UID)
    .collection("direct_message_inbox").doc(conversationId).get());
  await assertFails(anonymousDb.collection("social_graph").doc(BOB_UID)
    .collection("direct_message_inbox").doc(conversationId).get());

  const firstMessageId = "r".repeat(20);
  await assertSucceeds(batchDirectMessage(
    aliceDb, aliceConversation, firstMessageId, validDirectMessagePayload(ALICE_UID, "Hola, Bob")
  ));
  await assertFails(aliceInbox.update({ lastReadMessageId: firstMessageId }));
  await assertFails(bobInbox.update({ lastReadMessageId: "x".repeat(20) }));
  await assertFails(bobInbox.update({
    lastReadMessageId: firstMessageId,
    updatedAt: firebase.firestore.FieldValue.serverTimestamp(),
  }));
  await assertFails(bobInbox.update({ lastReadMessageId: firstMessageId, privateField: true }));
  await assertSucceeds(bobInbox.update({ lastReadMessageId: firstMessageId }));
  assert.equal((await assertSucceeds(bobInbox.get())).data().lastReadMessageId, firstMessageId);
  assert.equal((await assertSucceeds(aliceInbox.get())).data().lastReadMessageId, "");
  await assertFails(aliceDb.collection("social_graph").doc(BOB_UID)
    .collection("direct_message_inbox").doc(conversationId)
    .update({ lastReadMessageId: firstMessageId }));

  const secondMessageId = "s".repeat(20);
  await assertSucceeds(batchDirectMessage(
    aliceDb, aliceConversation, secondMessageId, validDirectMessagePayload(ALICE_UID, "Otro mensaje")
  ));
  assert.equal((await assertSucceeds(bobInbox.get())).data().lastReadMessageId, firstMessageId);
  await assertFails(bobInbox.update({ lastReadMessageId: firstMessageId }));
  await assertFails(bobInbox.update({ lastReadMessageId: "q".repeat(20) }));
  await assertSucceeds(bobInbox.update({ lastReadMessageId: secondMessageId }));

  const ownMessageId = "t".repeat(20);
  await assertSucceeds(batchDirectMessage(
    bobDb, bobConversation, ownMessageId, validDirectMessagePayload(BOB_UID, "Respuesta")
  ));
  await assertFails(bobInbox.update({ lastReadMessageId: ownMessageId }));
  await assertFails(eveDb.collection("social_graph").doc(BOB_UID)
    .collection("direct_message_inbox").doc(conversationId)
    .update({ lastReadMessageId: ownMessageId }));
});

test("Direct-message canonical IDs accept the full 260-character valid UID pair", async () => {
  const firstUid = "a".repeat(128);
  const secondUid = "z".repeat(128);
  const firstDb = testEnv.authenticatedContext(firstUid).firestore();
  const secondDb = testEnv.authenticatedContext(secondUid).firestore();
  await seedMutualDirectMessagePair(firstDb, secondDb, firstUid, secondUid, "LongA", "LongZ");
  const conversationId = directConversationIdFor(firstUid, secondUid);
  assert.equal(conversationId.length, 260);
  const ref = firstDb.collection("direct_conversations").doc(conversationId);
  await assertSucceeds(createDirectConversationWithInbox(
    firstDb, ref, validDirectConversationPayload(firstUid, secondUid, "LongA", "LongZ")
  ));
  assert.equal((await assertSucceeds(ref.get())).id, conversationId);
  await assertFails(firstDb.collection("direct_conversations").doc(`${conversationId}x`)
    .set(validDirectConversationPayload(firstUid, secondUid, "LongA", "LongZ")));
});
