const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_123";
const BOB_UID = "bob_456";
const STORAGE_HOST = process.env.FIREBASE_STORAGE_EMULATOR_HOST;
if (!STORAGE_HOST) {
  throw new Error("FIREBASE_STORAGE_EMULATOR_HOST must be set explicitly for Storage Rules tests.");
}
const [storageHost, storagePortText] = STORAGE_HOST.split(":");
const storagePort = Number(storagePortText);
if (!storageHost || !Number.isInteger(storagePort) || storagePort < 1 || storagePort > 65535) {
  throw new Error("FIREBASE_STORAGE_EMULATOR_HOST must use host:port format.");
}

before(async () => {
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    storage: {
      rules: fs.readFileSync("./storage.rules", "utf8"),
      host: storageHost,
      port: storagePort,
    },
  });
});

after(async () => {
  if (testEnv) await testEnv.cleanup();
});

beforeEach(async () => {
  if (testEnv) await testEnv.clearStorage();
});

test("Public post images are owner-written, authenticated-readable, bounded and owner-deletable", async () => {
  const postId = `public_post_${"a".repeat(32)}`;
  const path = `public-posts/${ALICE_UID}/${postId}/image`;
  const alice = testEnv.authenticatedContext(ALICE_UID).storage();
  const bob = testEnv.authenticatedContext(BOB_UID).storage();
  const anonymous = testEnv.unauthenticatedContext().storage();
  const imageRef = alice.ref(path);

  await assertSucceeds(imageRef.put(
    new Uint8Array([0xFF, 0xD8, 0xFF, 0x00]),
    { contentType: "image/jpeg" }
  ));
  await assertSucceeds(bob.ref(path).getDownloadURL());
  await assertFails(anonymous.ref(path).getDownloadURL());
  await assertFails(bob.ref(path).put(
    new Uint8Array([0xFF, 0xD8, 0xFF]),
    { contentType: "image/jpeg" }
  ));
  await assertFails(imageRef.put(
    new Uint8Array([0xFF, 0xD8, 0xFF]),
    { contentType: "image/jpeg" }
  ));
  await assertFails(alice.ref(`public-posts/${ALICE_UID}/not-a-public-post/image`).put(
    new Uint8Array([0xFF, 0xD8, 0xFF]),
    { contentType: "image/jpeg" }
  ));
  await assertFails(alice.ref(path).put(
    new Uint8Array([0x00, 0x01]),
    { contentType: "image/gif" }
  ));
  await assertFails(alice.ref(`public-posts/${ALICE_UID}/public_post_${"b".repeat(32)}/image`).put(
    new Uint8Array(8 * 1024 * 1024 + 1),
    { contentType: "image/png" }
  ));
  await assertFails(bob.ref(path).delete());
  await assertSucceeds(imageRef.delete());
});

test("Public post videos are owner-written MP4s, bounded, immutable and owner-deletable", async () => {
  const postId = `public_post_${"c".repeat(32)}`;
  const path = `public-posts/${ALICE_UID}/${postId}/video`;
  const alice = testEnv.authenticatedContext(ALICE_UID).storage();
  const bob = testEnv.authenticatedContext(BOB_UID).storage();
  const anonymous = testEnv.unauthenticatedContext().storage();
  const videoRef = alice.ref(path);
  const videoBytes = new Uint8Array([0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70]);

  await assertSucceeds(videoRef.put(videoBytes, { contentType: "video/mp4" }));
  await assertSucceeds(bob.ref(path).getDownloadURL());
  await assertFails(anonymous.ref(path).getDownloadURL());
  await assertFails(bob.ref(path).put(videoBytes, { contentType: "video/mp4" }));
  await assertFails(videoRef.put(videoBytes, { contentType: "video/mp4" }));
  await assertFails(videoRef.put(videoBytes, { contentType: "video/quicktime" }));
  await assertFails(alice.ref(`public-posts/${ALICE_UID}/not-a-public-post/video`).put(
    videoBytes,
    { contentType: "video/mp4" }
  ));
  await assertFails(bob.ref(`public-posts/${ALICE_UID}/${`public_post_${"d".repeat(32)}`}/video`).put(
    videoBytes,
    { contentType: "video/mp4" }
  ));
  await assertFails(alice.ref(`public-posts/${BOB_UID}/public_post_${"f".repeat(32)}/video`).put(
    videoBytes,
    { contentType: "video/mp4" }
  ));
  await assertFails(alice.ref(`public-posts/${ALICE_UID}/${`public_post_${"e".repeat(32)}`}/video`).put(
    new Uint8Array(50 * 1024 * 1024 + 1),
    { contentType: "video/mp4" }
  ));
  await assertFails(bob.ref(path).delete());
  await assertSucceeds(videoRef.delete());
});

