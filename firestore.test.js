const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_123";
const BOB_UID = "bob_456";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function validUserProgress(uid, timestamp) {
  return {
    userId: uid,
    coins: 120,
    revivalKeys: 2,
    bestScore: 0,
    bestTimeSeconds: 0,
    highestZoneReached: 0,
    completedJourneys: 0,
    bestStars: 0,
    unlockedIds: ["rider_alex", "helmet_teal", "outfit_coral"],
    riderId: "rider_alex",
    helmetId: "helmet_teal",
    outfitId: "outfit_coral",
    bagId: "bag_canvas",
    bikeId: "bike_commuter",
    paintId: "paint_orange",
    hornId: "horn_peep",
    soundEnabled: true,
    createdAt: timestamp,
    updatedAt: timestamp,
  };
}

function validLedgerEntry(uid, timestamp) {
  return {
    userId: uid,
    timestampLabel: "19 Dec, 12:00 PM",
    packLabel: "10 Revival Keys",
    keysAdded: 10,
    grossAmountInr: 80.0,
    taxableBaseInr: 67.8,
    gstInr: 12.2,
    gatewayFeeInr: 1.6,
    netPayoutInr: 66.2,
    utrRef: "DEMO",
    status: "Pending Verification (Demo)",
    createdAt: timestamp,
  };
}

function validRunRecord(uid, timestamp) {
  return {
    userId: uid,
    mode: "STORY_TO_COLLEGE",
    distanceMeters: 2400,
    score: 1850,
    coinsCollected: 45,
    timeSeconds: 58.4,
    zoneReached: "GYAN_GANGA_AVENUE",
    victory: true,
    grade: "A+",
    stars: 3,
    createdAt: timestamp,
  };
}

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

test("Unauthenticated user: cannot read or write user progress, ledger, or runs", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const ts = new Date(Date.now() - 1000);
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).set(validUserProgress(ALICE_UID, ts)));
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("payment_ledger").get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("runs").get());
});

test("Authenticated owner: valid create & action-based updates succeed", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 10000);
  const updated = new Date(Date.now() - 1000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set(validUserProgress(ALICE_UID, created))
  );

  // Action: toggle sound
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      soundEnabled: false,
      updatedAt: updated,
    })
  );

  // Action: record run summary
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      coins: 300,
      bestScore: 1850,
      bestTimeSeconds: 58.4,
      highestZoneReached: 3,
      completedJourneys: 1,
      bestStars: 3,
      updatedAt: updated,
    })
  );

  // Action: unlock & equip loadout
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      coins: 150,
      unlockedIds: ["rider_alex", "helmet_teal", "outfit_coral", "helmet_neon"],
      helmetId: "helmet_neon",
      updatedAt: updated,
    })
  );

  // Action: keys & coin exchange
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      revivalKeys: 12,
      updatedAt: updated,
    })
  );
});

test("Authenticated owner: rejects shadow fields, future timestamps, and immutable mutations", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 10000);
  const future = new Date(Date.now() + 60000);

  // Reject @DocumentId `id` field
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).set({
      id: ALICE_UID,
      ...validUserProgress(ALICE_UID, created),
    })
  );

  // Reject future timestamp
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).set(validUserProgress(ALICE_UID, future))
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set(validUserProgress(ALICE_UID, created))
  );

  // Reject ghost field
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      isAdmin: true,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Reject immutable createdAt modification
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      createdAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject negative coins
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      coins: -10,
      updatedAt: new Date(Date.now() - 1000),
    })
  );
});

test("Cross-user isolation: Bob cannot read or mutate Alice's profile, ledger, or runs", async () => {
  const ts = new Date(Date.now() - 10000);
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const adminDb = context.firestore();
    await adminDb.collection("users").doc(ALICE_UID).set(validUserProgress(ALICE_UID, ts));
    await adminDb.collection("users").doc(ALICE_UID).collection("payment_ledger").doc("entry_1").set(validLedgerEntry(ALICE_UID, ts));
    await adminDb.collection("users").doc(ALICE_UID).collection("runs").doc("run_1").set(validRunRecord(ALICE_UID, ts));
  });

  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  await assertFails(bobDb.collection("users").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).update({ coins: 9999, updatedAt: new Date(Date.now() - 1000) }));
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("payment_ledger").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("runs").get());
});

test("Subcollections: owner can create and list ledger entries and runs, cannot update them", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const ts = new Date(Date.now() - 5000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("payment_ledger").doc("entry_1").set(validLedgerEntry(ALICE_UID, ts))
  );
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("payment_ledger").get()
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("payment_ledger").doc("entry_1").update({ keysAdded: 99 })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("runs").doc("run_1").set(validRunRecord(ALICE_UID, ts))
  );
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("runs").get()
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("runs").doc("run_1").update({ score: 99999 })
  );
});
