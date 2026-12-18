const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_uid_123";
const BOB_UID = "bob_uid_456";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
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
});

test("Unauthenticated user cannot read or write any profile, conversation, message, or version", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const past = new Date(Date.now() - 1000);

  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Hacker",
      createdAt: past,
      updatedAt: past,
    })
  );
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("conversations").get()
  );
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("versions").get()
  );
});

test("Authenticated owner: valid Kotlin UserProfile create & partial update succeed, shadow fields & PII listing rejected", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 10000);

  // Create valid profile matching FirestoreSyncRepository.saveUserProfile
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Sandeep",
      email: "sandeep@example.com",
      themeMode: "DARK",
      preferredLanguage: "Auto-Detect",
      selectedEngineId: "super_mixed_engine",
      defaultThinkingMode: "CRITICAL",
      defaultPowerStop: "DEFAULT",
      targetFramework: "WEB_APP_GAME",
      createdAt: created,
      updatedAt: created,
    })
  );

  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).get());

  // Partial update without mutating createdAt or userId
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      displayName: "Sandeep Updated",
      themeMode: "LIGHT",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Reject listing /users root collection (PII protection)
  await assertFails(aliceDb.collection("users").get());

  // Reject shadow field injection
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      isAdmin: true,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject future timestamp spoofing
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      displayName: "Future",
      updatedAt: new Date(Date.now() + 60000),
    })
  );
});

test("Authenticated owner: Kotlin-mirrored Conversation, Message, and Version lifecycle succeeds; @DocumentId 'id' rejected", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 10000);
  const convId = "conv-123";
  const msgId = "msg-123";
  const verId = "ver-123";

  // 1. Create conversation (NO 'id' key)
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("conversations")
      .doc(convId)
      .set({
        userId: ALICE_UID,
        title: "Build Android Habit Tracker",
        lastMessagePreview: "Create a habit tracker...",
        messageCount: 1,
        createdAtEpochMs: 1700000000000,
        updatedAtEpochMs: 1700000001000,
        createdAt: created,
        updatedAt: created,
      })
  );

  // Partial update on conversation preserving createdAt & createdAtEpochMs
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("conversations")
      .doc(convId)
      .update({
        lastMessagePreview: "Done! Here is your app.",
        messageCount: 2,
        updatedAtEpochMs: 1700000005000,
        updatedAt: new Date(Date.now() - 1000),
      })
  );

  // Reject writing 'id' key into document data (would break @DocumentId deserialization)
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("conversations")
      .doc("conv-with-id")
      .set({
        id: "conv-with-id",
        userId: ALICE_UID,
        title: "Invalid",
        lastMessagePreview: "Bad",
        messageCount: 0,
        createdAtEpochMs: 1700000000000,
        updatedAtEpochMs: 1700000000000,
        createdAt: created,
        updatedAt: created,
      })
  );

  // 2. Create message (NO 'id' key, errorFlag instead of isError, null optional keys omitted)
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("conversations")
      .doc(convId)
      .collection("messages")
      .doc(msgId)
      .set({
        userId: ALICE_UID,
        conversationId: convId,
        role: "assistant",
        content: "Generated Compose screen.",
        timestampEpochMs: 1700000002000,
        taskCategory: "Android UI",
        routingSummary: "Critical • Default • 120ms",
        latencyMs: 120,
        errorFlag: false,
        thinkingMode: "Critical",
        ensembleMode: "Single",
        createdAt: created,
        updatedAt: created,
      })
  );

  // List subcollection queries succeed on owned paths
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("conversations")
      .get()
  );
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("conversations")
      .doc(convId)
      .collection("messages")
      .get()
  );

  // 3. Create project version
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("versions")
      .doc(verId)
      .set({
        userId: ALICE_UID,
        conversationId: convId,
        versionNumber: 1,
        summary: "Initial version",
        filesJson: "[]",
        createdAtEpochMs: 1700000003000,
        createdAt: created,
        updatedAt: created,
      })
  );
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("versions")
      .get()
  );
});

test("Cross-user isolation: Alice cannot read, list, update, or delete Bob's data", async () => {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();
    const past = new Date(Date.now() - 10000);
    await db.collection("users").doc(BOB_UID).set({
      userId: BOB_UID,
      displayName: "Bob",
      email: "bob@example.com",
      createdAt: past,
      updatedAt: past,
    });
    await db
      .collection("users")
      .doc(BOB_UID)
      .collection("conversations")
      .doc("bob-conv")
      .set({
        userId: BOB_UID,
        title: "Bob Private",
        lastMessagePreview: "Secret",
        messageCount: 1,
        createdAtEpochMs: 1700000000000,
        updatedAtEpochMs: 1700000000000,
        createdAt: past,
        updatedAt: past,
      });
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  await assertFails(aliceDb.collection("users").doc(BOB_UID).get());
  await assertFails(
    aliceDb.collection("users").doc(BOB_UID).update({ displayName: "Pwned", updatedAt: new Date(Date.now() - 1000) })
  );
  await assertFails(
    aliceDb.collection("users").doc(BOB_UID).collection("conversations").get()
  );
  await assertFails(
    aliceDb.collection("users").doc(BOB_UID).collection("conversations").doc("bob-conv").get()
  );
  await assertFails(
    aliceDb.collection("users").doc(BOB_UID).collection("conversations").doc("bob-conv").delete()
  );
});