test("Standalone Story media is authenticated, owner-written, bounded, immutable and owner-deletable", async () => {
  const mediaId = `public_story_${"a".repeat(32)}`;
  const imagePath = `public-stories/${ALICE_UID}/${mediaId}/image`;
  const videoPath = `public-stories/${ALICE_UID}/${mediaId}/video`;
  const alice = testEnv.authenticatedContext(ALICE_UID).storage();
  const bob = testEnv.authenticatedContext(BOB_UID).storage();
  const anonymous = testEnv.unauthenticatedContext().storage();
  const imageRef = alice.ref(imagePath);
  const videoRef = alice.ref(videoPath);
  const imageBytes = new Uint8Array([0xFF, 0xD8, 0xFF, 0x00]);
  const videoBytes = new Uint8Array([0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70]);

  await assertSucceeds(imageRef.put(imageBytes, { contentType: "image/jpeg" }));
  await assertSucceeds(bob.ref(imagePath).getDownloadURL());
  await assertFails(anonymous.ref(imagePath).getDownloadURL());
  await assertFails(bob.ref(imagePath).put(imageBytes, { contentType: "image/jpeg" }));
  await assertFails(imageRef.put(imageBytes, { contentType: "image/jpeg" }));
  await assertFails(alice.ref(`public-stories/${ALICE_UID}/not-a-story/image`).put(
    imageBytes,
    { contentType: "image/jpeg" }
  ));
  await assertFails(alice.ref(`public-stories/${ALICE_UID}/${mediaId}extra/image`).put(
    imageBytes,
    { contentType: "image/jpeg" }
  ));
  await assertFails(alice.ref(`public-stories/${BOB_UID}/${mediaId}/image`).put(
    imageBytes,
    { contentType: "image/jpeg" }
  ));
  await assertFails(alice.ref(`public-stories/${ALICE_UID}/${mediaId}/image`).put(
    imageBytes,
    { contentType: "image/gif" }
  ));
  await assertFails(alice.ref(`public-stories/${ALICE_UID}/public_story_${"e".repeat(32)}/image`).put(
    imageBytes,
    { contentType: "image/jpeg-extra" }
  ));
  await assertFails(alice.ref(`public-stories/${ALICE_UID}/public_story_${"b".repeat(32)}/image`).put(
    new Uint8Array(8 * 1024 * 1024 + 1),
    { contentType: "image/png" }
  ));

  await assertSucceeds(videoRef.put(videoBytes, { contentType: "video/mp4" }));
  await assertFails(alice.ref(`public-stories/${ALICE_UID}/public_story_${"c".repeat(32)}/video`).put(
    videoBytes,
    { contentType: "video/quicktime" }
  ));
  await assertFails(alice.ref(`public-stories/${ALICE_UID}/public_story_${"d".repeat(32)}/video`).put(
    new Uint8Array(50 * 1024 * 1024 + 1),
    { contentType: "video/mp4" }
  ));
  await assertFails(bob.ref(imagePath).delete());
  await assertSucceeds(imageRef.delete());
  await assertSucceeds(videoRef.delete());
});
