const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");
const { serverTimestamp } = require("/usr/local/lib/node_modules/@firebase/rules-unit-testing/node_modules/@firebase/firestore");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

const NOW_MINUS_1S = () => new Date(Date.now() - 1000);
const topCrypto = require("node:crypto");

function mpLockIdFor(adminId, supervisorId, year, month) {
  const canonical = `${adminId}|${String(supervisorId).toLowerCase()}|${year}|${month}`;
  return `mplock_${topCrypto.createHash("sha256").update(canonical).digest("hex").slice(0, 48)}`;
}

function asLockIdFor(adminId, supervisorId, schoolId, targetDateMs) {
  const d = new Date(targetDateMs);
  const dayKey = `${d.getUTCFullYear()}-${String(d.getUTCMonth() + 1).padStart(2, "0")}-${String(d.getUTCDate()).padStart(2, "0")}`;
  const canonical = `${adminId}|${String(supervisorId).toLowerCase()}|${schoolId}|${dayKey}`;
  return `aslock_${topCrypto.createHash("sha256").update(canonical).digest("hex").slice(0, 48)}`;
}

function commitMonthlyPlanWithLock(db, plan) {
  const lockId = mpLockIdFor(plan.administrationId, plan.supervisorId, plan.year, plan.month);
  const b = db.batch();
  b.set(db.collection("monthly_plans").doc(plan.planId), plan);
  b.set(db.collection("monthly_plan_locks").doc(lockId), {
    lockId,
    planId: plan.planId,
    administrationId: plan.administrationId,
    supervisorId: plan.supervisorId,
    month: plan.month,
    year: plan.year,
    active: true,
    updatedAt: serverTimestamp(),
  });
  return b.commit();
}

const ADMIN_UID = "uid_admin_001";
const ADMIN_EMP = "admin001";
const ADMIN_EMAIL = "emp.admin001@system.internal";

const MGR_A_UID = "uid_mgr_a_001";
const MGR_A_EMP = "mgra001";
const MGR_A_EMAIL = "emp.mgra001@system.internal";

const MGR_B_UID = "uid_mgr_b_001";
const MGR_B_EMP = "mgrb001";
const MGR_B_EMAIL = "emp.mgrb001@system.internal";

const SUP_A_UID = "uid_sup_a_001";
const SUP_A_EMP = "supa001";
const SUP_A_EMAIL = "emp.supa001@system.internal";

const SUP_B_UID = "uid_sup_b_002";
const SUP_B_EMP = "supb002";
const SUP_B_EMAIL = "emp.supb002@system.internal";

const SUP_OTHER_UID = "uid_sup_other";
const SUP_OTHER_EMP = "supother01";
const SUP_OTHER_EMAIL = "emp.supother01@system.internal";

const UNAPPROVED_UID = "uid_unapproved";
const UNAPPROVED_EMP = "unapproved01";
const UNAPPROVED_EMAIL = "emp.unapproved01@system.internal";

const INACTIVE_UID = "uid_inactive";
const INACTIVE_EMP = "inactive01";
const INACTIVE_EMAIL = "emp.inactive01@system.internal";

const UNKNOWN_ROLE_UID = "uid_unknown_role";
const UNKNOWN_ROLE_EMP = "unknown01";
const UNKNOWN_ROLE_EMAIL = "emp.unknown01@system.internal";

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

async function seedBaseFixtures() {
  const ts = new Date(Date.now() - 5000);
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("administrations").doc("admin_a").set({
      administrationId: "admin_a",
      name: "إدارة شرق التعليمية",
      managerName: "أحمد علي",
      isActive: true,
      createdAt: ts,
      updatedAt: ts,
    });
    await db.collection("administrations").doc("admin_b").set({
      administrationId: "admin_b",
      name: "إدارة غرب التعليمية",
      managerName: "سعيد حسن",
      isActive: true,
      createdAt: ts,
      updatedAt: ts,
    });
    await db.collection("schools").doc("school_a1").set({
      schoolId: "school_a1",
      name: "مدرسة النيل الابتدائية",
      type: "SCHOOL",
      administrationId: "admin_a",
      address: "شارع النيل",
      isActive: true,
      createdAt: ts,
      updatedAt: ts,
    });
    await db.collection("schools").doc("school_b1").set({
      schoolId: "school_b1",
      name: "معهد الفتح الأزهري",
      type: "INSTITUTE",
      administrationId: "admin_b",
      address: "شارع السلام",
      isActive: true,
      createdAt: ts,
      updatedAt: ts,
    });
    await db.collection("users").doc(ADMIN_EMP).set({
      employeeId: ADMIN_EMP,
      uid: ADMIN_UID,
      fullName: "المدير العام",
      role: "GENERAL_ADMIN",
      administrationId: "ALL",
      internalEmail: ADMIN_EMAIL,
      isActive: true,
      isApproved: true,
      createdAt: ts,
    });
    await db.collection("users").doc(MGR_A_EMP).set({
      employeeId: MGR_A_EMP,
      uid: MGR_A_UID,
      fullName: "مدير إدارة شرق",
      role: "ADMINISTRATION_MANAGER",
      administrationId: "admin_a",
      internalEmail: MGR_A_EMAIL,
      isActive: true,
      isApproved: true,
      createdAt: ts,
    });
    await db.collection("users").doc(MGR_B_EMP).set({
      employeeId: MGR_B_EMP,
      uid: MGR_B_UID,
      fullName: "مدير إدارة غرب",
      role: "ADMINISTRATION_MANAGER",
      administrationId: "admin_b",
      internalEmail: MGR_B_EMAIL,
      isActive: true,
      isApproved: true,
      createdAt: ts,
    });
    await db.collection("users").doc(SUP_A_EMP).set({
      employeeId: SUP_A_EMP,
      uid: SUP_A_UID,
      fullName: "موجه أول",
      role: "SUPERVISOR",
      administrationId: "admin_a",
      internalEmail: SUP_A_EMAIL,
      isActive: true,
      isApproved: true,
      createdAt: ts,
    });
    await db.collection("users").doc(SUP_B_EMP).set({
      employeeId: SUP_B_EMP,
      uid: SUP_B_UID,
      fullName: "موجه ثاني",
      role: "SUPERVISOR",
      administrationId: "admin_a",
      internalEmail: SUP_B_EMAIL,
      isActive: true,
      isApproved: true,
      createdAt: ts,
    });
    await db.collection("users").doc(SUP_OTHER_EMP).set({
      employeeId: SUP_OTHER_EMP,
      uid: SUP_OTHER_UID,
      fullName: "موجه غرب",
      role: "SUPERVISOR",
      administrationId: "admin_b",
      internalEmail: SUP_OTHER_EMAIL,
      isActive: true,
      isApproved: true,
      createdAt: ts,
    });
    await db.collection("users").doc(UNAPPROVED_EMP).set({
      employeeId: UNAPPROVED_EMP,
      uid: UNAPPROVED_UID,
      fullName: "حساب غير معتمد",
      role: "SUPERVISOR",
      administrationId: "admin_a",
      internalEmail: UNAPPROVED_EMAIL,
      isActive: true,
      isApproved: false,
      createdAt: ts,
    });
    await db.collection("users").doc(INACTIVE_EMP).set({
      employeeId: INACTIVE_EMP,
      uid: INACTIVE_UID,
      fullName: "حساب معطل",
      role: "SUPERVISOR",
      administrationId: "admin_a",
      internalEmail: INACTIVE_EMAIL,
      isActive: false,
      isApproved: true,
      createdAt: ts,
    });
    await db.collection("users").doc(UNKNOWN_ROLE_EMP).set({
      employeeId: UNKNOWN_ROLE_EMP,
      uid: UNKNOWN_ROLE_UID,
      fullName: "دور غير معروف",
      role: "SUPER_HACKER",
      administrationId: "admin_a",
      internalEmail: UNKNOWN_ROLE_EMAIL,
      isActive: true,
      isApproved: true,
      createdAt: ts,
    });
    await db.collection("monthly_plans").doc("plan_a1").set({
      planId: "plan_a1",
      month: 12,
      year: 2026,
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      status: "APPROVED",
      version: 1,
      createdBy: MGR_A_EMP,
      createdAt: ts,
      updatedAt: ts,
    });
    await db.collection("monthly_plans").doc("plan_a2").set({
      planId: "plan_a2",
      month: 12,
      year: 2026,
      administrationId: "admin_a",
      supervisorId: SUP_B_EMP,
      status: "APPROVED",
      version: 1,
      createdBy: MGR_A_EMP,
      createdAt: ts,
      updatedAt: ts,
    });
    await db.collection("plan_assignments").doc("assign_a1").set({
      assignmentId: "assign_a1",
      planId: "plan_a1",
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      schoolId: "school_a1",
      targetDate: Date.now() + 86400000,
      status: "UPCOMING",
      version: 1,
      updatedAt: ts,
    });
    await db.collection("visits").doc("visit_a1").set({
      visitId: "visit_a1",
      uid: SUP_A_UID,
      employeeId: SUP_A_EMP,
      supervisorName: "موجه أول",
      administrationId: "admin_a",
      schoolId: "school_a1",
      schoolName: "مدرسة النيل الابتدائية",
      planId: "plan_a1",
      assignmentId: "assign_a1",
      visitDate: Date.now(),
      latitude: 30.0444,
      longitude: 31.2357,
      gpsAccuracyMeters: 10.0,
      googleMapsUrl: "https://maps.google.com/?q=30.0444,31.2357",
      notes: "زيارة صحيحة",
      status: "SUBMITTED",
      isExempted: false,
      createdAt: ts,
    });
    await db.collection("assignment_visit_locks").doc("assign_a1").set({
      assignmentId: "assign_a1",
      visitId: "visit_a1",
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      schoolId: "school_a1",
      active: true,
      updatedAt: ts,
    });
  });
}

test("Unauthenticated user cannot read or write any collection", async () => {
  await seedBaseFixtures();
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("users").doc(SUP_A_EMP).get());
  await assertFails(unauthDb.collection("users").get());
  await assertFails(unauthDb.collection("administrations").get());
  await assertFails(unauthDb.collection("schools").get());
  await assertFails(unauthDb.collection("visits").get());
});

test("Approved active user can get own user doc; mismatched UID is rejected", async () => {
  await seedBaseFixtures();
  const supDb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();
  await assertSucceeds(supDb.collection("users").doc(SUP_A_EMP).get());

  // Spoofed UID with matching email fails
  const spoofDb = testEnv.authenticatedContext("wrong_uid", { email: SUP_A_EMAIL }).firestore();
  await assertFails(spoofDb.collection("users").doc(SUP_A_EMP).get());
  await assertFails(spoofDb.collection("schools").doc("school_a1").get());
});

test("Unapproved, inactive, and unknown-role accounts cannot read system data", async () => {
  await seedBaseFixtures();

  const unapprovedDb = testEnv.authenticatedContext(UNAPPROVED_UID, { email: UNAPPROVED_EMAIL }).firestore();
  await assertSucceeds(unapprovedDb.collection("users").doc(UNAPPROVED_EMP).get());
  await assertFails(unapprovedDb.collection("administrations").doc("admin_a").get());
  await assertFails(unapprovedDb.collection("schools").doc("school_a1").get());
  await assertFails(unapprovedDb.collection("monthly_plans").doc("plan_a1").get());

  const inactiveDb = testEnv.authenticatedContext(INACTIVE_UID, { email: INACTIVE_EMAIL }).firestore();
  await assertSucceeds(inactiveDb.collection("users").doc(INACTIVE_EMP).get());
  await assertFails(inactiveDb.collection("administrations").doc("admin_a").get());
  await assertFails(inactiveDb.collection("schools").doc("school_a1").get());

  const unknownDb = testEnv.authenticatedContext(UNKNOWN_ROLE_UID, { email: UNKNOWN_ROLE_EMAIL }).firestore();
  await assertFails(unknownDb.collection("administrations").doc("admin_a").get());
  await assertFails(unknownDb.collection("schools").doc("school_a1").get());
});

test("Privilege escalation prevention: user cannot modify role, isApproved, isActive, or administrationId", async () => {
  await seedBaseFixtures();
  const supDb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();

  await assertFails(supDb.collection("users").doc(SUP_A_EMP).update({ role: "GENERAL_ADMIN" }));
  await assertFails(supDb.collection("users").doc(SUP_A_EMP).update({ isApproved: true }));
  await assertFails(supDb.collection("users").doc(SUP_A_EMP).update({ administrationId: "admin_b" }));
  await assertFails(supDb.collection("users").doc("new_admin").set({
    employeeId: "new_admin",
    uid: SUP_A_UID,
    fullName: "Fake Admin",
    role: "GENERAL_ADMIN",
    administrationId: "ALL",
    internalEmail: "emp.new_admin@system.internal",
    isActive: true,
    isApproved: true,
    createdAt: NOW_MINUS_1S(),
  }));
});

test("Administration Manager is isolated to own administration and cannot create users or GENERAL_ADMIN", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  await assertSucceeds(mgrADb.collection("administrations").doc("admin_a").get());
  await assertSucceeds(mgrADb.collection("schools").doc("school_a1").get());
  await assertSucceeds(mgrADb.collection("schools").where("administrationId", "==", "admin_a").get());

  await assertFails(mgrADb.collection("administrations").doc("admin_b").get());
  await assertFails(mgrADb.collection("schools").doc("school_b1").get());
  await assertFails(mgrADb.collection("schools").where("administrationId", "==", "admin_b").get());
  await assertFails(mgrADb.collection("schools").doc("school_b2").set({
    schoolId: "school_b2",
    name: "مدرسة دخيلة",
    type: "SCHOOL",
    administrationId: "admin_b",
    address: "عنوان",
    isActive: true,
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  }));

  await assertFails(mgrADb.collection("users").doc("newsup01").set({
    employeeId: "newsup01",
    uid: "uid_newsup01",
    fullName: "موجه جديد",
    role: "SUPERVISOR",
    administrationId: "admin_a",
    internalEmail: "emp.newsup01@system.internal",
    isActive: true,
    isApproved: true,
    createdAt: NOW_MINUS_1S(),
  }));
  await assertFails(mgrADb.collection("users").doc(MGR_A_EMP).update({ role: "GENERAL_ADMIN" }));
});

test("General Admin can read across administrations, cannot overwrite existing user or create another GENERAL_ADMIN", async () => {
  await seedBaseFixtures();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();

  await assertSucceeds(adminDb.collection("administrations").doc("admin_b").get());
  await assertSucceeds(adminDb.collection("schools").doc("school_b1").get());

  await assertFails(adminDb.collection("users").doc("admin002").set({
    employeeId: "admin002",
    uid: "uid_admin_002",
    fullName: "مدير عام ثاني",
    role: "GENERAL_ADMIN",
    administrationId: "ALL",
    internalEmail: "emp.admin002@system.internal",
    isActive: true,
    isApproved: true,
    createdAt: NOW_MINUS_1S(),
  }));

  await assertFails(adminDb.collection("users").doc(SUP_A_EMP).set({
    employeeId: SUP_A_EMP,
    uid: "hijacked_uid",
    fullName: "Hijacked",
    role: "SUPERVISOR",
    administrationId: "admin_a",
    internalEmail: SUP_A_EMAIL,
    isActive: true,
    isApproved: true,
    createdAt: NOW_MINUS_1S(),
  }));

  await assertSucceeds(adminDb.collection("users").doc("supnew01").set({
    employeeId: "supnew01",
    uid: "uid_supnew01",
    fullName: "موجه معتمد",
    role: "SUPERVISOR",
    administrationId: "admin_a",
    internalEmail: "emp.supnew01@system.internal",
    isActive: true,
    isApproved: true,
    createdAt: NOW_MINUS_1S(),
  }));
});

test("Relational integrity: monthly_plans rejects supervisor from another administration", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // Reject creating plan in admin_a for supervisor belonging to admin_b
  await assertFails(mgrADb.collection("monthly_plans").doc("plan_cross_sup").set({
    planId: "plan_cross_sup",
    month: 1,
    year: 2027,
    administrationId: "admin_a",
    supervisorId: SUP_OTHER_EMP, // belongs to admin_b
    status: "DRAFT",
    version: 1,
    createdBy: MGR_A_EMP,
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  }));

  // Valid plan for supervisor in admin_a succeeds with atomic monthly_plan_locks claim
  await assertSucceeds(commitMonthlyPlanWithLock(mgrADb, {
    planId: "plan_valid_sup",
    month: 1,
    year: 2027,
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP, // belongs to admin_a
    status: "DRAFT",
    version: 1,
    createdBy: MGR_A_EMP,
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  }));
});

test("Relational integrity: plan_assignments rejects cross-administration school or supervisor", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // Cross-admin school (school_b1 is in admin_b, assignment is in admin_a)
  await assertFails(mgrADb.collection("plan_assignments").doc("assign_bad_school").set({
    assignmentId: "assign_bad_school",
    planId: "plan_a1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_b1", // in admin_b
    targetDate: Date.now() + 86400000,
    status: "UPCOMING",
    version: 1,
    updatedAt: NOW_MINUS_1S(),
  }));

  // Cross-admin supervisor (supother01 is in admin_b)
  await assertFails(mgrADb.collection("plan_assignments").doc("assign_bad_sup").set({
    assignmentId: "assign_bad_sup",
    planId: "plan_a1",
    administrationId: "admin_a",
    supervisorId: SUP_OTHER_EMP, // in admin_b
    schoolId: "school_a1",
    targetDate: Date.now() + 86400000,
    status: "UPCOMING",
    version: 1,
    updatedAt: NOW_MINUS_1S(),
  }));

  // Valid matching assignment succeeds (atomically claiming plan_school_locks and plan_assignment_locks)
  const validTargetMs = Date.now() + 86400000;
  const validDayKey = new Date(validTargetMs).toISOString().slice(0, 10);
  const validAsLockId = asLockIdFor("admin_a", SUP_A_EMP, "school_a1", validTargetMs);
  const validBatch = mgrADb.batch();
  validBatch.set(mgrADb.collection("plan_assignments").doc("assign_valid_2"), {
    assignmentId: "assign_valid_2",
    planId: "plan_a1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    targetDate: validTargetMs,
    status: "UPCOMING",
    version: 1,
    updatedAt: NOW_MINUS_1S(),
  });
  validBatch.set(mgrADb.collection("plan_assignment_locks").doc(validAsLockId), {
    lockId: validAsLockId,
    assignmentId: "assign_valid_2",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    dayKey: validDayKey,
    targetDate: validTargetMs,
    active: true,
    updatedAt: serverTimestamp(),
  });
  validBatch.set(mgrADb.collection("plan_school_locks").doc("pslock:plan_a1:school_a1"), {
    lockId: "pslock:plan_a1:school_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    assignmentId: "assign_valid_2",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    active: true,
    updatedAt: serverTimestamp(),
  });
  await assertSucceeds(validBatch.commit());
});

test("Relational integrity: exception_requests rejects school from another administration", async () => {
  await seedBaseFixtures();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();

  // Reject requesting school from admin_b by supervisor in admin_a
  await assertFails(supADb.collection("exception_requests").doc("exc_bad").set({
    exceptionId: "exc_bad",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    schoolId: "school_b1", // in admin_b
    reason: "طلب غير مصرح به",
    status: "PENDING",
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  }));

  // Valid exception request for school in admin_a succeeds
  await assertSucceeds(supADb.collection("exception_requests").doc("exc_good").set({
    exceptionId: "exc_good",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    schoolId: "school_a1",
    reason: "زيارة طارئة بناء على طلب المدرسة",
    status: "PENDING",
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  }));
});

test("Relational integrity: visits enforces matching school, plan, and assignment", async () => {
  await seedBaseFixtures();
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("plan_assignments").doc("assign_a_open").set({
      assignmentId: "assign_a_open",
      planId: "plan_a1",
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      schoolId: "school_a1",
      targetDate: Date.now() + 86400000,
      status: "UPCOMING",
      version: 1,
      updatedAt: NOW_MINUS_1S(),
    });
  });

  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();
  const baseVisit = {
    visitId: "visit_valid_01",
    uid: SUP_A_UID,
    employeeId: SUP_A_EMP,
    supervisorName: "موجه أول",
    administrationId: "admin_a",
    schoolId: "school_a1",
    schoolName: "مدرسة النيل الابتدائية",
    planId: "plan_a1",
    assignmentId: "assign_a_open",
    visitDate: Date.now(),
    latitude: 30.0444,
    longitude: 31.2357,
    gpsAccuracyMeters: 10.0,
    googleMapsUrl: "https://maps.google.com/?q=30.0444,31.2357",
    notes: "زيارة صحيحة",
    status: "SUBMITTED",
    isExempted: false,
    createdAt: NOW_MINUS_1S(),
  };

  // 1. Cross-administration school (school_b1) is rejected
  await assertFails(supADb.collection("visits").doc("visit_bad_school").set({
    ...baseVisit,
    visitId: "visit_bad_school",
    schoolId: "school_b1",
  }));

  // 2. Plan belonging to another supervisor (plan_a2 belongs to supb002) is rejected
  await assertFails(supADb.collection("visits").doc("visit_bad_plan").set({
    ...baseVisit,
    visitId: "visit_bad_plan",
    planId: "plan_a2",
  }));

  // 3. Fake non-existent assignment ID is rejected
  await assertFails(supADb.collection("visits").doc("visit_bad_assign").set({
    ...baseVisit,
    visitId: "visit_bad_assign",
    assignmentId: "fake_nonexistent_assignment",
  }));

  // 4. Valid linked visit succeeds atomically with assignment_visit_locks
  const validBatch = supADb.batch();
  validBatch.set(supADb.collection("assignment_visit_locks").doc("assign_a_open"), {
    assignmentId: "assign_a_open",
    visitId: "visit_valid_01",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    active: true,
    updatedAt: serverTimestamp(),
  });
  validBatch.set(supADb.collection("visits").doc("visit_valid_01"), baseVisit);
  await assertSucceeds(validBatch.commit());

  // 5. Submitted visit is strictly immutable and cannot be updated or deleted
  await assertFails(supADb.collection("visits").doc("visit_valid_01").update({ notes: "tamper" }));
  await assertFails(supADb.collection("visits").doc("visit_valid_01").delete());
});

test("Audit 1: Supervisor cannot create approval record", async () => {
  await seedBaseFixtures();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();
  await assertFails(supADb.collection("visit_approvals").doc("visit_a1").set({
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: SUP_A_EMP,
    approvedByUid: SUP_A_UID,
    approvedByRole: "SUPERVISOR",
    createdAt: NOW_MINUS_1S(),
  }));
});

test("Audit 2: Administration Manager cannot approve visit of another administration", async () => {
  await seedBaseFixtures();
  const mgrBDb = testEnv.authenticatedContext(MGR_B_UID, { email: MGR_B_EMAIL }).firestore();
  await assertFails(mgrBDb.collection("visit_approvals").doc("visit_a1").set({
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a", // visit belongs to admin_a, mgrb belongs to admin_b
    decision: "APPROVED",
    approvedBy: MGR_B_EMP,
    approvedByUid: MGR_B_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: NOW_MINUS_1S(),
  }));
});

test("Audit 3: Approval for non-existent visit is rejected", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  await assertFails(mgrADb.collection("visit_approvals").doc("nonexistent_visit").set({
    visitId: "nonexistent_visit",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: NOW_MINUS_1S(),
  }));
});

test("Audit 4: Approval with mismatched assignment is rejected", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  await assertFails(mgrADb.collection("visit_approvals").doc("visit_a1").set({
    visitId: "visit_a1",
    assignmentId: "wrong_assignment_id",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: NOW_MINUS_1S(),
  }));
});

test("Audit 5: Atomic coupling: APPROVED requires updating assignment to COMPLETED in same batch", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const validApproval = {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    notes: "معتمدة بناء على مطابقة إحداثيات التواجد",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  };

  // 1. Creating APPROVED alone without completing assignment MUST FAIL
  await assertFails(mgrADb.collection("visit_approvals").doc("visit_a1").set(validApproval));

  // 2. Updating assignment to COMPLETED alone without APPROVED approval in same batch MUST FAIL
  await assertFails(mgrADb.collection("plan_assignments").doc("assign_a1").update({
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  }));

  // 3. Atomic batch creating APPROVED AND updating assignment to COMPLETED MUST SUCCEED
  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), validApproval);
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertSucceeds(batch.commit());

  // 4. Verification: Assignment status must now be COMPLETED
  const assignDoc = await mgrADb.collection("plan_assignments").doc("assign_a1").get();
  if (assignDoc.data().status !== "COMPLETED") {
    throw new Error("Expected assignment status to be COMPLETED after atomic approval commit");
  }

  // 5. Second approval on same visit (duplicate) fails
  await assertFails(mgrADb.collection("visit_approvals").doc("visit_a1").set({
    ...validApproval,
    decision: "REJECTED",
  }));
});

test("Audit 6: Approval with spoofed role, UID, or employeeId in batch is rejected", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const base = {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  };

  // Spoofed role (manager claiming to be GENERAL_ADMIN)
  const batch1 = mgrADb.batch();
  batch1.set(mgrADb.collection("visit_approvals").doc("visit_a1"), { ...base, approvedByRole: "GENERAL_ADMIN" });
  batch1.update(mgrADb.collection("plan_assignments").doc("assign_a1"), { status: "COMPLETED", completedVisitId: "visit_a1", version: 2, updatedAt: serverTimestamp() });
  await assertFails(batch1.commit());

  // Spoofed UID
  const batch2 = mgrADb.batch();
  batch2.set(mgrADb.collection("visit_approvals").doc("visit_a1"), { ...base, approvedByUid: "fake_spoofed_uid" });
  batch2.update(mgrADb.collection("plan_assignments").doc("assign_a1"), { status: "COMPLETED", completedVisitId: "visit_a1", version: 2, updatedAt: serverTimestamp() });
  await assertFails(batch2.commit());

  // Spoofed approvedBy
  const batch3 = mgrADb.batch();
  batch3.set(mgrADb.collection("visit_approvals").doc("visit_a1"), { ...base, approvedBy: "fake_emp_id" });
  batch3.update(mgrADb.collection("plan_assignments").doc("assign_a1"), { status: "COMPLETED", completedVisitId: "visit_a1", version: 2, updatedAt: serverTimestamp() });
  await assertFails(batch3.commit());
});

test("Audit 7: Existing approval document cannot be updated or deleted", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertSucceeds(batch.commit());

  // Update rejected
  await assertFails(mgrADb.collection("visit_approvals").doc("visit_a1").update({ decision: "REJECTED" }));
  // Delete rejected
  await assertFails(mgrADb.collection("visit_approvals").doc("visit_a1").delete());
});

test("Audit 8: Exception requests reject updating unauthorized fields", async () => {
  await seedBaseFixtures();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  await assertSucceeds(supADb.collection("exception_requests").doc("exc_test").set({
    exceptionId: "exc_test",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    schoolId: "school_a1",
    reason: "طلب استثناء",
    status: "PENDING",
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  }));

  // Manager tries to update reason or schoolId (unauthorized fields)
  await assertFails(mgrADb.collection("exception_requests").doc("exc_test").update({
    reason: "سبب معدل غير مصرح بتعديله",
    status: "APPROVED",
    approvedBy: MGR_A_EMP,
    updatedAt: NOW_MINUS_1S(),
  }));
});

test("Audit 9: Schools, plans, assignments reject updating identity or administration fields", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // 1. Schools: cannot change administrationId
  await assertFails(mgrADb.collection("schools").doc("school_a1").update({
    administrationId: "admin_b",
  }));

  // 2. Monthly Plans: cannot change administrationId or createdBy
  await assertFails(mgrADb.collection("monthly_plans").doc("plan_a1").update({
    administrationId: "admin_b",
    version: 2,
    updatedAt: NOW_MINUS_1S(),
  }));
  await assertFails(mgrADb.collection("monthly_plans").doc("plan_a1").update({
    createdBy: "hacker",
    version: 2,
    updatedAt: NOW_MINUS_1S(),
  }));

  // 3. Plan Assignments: cannot change administrationId or planId
  await assertFails(mgrADb.collection("plan_assignments").doc("assign_a1").update({
    administrationId: "admin_b",
    version: 2,
    updatedAt: NOW_MINUS_1S(),
  }));
  await assertFails(mgrADb.collection("plan_assignments").doc("assign_a1").update({
    planId: "plan_hacked",
    version: 2,
    updatedAt: NOW_MINUS_1S(),
  }));
});

test("Audit 10: Administration Manager cannot read schools, plans, or visits of another administration", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // Read school in admin_b
  await assertFails(mgrADb.collection("schools").doc("school_b1").get());
  // Read administration admin_b
  await assertFails(mgrADb.collection("administrations").doc("admin_b").get());
});

test("Audit 11: Verification of callerEmployeeId extraction from internal email", async () => {
  await seedBaseFixtures();
  // Valid format extracts supa001 matching users/supa001
  const validSupDb = testEnv.authenticatedContext(SUP_A_UID, { email: "emp.supa001@system.internal" }).firestore();
  await assertSucceeds(validSupDb.collection("users").doc("supa001").get());

  // Non-matching employee ID in email fails
  const mismatchDb = testEnv.authenticatedContext(SUP_A_UID, { email: "emp.wronguser@system.internal" }).firestore();
  await assertFails(mismatchDb.collection("users").doc("supa001").get());

  // Invalid email domain fails
  const externalDb = testEnv.authenticatedContext(SUP_A_UID, { email: "supa001@gmail.com" }).firestore();
  await assertFails(externalDb.collection("users").doc("supa001").get());
});

test("Audit 12: Reject approval if assignment-school relation differs", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  // Approval payload specifies school_b1, but assignment assign_a1 belongs to school_a1
  await assertFails(mgrADb.collection("visit_approvals").doc("visit_a1").set({
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_b1", // Mismatched school
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  }));
});

test("Audit 13: Reject approval if assignment-plan relation differs", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  // Approval payload specifies plan_a2, but assignment assign_a1 belongs to plan_a1
  await assertFails(mgrADb.collection("visit_approvals").doc("visit_a1").set({
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a2", // Mismatched plan
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  }));
});

test("Audit 14: Reject approval if supervisor became inactive or unapproved", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // Deactivate supervisor supa001 via securityRulesDisabled
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("users").doc(SUP_A_EMP).update({ isActive: false });
  });

  // Approval must fail because supervisor is no longer active
  await assertFails(mgrADb.collection("visit_approvals").doc("visit_a1").set({
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  }));
});

test("Audit 15: Reject approval if administration differs in any linked document", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // Cross-administration injection attempt
  await assertFails(mgrADb.collection("visit_approvals").doc("visit_a1").set({
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_b", // Wrong administration
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  }));
});

test("Audit 16: Reject fake or client timestamp on approval", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // Client attempts to pass a static past date instead of serverTimestamp()
  await assertFails(mgrADb.collection("visit_approvals").doc("visit_a1").set({
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: new Date("2026-01-01T00:00:00Z"), // Fake static timestamp
  }));
});

test("Audit 17: Assignment is not completed when visit is rejected; supervisor cannot mark completed", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();

  // Manager records a REJECTED decision atomically releasing the assignment visit lock
  const rejectBatch = mgrADb.batch();
  rejectBatch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "REJECTED",
    notes: "لم يتم التواجد في الموعد المحدد",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  rejectBatch.set(mgrADb.collection("assignment_visit_locks").doc("assign_a1"), {
    assignmentId: "assign_a1",
    visitId: "visit_a1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    active: false,
    updatedAt: serverTimestamp(),
  });
  await assertSucceeds(rejectBatch.commit());

  // Supervisor attempts to bypass and set assignment status to COMPLETED
  await assertFails(supADb.collection("plan_assignments").doc("assign_a1").update({
    status: "COMPLETED",
  }));
});

test("Audit 18: Rollback verification: batch atomicity leaves all documents untouched on rejection", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // Initial state: assignment is UPCOMING, approval does not exist
  const initialAssign = await mgrADb.collection("plan_assignments").doc("assign_a1").get();
  if (initialAssign.data().status !== "UPCOMING") {
    throw new Error("Precondition failed: assignment should be UPCOMING");
  }

  // Attempt atomic batch with an invalid approval (spoofed approvedByUid)
  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: "fake_spoofed_uid", // WILL CAUSE FAILURE
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });

  await assertFails(batch.commit());

  // Verify rollback: visit_approvals/visit_a1 does NOT exist, and assign_a1 status is still UPCOMING
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const approvalDoc = await ctx.firestore().collection("visit_approvals").doc("visit_a1").get();
    if (approvalDoc.exists) {
      throw new Error("Rollback failed: approval document exists after failed batch");
    }
  });
  const postAssign = await mgrADb.collection("plan_assignments").doc("assign_a1").get();
  if (postAssign.data().status !== "UPCOMING" || postAssign.data().version !== 1) {
    throw new Error("Rollback failed: assignment was modified despite batch failure");
  }
});

test("Audit 19: Attempting to complete assignment when approval decision is REJECTED in batch fails", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "REJECTED", // REJECTED
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  // Attempt to set assignment to COMPLETED together with REJECTED approval
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });

  await assertFails(batch.commit());
});

test("Audit 20: Read assignment after REJECTED approval and assert status remains UPCOMING", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // Create REJECTED approval atomically with releasing the assignment visit lock
  const rejectBatch = mgrADb.batch();
  rejectBatch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "REJECTED",
    notes: "تقرير الزيارة مرفوض",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  rejectBatch.set(mgrADb.collection("assignment_visit_locks").doc("assign_a1"), {
    assignmentId: "assign_a1",
    visitId: "visit_a1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    active: false,
    updatedAt: serverTimestamp(),
  });
  await assertSucceeds(rejectBatch.commit());

  // Assert assignment is still UPCOMING
  const assignDoc = await mgrADb.collection("plan_assignments").doc("assign_a1").get();
  if (assignDoc.data().status !== "UPCOMING") {
    throw new Error(`Expected UPCOMING but got ${assignDoc.data().status}`);
  }
});

test("Audit 21: Reject approval if assignment schoolId in document differs from approval payload", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // Modify assignment schoolId in Firestore to create mismatch
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("plan_assignments").doc("assign_a1").update({ schoolId: "school_b1" });
  });

  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertFails(batch.commit());
});

test("Audit 22: Reject approval if assignment planId in document differs from approval payload", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("plan_assignments").doc("assign_a1").update({ planId: "plan_a2" });
  });

  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertFails(batch.commit());
});

test("Audit 23: Reject approval if assignment supervisorId in document differs from approval payload", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("plan_assignments").doc("assign_a1").update({ supervisorId: SUP_B_EMP });
  });

  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertFails(batch.commit());
});

test("Audit 24: Reject approval if administrationId changed in linked school document", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("schools").doc("school_a1").update({ administrationId: "admin_b" });
  });

  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertFails(batch.commit());
});

test("Audit 25: Deadlock prevention — allow resolving pre-submitted visit after school deactivation, reject new assignments/visits", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("schools").doc("school_a1").update({ isActive: false });
  });

  // Creating a NEW assignment for the deactivated school MUST fail
  const badAssignBatch = mgrADb.batch();
  badAssignBatch.set(mgrADb.collection("plan_assignments").doc("assign_deact_new"), {
    assignmentId: "assign_deact_new",
    planId: "plan_a1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    targetDate: Date.now() + 86400000,
    status: "UPCOMING",
    version: 1,
    updatedAt: NOW_MINUS_1S(),
  });
  badAssignBatch.set(mgrADb.collection("plan_school_locks").doc("pslock:plan_a1:school_a1"), {
    lockId: "pslock:plan_a1:school_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    assignmentId: "assign_deact_new",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    active: true,
    updatedAt: serverTimestamp(),
  });
  await assertFails(badAssignBatch.commit());

  // Resolving an ALREADY-SUBMITTED historical visit (APPROVED) MUST succeed (prevents deadlock)
  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertSucceeds(batch.commit());

  // Also verify REJECTED resolution succeeds after BOTH school AND supervisor deactivation,
  // while deactivated supervisor cannot submit any new visit.
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("plan_assignments").doc("assign_a1_hist_rej").set({
      assignmentId: "assign_a1_hist_rej",
      planId: "plan_a1",
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      schoolId: "school_a1",
      targetDate: Date.UTC(2026, 11, 23, 12, 0, 0),
      status: "UPCOMING",
      version: 1,
      updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("visits").doc("visit_a1_hist_rej").set({
      visitId: "visit_a1_hist_rej",
      uid: SUP_A_UID,
      employeeId: SUP_A_EMP,
      supervisorName: "مشرف أ",
      administrationId: "admin_a",
      schoolId: "school_a1",
      schoolName: "مدرسة النور",
      planId: "plan_a1",
      assignmentId: "assign_a1_hist_rej",
      visitDate: Date.UTC(2026, 11, 23, 12, 0, 0),
      latitude: 28.1,
      longitude: 30.7,
      gpsAccuracyMeters: 10.0,
      googleMapsUrl: "https://maps.google.com/?q=28.1,30.7",
      notes: "زيارة تاريخية قبل تعطيل المشرف والمدرسة",
      status: "SUBMITTED",
      isExempted: false,
      createdAt: NOW_MINUS_1S(),
    });
    await db.collection("assignment_visit_locks").doc("assign_a1_hist_rej").set({
      assignmentId: "assign_a1_hist_rej",
      visitId: "visit_a1_hist_rej",
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      schoolId: "school_a1",
      active: true,
      updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("users").doc(SUP_A_EMP).update({ isActive: false });
  });

  const rejBatch = mgrADb.batch();
  rejBatch.set(mgrADb.collection("visit_approvals").doc("visit_a1_hist_rej"), {
    visitId: "visit_a1_hist_rej",
    assignmentId: "assign_a1_hist_rej",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "REJECTED",
    notes: "رفض زيارة تاريخية بعد تعطيل المدرسة والمشرف",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  rejBatch.set(mgrADb.collection("assignment_visit_locks").doc("assign_a1_hist_rej"), {
    assignmentId: "assign_a1_hist_rej",
    visitId: "visit_a1_hist_rej",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    active: false,
    updatedAt: serverTimestamp(),
  });
  await assertSucceeds(rejBatch.commit());
});

test("Audit 26: Reject approval if decision is invalid (neither APPROVED nor REJECTED)", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "PENDING", // Invalid decision value
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertFails(batch.commit());
});

test("Audit 27: Reject completing assignment using a pre-existing APPROVED approval document", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // Pre-seed an approval document BEFORE the batch
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("visit_approvals").doc("visit_a1").set({
      visitId: "visit_a1",
      assignmentId: "assign_a1",
      planId: "plan_a1",
      schoolId: "school_a1",
      supervisorId: SUP_A_EMP,
      administrationId: "admin_a",
      decision: "APPROVED",
      approvedBy: MGR_A_EMP,
      approvedByUid: MGR_A_UID,
      approvedByRole: "ADMINISTRATION_MANAGER",
      createdAt: new Date(),
    });
  });

  // Attempting to update assignment to COMPLETED using the pre-existing approval MUST FAIL
  await assertFails(mgrADb.collection("plan_assignments").doc("assign_a1").update({
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  }));
});

test("Audit 28: Reject APPROVED approval if assignment was already COMPLETED prior to batch", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // Pre-set assignment to COMPLETED
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("plan_assignments").doc("assign_a1").update({
      status: "COMPLETED",
      completedVisitId: "old_visit",
    });
  });

  // Attempting to create APPROVED approval for already completed assignment MUST FAIL
  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertFails(batch.commit());
});

test("Audit 29: Reject approval if UID in visit document differs from supervisor user document", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // Tamper with visit UID in database so it no longer matches supervisor UID
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("visits").doc("visit_a1").update({
      uid: "mismatched_uid_value",
    });
  });

  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertFails(batch.commit());
});

test("Audit 30: System Settings: General Admin can update valid fields, but updating with unauthorized fields is rejected", async () => {
  await seedBaseFixtures();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // Seed default setting
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("system_settings").doc("global_config").set({
      settingId: "global_config",
      requireGeneralAdminPlanApproval: false,
      updatedAt: NOW_MINUS_1S(),
    });
  });

  // Non-General Admin cannot update system_settings
  await assertFails(mgrADb.collection("system_settings").doc("global_config").update({
    requireGeneralAdminPlanApproval: true,
    updatedAt: serverTimestamp(),
  }));

  // General Admin attempting to inject unauthorized extra fields MUST FAIL
  await assertFails(adminDb.collection("system_settings").doc("global_config").update({
    requireGeneralAdminPlanApproval: true,
    unauthorizedField: "malicious_injection",
    updatedAt: serverTimestamp(),
  }));

  // General Admin attempting to create system_settings with unauthorized fields MUST FAIL
  await assertFails(adminDb.collection("system_settings").doc("new_config").set({
    settingId: "new_config",
    requireGeneralAdminPlanApproval: true,
    arbitraryField: 123,
    updatedAt: serverTimestamp(),
  }));

  // General Admin updating valid schema fields succeeds
  await assertSucceeds(adminDb.collection("system_settings").doc("global_config").update({
    settingId: "global_config",
    requireGeneralAdminPlanApproval: true,
    updatedAt: serverTimestamp(),
  }));
});

test("Audit 31: Reject REJECTED approval if assignment version is changed in same batch", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "REJECTED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  // Attempt to alter assignment version during REJECTED approval
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    version: 2,
  });

  await assertFails(batch.commit());
});

test("Audit 32: Reject REJECTED approval if assignment targetDate is changed in same batch", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "REJECTED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  // Attempt to change targetDate during REJECTED approval
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    targetDate: Date.now() + 172800000,
    version: 2,
    updatedAt: serverTimestamp(),
  });

  await assertFails(batch.commit());
});

test("Audit 33: Reject REJECTED approval if assignment completedVisitId is changed in same batch", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "REJECTED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  // Attempt to set completedVisitId during REJECTED approval
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });

  await assertFails(batch.commit());
});

test("Audit 34: Reject REJECTED approval if assignment updatedAt is changed in same batch", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "REJECTED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  // Attempt to bump updatedAt during REJECTED approval
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    version: 2,
    updatedAt: serverTimestamp(),
  });

  await assertFails(batch.commit());
});

test("Audit 35: Reject REJECTED approval if assignment relation fields (schoolId, supervisorId) are changed in same batch", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // 1. Changing schoolId during REJECTED approval
  const batch1 = mgrADb.batch();
  batch1.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "REJECTED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  batch1.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    schoolId: "school_b1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertFails(batch1.commit());

  // 2. Changing supervisorId during REJECTED approval
  const batch2 = mgrADb.batch();
  batch2.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "REJECTED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  batch2.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    supervisorId: SUP_B_EMP,
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertFails(batch2.commit());
});

test("Audit 36: Succeeded REJECTED approval without touching assignment preserves all assignment fields exactly", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // Read assignment snapshot BEFORE rejection
  const beforeAssign = (await mgrADb.collection("plan_assignments").doc("assign_a1").get()).data();

  // Create REJECTED approval record atomically with lock release, without touching assignment
  const rejectBatch = mgrADb.batch();
  rejectBatch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "REJECTED",
    notes: "تقرير الزيارة غير مطابق للمعايير",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  rejectBatch.set(mgrADb.collection("assignment_visit_locks").doc("assign_a1"), {
    assignmentId: "assign_a1",
    visitId: "visit_a1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    active: false,
    updatedAt: serverTimestamp(),
  });
  await assertSucceeds(rejectBatch.commit());

  // Read assignment snapshot AFTER rejection and verify all fields are intact
  const afterAssign = (await mgrADb.collection("plan_assignments").doc("assign_a1").get()).data();
  if (afterAssign.status !== "UPCOMING" || afterAssign.status !== beforeAssign.status) {
    throw new Error("Assignment status changed during rejection!");
  }
  if (afterAssign.version !== beforeAssign.version) {
    throw new Error("Assignment version changed during rejection!");
  }
  if (afterAssign.schoolId !== beforeAssign.schoolId) {
    throw new Error("Assignment schoolId changed during rejection!");
  }
  if (afterAssign.supervisorId !== beforeAssign.supervisorId) {
    throw new Error("Assignment supervisorId changed during rejection!");
  }
  if (afterAssign.planId !== beforeAssign.planId) {
    throw new Error("Assignment planId changed during rejection!");
  }
  if (afterAssign.administrationId !== beforeAssign.administrationId) {
    throw new Error("Assignment administrationId changed during rejection!");
  }
  if (afterAssign.targetDate !== beforeAssign.targetDate) {
    throw new Error("Assignment targetDate changed during rejection!");
  }
  if ("completedVisitId" in afterAssign) {
    throw new Error("Assignment completedVisitId was unexpectedly added during rejection!");
  }
  if (afterAssign.updatedAt.toMillis() !== beforeAssign.updatedAt.toMillis()) {
    throw new Error("Assignment updatedAt changed during rejection!");
  }
});

test("Audit 37: Reject reopening a completed assignment from COMPLETED to UPCOMING", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  
  const validApproval = {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  };
  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), validApproval);
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertSucceeds(batch.commit());

  // Attempting to reopen assignment from COMPLETED to UPCOMING MUST FAIL
  await assertFails(mgrADb.collection("plan_assignments").doc("assign_a1").update({
    status: "UPCOMING",
    version: 3,
    updatedAt: serverTimestamp(),
  }));
});

test("Audit 38: Reject modifying any field in a completed assignment", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  
  const validApproval = {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  };
  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), validApproval);
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertSucceeds(batch.commit());

  // Attempting to modify targetDate on completed assignment MUST FAIL
  await assertFails(mgrADb.collection("plan_assignments").doc("assign_a1").update({
    targetDate: Date.now() + 999999,
    version: 3,
    updatedAt: serverTimestamp(),
  }));
});

test("Audit 39: User fullName enforces trimmed length 2..100 and rejects whitespace-only/tab/newline", async () => {
  await seedBaseFixtures();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();

  const makeUser = (empId, overrides = {}) => ({
    employeeId: empId,
    uid: `uid_${empId}`,
    fullName: "أحمد محمد",
    role: "SUPERVISOR",
    administrationId: "admin_a",
    internalEmail: `emp.${empId}@system.internal`,
    isActive: true,
    isApproved: true,
    createdAt: NOW_MINUS_1S(),
    ...overrides,
  });

  // Accepted boundary & trimmed valid names
  await assertSucceeds(adminDb.collection("users").doc("fn_ok_2").set(makeUser("fn_ok_2", { fullName: "أح" })));
  await assertSucceeds(adminDb.collection("users").doc("fn_ok_pad").set(makeUser("fn_ok_pad", { fullName: "  أح  " })));
  await assertSucceeds(adminDb.collection("users").doc("fn_ok_tab_nl").set(makeUser("fn_ok_tab_nl", { fullName: "\t أح \n" })));
  await assertSucceeds(adminDb.collection("users").doc("fn_ok_100").set(makeUser("fn_ok_100", { fullName: "أ".repeat(100) })));
  await assertSucceeds(adminDb.collection("users").doc("fn_ok_100_pad").set(makeUser("fn_ok_100_pad", { fullName: "  " + "أ".repeat(100) + "  " })));

  // Rejected invalid names
  await assertFails(adminDb.collection("users").doc("fn_empty").set(makeUser("fn_empty", { fullName: "" })));
  await assertFails(adminDb.collection("users").doc("fn_spaces").set(makeUser("fn_spaces", { fullName: "   " })));
  await assertFails(adminDb.collection("users").doc("fn_tab").set(makeUser("fn_tab", { fullName: "\t\t" })));
  await assertFails(adminDb.collection("users").doc("fn_nl").set(makeUser("fn_nl", { fullName: "\n\n" })));
  await assertFails(adminDb.collection("users").doc("fn_ws_mix").set(makeUser("fn_ws_mix", { fullName: "\t \n " })));
  await assertFails(adminDb.collection("users").doc("fn_1").set(makeUser("fn_1", { fullName: "أ" })));
  await assertFails(adminDb.collection("users").doc("fn_1_pad").set(makeUser("fn_1_pad", { fullName: "  أ  " })));
  await assertFails(adminDb.collection("users").doc("fn_101").set(makeUser("fn_101", { fullName: "أ".repeat(101) })));
  await assertFails(adminDb.collection("users").doc("fn_null").set(makeUser("fn_null", { fullName: null })));
  await assertFails(adminDb.collection("users").doc("fn_num").set(makeUser("fn_num", { fullName: 12345 })));
});

test("Audit 40: User specialization allows absence, explicit null, trimmed <=100, and rejects >100 or non-string", async () => {
  await seedBaseFixtures();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();

  const makeUser = (empId, overrides = {}) => ({
    employeeId: empId,
    uid: `uid_${empId}`,
    fullName: "أحمد محمد",
    role: "SUPERVISOR",
    administrationId: "admin_a",
    internalEmail: `emp.${empId}@system.internal`,
    isActive: true,
    isApproved: true,
    createdAt: NOW_MINUS_1S(),
    ...overrides,
  });

  // Accepted: omitted, explicit null, empty/whitespace, trimmed <= 100
  await assertSucceeds(adminDb.collection("users").doc("sp_omitted").set(makeUser("sp_omitted")));
  await assertSucceeds(adminDb.collection("users").doc("sp_null").set(makeUser("sp_null", { specialization: null })));
  await assertSucceeds(adminDb.collection("users").doc("sp_empty").set(makeUser("sp_empty", { specialization: "" })));
  await assertSucceeds(adminDb.collection("users").doc("sp_ws").set(makeUser("sp_ws", { specialization: " \t\n " })));
  await assertSucceeds(adminDb.collection("users").doc("sp_pad").set(makeUser("sp_pad", { specialization: "  رياضيات  " })));
  await assertSucceeds(adminDb.collection("users").doc("sp_100").set(makeUser("sp_100", { specialization: "ت".repeat(100) })));
  await assertSucceeds(adminDb.collection("users").doc("sp_100_pad").set(makeUser("sp_100_pad", { specialization: "\t " + "ت".repeat(100) + " \n" })));

  // Rejected: > 100 after trim, number, boolean
  await assertFails(adminDb.collection("users").doc("sp_101").set(makeUser("sp_101", { specialization: "ت".repeat(101) })));
  await assertFails(adminDb.collection("users").doc("sp_num").set(makeUser("sp_num", { specialization: 12345 })));
  await assertFails(adminDb.collection("users").doc("sp_bool").set(makeUser("sp_bool", { specialization: true })));
});

test("Audit 41: User phone allows absence, explicit null, trimmed <=30, and rejects >30 or non-string", async () => {
  await seedBaseFixtures();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();

  const makeUser = (empId, overrides = {}) => ({
    employeeId: empId,
    uid: `uid_${empId}`,
    fullName: "أحمد محمد",
    role: "SUPERVISOR",
    administrationId: "admin_a",
    internalEmail: `emp.${empId}@system.internal`,
    isActive: true,
    isApproved: true,
    createdAt: NOW_MINUS_1S(),
    ...overrides,
  });

  // Accepted
  await assertSucceeds(adminDb.collection("users").doc("ph_omitted").set(makeUser("ph_omitted")));
  await assertSucceeds(adminDb.collection("users").doc("ph_null").set(makeUser("ph_null", { phone: null })));
  await assertSucceeds(adminDb.collection("users").doc("ph_empty").set(makeUser("ph_empty", { phone: "" })));
  await assertSucceeds(adminDb.collection("users").doc("ph_ws").set(makeUser("ph_ws", { phone: " \t\n " })));
  await assertSucceeds(adminDb.collection("users").doc("ph_pad").set(makeUser("ph_pad", { phone: "  01012345678  " })));
  await assertSucceeds(adminDb.collection("users").doc("ph_30").set(makeUser("ph_30", { phone: "1".repeat(30) })));
  await assertSucceeds(adminDb.collection("users").doc("ph_30_pad").set(makeUser("ph_30_pad", { phone: "\t " + "1".repeat(30) + " \n" })));

  // Rejected
  await assertFails(adminDb.collection("users").doc("ph_31").set(makeUser("ph_31", { phone: "1".repeat(31) })));
  await assertFails(adminDb.collection("users").doc("ph_bool").set(makeUser("ph_bool", { phone: true })));
  await assertFails(adminDb.collection("users").doc("ph_num").set(makeUser("ph_num", { phone: 1012345678 })));
});

test("Audit 42: User createdAt & updatedAt enforce timestamp types, null policy, and reject future timestamps", async () => {
  await seedBaseFixtures();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();

  const makeUser = (empId, overrides = {}) => ({
    employeeId: empId,
    uid: `uid_${empId}`,
    fullName: "أحمد محمد",
    role: "SUPERVISOR",
    administrationId: "admin_a",
    internalEmail: `emp.${empId}@system.internal`,
    isActive: true,
    isApproved: true,
    createdAt: NOW_MINUS_1S(),
    ...overrides,
  });

  // updatedAt accepted: omitted, explicit null, valid past timestamp, serverTimestamp
  await assertSucceeds(adminDb.collection("users").doc("ts_omit").set(makeUser("ts_omit")));
  await assertSucceeds(adminDb.collection("users").doc("ts_null").set(makeUser("ts_null", { updatedAt: null })));
  await assertSucceeds(adminDb.collection("users").doc("ts_past").set(makeUser("ts_past", { updatedAt: NOW_MINUS_1S() })));
  await assertSucceeds(adminDb.collection("users").doc("ts_srv").set(makeUser("ts_srv", { updatedAt: serverTimestamp() })));

  // updatedAt rejected: wrong types or future timestamp
  await assertFails(adminDb.collection("users").doc("ts_str").set(makeUser("ts_str", { updatedAt: "2026-01-01" })));
  await assertFails(adminDb.collection("users").doc("ts_num").set(makeUser("ts_num", { updatedAt: 1700000000000 })));
  await assertFails(adminDb.collection("users").doc("ts_fut").set(makeUser("ts_fut", { updatedAt: new Date(Date.now() + 600000) })));

  // Update with explicit null vs future updatedAt
  await assertSucceeds(adminDb.collection("users").doc(SUP_A_EMP).update({ updatedAt: null }));
  await assertFails(adminDb.collection("users").doc(SUP_A_EMP).update({ updatedAt: new Date(Date.now() + 600000) }));
  await assertFails(adminDb.collection("users").doc(SUP_A_EMP).update({ updatedAt: "invalid" }));

  // createdAt rejected: missing, null, wrong type, future timestamp
  const withoutCreated = makeUser("ca_missing");
  delete withoutCreated.createdAt;
  await assertFails(adminDb.collection("users").doc("ca_missing").set(withoutCreated));
  await assertFails(adminDb.collection("users").doc("ca_null").set(makeUser("ca_null", { createdAt: null })));
  await assertFails(adminDb.collection("users").doc("ca_str").set(makeUser("ca_str", { createdAt: "2026-01-01" })));
  await assertFails(adminDb.collection("users").doc("ca_fut").set(makeUser("ca_fut", { createdAt: new Date(Date.now() + 600000) })));
});

test("Audit 43: User administrationId rejects surrounding spaces, tab, newline on create and update", async () => {
  await seedBaseFixtures();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();

  const makeUser = (empId, adminId) => ({
    employeeId: empId,
    uid: `uid_${empId}`,
    fullName: "أحمد محمد",
    role: "SUPERVISOR",
    administrationId: adminId,
    internalEmail: `emp.${empId}@system.internal`,
    isActive: true,
    isApproved: true,
    createdAt: NOW_MINUS_1S(),
  });

  // Create rejections
  await assertFails(adminDb.collection("users").doc("adm_lead").set(makeUser("adm_lead", " admin_a")));
  await assertFails(adminDb.collection("users").doc("adm_trail").set(makeUser("adm_trail", "admin_a ")));
  await assertFails(adminDb.collection("users").doc("adm_both").set(makeUser("adm_both", " admin_a ")));
  await assertFails(adminDb.collection("users").doc("adm_tab").set(makeUser("adm_tab", "\tadmin_a")));
  await assertFails(adminDb.collection("users").doc("adm_nl").set(makeUser("adm_nl", "admin_a\n")));
  await assertFails(adminDb.collection("users").doc("adm_all").set(makeUser("adm_all", "ALL")));

  // Update rejections & valid update
  await assertFails(adminDb.collection("users").doc(SUP_A_EMP).update({ administrationId: " admin_b" }));
  await assertFails(adminDb.collection("users").doc(SUP_A_EMP).update({ administrationId: "admin_b " }));
  await assertFails(adminDb.collection("users").doc(SUP_A_EMP).update({ administrationId: "\tadmin_b\n" }));
  await assertSucceeds(adminDb.collection("users").doc(SUP_A_EMP).update({ administrationId: "admin_b" }));
});

test("Audit 44: Unicode, Arabic diacritics, combining marks, and emoji length evaluation in Firestore Rules", async () => {
  await seedBaseFixtures();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();

  const makeUser = (empId, fullName) => ({
    employeeId: empId,
    uid: `uid_${empId}`,
    fullName,
    role: "SUPERVISOR",
    administrationId: "admin_a",
    internalEmail: `emp.${empId}@system.internal`,
    isActive: true,
    isApproved: true,
    createdAt: NOW_MINUS_1S(),
  });

  // Arabic with tashkeel (base + diacritics counted per code point)
  await assertSucceeds(adminDb.collection("users").doc("uni_tashkeel").set(makeUser("uni_tashkeel", "مُحَمَّد")));
  await assertSucceeds(adminDb.collection("users").doc("uni_tash100").set(makeUser("uni_tash100", "مَ".repeat(50))));
  await assertFails(adminDb.collection("users").doc("uni_tash102").set(makeUser("uni_tash102", "مَ".repeat(51))));

  // Combining character ("a\u0301" = 2 code points)
  await assertSucceeds(adminDb.collection("users").doc("uni_comb2").set(makeUser("uni_comb2", "a\u0301")));
  await assertSucceeds(adminDb.collection("users").doc("uni_comb100").set(makeUser("uni_comb100", "a\u0301".repeat(50))));
  await assertFails(adminDb.collection("users").doc("uni_comb102").set(makeUser("uni_comb102", "a\u0301".repeat(51))));

  // Emoji surrogate pair ("😀"): Firestore Emulator rules engine evaluates size() as UTF-16 code units (2 per "😀"),
  // matching Kotlin String.length: "😀" -> 2 (accepted), 50x"😀" -> 100 (accepted), 51x"😀" -> 102 (rejected).
  await assertSucceeds(adminDb.collection("users").doc("uni_emoji1").set(makeUser("uni_emoji1", "😀")));
  await assertSucceeds(adminDb.collection("users").doc("uni_emoji50").set(makeUser("uni_emoji50", "😀".repeat(50))));
  await assertFails(adminDb.collection("users").doc("uni_emoji51").set(makeUser("uni_emoji51", "😀".repeat(51))));
});

test("Audit 45: plan_assignments lifecycle prevents direct COMPLETED creation, uncompleted completedVisitId, and relation tampering during approval", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // Seed a second active school in admin_a so we can test valid vs tampered schoolId
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("schools").doc("school_a2").set({
      schoolId: "school_a2",
      name: "مدرسة النصر",
      type: "SCHOOL",
      administrationId: "admin_a",
      address: "شارع التحرير",
      isActive: true,
      createdAt: NOW_MINUS_1S(),
      updatedAt: NOW_MINUS_1S(),
    });
  });

  const baseAssign = {
    assignmentId: "assign_new_1",
    planId: "plan_a1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    targetDate: Date.now() + 86400000,
    status: "UPCOMING",
    version: 1,
    updatedAt: NOW_MINUS_1S(),
  };

  // 1. Reject creating assignment directly as COMPLETED
  await assertFails(mgrADb.collection("plan_assignments").doc("assign_bad_comp").set({
    ...baseAssign,
    assignmentId: "assign_bad_comp",
    status: "COMPLETED",
  }));

  // 2. Reject creating assignment containing completedVisitId (whether UPCOMING or COMPLETED)
  await assertFails(mgrADb.collection("plan_assignments").doc("assign_bad_vid_1").set({
    ...baseAssign,
    assignmentId: "assign_bad_vid_1",
    completedVisitId: "visit_a1",
  }));
  await assertFails(mgrADb.collection("plan_assignments").doc("assign_bad_vid_2").set({
    ...baseAssign,
    assignmentId: "assign_bad_vid_2",
    status: "COMPLETED",
    completedVisitId: "visit_a1",
  }));

  // 3. Accept valid assignment creation (UPCOMING without completedVisitId) with atomic plan_school_locks & plan_assignment_locks claims
  const validAsLockId = asLockIdFor("admin_a", SUP_A_EMP, "school_a1", baseAssign.targetDate);
  const validDayKey = new Date(baseAssign.targetDate).toISOString().slice(0, 10);
  const validCreateBatch = mgrADb.batch();
  validCreateBatch.set(mgrADb.collection("plan_assignments").doc("assign_new_1"), baseAssign);
  validCreateBatch.set(mgrADb.collection("plan_assignment_locks").doc(validAsLockId), {
    lockId: validAsLockId,
    assignmentId: "assign_new_1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    dayKey: validDayKey,
    targetDate: baseAssign.targetDate,
    active: true,
    updatedAt: serverTimestamp(),
  });
  validCreateBatch.set(mgrADb.collection("plan_school_locks").doc("pslock:plan_a1:school_a1"), {
    lockId: "pslock:plan_a1:school_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    assignmentId: "assign_new_1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    active: true,
    updatedAt: serverTimestamp(),
  });
  await assertSucceeds(validCreateBatch.commit());

  // 4. Reject adding completedVisitId to a non-completed assignment update (DUE_TODAY / EXEMPTED)
  await assertFails(mgrADb.collection("plan_assignments").doc("assign_new_1").update({
    status: "DUE_TODAY",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  }));
  await assertFails(mgrADb.collection("plan_assignments").doc("assign_new_1").update({
    status: "EXEMPTED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  }));
  const exemptBatch = mgrADb.batch();
  exemptBatch.update(mgrADb.collection("plan_assignments").doc("assign_new_1"), {
    status: "EXEMPTED",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  exemptBatch.update(mgrADb.collection("plan_assignment_locks").doc(validAsLockId), {
    active: false,
    updatedAt: serverTimestamp(),
  });
  await assertSucceeds(exemptBatch.commit());

  // 5. Reject changing schoolId or supervisorId during atomic approval batch to COMPLETED
  const validApproval = {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  };

  const batchTamperSchool = mgrADb.batch();
  batchTamperSchool.set(mgrADb.collection("visit_approvals").doc("visit_a1"), validApproval);
  batchTamperSchool.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    schoolId: "school_a2",
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertFails(batchTamperSchool.commit());

  const batchTamperSup = mgrADb.batch();
  batchTamperSup.set(mgrADb.collection("visit_approvals").doc("visit_a1"), validApproval);
  batchTamperSup.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    supervisorId: SUP_B_EMP,
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertFails(batchTamperSup.commit());

  // 6. Legitimate atomic approval succeeds and completed assignment remains immutable/non-reopenable
  const validBatch = mgrADb.batch();
  validBatch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), validApproval);
  validBatch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertSucceeds(validBatch.commit());

  await assertFails(mgrADb.collection("plan_assignments").doc("assign_a1").update({
    status: "UPCOMING",
    version: 3,
    updatedAt: serverTimestamp(),
  }));
});

test("Audit 46: visits enforce open assignment status, strict keys, trimmed names, and valid googleMapsUrl", async () => {
  await seedBaseFixtures();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();

  // Seed COMPLETED and EXEMPTED assignments for supa001
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("plan_assignments").doc("assign_completed").set({
      assignmentId: "assign_completed",
      planId: "plan_a1",
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      schoolId: "school_a1",
      targetDate: Date.now() + 86400000,
      status: "COMPLETED",
      completedVisitId: "visit_a1",
      version: 2,
      updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("plan_assignments").doc("assign_exempted").set({
      assignmentId: "assign_exempted",
      planId: "plan_a1",
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      schoolId: "school_a1",
      targetDate: Date.now() + 86400000,
      status: "EXEMPTED",
      version: 2,
      updatedAt: NOW_MINUS_1S(),
    });
    for (const openId of ["assign_url_1", "assign_url_2", "assign_url_3"]) {
      await db.collection("plan_assignments").doc(openId).set({
        assignmentId: openId,
        planId: "plan_a1",
        administrationId: "admin_a",
        supervisorId: SUP_A_EMP,
        schoolId: "school_a1",
        targetDate: Date.now() + 86400000,
        status: "UPCOMING",
        version: 1,
        updatedAt: NOW_MINUS_1S(),
      });
    }
  });

  const baseVisit = {
    visitId: "visit_new_01",
    uid: SUP_A_UID,
    employeeId: SUP_A_EMP,
    supervisorName: "موجه أول",
    administrationId: "admin_a",
    schoolId: "school_a1",
    schoolName: "مدرسة النيل الابتدائية",
    planId: "plan_a1",
    assignmentId: "assign_url_1",
    visitDate: Date.now(),
    latitude: 30.0444,
    longitude: 31.2357,
    gpsAccuracyMeters: 10.0,
    googleMapsUrl: "https://maps.google.com/?q=30.0444,31.2357",
    notes: "زيارة ميدانية مكتملة",
    status: "SUBMITTED",
    isExempted: false,
    createdAt: NOW_MINUS_1S(),
  };

  // 1. Reject submitting visit for COMPLETED or EXEMPTED assignment
  await assertFails(supADb.collection("visits").doc("v_on_comp").set({
    ...baseVisit,
    visitId: "v_on_comp",
    assignmentId: "assign_completed",
  }));
  await assertFails(supADb.collection("visits").doc("v_on_ex").set({
    ...baseVisit,
    visitId: "v_on_ex",
    assignmentId: "assign_exempted",
  }));

  // 2. Reject extra unauthorized fields
  await assertFails(supADb.collection("visits").doc("v_extra").set({
    ...baseVisit,
    visitId: "v_extra",
    extraField: "unauthorized_payload",
  }));

  // 3. Reject empty/whitespace/oversized/wrong-type supervisorName & schoolName
  await assertFails(supADb.collection("visits").doc("v_sup_ws").set({
    ...baseVisit,
    visitId: "v_sup_ws",
    supervisorName: "   ",
  }));
  await assertFails(supADb.collection("visits").doc("v_sup_101").set({
    ...baseVisit,
    visitId: "v_sup_101",
    supervisorName: "م".repeat(101),
  }));
  await assertFails(supADb.collection("visits").doc("v_sch_ws").set({
    ...baseVisit,
    visitId: "v_sch_ws",
    schoolName: "\t\n ",
  }));
  await assertFails(supADb.collection("visits").doc("v_sch_151").set({
    ...baseVisit,
    visitId: "v_sch_151",
    schoolName: "م".repeat(151),
  }));
  await assertFails(supADb.collection("visits").doc("v_sch_num").set({
    ...baseVisit,
    visitId: "v_sch_num",
    schoolName: 12345,
  }));

  // 4. Reject invalid googleMapsUrl formats
  await assertFails(supADb.collection("visits").doc("v_url_empty").set({
    ...baseVisit,
    visitId: "v_url_empty",
    googleMapsUrl: "",
  }));
  await assertFails(supADb.collection("visits").doc("v_url_rand").set({
    ...baseVisit,
    visitId: "v_url_rand",
    googleMapsUrl: "random text without url",
  }));
  await assertFails(supADb.collection("visits").doc("v_url_http").set({
    ...baseVisit,
    visitId: "v_url_http",
    googleMapsUrl: "http://maps.google.com/?q=30.0,31.0",
  }));
  await assertFails(supADb.collection("visits").doc("v_url_evil").set({
    ...baseVisit,
    visitId: "v_url_evil",
    googleMapsUrl: "https://evil.example.com/?q=30.0,31.0",
  }));

  // 5. Accept valid Google Maps URL formats & boundary lengths atomically with assignment_visit_locks
  for (const [vid, asgId, supName, schName, url, notes] of [
    ["visit_new_01", "assign_url_1", baseVisit.supervisorName, baseVisit.schoolName, baseVisit.googleMapsUrl, baseVisit.notes],
    ["visit_new_02", "assign_url_2", "م".repeat(100), "م".repeat(150), "https://www.google.com/maps/search/?api=1&query=30.0444,31.2357", "ن".repeat(2000)],
    ["visit_new_03", "assign_url_3", baseVisit.supervisorName, baseVisit.schoolName, "https://maps.app.goo.gl/xyz123", baseVisit.notes],
  ]) {
    const b = supADb.batch();
    b.set(supADb.collection("assignment_visit_locks").doc(asgId), {
      assignmentId: asgId,
      visitId: vid,
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      schoolId: "school_a1",
      active: true,
      updatedAt: serverTimestamp(),
    });
    b.set(supADb.collection("visits").doc(vid), {
      ...baseVisit,
      visitId: vid,
      assignmentId: asgId,
      supervisorName: supName,
      schoolName: schName,
      googleMapsUrl: url,
      notes,
    });
    await assertSucceeds(b.commit());
  }
});

test("Audit 47: exception_requests enforce strict keys, trimmed reason boundaries, and single PENDING->decision flow", async () => {
  await seedBaseFixtures();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  const baseExc = {
    exceptionId: "exc_ok_1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    schoolId: "school_a1",
    reason: "طلب زيارة استثنائية",
    status: "PENDING",
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  };

  // 1. Reject extra unauthorized fields
  await assertFails(supADb.collection("exception_requests").doc("exc_extra").set({
    ...baseExc,
    exceptionId: "exc_extra",
    extraField: "not_allowed",
  }));

  // 2. Reject empty/whitespace/short (<3)/oversized (>500)/non-string reason
  await assertFails(supADb.collection("exception_requests").doc("exc_ws").set({
    ...baseExc,
    exceptionId: "exc_ws",
    reason: "   ",
  }));
  await assertFails(supADb.collection("exception_requests").doc("exc_tab").set({
    ...baseExc,
    exceptionId: "exc_tab",
    reason: "\t\n ",
  }));
  await assertFails(supADb.collection("exception_requests").doc("exc_short").set({
    ...baseExc,
    exceptionId: "exc_short",
    reason: " أب ",
  }));
  await assertFails(supADb.collection("exception_requests").doc("exc_501").set({
    ...baseExc,
    exceptionId: "exc_501",
    reason: "ط".repeat(501),
  }));
  await assertFails(supADb.collection("exception_requests").doc("exc_num").set({
    ...baseExc,
    exceptionId: "exc_num",
    reason: 999,
  }));

  // 3. Accept valid min (3) and max (500) reasons
  await assertSucceeds(supADb.collection("exception_requests").doc("exc_ok_1").set({
    ...baseExc,
    reason: "سبب",
  }));
  await assertSucceeds(supADb.collection("exception_requests").doc("exc_ok_500").set({
    ...baseExc,
    exceptionId: "exc_ok_500",
    reason: "ط".repeat(500),
  }));

  // 4. Manager approves PENDING request, and cannot modify it again afterwards
  await assertSucceeds(mgrADb.collection("exception_requests").doc("exc_ok_1").update({
    status: "APPROVED",
    approvedBy: MGR_A_EMP,
    updatedAt: serverTimestamp(),
  }));
  await assertFails(mgrADb.collection("exception_requests").doc("exc_ok_1").update({
    status: "REJECTED",
    approvedBy: MGR_A_EMP,
    updatedAt: serverTimestamp(),
  }));
});

test("Audit 48: plan_history enforces plan existence, administration match, strict keys, trimmed action, and immutability", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();

  // Seed a plan in admin_b for cross-administration referential test
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("monthly_plans").doc("plan_b1").set({
      planId: "plan_b1",
      month: 12,
      year: 2026,
      administrationId: "admin_b",
      supervisorId: SUP_OTHER_EMP,
      status: "APPROVED",
      version: 1,
      createdBy: MGR_B_EMP,
      createdAt: NOW_MINUS_1S(),
      updatedAt: NOW_MINUS_1S(),
    });
  });

  const baseHist = {
    historyId: "hist_ok_1",
    planId: "plan_a1",
    administrationId: "admin_a",
    action: "PLAN_APPROVED",
    performedBy: MGR_A_EMP,
    details: "تم اعتماد الخطة الشهرية",
    createdAt: NOW_MINUS_1S(),
  };

  // 1. Valid history creation by Administration Manager
  await assertSucceeds(mgrADb.collection("plan_history").doc("hist_ok_1").set(baseHist));

  // 2. Reject non-existent planId
  await assertFails(mgrADb.collection("plan_history").doc("hist_no_plan").set({
    ...baseHist,
    historyId: "hist_no_plan",
    planId: "nonexistent_plan",
  }));

  // 3. Reject plan belonging to another administration (even by General Admin if mismatched)
  await assertFails(mgrADb.collection("plan_history").doc("hist_cross_1").set({
    ...baseHist,
    historyId: "hist_cross_1",
    planId: "plan_b1",
    administrationId: "admin_a",
  }));
  await assertFails(adminDb.collection("plan_history").doc("hist_cross_2").set({
    ...baseHist,
    historyId: "hist_cross_2",
    planId: "plan_b1",
    administrationId: "admin_a",
    performedBy: ADMIN_EMP,
  }));

  // 4. Reject extra unauthorized field
  await assertFails(mgrADb.collection("plan_history").doc("hist_extra").set({
    ...baseHist,
    historyId: "hist_extra",
    extraField: "hack",
  }));

  // 5. Reject whitespace-only/short/oversized/non-string action & oversized details
  await assertFails(mgrADb.collection("plan_history").doc("hist_act_ws").set({
    ...baseHist,
    historyId: "hist_act_ws",
    action: "   ",
  }));
  await assertFails(mgrADb.collection("plan_history").doc("hist_act_1").set({
    ...baseHist,
    historyId: "hist_act_1",
    action: "A",
  }));
  await assertFails(mgrADb.collection("plan_history").doc("hist_act_81").set({
    ...baseHist,
    historyId: "hist_act_81",
    action: "A".repeat(81),
  }));
  await assertFails(mgrADb.collection("plan_history").doc("hist_det_1001").set({
    ...baseHist,
    historyId: "hist_det_1001",
    details: "د".repeat(1001),
  }));

  // 6. Reject Supervisor creation, and reject update/delete on existing history
  await assertFails(supADb.collection("plan_history").doc("hist_sup").set({
    ...baseHist,
    historyId: "hist_sup",
    performedBy: SUP_A_EMP,
  }));
  await assertFails(mgrADb.collection("plan_history").doc("hist_ok_1").update({ details: "tamper" }));
  await assertFails(mgrADb.collection("plan_history").doc("hist_ok_1").delete());
});

test("Audit 49: administrations and schools reject whitespace-only/oversized/wrong-type mandatory fields and accept valid boundaries", async () => {
  await seedBaseFixtures();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  const baseAdminDoc = {
    administrationId: "admin_c",
    name: "إدارة وسط",
    managerName: "خالد محمود",
    isActive: true,
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  };

  // Administrations rejections
  await assertFails(adminDb.collection("administrations").doc("adm_ws").set({ ...baseAdminDoc, administrationId: "adm_ws", name: "   " }));
  await assertFails(adminDb.collection("administrations").doc("adm_tab").set({ ...baseAdminDoc, administrationId: "adm_tab", managerName: "\t\n " }));
  await assertFails(adminDb.collection("administrations").doc("adm_1").set({ ...baseAdminDoc, administrationId: "adm_1", name: "إ" }));
  await assertFails(adminDb.collection("administrations").doc("adm_121").set({ ...baseAdminDoc, administrationId: "adm_121", name: "إ".repeat(121) }));
  await assertFails(adminDb.collection("administrations").doc("adm_m101").set({ ...baseAdminDoc, administrationId: "adm_m101", managerName: "م".repeat(101) }));
  await assertFails(adminDb.collection("administrations").doc("adm_num").set({ ...baseAdminDoc, administrationId: "adm_num", name: 123 }));

  // Administrations valid boundary create & update
  await assertSucceeds(adminDb.collection("administrations").doc("admin_c").set({
    ...baseAdminDoc,
    name: "إ".repeat(120),
    managerName: "م".repeat(100),
  }));
  await assertFails(adminDb.collection("administrations").doc("admin_c").update({ name: "   ", updatedAt: serverTimestamp() }));
  await assertSucceeds(adminDb.collection("administrations").doc("admin_c").update({ name: "إدارة وسط المعدلة", updatedAt: serverTimestamp() }));

  // Schools rejections & valid boundaries
  const baseSchoolDoc = {
    schoolId: "school_a_new",
    name: "مدرسة المستقبل",
    type: "SCHOOL",
    administrationId: "admin_a",
    address: "الحي الثاني",
    isActive: true,
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  };
  await assertFails(mgrADb.collection("schools").doc("sch_ws").set({ ...baseSchoolDoc, schoolId: "sch_ws", name: "   " }));
  await assertFails(mgrADb.collection("schools").doc("sch_nl").set({ ...baseSchoolDoc, schoolId: "sch_nl", name: "\n\t" }));
  await assertFails(mgrADb.collection("schools").doc("sch_1").set({ ...baseSchoolDoc, schoolId: "sch_1", name: "م" }));
  await assertFails(mgrADb.collection("schools").doc("sch_151").set({ ...baseSchoolDoc, schoolId: "sch_151", name: "م".repeat(151) }));
  await assertFails(mgrADb.collection("schools").doc("sch_num").set({ ...baseSchoolDoc, schoolId: "sch_num", name: 456 }));

  await assertSucceeds(mgrADb.collection("schools").doc("school_a_new").set({
    ...baseSchoolDoc,
    name: "م".repeat(150),
  }));
  await assertFails(mgrADb.collection("schools").doc("school_a_new").update({ name: "  ", updatedAt: serverTimestamp() }));
  await assertSucceeds(mgrADb.collection("schools").doc("school_a_new").update({ name: "مدرسة النجاح", updatedAt: serverTimestamp() }));
});

test("Audit 50: End-to-end legitimate permissions continue working for GENERAL_ADMIN, ADMINISTRATION_MANAGER, and SUPERVISOR", async () => {
  await seedBaseFixtures();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();

  // 1. GENERAL_ADMIN: creates administration, creates supervisor user, reads cross-admin plan
  await assertSucceeds(adminDb.collection("administrations").doc("admin_d").set({
    administrationId: "admin_d",
    name: "إدارة الجنوب",
    managerName: "طارق سالم",
    isActive: true,
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  }));
  await assertSucceeds(adminDb.collection("users").doc("supd001").set({
    employeeId: "supd001",
    uid: "uid_sup_d_001",
    fullName: "موجه الجنوب",
    role: "SUPERVISOR",
    administrationId: "admin_d",
    internalEmail: "emp.supd001@system.internal",
    isActive: true,
    isApproved: true,
    createdAt: NOW_MINUS_1S(),
  }));
  await assertSucceeds(adminDb.collection("monthly_plans").doc("plan_a1").get());

  // 2. ADMINISTRATION_MANAGER: creates school, monthly plan, assignment, and history in admin_a
  await assertSucceeds(mgrADb.collection("schools").doc("school_a_e2e").set({
    schoolId: "school_a_e2e",
    name: "مدرسة الأمل",
    type: "SCHOOL",
    administrationId: "admin_a",
    address: "شارع الأمل",
    isActive: true,
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  }));
  await assertSucceeds(commitMonthlyPlanWithLock(mgrADb, {
    planId: "plan_e2e",
    month: 1,
    year: 2027,
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    status: "APPROVED",
    version: 1,
    createdBy: MGR_A_EMP,
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  }));
  const e2eTargetDate = Date.now() + 86400000;
  const e2eDayKey = new Date(e2eTargetDate).toISOString().slice(0, 10);
  const e2eAsLockId = asLockIdFor("admin_a", SUP_A_EMP, "school_a_e2e", e2eTargetDate);
  const e2eAssignBatch = mgrADb.batch();
  e2eAssignBatch.set(mgrADb.collection("plan_assignments").doc("assign_e2e"), {
    assignmentId: "assign_e2e",
    planId: "plan_e2e",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a_e2e",
    targetDate: e2eTargetDate,
    status: "UPCOMING",
    version: 1,
    updatedAt: NOW_MINUS_1S(),
  });
  e2eAssignBatch.set(mgrADb.collection("plan_assignment_locks").doc(e2eAsLockId), {
    lockId: e2eAsLockId,
    assignmentId: "assign_e2e",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a_e2e",
    dayKey: e2eDayKey,
    targetDate: e2eTargetDate,
    active: true,
    updatedAt: serverTimestamp(),
  });
  e2eAssignBatch.set(mgrADb.collection("plan_school_locks").doc("pslock:plan_e2e:school_a_e2e"), {
    lockId: "pslock:plan_e2e:school_a_e2e",
    planId: "plan_e2e",
    schoolId: "school_a_e2e",
    assignmentId: "assign_e2e",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    active: true,
    updatedAt: serverTimestamp(),
  });
  await assertSucceeds(e2eAssignBatch.commit());
  await assertSucceeds(mgrADb.collection("plan_history").doc("hist_e2e").set({
    historyId: "hist_e2e",
    planId: "plan_e2e",
    administrationId: "admin_a",
    action: "PLAN_CREATED",
    performedBy: MGR_A_EMP,
    details: "إنشاء الخطة الشهرية",
    createdAt: NOW_MINUS_1S(),
  }));

  // 3. SUPERVISOR: reads own plan/assignment, submits visit & exception request
  await assertSucceeds(supADb.collection("monthly_plans").doc("plan_e2e").get());
  await assertSucceeds(supADb.collection("plan_assignments").doc("assign_e2e").get());
  const e2eVisitBatch = supADb.batch();
  e2eVisitBatch.set(supADb.collection("assignment_visit_locks").doc("assign_e2e"), {
    assignmentId: "assign_e2e",
    visitId: "visit_e2e",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a_e2e",
    active: true,
    updatedAt: serverTimestamp(),
  });
  e2eVisitBatch.set(supADb.collection("visits").doc("visit_e2e"), {
    visitId: "visit_e2e",
    uid: SUP_A_UID,
    employeeId: SUP_A_EMP,
    supervisorName: "موجه أول",
    administrationId: "admin_a",
    schoolId: "school_a_e2e",
    schoolName: "مدرسة الأمل",
    planId: "plan_e2e",
    assignmentId: "assign_e2e",
    visitDate: Date.now(),
    latitude: 30.0444,
    longitude: 31.2357,
    gpsAccuracyMeters: 8.5,
    googleMapsUrl: "https://maps.google.com/?q=30.0444,31.2357",
    notes: "زيارة ميدانية ناجحة",
    status: "SUBMITTED",
    isExempted: false,
    createdAt: NOW_MINUS_1S(),
  });
  await assertSucceeds(e2eVisitBatch.commit());
  await assertSucceeds(supADb.collection("exception_requests").doc("exc_e2e").set({
    exceptionId: "exc_e2e",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    schoolId: "school_a_e2e",
    reason: "متابعة عاجلة للمدرسة",
    status: "PENDING",
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  }));

  // 4. ADMINISTRATION_MANAGER completes visit approval atomically
  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_e2e"), {
    visitId: "visit_e2e",
    assignmentId: "assign_e2e",
    planId: "plan_e2e",
    schoolId: "school_a_e2e",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    notes: "معتمد",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  batch.update(mgrADb.collection("plan_assignments").doc("assign_e2e"), {
    status: "COMPLETED",
    completedVisitId: "visit_e2e",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertSucceeds(batch.commit());
});

test("Audit 51: Reject changing administrationId in plan_assignments during atomic visit approval batch and verify zero partial writes", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();

  const beforeAssign = (await mgrADb.collection("plan_assignments").doc("assign_a1").get()).data();

  // 1. ADMINISTRATION_MANAGER attempts atomic approval while tampering only administrationId on plan_assignments
  const mgrBatch = mgrADb.batch();
  mgrBatch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    notes: "معتمد",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  mgrBatch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    administrationId: "admin_b",
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertFails(mgrBatch.commit());

  // Verify no partial write occurred after manager batch failure
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const approvalDoc = await ctx.firestore().collection("visit_approvals").doc("visit_a1").get();
    if (approvalDoc.exists) {
      throw new Error("Partial write detected after manager batch rejection: visit_approvals/visit_a1 was created!");
    }
  });
  const afterMgrAssign = (await mgrADb.collection("plan_assignments").doc("assign_a1").get()).data();
  if (
    afterMgrAssign.administrationId !== "admin_a" ||
    afterMgrAssign.administrationId !== beforeAssign.administrationId ||
    afterMgrAssign.status !== "UPCOMING" ||
    afterMgrAssign.version !== beforeAssign.version ||
    "completedVisitId" in afterMgrAssign ||
    afterMgrAssign.updatedAt.toMillis() !== beforeAssign.updatedAt.toMillis()
  ) {
    throw new Error("Partial write detected after manager batch rejection: plan_assignments/assign_a1 was modified!");
  }

  // 2. GENERAL_ADMIN (who has cross-admin read/write authority) attempts the same administrationId tampering in atomic approval
  const adminBatch = adminDb.batch();
  adminBatch.set(adminDb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    notes: "معتمد",
    approvedBy: ADMIN_EMP,
    approvedByUid: ADMIN_UID,
    approvedByRole: "GENERAL_ADMIN",
    createdAt: serverTimestamp(),
  });
  adminBatch.update(adminDb.collection("plan_assignments").doc("assign_a1"), {
    administrationId: "admin_b",
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertFails(adminBatch.commit());

  // Verify no partial write occurred after General Admin batch failure
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const approvalDoc = await ctx.firestore().collection("visit_approvals").doc("visit_a1").get();
    if (approvalDoc.exists) {
      throw new Error("Partial write detected after admin batch rejection: visit_approvals/visit_a1 was created!");
    }
  });
  const afterAdminAssign = (await adminDb.collection("plan_assignments").doc("assign_a1").get()).data();
  if (
    afterAdminAssign.administrationId !== "admin_a" ||
    afterAdminAssign.administrationId !== beforeAssign.administrationId ||
    afterAdminAssign.status !== "UPCOMING" ||
    afterAdminAssign.version !== beforeAssign.version ||
    "completedVisitId" in afterAdminAssign ||
    afterAdminAssign.updatedAt.toMillis() !== beforeAssign.updatedAt.toMillis()
  ) {
    throw new Error("Partial write detected after admin batch rejection: plan_assignments/assign_a1 was modified!");
  }
});

test("Audit 52: Deterministic plan_assignment_locks claim succeeds atomically via transaction and rejects duplicate second assignment on same day", async () => {
  const crypto = require("node:crypto");
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  const dayKey = "2026-12-20";
  const targetDateMs = Date.UTC(2026, 11, 20, 12, 0, 0);
  const hash = crypto
    .createHash("sha256")
    .update(`admin_a|${SUP_A_EMP}|school_a1|${dayKey}`)
    .digest("hex")
    .slice(0, 48);
  const lockId = `aslock_${hash}`;

  // Claim lock + create first assignment in single batch/tx
  const batch1 = mgrADb.batch();
  batch1.set(mgrADb.collection("plan_assignments").doc("assign_lock_1"), {
    assignmentId: "assign_lock_1",
    planId: "plan_a1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    targetDate: targetDateMs,
    status: "UPCOMING",
    version: 1,
    updatedAt: serverTimestamp(),
  });
  batch1.set(mgrADb.collection("plan_assignment_locks").doc(lockId), {
    lockId,
    assignmentId: "assign_lock_1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    dayKey,
    targetDate: targetDateMs,
    active: true,
    updatedAt: serverTimestamp(),
  });
  batch1.set(mgrADb.collection("plan_school_locks").doc("pslock:plan_a1:school_a1"), {
    lockId: "pslock:plan_a1:school_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    assignmentId: "assign_lock_1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    active: true,
    updatedAt: serverTimestamp(),
  });
  await assertSucceeds(batch1.commit());

  // Second concurrent/duplicate assignment claiming the SAME active lock for a different assignmentId MUST FAIL
  const batch2 = mgrADb.batch();
  batch2.set(mgrADb.collection("plan_assignments").doc("assign_lock_2"), {
    assignmentId: "assign_lock_2",
    planId: "plan_a1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    targetDate: targetDateMs + 3600000,
    status: "UPCOMING",
    version: 1,
    updatedAt: serverTimestamp(),
  });
  batch2.set(mgrADb.collection("plan_assignment_locks").doc(lockId), {
    lockId,
    assignmentId: "assign_lock_2",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    dayKey,
    targetDate: targetDateMs + 3600000,
    active: true,
    updatedAt: serverTimestamp(),
  });
  batch2.set(mgrADb.collection("plan_school_locks").doc("pslock:plan_a1:school_a1"), {
    lockId: "pslock:plan_a1:school_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    assignmentId: "assign_lock_2",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    active: true,
    updatedAt: serverTimestamp(),
  });
  await assertFails(batch2.commit());
});

test("Audit 53: EXEMPTED releases plan_assignment_locks for another plan but keeps plan_school_locks active to block same-plan duplicates", async () => {
  const crypto = require("node:crypto");
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  const dayKey = "2026-12-22";
  const targetDateMs = Date.UTC(2026, 11, 22, 12, 0, 0);
  const hash = crypto
    .createHash("sha256")
    .update(`admin_a|${SUP_A_EMP}|school_a1|${dayKey}`)
    .digest("hex")
    .slice(0, 48);
  const lockId = `aslock_${hash}`;

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("monthly_plans").doc("plan_a2").set({
      planId: "plan_a2",
      month: 1,
      year: 2027,
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      status: "DRAFT",
      version: 1,
      createdBy: MGR_A_EMP,
      createdAt: NOW_MINUS_1S(),
      updatedAt: NOW_MINUS_1S(),
    });
  });

  const claimBatch = mgrADb.batch();
  claimBatch.set(mgrADb.collection("plan_assignments").doc("assign_rel_1"), {
    assignmentId: "assign_rel_1",
    planId: "plan_a1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    targetDate: targetDateMs,
    status: "UPCOMING",
    version: 1,
    updatedAt: serverTimestamp(),
  });
  claimBatch.set(mgrADb.collection("plan_assignment_locks").doc(lockId), {
    lockId,
    assignmentId: "assign_rel_1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    dayKey,
    targetDate: targetDateMs,
    active: true,
    updatedAt: serverTimestamp(),
  });
  claimBatch.set(mgrADb.collection("plan_school_locks").doc("pslock:plan_a1:school_a1"), {
    lockId: "pslock:plan_a1:school_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    assignmentId: "assign_rel_1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    active: true,
    updatedAt: serverTimestamp(),
  });
  await assertSucceeds(claimBatch.commit());

  // Forged lock release while assignment is still UPCOMING MUST fail
  await assertFails(
    mgrADb.collection("plan_assignment_locks").doc(lockId).set({
      lockId,
      assignmentId: "assign_rel_1",
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      schoolId: "school_a1",
      dayKey,
      targetDate: targetDateMs,
      active: false,
      updatedAt: serverTimestamp(),
    })
  );

  // Attempting to release plan_school_locks on EXEMPTED MUST fail (strict one-school-per-plan invariant)
  const badExemptBatch = mgrADb.batch();
  badExemptBatch.update(mgrADb.collection("plan_assignments").doc("assign_rel_1"), {
    status: "EXEMPTED",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  badExemptBatch.set(mgrADb.collection("plan_assignment_locks").doc(lockId), {
    lockId,
    assignmentId: "assign_rel_1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    dayKey,
    targetDate: targetDateMs,
    active: false,
    updatedAt: serverTimestamp(),
  });
  badExemptBatch.set(mgrADb.collection("plan_school_locks").doc("pslock:plan_a1:school_a1"), {
    lockId: "pslock:plan_a1:school_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    assignmentId: "assign_rel_1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    active: false,
    updatedAt: serverTimestamp(),
  });
  await assertFails(badExemptBatch.commit());

  // Legitimate transition to EXEMPTED releases ONLY plan_assignment_locks; plan_school_locks stays active
  const exemptBatch = mgrADb.batch();
  exemptBatch.update(mgrADb.collection("plan_assignments").doc("assign_rel_1"), {
    status: "EXEMPTED",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  exemptBatch.set(mgrADb.collection("plan_assignment_locks").doc(lockId), {
    lockId,
    assignmentId: "assign_rel_1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    dayKey,
    targetDate: targetDateMs,
    active: false,
    updatedAt: serverTimestamp(),
  });
  await assertSucceeds(exemptBatch.commit());

  // Duplicate assignment in the SAME plan_a1 MUST still fail even after EXEMPTED
  const samePlanDupBatch = mgrADb.batch();
  samePlanDupBatch.set(mgrADb.collection("plan_assignments").doc("assign_rel_dup_same"), {
    assignmentId: "assign_rel_dup_same",
    planId: "plan_a1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    targetDate: targetDateMs,
    status: "UPCOMING",
    version: 1,
    updatedAt: serverTimestamp(),
  });
  samePlanDupBatch.set(mgrADb.collection("plan_assignment_locks").doc(lockId), {
    lockId,
    assignmentId: "assign_rel_dup_same",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    dayKey,
    targetDate: targetDateMs,
    active: true,
    updatedAt: serverTimestamp(),
  });
  samePlanDupBatch.set(mgrADb.collection("plan_school_locks").doc("pslock:plan_a1:school_a1"), {
    lockId: "pslock:plan_a1:school_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    assignmentId: "assign_rel_dup_same",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    active: true,
    updatedAt: serverTimestamp(),
  });
  await assertFails(samePlanDupBatch.commit());

  // Replacement assignment in a DIFFERENT plan (plan_a2) can reclaim the released same-day plan_assignment_locks
  const reclaimBatch = mgrADb.batch();
  reclaimBatch.set(mgrADb.collection("plan_assignments").doc("assign_rel_2"), {
    assignmentId: "assign_rel_2",
    planId: "plan_a2",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    targetDate: targetDateMs,
    status: "UPCOMING",
    version: 1,
    updatedAt: serverTimestamp(),
  });
  reclaimBatch.set(mgrADb.collection("plan_assignment_locks").doc(lockId), {
    lockId,
    assignmentId: "assign_rel_2",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    dayKey,
    targetDate: targetDateMs,
    active: true,
    updatedAt: serverTimestamp(),
  });
  reclaimBatch.set(mgrADb.collection("plan_school_locks").doc("pslock:plan_a2:school_a1"), {
    lockId: "pslock:plan_a2:school_a1",
    planId: "plan_a2",
    schoolId: "school_a1",
    assignmentId: "assign_rel_2",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    active: true,
    updatedAt: serverTimestamp(),
  });
  await assertSucceeds(reclaimBatch.commit());
});

test("Audit 54: Reject malformed lock IDs, orphan lock writes without plan/assignment, cross-admin claims, and deletes", async () => {
  const crypto = require("node:crypto");
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const mgrBDb = testEnv.authenticatedContext(MGR_B_UID, { email: MGR_B_EMAIL }).firestore();

  const hash = crypto
    .createHash("sha256")
    .update(`admin_a|${SUP_A_EMP}|school_a1|2026-12-25`)
    .digest("hex")
    .slice(0, 48);
  const validLockId = `aslock_${hash}`;

  // 1. Standalone lock write referencing non-existent assignmentId fails
  await assertFails(
    mgrADb.collection("plan_assignment_locks").doc(validLockId).set({
      lockId: validLockId,
      assignmentId: "does_not_exist",
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      schoolId: "school_a1",
      dayKey: "2026-12-25",
      targetDate: Date.UTC(2026, 11, 25, 12, 0, 0),
      active: true,
      updatedAt: serverTimestamp(),
    })
  );

  // 2. Malformed lock ID fails
  await assertFails(
    mgrADb.collection("plan_assignment_locks").doc("bad_lock_id").set({
      lockId: "bad_lock_id",
      assignmentId: "assign_a1",
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      schoolId: "school_a1",
      dayKey: "2026-12-25",
      targetDate: Date.UTC(2026, 11, 25, 12, 0, 0),
      active: true,
      updatedAt: serverTimestamp(),
    })
  );

  // 3. Cross-administration manager cannot claim lock for admin_a
  await assertFails(
    mgrBDb.collection("plan_assignment_locks").doc(validLockId).set({
      lockId: validLockId,
      assignmentId: "assign_a1",
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      schoolId: "school_a1",
      dayKey: "2026-12-25",
      targetDate: Date.UTC(2026, 11, 25, 12, 0, 0),
      active: true,
      updatedAt: serverTimestamp(),
    })
  );

  // 4. Delete is always forbidden
  await assertFails(mgrADb.collection("plan_assignment_locks").doc(validLockId).delete());
  await assertFails(mgrADb.collection("monthly_plan_locks").doc(`mplock_${"a".repeat(48)}`).delete());
});

test("Audit 55: Deterministic monthly_plan_locks enforce one active plan per supervisor/month/year and release on CANCELLED", async () => {
  const crypto = require("node:crypto");
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  const mpHash = crypto
    .createHash("sha256")
    .update(`admin_a|${SUP_A_EMP}|2027|1`)
    .digest("hex")
    .slice(0, 48);
  const mpLockId = `mplock_${mpHash}`;

  // Claim monthly plan lock + plan_jan_1 atomically
  const b1 = mgrADb.batch();
  b1.set(mgrADb.collection("monthly_plans").doc("plan_jan_1"), {
    planId: "plan_jan_1",
    month: 1,
    year: 2027,
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    status: "DRAFT",
    version: 1,
    createdBy: MGR_A_EMP,
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
  });
  b1.set(mgrADb.collection("monthly_plan_locks").doc(mpLockId), {
    lockId: mpLockId,
    planId: "plan_jan_1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    month: 1,
    year: 2027,
    active: true,
    updatedAt: serverTimestamp(),
  });
  await assertSucceeds(b1.commit());

  // Duplicate active plan for same supervisor/month/year MUST FAIL
  const b2 = mgrADb.batch();
  b2.set(mgrADb.collection("monthly_plans").doc("plan_jan_2"), {
    planId: "plan_jan_2",
    month: 1,
    year: 2027,
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    status: "DRAFT",
    version: 1,
    createdBy: MGR_A_EMP,
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
  });
  b2.set(mgrADb.collection("monthly_plan_locks").doc(mpLockId), {
    lockId: mpLockId,
    planId: "plan_jan_2",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    month: 1,
    year: 2027,
    active: true,
    updatedAt: serverTimestamp(),
  });
  await assertFails(b2.commit());

  // Cancelling plan_jan_1 releases monthly_plan_locks -> plan_jan_2 succeeds
  const cancelBatch = mgrADb.batch();
  cancelBatch.update(mgrADb.collection("monthly_plans").doc("plan_jan_1"), {
    status: "CANCELLED",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  cancelBatch.set(mgrADb.collection("monthly_plan_locks").doc(mpLockId), {
    lockId: mpLockId,
    planId: "plan_jan_1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    month: 1,
    year: 2027,
    active: false,
    updatedAt: serverTimestamp(),
  });
  await assertSucceeds(cancelBatch.commit());

  const b3 = mgrADb.batch();
  b3.set(mgrADb.collection("monthly_plans").doc("plan_jan_2"), {
    planId: "plan_jan_2",
    month: 1,
    year: 2027,
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    status: "DRAFT",
    version: 1,
    createdBy: MGR_A_EMP,
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
  });
  b3.set(mgrADb.collection("monthly_plan_locks").doc(mpLockId), {
    lockId: mpLockId,
    planId: "plan_jan_2",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    month: 1,
    year: 2027,
    active: true,
    updatedAt: serverTimestamp(),
  });
  await assertSucceeds(b3.commit());
});

test("Audit 56: /server_time_probes allows active approved supervisor create and repeated update with serverTimestamp only", async () => {
  await seedBaseFixtures();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();
  const probeRef = supADb.collection("server_time_probes").doc(SUP_A_EMP);

  // 1. Create probe using serverTimestamp() succeeds
  await assertSucceeds(
    probeRef.set({
      employeeId: SUP_A_EMP,
      uid: SUP_A_UID,
      probedAt: serverTimestamp(),
    })
  );

  // 2. Get own probe succeeds and returns server-confirmed timestamp
  const snap1 = await assertSucceeds(probeRef.get());
  const firstProbedMillis = snap1.data().probedAt.toMillis();
  if (!Number.isFinite(firstProbedMillis) || firstProbedMillis <= 0) {
    throw new Error("Expected server-confirmed probedAt timestamp on create");
  }

  // 3. Repeated set/update by same supervisor succeeds
  await assertSucceeds(
    probeRef.set({
      employeeId: SUP_A_EMP,
      uid: SUP_A_UID,
      probedAt: serverTimestamp(),
    })
  );
  const snap2 = await assertSucceeds(probeRef.get());
  if (snap2.data().probedAt.toMillis() < firstProbedMillis) {
    throw new Error("Expected monotonic server timestamp on repeated probe update");
  }
});

test("Audit 57: /server_time_probes denies cross-user access, non-supervisors, inactive/unapproved accounts, list, and delete", async () => {
  await seedBaseFixtures();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();
  const supBDb = testEnv.authenticatedContext(SUP_B_UID, { email: SUP_B_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const inactiveDb = testEnv.authenticatedContext(INACTIVE_UID, { email: INACTIVE_EMAIL }).firestore();
  const unapprovedDb = testEnv.authenticatedContext(UNAPPROVED_UID, { email: UNAPPROVED_EMAIL }).firestore();

  // Seed SUP_A probe first
  await assertSucceeds(
    supADb.collection("server_time_probes").doc(SUP_A_EMP).set({
      employeeId: SUP_A_EMP,
      uid: SUP_A_UID,
      probedAt: serverTimestamp(),
    })
  );

  // Unauthenticated read/write denied
  await assertFails(unauthDb.collection("server_time_probes").doc(SUP_A_EMP).get());
  await assertFails(
    unauthDb.collection("server_time_probes").doc(SUP_A_EMP).set({
      employeeId: SUP_A_EMP,
      uid: SUP_A_UID,
      probedAt: serverTimestamp(),
    })
  );

  // Another supervisor cannot get, create, or overwrite SUP_A's probe
  await assertFails(supBDb.collection("server_time_probes").doc(SUP_A_EMP).get());
  await assertFails(
    supBDb.collection("server_time_probes").doc(SUP_A_EMP).set({
      employeeId: SUP_A_EMP,
      uid: SUP_B_UID,
      probedAt: serverTimestamp(),
    })
  );
  await assertFails(
    supBDb.collection("server_time_probes").doc(SUP_A_EMP).set({
      employeeId: SUP_A_EMP,
      uid: SUP_A_UID,
      probedAt: serverTimestamp(),
    })
  );

  // General Admin and Administration Manager are not SUPERVISOR -> denied
  await assertFails(adminDb.collection("server_time_probes").doc(ADMIN_EMP).set({
    employeeId: ADMIN_EMP,
    uid: ADMIN_UID,
    probedAt: serverTimestamp(),
  }));
  await assertFails(mgrADb.collection("server_time_probes").doc(MGR_A_EMP).set({
    employeeId: MGR_A_EMP,
    uid: MGR_A_UID,
    probedAt: serverTimestamp(),
  }));
  await assertFails(adminDb.collection("server_time_probes").doc(SUP_A_EMP).get());

  // Inactive and unapproved supervisors are denied
  await assertFails(inactiveDb.collection("server_time_probes").doc(INACTIVE_EMP).set({
    employeeId: INACTIVE_EMP,
    uid: INACTIVE_UID,
    probedAt: serverTimestamp(),
  }));
  await assertFails(unapprovedDb.collection("server_time_probes").doc(UNAPPROVED_EMP).set({
    employeeId: UNAPPROVED_EMP,
    uid: UNAPPROVED_UID,
    probedAt: serverTimestamp(),
  }));

  // List queries and delete are always denied
  await assertFails(supADb.collection("server_time_probes").get());
  await assertFails(adminDb.collection("server_time_probes").get());
  await assertFails(supADb.collection("server_time_probes").doc(SUP_A_EMP).delete());
  await assertFails(adminDb.collection("server_time_probes").doc(SUP_A_EMP).delete());
});

test("Audit 58: /server_time_probes rejects client timestamps, missing fields, extra fields, and spoofed UID", async () => {
  await seedBaseFixtures();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();

  // 1. Client-supplied static/past timestamp (probedAt != request.time) MUST FAIL
  await assertFails(
    supADb.collection("server_time_probes").doc(SUP_A_EMP).set({
      employeeId: SUP_A_EMP,
      uid: SUP_A_UID,
      probedAt: NOW_MINUS_1S(),
    })
  );

  // 2. Client-supplied future timestamp MUST FAIL
  await assertFails(
    supADb.collection("server_time_probes").doc(SUP_A_EMP).set({
      employeeId: SUP_A_EMP,
      uid: SUP_A_UID,
      probedAt: new Date(Date.now() + 60000),
    })
  );

  // 3. Missing probedAt MUST FAIL
  await assertFails(
    supADb.collection("server_time_probes").doc(SUP_A_EMP).set({
      employeeId: SUP_A_EMP,
      uid: SUP_A_UID,
    })
  );

  // 4. Extra unauthorized field MUST FAIL
  await assertFails(
    supADb.collection("server_time_probes").doc(SUP_A_EMP).set({
      employeeId: SUP_A_EMP,
      uid: SUP_A_UID,
      probedAt: serverTimestamp(),
      spoofedRole: "GENERAL_ADMIN",
    })
  );

  // 5. Spoofed UID on create MUST FAIL
  await assertFails(
    supADb.collection("server_time_probes").doc(SUP_A_EMP).set({
      employeeId: SUP_A_EMP,
      uid: "spoofed_uid",
      probedAt: serverTimestamp(),
    })
  );
});

test("Audit 59: plan_history allow get handles resource == null safely while preserving strict role and administration isolation", async () => {
  await seedBaseFixtures();
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();
  const unapprovedDb = testEnv.authenticatedContext(UNAPPROVED_UID, { email: UNAPPROVED_EMAIL }).firestore();
  const inactiveDb = testEnv.authenticatedContext(INACTIVE_UID, { email: INACTIVE_EMAIL }).firestore();
  const unknownDb = testEnv.authenticatedContext(UNKNOWN_ROLE_UID, { email: UNKNOWN_ROLE_EMAIL }).firestore();

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("plan_history").doc("hist_admin_a_existing").set({
      historyId: "hist_admin_a_existing",
      planId: "plan_a1",
      administrationId: "admin_a",
      action: "PLAN_STATUS_CHANGED",
      performedBy: MGR_A_EMP,
      details: "تغيير حالة خطة إدارة أ",
      createdAt: NOW_MINUS_1S(),
    });
    await db.collection("plan_history").doc("hist_admin_b_existing").set({
      historyId: "hist_admin_b_existing",
      planId: "plan_b1",
      administrationId: "admin_b",
      action: "PLAN_STATUS_CHANGED",
      performedBy: MGR_B_EMP,
      details: "تغيير حالة خطة إدارة ب",
      createdAt: NOW_MINUS_1S(),
    });
  });

  const missingHistoryId = "hist_0123456789abcdef01234567";

  // 1. GENERAL_ADMIN and ADMINISTRATION_MANAGER can get a valid non-existent plan_history doc
  const adminMissingSnap = await assertSucceeds(adminDb.collection("plan_history").doc(missingHistoryId).get());
  if (adminMissingSnap.exists) {
    throw new Error("Expected missing plan_history doc not to exist for GENERAL_ADMIN");
  }
  const mgrMissingSnap = await assertSucceeds(mgrADb.collection("plan_history").doc(missingHistoryId).get());
  if (mgrMissingSnap.exists) {
    throw new Error("Expected missing plan_history doc not to exist for ADMINISTRATION_MANAGER");
  }

  // 2. SUPERVISOR, unauthenticated, unapproved, inactive, and unknown-role accounts are denied on missing doc
  await assertFails(supADb.collection("plan_history").doc(missingHistoryId).get());
  await assertFails(unauthDb.collection("plan_history").doc(missingHistoryId).get());
  await assertFails(unapprovedDb.collection("plan_history").doc(missingHistoryId).get());
  await assertFails(inactiveDb.collection("plan_history").doc(missingHistoryId).get());
  await assertFails(unknownDb.collection("plan_history").doc(missingHistoryId).get());

  // 3. Invalid history ID remains denied even for GENERAL_ADMIN
  await assertFails(adminDb.collection("plan_history").doc("a").get());

  // 4. Existing documents retain strict administration isolation and role restrictions
  await assertFails(mgrADb.collection("plan_history").doc("hist_admin_b_existing").get());
  await assertSucceeds(mgrADb.collection("plan_history").doc("hist_admin_a_existing").get());
  await assertSucceeds(adminDb.collection("plan_history").doc("hist_admin_b_existing").get());
  await assertFails(supADb.collection("plan_history").doc("hist_admin_a_existing").get());
});

test("Audit 60: monthly_plans allow get handles resource == null safely while preserving strict role, administration, and supervisor isolation", async () => {
  await seedBaseFixtures();
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const mgrBDb = testEnv.authenticatedContext(MGR_B_UID, { email: MGR_B_EMAIL }).firestore();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();
  const supBDb = testEnv.authenticatedContext(SUP_B_UID, { email: SUP_B_EMAIL }).firestore();
  const unapprovedDb = testEnv.authenticatedContext(UNAPPROVED_UID, { email: UNAPPROVED_EMAIL }).firestore();
  const inactiveDb = testEnv.authenticatedContext(INACTIVE_UID, { email: INACTIVE_EMAIL }).firestore();
  const unknownDb = testEnv.authenticatedContext(UNKNOWN_ROLE_UID, { email: UNKNOWN_ROLE_EMAIL }).firestore();

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const ts = new Date(Date.now() - 5000);
    await ctx.firestore().collection("monthly_plans").doc("plan_b1").set({
      planId: "plan_b1",
      month: 12,
      year: 2026,
      administrationId: "admin_b",
      supervisorId: SUP_OTHER_EMP,
      status: "APPROVED",
      version: 1,
      createdBy: MGR_B_EMP,
      createdAt: ts,
      updatedAt: ts,
    });
  });

  const missingPlanId = "plan_missing_0123456789";

  // 1. GENERAL_ADMIN and ADMINISTRATION_MANAGER can get a valid non-existent monthly_plans doc
  const adminMissingSnap = await assertSucceeds(adminDb.collection("monthly_plans").doc(missingPlanId).get());
  if (adminMissingSnap.exists) {
    throw new Error("Expected missing monthly_plans doc not to exist for GENERAL_ADMIN");
  }
  const mgrMissingSnap = await assertSucceeds(mgrADb.collection("monthly_plans").doc(missingPlanId).get());
  if (mgrMissingSnap.exists) {
    throw new Error("Expected missing monthly_plans doc not to exist for ADMINISTRATION_MANAGER");
  }

  // 2. SUPERVISOR, unauthenticated, unapproved, inactive, and unknown-role accounts are denied on missing doc
  await assertFails(supADb.collection("monthly_plans").doc(missingPlanId).get());
  await assertFails(unauthDb.collection("monthly_plans").doc(missingPlanId).get());
  await assertFails(unapprovedDb.collection("monthly_plans").doc(missingPlanId).get());
  await assertFails(inactiveDb.collection("monthly_plans").doc(missingPlanId).get());
  await assertFails(unknownDb.collection("monthly_plans").doc(missingPlanId).get());

  // 3. Invalid planId remains denied even for GENERAL_ADMIN and ADMINISTRATION_MANAGER
  await assertFails(adminDb.collection("monthly_plans").doc("a").get());
  await assertFails(mgrADb.collection("monthly_plans").doc("a").get());

  // 4. Existing documents preserve exact canReadSupervisorScopedResource isolation
  await assertSucceeds(adminDb.collection("monthly_plans").doc("plan_a1").get());
  await assertSucceeds(adminDb.collection("monthly_plans").doc("plan_b1").get());
  await assertSucceeds(mgrADb.collection("monthly_plans").doc("plan_a1").get());
  await assertSucceeds(mgrADb.collection("monthly_plans").doc("plan_a2").get());
  await assertFails(mgrADb.collection("monthly_plans").doc("plan_b1").get());
  await assertFails(mgrBDb.collection("monthly_plans").doc("plan_a1").get());
  await assertSucceeds(supADb.collection("monthly_plans").doc("plan_a1").get());
  await assertFails(supADb.collection("monthly_plans").doc("plan_a2").get());
  await assertFails(supADb.collection("monthly_plans").doc("plan_b1").get());
  await assertFails(supBDb.collection("monthly_plans").doc("plan_a1").get());
  await assertFails(unauthDb.collection("monthly_plans").doc("plan_a1").get());
  await assertFails(unapprovedDb.collection("monthly_plans").doc("plan_a1").get());
  await assertFails(inactiveDb.collection("monthly_plans").doc("plan_a1").get());
  await assertFails(unknownDb.collection("monthly_plans").doc("plan_a1").get());
});

test("Audit 61: plan_assignments allow get handles resource == null safely while preserving strict role, administration, and supervisor isolation", async () => {
  await seedBaseFixtures();
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const mgrBDb = testEnv.authenticatedContext(MGR_B_UID, { email: MGR_B_EMAIL }).firestore();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();
  const supBDb = testEnv.authenticatedContext(SUP_B_UID, { email: SUP_B_EMAIL }).firestore();
  const unapprovedDb = testEnv.authenticatedContext(UNAPPROVED_UID, { email: UNAPPROVED_EMAIL }).firestore();
  const inactiveDb = testEnv.authenticatedContext(INACTIVE_UID, { email: INACTIVE_EMAIL }).firestore();
  const unknownDb = testEnv.authenticatedContext(UNKNOWN_ROLE_UID, { email: UNKNOWN_ROLE_EMAIL }).firestore();

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    const ts = new Date(Date.now() - 5000);
    await db.collection("monthly_plans").doc("plan_b1").set({
      planId: "plan_b1",
      month: 12,
      year: 2026,
      administrationId: "admin_b",
      supervisorId: SUP_OTHER_EMP,
      status: "APPROVED",
      version: 1,
      createdBy: MGR_B_EMP,
      createdAt: ts,
      updatedAt: ts,
    });
    await db.collection("plan_assignments").doc("assign_a2").set({
      assignmentId: "assign_a2",
      planId: "plan_a2",
      administrationId: "admin_a",
      supervisorId: SUP_B_EMP,
      schoolId: "school_a1",
      targetDate: Date.now() + 86400000,
      status: "UPCOMING",
      version: 1,
      updatedAt: ts,
    });
    await db.collection("plan_assignments").doc("assign_b1").set({
      assignmentId: "assign_b1",
      planId: "plan_b1",
      administrationId: "admin_b",
      supervisorId: SUP_OTHER_EMP,
      schoolId: "school_b1",
      targetDate: Date.now() + 86400000,
      status: "UPCOMING",
      version: 1,
      updatedAt: ts,
    });
  });

  const missingAssignmentId = "assign_missing_0123456789";

  // 1. GENERAL_ADMIN and ADMINISTRATION_MANAGER can get a valid non-existent plan_assignments doc
  const adminMissingSnap = await assertSucceeds(adminDb.collection("plan_assignments").doc(missingAssignmentId).get());
  if (adminMissingSnap.exists) {
    throw new Error("Expected missing plan_assignments doc not to exist for GENERAL_ADMIN");
  }
  const mgrMissingSnap = await assertSucceeds(mgrADb.collection("plan_assignments").doc(missingAssignmentId).get());
  if (mgrMissingSnap.exists) {
    throw new Error("Expected missing plan_assignments doc not to exist for ADMINISTRATION_MANAGER");
  }

  // 2. SUPERVISOR, unauthenticated, unapproved, inactive, and unknown-role accounts are denied on missing doc
  await assertFails(supADb.collection("plan_assignments").doc(missingAssignmentId).get());
  await assertFails(unauthDb.collection("plan_assignments").doc(missingAssignmentId).get());
  await assertFails(unapprovedDb.collection("plan_assignments").doc(missingAssignmentId).get());
  await assertFails(inactiveDb.collection("plan_assignments").doc(missingAssignmentId).get());
  await assertFails(unknownDb.collection("plan_assignments").doc(missingAssignmentId).get());

  // 3. Invalid assignmentId remains denied even for GENERAL_ADMIN and ADMINISTRATION_MANAGER
  await assertFails(adminDb.collection("plan_assignments").doc("a").get());
  await assertFails(mgrADb.collection("plan_assignments").doc("a").get());

  // 4. Existing documents preserve exact canReadSupervisorScopedResource isolation
  await assertSucceeds(adminDb.collection("plan_assignments").doc("assign_a1").get());
  await assertSucceeds(adminDb.collection("plan_assignments").doc("assign_b1").get());
  await assertSucceeds(mgrADb.collection("plan_assignments").doc("assign_a1").get());
  await assertSucceeds(mgrADb.collection("plan_assignments").doc("assign_a2").get());
  await assertFails(mgrADb.collection("plan_assignments").doc("assign_b1").get());
  await assertFails(mgrBDb.collection("plan_assignments").doc("assign_a1").get());
  await assertSucceeds(supADb.collection("plan_assignments").doc("assign_a1").get());
  await assertFails(supADb.collection("plan_assignments").doc("assign_a2").get());
  await assertFails(supADb.collection("plan_assignments").doc("assign_b1").get());
  await assertFails(supBDb.collection("plan_assignments").doc("assign_a1").get());
  await assertFails(unauthDb.collection("plan_assignments").doc("assign_a1").get());
  await assertFails(unapprovedDb.collection("plan_assignments").doc("assign_a1").get());
  await assertFails(inactiveDb.collection("plan_assignments").doc("assign_a1").get());
  await assertFails(unknownDb.collection("plan_assignments").doc("assign_a1").get());
});

test("Audit 62: Create-plan and create-assignment transactions succeed when pre-reading nonexistent target, history, and lock docs", async () => {
  const crypto = require("node:crypto");
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  const newPlanId = "plan_tx_feb_2027";
  const newPlanHistId = "hist_tx_plan_feb_2027";
  const mpHash = crypto
    .createHash("sha256")
    .update(`admin_a|${SUP_A_EMP}|2027|2`)
    .digest("hex")
    .slice(0, 48);
  const mpLockId = `mplock_${mpHash}`;

  // Mirrors MonthlyPlanRemoteDataSource.createMonthlyPlan transaction flow
  await assertSucceeds(
    mgrADb.runTransaction(async (tx) => {
      const planRef = mgrADb.collection("monthly_plans").doc(newPlanId);
      const histRef = mgrADb.collection("plan_history").doc(newPlanHistId);
      const lockRef = mgrADb.collection("monthly_plan_locks").doc(mpLockId);
      const adminRef = mgrADb.collection("administrations").doc("admin_a");
      const supRef = mgrADb.collection("users").doc(SUP_A_EMP);

      const planSnap = await tx.get(planRef);
      const histSnap = await tx.get(histRef);
      const lockSnap = await tx.get(lockRef);
      const adminSnap = await tx.get(adminRef);
      const supSnap = await tx.get(supRef);

      if (planSnap.exists || histSnap.exists || lockSnap.exists) {
        throw new Error("Expected new plan, history, and lock docs not to exist");
      }
      if (!adminSnap.exists || !supSnap.exists) {
        throw new Error("Expected administration and supervisor fixtures to exist");
      }

      tx.set(planRef, {
        planId: newPlanId,
        month: 2,
        year: 2027,
        administrationId: "admin_a",
        supervisorId: SUP_A_EMP,
        status: "DRAFT",
        version: 1,
        createdBy: MGR_A_EMP,
        createdAt: serverTimestamp(),
        updatedAt: serverTimestamp(),
      });
      tx.set(lockRef, {
        lockId: mpLockId,
        planId: newPlanId,
        administrationId: "admin_a",
        supervisorId: SUP_A_EMP,
        month: 2,
        year: 2027,
        active: true,
        updatedAt: serverTimestamp(),
      });
      tx.set(histRef, {
        historyId: newPlanHistId,
        planId: newPlanId,
        administrationId: "admin_a",
        action: "PLAN_CREATED",
        performedBy: MGR_A_EMP,
        details: "إنشاء خطة شهرية جديدة",
        createdAt: serverTimestamp(),
      });
    })
  );

  // Mirrors PlanAssignmentRemoteDataSource.createAssignment transaction flow
  const newAssignId = "assign_tx_feb_01";
  const newAssignHistId = "hist_tx_assign_feb_01";
  const dayKey = "2027-02-10";
  const targetDateMs = Date.UTC(2027, 1, 10, 12, 0, 0);
  const asHash = crypto
    .createHash("sha256")
    .update(`admin_a|${SUP_A_EMP}|school_a1|${dayKey}`)
    .digest("hex")
    .slice(0, 48);
  const asLockId = `aslock_${asHash}`;

  await assertSucceeds(
    mgrADb.runTransaction(async (tx) => {
      const assignRef = mgrADb.collection("plan_assignments").doc(newAssignId);
      const histRef = mgrADb.collection("plan_history").doc(newAssignHistId);
      const lockRef = mgrADb.collection("plan_assignment_locks").doc(asLockId);
      const adminRef = mgrADb.collection("administrations").doc("admin_a");
      const planRef = mgrADb.collection("monthly_plans").doc(newPlanId);
      const supRef = mgrADb.collection("users").doc(SUP_A_EMP);
      const schoolRef = mgrADb.collection("schools").doc("school_a1");

      const assignSnap = await tx.get(assignRef);
      const histSnap = await tx.get(histRef);
      const lockSnap = await tx.get(lockRef);
      const adminSnap = await tx.get(adminRef);
      const planSnap = await tx.get(planRef);
      const supSnap = await tx.get(supRef);
      const schoolSnap = await tx.get(schoolRef);

      if (assignSnap.exists || histSnap.exists || lockSnap.exists) {
        throw new Error("Expected new assignment, history, and lock docs not to exist");
      }
      if (!adminSnap.exists || !planSnap.exists || !supSnap.exists || !schoolSnap.exists) {
        throw new Error("Expected relational fixtures to exist");
      }

      tx.set(assignRef, {
        assignmentId: newAssignId,
        planId: newPlanId,
        administrationId: "admin_a",
        supervisorId: SUP_A_EMP,
        schoolId: "school_a1",
        targetDate: targetDateMs,
        status: "UPCOMING",
        version: 1,
        updatedAt: serverTimestamp(),
      });
      tx.set(lockRef, {
        lockId: asLockId,
        assignmentId: newAssignId,
        administrationId: "admin_a",
        supervisorId: SUP_A_EMP,
        schoolId: "school_a1",
        dayKey,
        targetDate: targetDateMs,
        active: true,
        updatedAt: serverTimestamp(),
      });
      const psLockId = `pslock:${newPlanId}:school_a1`;
      const psLockRef = mgrADb.collection("plan_school_locks").doc(psLockId);
      tx.set(psLockRef, {
        lockId: psLockId,
        planId: newPlanId,
        schoolId: "school_a1",
        assignmentId: newAssignId,
        administrationId: "admin_a",
        supervisorId: SUP_A_EMP,
        active: true,
        updatedAt: serverTimestamp(),
      });
      tx.set(histRef, {
        historyId: newAssignHistId,
        planId: newPlanId,
        administrationId: "admin_a",
        action: "ASSIGNMENT_CREATED",
        performedBy: MGR_A_EMP,
        details: "إضافة تكليف مدرسة إلى الخطة الشهرية",
        createdAt: serverTimestamp(),
      });
    })
  );
});

test("Audit 63: monthly_plan_locks and plan_assignment_locks read isolation, missing-doc get, invalid payloads, and cross-admin write denials", async () => {
  const crypto = require("node:crypto");
  await seedBaseFixtures();
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const mgrBDb = testEnv.authenticatedContext(MGR_B_UID, { email: MGR_B_EMAIL }).firestore();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();
  const unapprovedDb = testEnv.authenticatedContext(UNAPPROVED_UID, { email: UNAPPROVED_EMAIL }).firestore();
  const inactiveDb = testEnv.authenticatedContext(INACTIVE_UID, { email: INACTIVE_EMAIL }).firestore();
  const unknownDb = testEnv.authenticatedContext(UNKNOWN_ROLE_UID, { email: UNKNOWN_ROLE_EMAIL }).firestore();

  const mpLockA = `mplock_${crypto.createHash("sha256").update(`admin_a|${SUP_A_EMP}|2027|3`).digest("hex").slice(0, 48)}`;
  const mpLockB = `mplock_${crypto.createHash("sha256").update(`admin_b|${SUP_OTHER_EMP}|2027|3`).digest("hex").slice(0, 48)}`;
  const mpLockMissing = `mplock_${"b".repeat(48)}`;
  const asLockA = `aslock_${crypto.createHash("sha256").update(`admin_a|${SUP_A_EMP}|school_a1|2027-03-10`).digest("hex").slice(0, 48)}`;
  const asLockB = `aslock_${crypto.createHash("sha256").update(`admin_b|${SUP_OTHER_EMP}|school_b1|2027-03-10`).digest("hex").slice(0, 48)}`;
  const asLockMissing = `aslock_${"c".repeat(48)}`;

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    const ts = new Date(Date.now() - 5000);
    await db.collection("monthly_plans").doc("plan_a_mar").set({
      planId: "plan_a_mar",
      month: 3,
      year: 2027,
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      status: "DRAFT",
      version: 1,
      createdBy: MGR_A_EMP,
      createdAt: ts,
      updatedAt: ts,
    });
    await db.collection("monthly_plan_locks").doc(mpLockA).set({
      lockId: mpLockA,
      planId: "plan_a_mar",
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      month: 3,
      year: 2027,
      active: true,
      updatedAt: ts,
    });
    await db.collection("monthly_plan_locks").doc(mpLockB).set({
      lockId: mpLockB,
      planId: "plan_b_mar",
      administrationId: "admin_b",
      supervisorId: SUP_OTHER_EMP,
      month: 3,
      year: 2027,
      active: true,
      updatedAt: ts,
    });
    await db.collection("plan_assignment_locks").doc(asLockA).set({
      lockId: asLockA,
      assignmentId: "assign_a_mar",
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      schoolId: "school_a1",
      dayKey: "2027-03-10",
      targetDate: Date.UTC(2027, 2, 10, 12, 0, 0),
      active: true,
      updatedAt: ts,
    });
    await db.collection("plan_assignment_locks").doc(asLockB).set({
      lockId: asLockB,
      assignmentId: "assign_b_mar",
      administrationId: "admin_b",
      supervisorId: SUP_OTHER_EMP,
      schoolId: "school_b1",
      dayKey: "2027-03-10",
      targetDate: Date.UTC(2027, 2, 10, 12, 0, 0),
      active: true,
      updatedAt: ts,
    });
  });

  // 1. Missing lock reads for valid IDs
  await assertSucceeds(adminDb.collection("monthly_plan_locks").doc(mpLockMissing).get());
  await assertSucceeds(mgrADb.collection("monthly_plan_locks").doc(mpLockMissing).get());
  await assertSucceeds(adminDb.collection("plan_assignment_locks").doc(asLockMissing).get());
  await assertSucceeds(mgrADb.collection("plan_assignment_locks").doc(asLockMissing).get());
  // Unauthorized accounts denied on missing lock docs
  await assertFails(unauthDb.collection("monthly_plan_locks").doc(mpLockMissing).get());
  await assertFails(unapprovedDb.collection("monthly_plan_locks").doc(mpLockMissing).get());
  await assertFails(inactiveDb.collection("monthly_plan_locks").doc(mpLockMissing).get());
  await assertFails(unknownDb.collection("monthly_plan_locks").doc(mpLockMissing).get());
  await assertFails(unauthDb.collection("plan_assignment_locks").doc(asLockMissing).get());
  await assertFails(unapprovedDb.collection("plan_assignment_locks").doc(asLockMissing).get());
  await assertFails(inactiveDb.collection("plan_assignment_locks").doc(asLockMissing).get());
  await assertFails(unknownDb.collection("plan_assignment_locks").doc(asLockMissing).get());
  // Malformed lock IDs denied even for GENERAL_ADMIN
  await assertFails(adminDb.collection("monthly_plan_locks").doc("invalid_lock").get());
  await assertFails(adminDb.collection("plan_assignment_locks").doc("invalid_lock").get());

  // 2. Existing lock reads preserve administration isolation
  await assertSucceeds(adminDb.collection("monthly_plan_locks").doc(mpLockA).get());
  await assertSucceeds(adminDb.collection("monthly_plan_locks").doc(mpLockB).get());
  await assertSucceeds(mgrADb.collection("monthly_plan_locks").doc(mpLockA).get());
  await assertFails(mgrADb.collection("monthly_plan_locks").doc(mpLockB).get());
  await assertSucceeds(adminDb.collection("plan_assignment_locks").doc(asLockA).get());
  await assertSucceeds(adminDb.collection("plan_assignment_locks").doc(asLockB).get());
  await assertSucceeds(mgrADb.collection("plan_assignment_locks").doc(asLockA).get());
  await assertFails(mgrADb.collection("plan_assignment_locks").doc(asLockB).get());
  await assertFails(unauthDb.collection("monthly_plan_locks").doc(mpLockA).get());
  await assertFails(unauthDb.collection("plan_assignment_locks").doc(asLockA).get());

  // 3. Cross-admin manager and supervisor writes denied on monthly_plan_locks
  await assertFails(
    mgrBDb.collection("monthly_plan_locks").doc(mpLockA).set({
      lockId: mpLockA,
      planId: "plan_a_mar",
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      month: 3,
      year: 2027,
      active: false,
      updatedAt: serverTimestamp(),
    })
  );
  await assertFails(
    supADb.collection("monthly_plan_locks").doc(mpLockMissing).set({
      lockId: mpLockMissing,
      planId: "plan_a_mar",
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      month: 3,
      year: 2027,
      active: true,
      updatedAt: serverTimestamp(),
    })
  );
  await assertFails(
    supADb.collection("plan_assignment_locks").doc(asLockMissing).set({
      lockId: asLockMissing,
      assignmentId: "assign_a1",
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      schoolId: "school_a1",
      dayKey: "2027-03-11",
      targetDate: Date.UTC(2027, 2, 11, 12, 0, 0),
      active: true,
      updatedAt: serverTimestamp(),
    })
  );

  // 4. Forged release of active monthly_plan_locks while plan is still DRAFT is denied
  await assertFails(
    mgrADb.collection("monthly_plan_locks").doc(mpLockA).set({
      lockId: mpLockA,
      planId: "plan_a_mar",
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      month: 3,
      year: 2027,
      active: false,
      updatedAt: serverTimestamp(),
    })
  );

  // 5. Client-supplied timestamp and extra fields rejected on both lock collections
  await assertFails(
    mgrADb.collection("monthly_plan_locks").doc(mpLockA).set({
      lockId: mpLockA,
      planId: "plan_a_mar",
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      month: 3,
      year: 2027,
      active: true,
      updatedAt: NOW_MINUS_1S(),
    })
  );
  await assertFails(
    mgrADb.collection("monthly_plan_locks").doc(mpLockA).set({
      lockId: mpLockA,
      planId: "plan_a_mar",
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      month: 3,
      year: 2027,
      active: true,
      extraField: "disallowed",
      updatedAt: serverTimestamp(),
    })
  );
  await assertFails(
    mgrADb.collection("plan_assignment_locks").doc(asLockA).set({
      lockId: asLockA,
      assignmentId: "assign_a_mar",
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      schoolId: "school_a1",
      dayKey: "2027-03-10",
      targetDate: Date.UTC(2027, 2, 10, 12, 0, 0),
      active: true,
      updatedAt: NOW_MINUS_1S(),
    })
  );
});

test("Audit 64: Direct visit creation bypassing assignment_visit_locks is denied", async () => {
  await seedBaseFixtures();
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("plan_assignments").doc("assign_open_64").set({
      assignmentId: "assign_open_64",
      planId: "plan_a1",
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      schoolId: "school_a1",
      targetDate: Date.now() + 86400000,
      status: "UPCOMING",
      version: 1,
      updatedAt: NOW_MINUS_1S(),
    });
  });

  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();
  const visitPayload = {
    visitId: "visit_bypass_64",
    uid: SUP_A_UID,
    employeeId: SUP_A_EMP,
    supervisorName: "موجه أول",
    administrationId: "admin_a",
    schoolId: "school_a1",
    schoolName: "مدرسة النيل الابتدائية",
    planId: "plan_a1",
    assignmentId: "assign_open_64",
    visitDate: Date.now(),
    latitude: 30.0444,
    longitude: 31.2357,
    gpsAccuracyMeters: 10.0,
    googleMapsUrl: "https://maps.google.com/?q=30.0444,31.2357",
    notes: "محاولة تجاوز القفل",
    status: "SUBMITTED",
    isExempted: false,
    createdAt: NOW_MINUS_1S(),
  };

  // 1. Direct write to visits without claiming lock in the same atomic batch fails
  await assertFails(supADb.collection("visits").doc("visit_bypass_64").set(visitPayload));

  // 2. Claiming lock alone without creating visits/{visitId} fails
  await assertFails(supADb.collection("assignment_visit_locks").doc("assign_open_64").set({
    assignmentId: "assign_open_64",
    visitId: "visit_bypass_64",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    active: true,
    updatedAt: serverTimestamp(),
  }));

  // 3. Batch with mismatched lock visitId or client-fabricated updatedAt fails
  const badTsBatch = supADb.batch();
  badTsBatch.set(supADb.collection("assignment_visit_locks").doc("assign_open_64"), {
    assignmentId: "assign_open_64",
    visitId: "visit_bypass_64",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    active: true,
    updatedAt: NOW_MINUS_1S(),
  });
  badTsBatch.set(supADb.collection("visits").doc("visit_bypass_64"), visitPayload);
  await assertFails(badTsBatch.commit());
});

test("Audit 65: Two devices racing for the same assignment_visit_locks cannot both succeed", async () => {
  await seedBaseFixtures();
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("plan_assignments").doc("assign_race_65").set({
      assignmentId: "assign_race_65",
      planId: "plan_a1",
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      schoolId: "school_a1",
      targetDate: Date.now() + 86400000,
      status: "UPCOMING",
      version: 1,
      updatedAt: NOW_MINUS_1S(),
    });
  });

  const device1Db = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();
  const device2Db = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();

  const makeAtomicClaim = (db, visitId) => {
    const b = db.batch();
    b.set(db.collection("assignment_visit_locks").doc("assign_race_65"), {
      assignmentId: "assign_race_65",
      visitId,
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      schoolId: "school_a1",
      active: true,
      updatedAt: serverTimestamp(),
    });
    b.set(db.collection("visits").doc(visitId), {
      visitId,
      uid: SUP_A_UID,
      employeeId: SUP_A_EMP,
      supervisorName: "موجه أول",
      administrationId: "admin_a",
      schoolId: "school_a1",
      schoolName: "مدرسة النيل الابتدائية",
      planId: "plan_a1",
      assignmentId: "assign_race_65",
      visitDate: Date.now(),
      latitude: 30.0444,
      longitude: 31.2357,
      gpsAccuracyMeters: 8.0,
      googleMapsUrl: "https://maps.google.com/?q=30.0444,31.2357",
      notes: "زيارة تنافسية",
      status: "SUBMITTED",
      isExempted: false,
      createdAt: NOW_MINUS_1S(),
    });
    return b.commit();
  };

  // Device 1 succeeds first
  await assertSucceeds(makeAtomicClaim(device1Db, "visit_dev_1"));

  // Device 2 cannot overwrite the active lock or create a second active visit
  await assertFails(makeAtomicClaim(device2Db, "visit_dev_2"));

  // Concurrent race on a fresh assignment allows AT MOST ONE winner via runTransaction
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("plan_assignments").doc("assign_race_65b").set({
      assignmentId: "assign_race_65b",
      planId: "plan_a1",
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      schoolId: "school_a1",
      targetDate: Date.now() + 86400000,
      status: "UPCOMING",
      version: 1,
      updatedAt: NOW_MINUS_1S(),
    });
  });

  const makeTxClaim = (db, visitId) => db.runTransaction(async (tx) => {
    const lockRef = db.collection("assignment_visit_locks").doc("assign_race_65b");
    const visitRef = db.collection("visits").doc(visitId);
    const lockSnap = await tx.get(lockRef);
    if (lockSnap.exists) {
      throw new Error("LOCK_HELD");
    }
    tx.set(lockRef, {
      assignmentId: "assign_race_65b",
      visitId,
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      schoolId: "school_a1",
      active: true,
      updatedAt: serverTimestamp(),
    });
    tx.set(visitRef, {
      visitId,
      uid: SUP_A_UID,
      employeeId: SUP_A_EMP,
      supervisorName: "موجه أول",
      administrationId: "admin_a",
      schoolId: "school_a1",
      schoolName: "مدرسة النيل الابتدائية",
      planId: "plan_a1",
      assignmentId: "assign_race_65b",
      visitDate: Date.now(),
      latitude: 30.0444,
      longitude: 31.2357,
      gpsAccuracyMeters: 8.0,
      googleMapsUrl: "https://maps.google.com/?q=30.0444,31.2357",
      notes: "زيارة متزامنة",
      status: "SUBMITTED",
      isExempted: false,
      createdAt: NOW_MINUS_1S(),
    });
  });

  const outcomes = await Promise.allSettled([
    makeTxClaim(device1Db, "visit_tx_1"),
    makeTxClaim(device2Db, "visit_tx_2"),
  ]);
  const fulfilledCount = outcomes.filter((r) => r.status === "fulfilled").length;
  if (fulfilledCount !== 1) {
    throw new Error(`Expected exactly 1 concurrent winner, got ${fulfilledCount}`);
  }
});

test("Audit 66: Unauthorized lock release or fabricated REJECTED status without valid visit_approvals is denied", async () => {
  await seedBaseFixtures();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const mgrBDb = testEnv.authenticatedContext(MGR_B_UID, { email: MGR_B_EMAIL }).firestore();

  // 1. Supervisor cannot set active = false on lock directly or together with forged approval
  await assertFails(supADb.collection("assignment_visit_locks").doc("assign_a1").set({
    assignmentId: "assign_a1",
    visitId: "visit_a1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    active: false,
    updatedAt: serverTimestamp(),
  }));

  const supForgedBatch = supADb.batch();
  supForgedBatch.set(supADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "REJECTED",
    approvedBy: SUP_A_EMP,
    approvedByUid: SUP_A_UID,
    approvedByRole: "SUPERVISOR",
    createdAt: serverTimestamp(),
  });
  supForgedBatch.set(supADb.collection("assignment_visit_locks").doc("assign_a1"), {
    assignmentId: "assign_a1",
    visitId: "visit_a1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    active: false,
    updatedAt: serverTimestamp(),
  });
  await assertFails(supForgedBatch.commit());

  // 2. Cross-administration manager cannot release admin_a lock
  const crossAdminBatch = mgrBDb.batch();
  crossAdminBatch.set(mgrBDb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "REJECTED",
    approvedBy: MGR_B_EMP,
    approvedByUid: MGR_B_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  crossAdminBatch.set(mgrBDb.collection("assignment_visit_locks").doc("assign_a1"), {
    assignmentId: "assign_a1",
    visitId: "visit_a1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    active: false,
    updatedAt: serverTimestamp(),
  });
  await assertFails(crossAdminBatch.commit());

  // 3. Even same-admin manager CANNOT release lock without an atomic visit_approvals REJECTED doc
  await assertFails(mgrADb.collection("assignment_visit_locks").doc("assign_a1").set({
    assignmentId: "assign_a1",
    visitId: "visit_a1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    active: false,
    updatedAt: serverTimestamp(),
  }));

  // 4. Manager cannot delete assignment_visit_locks
  await assertFails(mgrADb.collection("assignment_visit_locks").doc("assign_a1").delete());

  // 5. Manager cannot approve AND release lock simultaneously
  const approvedWithReleaseBatch = mgrADb.batch();
  approvedWithReleaseBatch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  approvedWithReleaseBatch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  approvedWithReleaseBatch.set(mgrADb.collection("assignment_visit_locks").doc("assign_a1"), {
    assignmentId: "assign_a1",
    visitId: "visit_a1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    active: false,
    updatedAt: serverTimestamp(),
  });
  await assertFails(approvedWithReleaseBatch.commit());
});

test("Audit 67: Official REJECTED permits one replacement visit; APPROVED permanently closes assignment", async () => {
  await seedBaseFixtures();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // 1. Authorized manager rejects visit_a1 atomically with lock active = false
  const rejectBatch = mgrADb.batch();
  rejectBatch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "REJECTED",
    notes: "يرجى إعادة التوثيق",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  rejectBatch.set(mgrADb.collection("assignment_visit_locks").doc("assign_a1"), {
    assignmentId: "assign_a1",
    visitId: "visit_a1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    active: false,
    updatedAt: serverTimestamp(),
  });
  await assertSucceeds(rejectBatch.commit());

  // 2. Duplicate decision on visit_a1 is denied
  await assertFails(mgrADb.collection("visit_approvals").doc("visit_a1").set({
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  }));

  // 3. Supervisor cannot re-claim lock using the SAME rejected visitId (visit_a1)
  await assertFails(supADb.collection("assignment_visit_locks").doc("assign_a1").set({
    assignmentId: "assign_a1",
    visitId: "visit_a1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    active: true,
    updatedAt: serverTimestamp(),
  }));

  // 4. Supervisor CAN atomically create replacement visit_a2 and re-claim active lock
  const replacementBatch = supADb.batch();
  replacementBatch.set(supADb.collection("assignment_visit_locks").doc("assign_a1"), {
    assignmentId: "assign_a1",
    visitId: "visit_a2",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    active: true,
    updatedAt: serverTimestamp(),
  });
  replacementBatch.set(supADb.collection("visits").doc("visit_a2"), {
    visitId: "visit_a2",
    uid: SUP_A_UID,
    employeeId: SUP_A_EMP,
    supervisorName: "موجه أول",
    administrationId: "admin_a",
    schoolId: "school_a1",
    schoolName: "مدرسة النيل الابتدائية",
    planId: "plan_a1",
    assignmentId: "assign_a1",
    visitDate: Date.now(),
    latitude: 30.0444,
    longitude: 31.2357,
    gpsAccuracyMeters: 7.5,
    googleMapsUrl: "https://maps.google.com/?q=30.0444,31.2357",
    notes: "زيارة بديلة معتمدة بعد الرفض",
    status: "SUBMITTED",
    isExempted: false,
    createdAt: NOW_MINUS_1S(),
  });
  await assertSucceeds(replacementBatch.commit());

  // 5. Third visit (visit_a3) while visit_a2 is active is denied
  const thirdBatch = supADb.batch();
  thirdBatch.set(supADb.collection("assignment_visit_locks").doc("assign_a1"), {
    assignmentId: "assign_a1",
    visitId: "visit_a3",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    active: true,
    updatedAt: serverTimestamp(),
  });
  thirdBatch.set(supADb.collection("visits").doc("visit_a3"), {
    visitId: "visit_a3",
    uid: SUP_A_UID,
    employeeId: SUP_A_EMP,
    supervisorName: "موجه أول",
    administrationId: "admin_a",
    schoolId: "school_a1",
    schoolName: "مدرسة النيل الابتدائية",
    planId: "plan_a1",
    assignmentId: "assign_a1",
    visitDate: Date.now(),
    latitude: 30.0444,
    longitude: 31.2357,
    gpsAccuracyMeters: 7.5,
    googleMapsUrl: "https://maps.google.com/?q=30.0444,31.2357",
    notes: "زيارة ثالثة غير مسموحة",
    status: "SUBMITTED",
    isExempted: false,
    createdAt: NOW_MINUS_1S(),
  });
  await assertFails(thirdBatch.commit());

  // 6. General admin approves visit_a2 atomically -> closes assignment COMPLETED
  const gAdminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();
  const approveBatch = gAdminDb.batch();
  approveBatch.set(gAdminDb.collection("visit_approvals").doc("visit_a2"), {
    visitId: "visit_a2",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: ADMIN_EMP,
    approvedByUid: ADMIN_UID,
    approvedByRole: "GENERAL_ADMIN",
    createdAt: serverTimestamp(),
  });
  approveBatch.update(gAdminDb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a2",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertSucceeds(approveBatch.commit());

  // 7. After APPROVED/COMPLETED, creating another visit/lock or rejecting visit_a2 is permanently denied
  const postApprovalBatch = supADb.batch();
  postApprovalBatch.set(supADb.collection("assignment_visit_locks").doc("assign_a1"), {
    assignmentId: "assign_a1",
    visitId: "visit_a4",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    active: true,
    updatedAt: serverTimestamp(),
  });
  postApprovalBatch.set(supADb.collection("visits").doc("visit_a4"), {
    visitId: "visit_a4",
    uid: SUP_A_UID,
    employeeId: SUP_A_EMP,
    supervisorName: "موجه أول",
    administrationId: "admin_a",
    schoolId: "school_a1",
    schoolName: "مدرسة النيل الابتدائية",
    planId: "plan_a1",
    assignmentId: "assign_a1",
    visitDate: Date.now(),
    latitude: 30.0444,
    longitude: 31.2357,
    gpsAccuracyMeters: 7.5,
    googleMapsUrl: "https://maps.google.com/?q=30.0444,31.2357",
    notes: "محاولة بعد الاعتماد",
    status: "SUBMITTED",
    isExempted: false,
    createdAt: NOW_MINUS_1S(),
  });
  await assertFails(postApprovalBatch.commit());
});

test("Audit 68: COMPLETED and CANCELLED monthly_plans are strictly immutable for all roles while eligible updates and creation remain intact", async () => {
  await seedBaseFixtures();
  const ts = new Date(Date.now() - 5000);

  const completedSeed = {
    planId: "plan_completed_a1",
    month: 10,
    year: 2026,
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    status: "COMPLETED",
    version: 3,
    adminNotes: "خطة مكتملة أصلية",
    createdBy: MGR_A_EMP,
    createdAt: ts,
    updatedAt: ts,
  };

  const cancelledSeed = {
    planId: "plan_cancelled_a1",
    month: 11,
    year: 2026,
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    status: "CANCELLED",
    version: 2,
    adminNotes: "خطة ملغاة أصلية",
    createdBy: MGR_A_EMP,
    createdAt: ts,
    updatedAt: ts,
  };

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("monthly_plans").doc(completedSeed.planId).set(completedSeed);
    await db.collection("monthly_plans").doc(cancelledSeed.planId).set(cancelledSeed);
  });

  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const mgrBDb = testEnv.authenticatedContext(MGR_B_UID, { email: MGR_B_EMAIL }).firestore();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();
  const unapprovedDb = testEnv.authenticatedContext(UNAPPROVED_UID, { email: UNAPPROVED_EMAIL }).firestore();
  const inactiveDb = testEnv.authenticatedContext(INACTIVE_UID, { email: INACTIVE_EMAIL }).firestore();
  const unknownDb = testEnv.authenticatedContext(UNKNOWN_ROLE_UID, { email: UNKNOWN_ROLE_EMAIL }).firestore();

  const completedAdminRef = adminDb.collection("monthly_plans").doc(completedSeed.planId);
  const completedMgrARef = mgrADb.collection("monthly_plans").doc(completedSeed.planId);
  const cancelledAdminRef = adminDb.collection("monthly_plans").doc(cancelledSeed.planId);
  const cancelledMgrARef = mgrADb.collection("monthly_plans").doc(cancelledSeed.planId);

  // 1 & 2. GENERAL_ADMIN and ADMINISTRATION_MANAGER cannot update metadata/notes on a COMPLETED plan
  await assertFails(completedAdminRef.update({
    adminNotes: "محاولة تعديل ملاحظات من المدير العام",
    version: completedSeed.version + 1,
    updatedAt: serverTimestamp(),
  }));
  await assertFails(completedMgrARef.update({
    adminNotes: "محاولة تعديل ملاحظات من مدير الإدارة",
    version: completedSeed.version + 1,
    updatedAt: serverTimestamp(),
  }));

  // 3. Neither role can revert a COMPLETED plan back to ACTIVE, IN_PROGRESS, APPROVED, or DRAFT
  for (const targetStatus of ["ACTIVE", "IN_PROGRESS", "APPROVED", "DRAFT", "COMPLETED"]) {
    await assertFails(completedAdminRef.update({
      status: targetStatus,
      version: completedSeed.version + 1,
      updatedAt: serverTimestamp(),
    }));
    await assertFails(completedMgrARef.update({
      status: targetStatus,
      version: completedSeed.version + 1,
      updatedAt: serverTimestamp(),
    }));
  }

  // 4. Neither role can update a CANCELLED plan (notes or status transitions)
  await assertFails(cancelledAdminRef.update({
    adminNotes: "محاولة تعديل خطة ملغاة",
    version: cancelledSeed.version + 1,
    updatedAt: serverTimestamp(),
  }));
  await assertFails(cancelledMgrARef.update({
    adminNotes: "محاولة تعديل خطة ملغاة من المدير",
    version: cancelledSeed.version + 1,
    updatedAt: serverTimestamp(),
  }));
  for (const targetStatus of ["ACTIVE", "IN_PROGRESS", "APPROVED", "DRAFT", "COMPLETED", "CANCELLED"]) {
    await assertFails(cancelledAdminRef.update({
      status: targetStatus,
      version: cancelledSeed.version + 1,
      updatedAt: serverTimestamp(),
    }));
    await assertFails(cancelledMgrARef.update({
      status: targetStatus,
      version: cancelledSeed.version + 1,
      updatedAt: serverTimestamp(),
    }));
  }

  // 5. Unauthorized users remain denied on both terminal and non-terminal plans
  for (const db of [unauthDb, mgrBDb, supADb, unapprovedDb, inactiveDb, unknownDb]) {
    await assertFails(db.collection("monthly_plans").doc(completedSeed.planId).update({
      adminNotes: "تعديل غير مصرح",
      version: completedSeed.version + 1,
      updatedAt: serverTimestamp(),
    }));
    await assertFails(db.collection("monthly_plans").doc(cancelledSeed.planId).update({
      adminNotes: "تعديل غير مصرح",
      version: cancelledSeed.version + 1,
      updatedAt: serverTimestamp(),
    }));
    await assertFails(db.collection("monthly_plans").doc("plan_a1").update({
      adminNotes: "تعديل غير مصرح على خطة فعالة",
      version: 2,
      updatedAt: serverTimestamp(),
    }));
  }

  // 8. Cannot bypass restriction by changing status and other fields together, merge set, or full overwrite
  for (const ref of [completedAdminRef, completedMgrARef]) {
    await assertFails(ref.update({
      status: "DRAFT",
      month: 9,
      year: 2027,
      supervisorId: SUP_B_EMP,
      adminNotes: "محاولة التفاف متعددة الحقول",
      version: completedSeed.version + 1,
      updatedAt: serverTimestamp(),
    }));
    await assertFails(ref.set({
      status: "IN_PROGRESS",
      adminNotes: "محاولة التفاف عبر merge",
      version: completedSeed.version + 1,
      updatedAt: serverTimestamp(),
    }, { merge: true }));
    await assertFails(ref.set({
      ...completedSeed,
      status: "DRAFT",
      adminNotes: "محاولة استبدال كامل",
      version: completedSeed.version + 1,
      updatedAt: serverTimestamp(),
    }));
  }
  for (const ref of [cancelledAdminRef, cancelledMgrARef]) {
    await assertFails(ref.update({
      status: "DRAFT",
      month: 8,
      year: 2027,
      supervisorId: SUP_B_EMP,
      adminNotes: "محاولة التفاف متعددة الحقول على ملغاة",
      version: cancelledSeed.version + 1,
      updatedAt: serverTimestamp(),
    }));
    await assertFails(ref.set({
      status: "APPROVED",
      adminNotes: "محاولة التفاف عبر merge على ملغاة",
      version: cancelledSeed.version + 1,
      updatedAt: serverTimestamp(),
    }, { merge: true }));
    await assertFails(ref.set({
      ...cancelledSeed,
      status: "DRAFT",
      adminNotes: "محاولة استبدال كامل على ملغاة",
      version: cancelledSeed.version + 1,
      updatedAt: serverTimestamp(),
    }));
  }

  // 6. Valid updates to eligible non-terminal plans continue to work
  await assertSucceeds(mgrADb.collection("monthly_plans").doc("plan_a1").update({
    status: "IN_PROGRESS",
    adminNotes: "بدء تنفيذ الخطة",
    version: 2,
    updatedAt: serverTimestamp(),
  }));
  await assertSucceeds(adminDb.collection("monthly_plans").doc("plan_a1").update({
    status: "COMPLETED",
    adminNotes: "تم إكمال الخطة",
    version: 3,
    updatedAt: serverTimestamp(),
  }));
  // Immediately after becoming COMPLETED, further updates are denied for both roles
  await assertFails(adminDb.collection("monthly_plans").doc("plan_a1").update({
    status: "IN_PROGRESS",
    version: 4,
    updatedAt: serverTimestamp(),
  }));
  await assertFails(mgrADb.collection("monthly_plans").doc("plan_a1").update({
    adminNotes: "تعديل بعد الإكمال",
    version: 4,
    updatedAt: serverTimestamp(),
  }));

  // Eligible transition to CANCELLED still works, then locks the plan
  await assertSucceeds(mgrADb.collection("monthly_plans").doc("plan_a2").update({
    status: "CANCELLED",
    adminNotes: "إلغاء الخطة",
    version: 2,
    updatedAt: serverTimestamp(),
  }));
  await assertFails(adminDb.collection("monthly_plans").doc("plan_a2").update({
    status: "DRAFT",
    version: 3,
    updatedAt: serverTimestamp(),
  }));

  // 7. Existing plan creation behavior remains protected with atomic monthly_plan_locks claim
  await assertSucceeds(commitMonthlyPlanWithLock(mgrADb, {
    planId: "plan_new_mgr",
    month: 4,
    year: 2027,
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    status: "DRAFT",
    version: 1,
    createdBy: MGR_A_EMP,
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
  }));
  await assertSucceeds(commitMonthlyPlanWithLock(adminDb, {
    planId: "plan_new_admin",
    month: 5,
    year: 2027,
    administrationId: "admin_a",
    supervisorId: SUP_B_EMP,
    status: "DRAFT",
    version: 1,
    createdBy: ADMIN_EMP,
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
  }));
  await assertFails(mgrADb.collection("monthly_plans").doc("plan_bad_ver").set({
    planId: "plan_bad_ver",
    month: 6,
    year: 2027,
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    status: "DRAFT",
    version: 2,
    createdBy: MGR_A_EMP,
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
  }));
  await assertFails(mgrADb.collection("monthly_plans").doc("plan_bad_creator").set({
    planId: "plan_bad_creator",
    month: 6,
    year: 2027,
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    status: "DRAFT",
    version: 1,
    createdBy: ADMIN_EMP,
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
  }));

  // 9. Existing terminal plan documents and their stored IDs remain completely untouched
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    const postCompleted = await db.collection("monthly_plans").doc(completedSeed.planId).get();
    const postCancelled = await db.collection("monthly_plans").doc(cancelledSeed.planId).get();

    for (const [label, snap, expected] of [
      ["COMPLETED", postCompleted, completedSeed],
      ["CANCELLED", postCancelled, cancelledSeed],
    ]) {
      if (!snap.exists || snap.id !== expected.planId) {
        throw new Error(`Expected ${label} plan document ID ${expected.planId} to remain intact`);
      }
      const actual = snap.data();
      for (const field of ["planId", "month", "year", "administrationId", "supervisorId", "status", "version", "adminNotes", "createdBy"]) {
        if (actual[field] !== expected[field]) {
          throw new Error(`Expected ${label} plan field '${field}' to remain ${expected[field]}, got ${actual[field]}`);
        }
      }
    }
  });
});

test("Audit 69: monthly_plans creation allows only DRAFT, PENDING_APPROVAL, and APPROVED for authorized roles", async () => {
  await seedBaseFixtures();
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const mgrBDb = testEnv.authenticatedContext(MGR_B_UID, { email: MGR_B_EMAIL }).firestore();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();
  const unapprovedDb = testEnv.authenticatedContext(UNAPPROVED_UID, { email: UNAPPROVED_EMAIL }).firestore();
  const inactiveDb = testEnv.authenticatedContext(INACTIVE_UID, { email: INACTIVE_EMAIL }).firestore();
  const unknownDb = testEnv.authenticatedContext(UNKNOWN_ROLE_UID, { email: UNKNOWN_ROLE_EMAIL }).firestore();

  const makePlan = (planId, status, createdBy, month = 1) => ({
    planId,
    month,
    year: 2027,
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    status,
    version: 1,
    createdBy,
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
  });

  // Allowed initial statuses succeed for both GENERAL_ADMIN and ADMINISTRATION_MANAGER when claiming monthly_plan_locks atomically
  for (const [idx, status] of ["DRAFT", "PENDING_APPROVAL", "APPROVED"].entries()) {
    await assertSucceeds(
      commitMonthlyPlanWithLock(mgrADb, makePlan(`plan_create_mgr_ok_${idx}`, status, MGR_A_EMP, idx + 1))
    );
    await assertSucceeds(
      commitMonthlyPlanWithLock(adminDb, makePlan(`plan_create_adm_ok_${idx}`, status, ADMIN_EMP, idx + 4))
    );
  }

  // Disallowed operational, terminal, and invalid/unknown statuses fail for both roles
  const disallowedCreateStatuses = [
    "IN_PROGRESS",
    "OVERDUE",
    "COMPLETED",
    "CANCELLED",
    "ACTIVE",
    "UNKNOWN",
    "",
    null,
  ];
  for (const [idx, status] of disallowedCreateStatuses.entries()) {
    await assertFails(
      mgrADb.collection("monthly_plans").doc(`plan_create_mgr_bad_${idx}`).set(
        makePlan(`plan_create_mgr_bad_${idx}`, status, MGR_A_EMP, 7)
      )
    );
    await assertFails(
      adminDb.collection("monthly_plans").doc(`plan_create_adm_bad_${idx}`).set(
        makePlan(`plan_create_adm_bad_${idx}`, status, ADMIN_EMP, 7)
      )
    );
  }

  // Unauthorized callers remain denied for all three allowed initial statuses
  const unauthorizedCallers = [
    ["unauth", unauthDb, MGR_A_EMP],
    ["mgr_b", mgrBDb, MGR_B_EMP],
    ["sup_a", supADb, SUP_A_EMP],
    ["unapproved", unapprovedDb, UNAPPROVED_EMP],
    ["inactive", inactiveDb, INACTIVE_EMP],
    ["unknown", unknownDb, UNKNOWN_ROLE_EMP],
  ];
  for (const [label, db, empId] of unauthorizedCallers) {
    for (const status of ["DRAFT", "PENDING_APPROVAL", "APPROVED"]) {
      const id = `plan_create_unauth_${label}_${status}`;
      await assertFails(
        db.collection("monthly_plans").doc(id).set(makePlan(id, status, empId, 8))
      );
    }
  }
});

test("Audit 70: monthly_plans update allows every exact edge in PLAN_TRANSITIONS including metadata-only self-transitions", async () => {
  await seedBaseFixtures();
  const ts = new Date(Date.now() - 5000);
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  const allowedTransitions = {
    DRAFT: ["DRAFT", "PENDING_APPROVAL", "APPROVED", "CANCELLED"],
    PENDING_APPROVAL: ["PENDING_APPROVAL", "APPROVED", "DRAFT", "CANCELLED"],
    APPROVED: ["APPROVED", "IN_PROGRESS", "COMPLETED", "OVERDUE", "CANCELLED"],
    IN_PROGRESS: ["IN_PROGRESS", "COMPLETED", "OVERDUE", "CANCELLED"],
    OVERDUE: ["OVERDUE", "IN_PROGRESS", "COMPLETED", "CANCELLED"],
  };

  // Seed one doc per (role, from, to) edge plus metadata-only self-update docs
  const cases = [];
  let seq = 0;
  for (const [fromStatus, targets] of Object.entries(allowedTransitions)) {
    for (const toStatus of targets) {
      seq += 1;
      cases.push({
        id: `plan_allow_mgr_${seq}`,
        role: "mgr",
        fromStatus,
        toStatus,
      });
      cases.push({
        id: `plan_allow_adm_${seq}`,
        role: "adm",
        fromStatus,
        toStatus,
      });
    }
  }
  const metaSelfCases = Object.keys(allowedTransitions).map((st, idx) => ({
    id: `plan_meta_self_${idx}`,
    status: st,
  }));

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    for (const c of cases) {
      await db.collection("monthly_plans").doc(c.id).set({
        planId: c.id,
        month: 3,
        year: 2027,
        administrationId: "admin_a",
        supervisorId: SUP_A_EMP,
        status: c.fromStatus,
        version: 1,
        adminNotes: `أصل ${c.fromStatus}`,
        createdBy: MGR_A_EMP,
        createdAt: ts,
        updatedAt: ts,
      });
    }
    for (const m of metaSelfCases) {
      await db.collection("monthly_plans").doc(m.id).set({
        planId: m.id,
        month: 4,
        year: 2027,
        administrationId: "admin_a",
        supervisorId: SUP_A_EMP,
        status: m.status,
        version: 1,
        adminNotes: "ملاحظة قبل التحديث",
        createdBy: MGR_A_EMP,
        createdAt: ts,
        updatedAt: ts,
      });
    }
  });

  // Verify every single allowed edge succeeds for both ADMINISTRATION_MANAGER and GENERAL_ADMIN
  for (const c of cases) {
    const db = c.role === "mgr" ? mgrADb : adminDb;
    await assertSucceeds(
      db.collection("monthly_plans").doc(c.id).update({
        status: c.toStatus,
        adminNotes: `انتقال ${c.fromStatus} -> ${c.toStatus}`,
        version: 2,
        updatedAt: serverTimestamp(),
      })
    );
  }

  // Verify metadata-only self-transitions (status omitted) succeed for all 5 non-terminal statuses
  for (const m of metaSelfCases) {
    await assertSucceeds(
      mgrADb.collection("monthly_plans").doc(m.id).update({
        adminNotes: "تحديث بيانات فقط بدون تغيير الحالة",
        version: 2,
        updatedAt: serverTimestamp(),
      })
    );
    await assertSucceeds(
      adminDb.collection("monthly_plans").doc(m.id).update({
        adminNotes: "تحديث ملاحظات من المدير العام",
        version: 3,
        updatedAt: serverTimestamp(),
      })
    );
  }

  // Verify full legitimate lifecycle chain: DRAFT -> PENDING_APPROVAL -> APPROVED -> IN_PROGRESS -> OVERDUE -> IN_PROGRESS -> COMPLETED (then locked)
  await assertSucceeds(
    commitMonthlyPlanWithLock(mgrADb, {
      planId: "plan_lifecycle_chain",
      month: 6,
      year: 2027,
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      status: "DRAFT",
      version: 1,
      createdBy: MGR_A_EMP,
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    })
  );
  const chainRef = mgrADb.collection("monthly_plans").doc("plan_lifecycle_chain");
  const chainSteps = [
    [2, "PENDING_APPROVAL", mgrADb],
    [3, "APPROVED", adminDb],
    [4, "IN_PROGRESS", mgrADb],
    [5, "OVERDUE", adminDb],
    [6, "IN_PROGRESS", mgrADb],
    [7, "COMPLETED", adminDb],
  ];
  for (const [version, status, db] of chainSteps) {
    await assertSucceeds(
      db.collection("monthly_plans").doc("plan_lifecycle_chain").update({
        status,
        version,
        updatedAt: serverTimestamp(),
      })
    );
  }
  await assertFails(chainRef.update({ status: "IN_PROGRESS", version: 8, updatedAt: serverTimestamp() }));
});

test("Audit 71: monthly_plans update rejects every disallowed non-terminal transition via update, merge set, and full overwrite", async () => {
  await seedBaseFixtures();
  const ts = new Date(Date.now() - 5000);
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  const disallowedTransitions = {
    DRAFT: ["IN_PROGRESS", "OVERDUE", "COMPLETED"],
    PENDING_APPROVAL: ["IN_PROGRESS", "OVERDUE", "COMPLETED"],
    APPROVED: ["DRAFT", "PENDING_APPROVAL"],
    IN_PROGRESS: ["DRAFT", "PENDING_APPROVAL", "APPROVED"],
    OVERDUE: ["DRAFT", "PENDING_APPROVAL", "APPROVED"],
  };

  const seeds = {};
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    for (const fromStatus of Object.keys(disallowedTransitions)) {
      const id = `plan_disallow_${fromStatus}`;
      const doc = {
        planId: id,
        month: 7,
        year: 2027,
        administrationId: "admin_a",
        supervisorId: SUP_A_EMP,
        status: fromStatus,
        version: 2,
        adminNotes: `ثابت ${fromStatus}`,
        createdBy: MGR_A_EMP,
        createdAt: ts,
        updatedAt: ts,
      };
      seeds[id] = doc;
      await db.collection("monthly_plans").doc(id).set(doc);
    }
  });

  for (const [fromStatus, badTargets] of Object.entries(disallowedTransitions)) {
    const id = `plan_disallow_${fromStatus}`;
    const seed = seeds[id];
    for (const badTarget of badTargets) {
      for (const db of [mgrADb, adminDb]) {
        const ref = db.collection("monthly_plans").doc(id);
        await assertFails(ref.update({
          status: badTarget,
          version: seed.version + 1,
          updatedAt: serverTimestamp(),
        }));
        await assertFails(ref.set({
          status: badTarget,
          version: seed.version + 1,
          updatedAt: serverTimestamp(),
        }, { merge: true }));
        await assertFails(ref.set({
          ...seed,
          status: badTarget,
          version: seed.version + 1,
          updatedAt: serverTimestamp(),
        }));
      }
    }
  }

  // Confirm none of the seeded documents or their IDs/timestamps were modified
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    for (const [id, expected] of Object.entries(seeds)) {
      const snap = await db.collection("monthly_plans").doc(id).get();
      if (!snap.exists || snap.id !== expected.planId) {
        throw new Error(`Expected ${id} to remain intact`);
      }
      const actual = snap.data();
      for (const field of ["planId", "month", "year", "administrationId", "supervisorId", "status", "version", "adminNotes", "createdBy"]) {
        if (actual[field] !== expected[field]) {
          throw new Error(`Expected ${id}.${field} to remain ${expected[field]}, got ${actual[field]}`);
        }
      }
      if (actual.createdAt.toMillis() !== expected.createdAt.getTime()) {
        throw new Error(`Expected ${id}.createdAt to remain unchanged`);
      }
      if (actual.updatedAt.toMillis() !== expected.updatedAt.getTime()) {
        throw new Error(`Expected ${id}.updatedAt to remain unchanged`);
      }
    }
  });
});

test("Audit 72: monthly_plans lifecycle security blocks combined bypasses, stale/skipped versions, unknown/missing statuses, and preserves terminal immutability", async () => {
  await seedBaseFixtures();
  const ts = new Date(Date.now() - 5000);
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  const docs = {
    plan_draft_sec: {
      planId: "plan_draft_sec",
      month: 9,
      year: 2027,
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      status: "DRAFT",
      version: 2,
      adminNotes: "مسودة أصلية",
      createdBy: MGR_A_EMP,
      createdAt: ts,
      updatedAt: ts,
    },
    plan_legacy_unknown: {
      planId: "plan_legacy_unknown",
      month: 9,
      year: 2026,
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      status: "LEGACY_OPEN",
      version: 1,
      adminNotes: "حالة غير معروفة",
      createdBy: MGR_A_EMP,
      createdAt: ts,
      updatedAt: ts,
    },
    plan_legacy_active: {
      planId: "plan_legacy_active",
      month: 8,
      year: 2026,
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      status: "ACTIVE",
      version: 1,
      adminNotes: "حالة نشطة قديمة",
      createdBy: MGR_A_EMP,
      createdAt: ts,
      updatedAt: ts,
    },
    plan_missing_status: {
      planId: "plan_missing_status",
      month: 7,
      year: 2026,
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      version: 1,
      adminNotes: "بدون حقل حالة",
      createdBy: MGR_A_EMP,
      createdAt: ts,
      updatedAt: ts,
    },
    plan_term_completed: {
      planId: "plan_term_completed",
      month: 10,
      year: 2026,
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      status: "COMPLETED",
      version: 4,
      adminNotes: "مكتملة نهائيًا",
      createdBy: MGR_A_EMP,
      createdAt: ts,
      updatedAt: ts,
    },
    plan_term_cancelled: {
      planId: "plan_term_cancelled",
      month: 11,
      year: 2026,
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      status: "CANCELLED",
      version: 3,
      adminNotes: "ملغاة نهائيًا",
      createdBy: MGR_A_EMP,
      createdAt: ts,
      updatedAt: ts,
    },
  };

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    for (const [id, data] of Object.entries(docs)) {
      await db.collection("monthly_plans").doc(id).set(data);
    }
  });

  for (const db of [mgrADb, adminDb]) {
    // 1. Combined invalid status + metadata changes in a single request must fail
    await assertFails(db.collection("monthly_plans").doc("plan_draft_sec").update({
      status: "COMPLETED",
      month: 10,
      year: 2027,
      supervisorId: SUP_B_EMP,
      adminNotes: "محاولة التفاف مجمّعة",
      version: 3,
      updatedAt: serverTimestamp(),
    }));
    await assertFails(db.collection("monthly_plans").doc("plan_a1").update({
      status: "DRAFT",
      month: 11,
      adminNotes: "إرجاع معتمد إلى مسودة",
      version: 2,
      updatedAt: serverTimestamp(),
    }));

    // 2. Stale or skipped version increments rejected even on valid transitions
    await assertFails(db.collection("monthly_plans").doc("plan_draft_sec").update({
      status: "PENDING_APPROVAL",
      version: 2, // stale (equal)
      updatedAt: serverTimestamp(),
    }));
    await assertFails(db.collection("monthly_plans").doc("plan_draft_sec").update({
      status: "PENDING_APPROVAL",
      version: 4, // skipped (+2)
      updatedAt: serverTimestamp(),
    }));
    await assertFails(db.collection("monthly_plans").doc("plan_a1").update({
      status: "IN_PROGRESS",
      version: 1, // stale
      updatedAt: serverTimestamp(),
    }));
    await assertFails(db.collection("monthly_plans").doc("plan_a1").update({
      status: "IN_PROGRESS",
      version: 3, // skipped
      updatedAt: serverTimestamp(),
    }));

    // 3. Unknown or missing existing status rejects all updates (metadata, status repair, merge, overwrite)
    for (const legacyId of ["plan_legacy_unknown", "plan_legacy_active", "plan_missing_status"]) {
      const ref = db.collection("monthly_plans").doc(legacyId);
      const seed = docs[legacyId];
      await assertFails(ref.update({
        adminNotes: "تعديل ملاحظة على سجل قديم",
        version: seed.version + 1,
        updatedAt: serverTimestamp(),
      }));
      await assertFails(ref.update({
        status: "DRAFT",
        version: seed.version + 1,
        updatedAt: serverTimestamp(),
      }));
      await assertFails(ref.set({
        status: "DRAFT",
        version: seed.version + 1,
        updatedAt: serverTimestamp(),
      }, { merge: true }));
      await assertFails(ref.set({
        ...seed,
        status: "DRAFT",
        version: seed.version + 1,
        updatedAt: serverTimestamp(),
      }));
    }

    // 4. COMPLETED and CANCELLED remain strictly immutable with new helpers in place
    for (const termId of ["plan_term_completed", "plan_term_cancelled"]) {
      const ref = db.collection("monthly_plans").doc(termId);
      const seed = docs[termId];
      await assertFails(ref.update({
        adminNotes: "تعديل بعد الإغلاق",
        version: seed.version + 1,
        updatedAt: serverTimestamp(),
      }));
      for (const target of ["DRAFT", "PENDING_APPROVAL", "APPROVED", "IN_PROGRESS", "OVERDUE", "COMPLETED", "CANCELLED"]) {
        await assertFails(ref.update({
          status: target,
          version: seed.version + 1,
          updatedAt: serverTimestamp(),
        }));
      }
      await assertFails(ref.set({
        ...seed,
        status: "DRAFT",
        version: seed.version + 1,
        updatedAt: serverTimestamp(),
      }));
    }
  }

  // 5. Verify all protected docs and IDs (including timestamps) remain untouched
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    for (const [id, expected] of Object.entries(docs)) {
      const snap = await db.collection("monthly_plans").doc(id).get();
      if (!snap.exists || snap.id !== expected.planId) {
        throw new Error(`Expected ${id} document ID to remain intact`);
      }
      const actual = snap.data();
      for (const field of ["planId", "month", "year", "administrationId", "supervisorId", "version", "adminNotes", "createdBy"]) {
        if (actual[field] !== expected[field]) {
          throw new Error(`Expected ${id}.${field} to remain ${expected[field]}, got ${actual[field]}`);
        }
      }
      if ("status" in expected) {
        if (actual.status !== expected.status) {
          throw new Error(`Expected ${id}.status to remain ${expected.status}, got ${actual.status}`);
        }
      } else if ("status" in actual) {
        throw new Error(`Expected ${id} to remain without status field, got ${actual.status}`);
      }
      if (actual.createdAt.toMillis() !== expected.createdAt.getTime()) {
        throw new Error(`Expected ${id}.createdAt to remain unchanged`);
      }
      if (actual.updatedAt.toMillis() !== expected.updatedAt.getTime()) {
        throw new Error(`Expected ${id}.updatedAt to remain unchanged`);
      }
    }
  });
});

test("Audit 73: Missing-doc get on visits is denied for all callers while assignment_visit_locks and 2-read 2-write createVisit transaction succeed for owning supervisor", async () => {
  await seedBaseFixtures();
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("plan_assignments").doc("assign_open_73").set({
      assignmentId: "assign_open_73",
      planId: "plan_a1",
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      schoolId: "school_a1",
      targetDate: Date.now() + 86400000,
      status: "UPCOMING",
      version: 1,
      updatedAt: NOW_MINUS_1S(),
    });
  });

  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();
  const supBDb = testEnv.authenticatedContext(SUP_B_UID, { email: SUP_B_EMAIL }).firestore();
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const inactiveDb = testEnv.authenticatedContext(INACTIVE_UID, { email: INACTIVE_EMAIL }).firestore();
  const unapprovedDb = testEnv.authenticatedContext(UNAPPROVED_UID, { email: UNAPPROVED_EMAIL }).firestore();

  // 1. Missing-doc get on visits/{visitId} denied for ALL roles (zero existence-oracle leaks)
  await assertFails(adminDb.collection("visits").doc("vis_0123456789abcdef").get());
  await assertFails(mgrADb.collection("visits").doc("vis_0123456789abcdef").get());
  await assertFails(supADb.collection("visits").doc("vis_0123456789abcdef").get());
  await assertFails(supBDb.collection("visits").doc("vis_0123456789abcdef").get());
  await assertFails(unauthDb.collection("visits").doc("vis_0123456789abcdef").get());
  await assertFails(inactiveDb.collection("visits").doc("vis_0123456789abcdef").get());
  await assertFails(unapprovedDb.collection("visits").doc("vis_0123456789abcdef").get());

  // 2. Missing-doc get on assignment_visit_locks/{assignmentId} allowed ONLY for owning supervisor (or admin/manager)
  const missingLockSnap = await assertSucceeds(
    supADb.collection("assignment_visit_locks").doc("assign_open_73").get()
  );
  if (missingLockSnap.exists) {
    throw new Error("Expected missing lock doc not to exist");
  }
  await assertFails(supBDb.collection("assignment_visit_locks").doc("assign_open_73").get());
  await assertFails(unauthDb.collection("assignment_visit_locks").doc("assign_open_73").get());

  // 3. Exact FirebaseVisitFirestoreGateway.createVisit 2-read + 2-write transaction succeeds without missing visit read
  const visitId = "vis_abcdef0123456789";
  await assertSucceeds(supADb.runTransaction(async (tx) => {
    const visitRef = supADb.collection("visits").doc(visitId);
    const assignRef = supADb.collection("plan_assignments").doc("assign_open_73");
    const lockRef = supADb.collection("assignment_visit_locks").doc("assign_open_73");

    const assignSnap = await tx.get(assignRef);
    const lockSnap = await tx.get(lockRef);
    if (!assignSnap.exists || lockSnap.exists) {
      throw new Error("Unexpected precondition state in tx");
    }

    tx.set(lockRef, {
      assignmentId: "assign_open_73",
      visitId,
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      schoolId: "school_a1",
      active: true,
      updatedAt: serverTimestamp(),
    });
    tx.set(visitRef, {
      visitId,
      uid: SUP_A_UID,
      employeeId: SUP_A_EMP,
      supervisorName: "موجه أول",
      administrationId: "admin_a",
      schoolId: "school_a1",
      schoolName: "مدرسة النيل الابتدائية",
      planId: "plan_a1",
      assignmentId: "assign_open_73",
      visitDate: Date.now(),
      latitude: 30.0444,
      longitude: 31.2357,
      gpsAccuracyMeters: 7.5,
      googleMapsUrl: "https://maps.google.com/?q=30.0444,31.2357",
      notes: "زيارة ميدانية كاملة",
      status: "SUBMITTED",
      isExempted: false,
      createdAt: NOW_MINUS_1S(),
    });
  }));
});

test("Audit 74: Visit isolation, atomic lock protection, approved visit lock immutability, and official rejection replacement path", async () => {
  await seedBaseFixtures();
  const ts = NOW_MINUS_1S();

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("plan_assignments").doc("assign_open_74").set({
      assignmentId: "assign_open_74",
      planId: "plan_a1",
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      schoolId: "school_a1",
      targetDate: Date.now() + 86400000,
      status: "UPCOMING",
      version: 1,
      updatedAt: ts,
    });
    await db.collection("plan_assignments").doc("assign_oob_active_74").set({
      assignmentId: "assign_oob_active_74",
      planId: "plan_a1",
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      schoolId: "school_a1",
      targetDate: Date.now() + 86400000,
      status: "UPCOMING",
      version: 1,
      updatedAt: ts,
    });
    await db.collection("visits").doc("vis_oob_old_74").set({
      visitId: "vis_oob_old_74",
      uid: SUP_A_UID,
      employeeId: SUP_A_EMP,
      supervisorName: "موجه أول",
      administrationId: "admin_a",
      schoolId: "school_a1",
      schoolName: "مدرسة النيل الابتدائية",
      planId: "plan_a1",
      assignmentId: "assign_oob_active_74",
      visitDate: Date.now(),
      latitude: 30.0444,
      longitude: 31.2357,
      gpsAccuracyMeters: 8.0,
      googleMapsUrl: "https://maps.google.com/?q=30.0444,31.2357",
      notes: "زيارة سابقة بقفل لم يُحرر",
      status: "SUBMITTED",
      isExempted: false,
      createdAt: ts,
    });
    await db.collection("visit_approvals").doc("vis_oob_old_74").set({
      visitId: "vis_oob_old_74",
      assignmentId: "assign_oob_active_74",
      planId: "plan_a1",
      schoolId: "school_a1",
      supervisorId: SUP_A_EMP,
      administrationId: "admin_a",
      decision: "REJECTED",
      approvedBy: MGR_A_EMP,
      approvedByUid: MGR_A_UID,
      approvedByRole: "ADMINISTRATION_MANAGER",
      createdAt: ts,
    });
    await db.collection("assignment_visit_locks").doc("assign_oob_active_74").set({
      assignmentId: "assign_oob_active_74",
      visitId: "vis_oob_old_74",
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      schoolId: "school_a1",
      active: true,
      updatedAt: ts,
    });
  });

  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const mgrBDb = testEnv.authenticatedContext(MGR_B_UID, { email: MGR_B_EMAIL }).firestore();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();
  const supBDb = testEnv.authenticatedContext(SUP_B_UID, { email: SUP_B_EMAIL }).firestore();
  const supOtherDb = testEnv.authenticatedContext(SUP_OTHER_UID, { email: SUP_OTHER_EMAIL }).firestore();

  const makeVisitPayload = (visitId, assignmentId, notes = "زيارة ميدانية") => ({
    visitId,
    uid: SUP_A_UID,
    employeeId: SUP_A_EMP,
    supervisorName: "موجه أول",
    administrationId: "admin_a",
    schoolId: "school_a1",
    schoolName: "مدرسة النيل الابتدائية",
    planId: "plan_a1",
    assignmentId,
    visitDate: Date.now(),
    latitude: 30.0444,
    longitude: 31.2357,
    gpsAccuracyMeters: 7.5,
    googleMapsUrl: "https://maps.google.com/?q=30.0444,31.2357",
    notes,
    status: "SUBMITTED",
    isExempted: false,
    createdAt: NOW_MINUS_1S(),
  });

  const makeLockPayload = (visitId, assignmentId, active = true) => ({
    assignmentId,
    visitId,
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    active,
    updatedAt: serverTimestamp(),
  });

  // 1. Missing visit doc read (resource == null) MUST be denied even for active supervisors/managers/admins
  await assertFails(supADb.collection("visits").doc("vis_missing_74").get());
  await assertFails(mgrADb.collection("visits").doc("vis_missing_74").get());
  await assertFails(adminDb.collection("visits").doc("vis_missing_74").get());

  // 2. Supervisor CANNOT read another supervisor's visit (same admin or other admin), get or list
  await assertSucceeds(supADb.collection("visits").doc("visit_a1").get());
  await assertSucceeds(mgrADb.collection("visits").doc("visit_a1").get());
  await assertSucceeds(adminDb.collection("visits").doc("visit_a1").get());
  await assertFails(supBDb.collection("visits").doc("visit_a1").get());
  await assertFails(supOtherDb.collection("visits").doc("visit_a1").get());
  await assertFails(mgrBDb.collection("visits").doc("visit_a1").get());
  await assertFails(
    supBDb.collection("visits")
      .where("administrationId", "==", "admin_a")
      .where("employeeId", "==", SUP_A_EMP)
      .get()
  );
  await assertFails(
    supOtherDb.collection("visits")
      .where("employeeId", "==", SUP_A_EMP)
      .get()
  );

  // 2B. Owning supervisor can read own missing lock; other supervisors CANNOT read missing or existing locks
  const missingOwnLock = await assertSucceeds(
    supADb.collection("assignment_visit_locks").doc("assign_open_74").get()
  );
  if (missingOwnLock.exists) {
    throw new Error("Expected missing own assignment lock not to exist");
  }
  await assertSucceeds(supADb.collection("assignment_visit_locks").doc("assign_a1").get());
  await assertFails(supBDb.collection("assignment_visit_locks").doc("assign_open_74").get());
  await assertFails(supOtherDb.collection("assignment_visit_locks").doc("assign_open_74").get());
  await assertFails(supADb.collection("assignment_visit_locks").doc("assign_nonexistent_74").get());
  await assertFails(supBDb.collection("assignment_visit_locks").doc("assign_a1").get());
  await assertFails(supOtherDb.collection("assignment_visit_locks").doc("assign_a1").get());
  await assertFails(mgrBDb.collection("assignment_visit_locks").doc("assign_a1").get());
  await assertFails(
    supBDb.collection("assignment_visit_locks")
      .where("administrationId", "==", "admin_a")
      .where("supervisorId", "==", SUP_A_EMP)
      .get()
  );
  await assertFails(
    supOtherDb.collection("assignment_visit_locks")
      .where("supervisorId", "==", SUP_A_EMP)
      .get()
  );

  // 3. Authorized visit + lock creation transaction succeeds atomically without reading missing visit doc
  const firstVisitId = "vis_flow_74_v1";
  await assertSucceeds(supADb.runTransaction(async (tx) => {
    const visitRef = supADb.collection("visits").doc(firstVisitId);
    const assignRef = supADb.collection("plan_assignments").doc("assign_open_74");
    const lockRef = supADb.collection("assignment_visit_locks").doc("assign_open_74");
    const aSnap = await tx.get(assignRef);
    const lSnap = await tx.get(lockRef);
    if (!aSnap.exists || lSnap.exists) {
      throw new Error("Unexpected state before initial createVisit tx");
    }
    tx.set(lockRef, makeLockPayload(firstVisitId, "assign_open_74", true));
    tx.set(visitRef, makeVisitPayload(firstVisitId, "assign_open_74"));
  }));

  // 4. Cannot create a second visit while lock is active (normal active lock OR out-of-band REJECTED with active==true)
  const secondVisitId = "vis_flow_74_v2_blocked";
  await assertFails(supADb.runTransaction(async (tx) => {
    const visitRef = supADb.collection("visits").doc(secondVisitId);
    const lockRef = supADb.collection("assignment_visit_locks").doc("assign_open_74");
    await tx.get(lockRef);
    tx.set(lockRef, makeLockPayload(secondVisitId, "assign_open_74", true));
    tx.set(visitRef, makeVisitPayload(secondVisitId, "assign_open_74"));
  }));

  // Creating visit without touching lock also fails
  const soloBatch = supADb.batch();
  soloBatch.set(supADb.collection("visits").doc(secondVisitId), makeVisitPayload(secondVisitId, "assign_open_74"));
  await assertFails(soloBatch.commit());

  // Out-of-band REJECTED approval where lock still has active == true must ALSO fail
  const oobVisitId = "vis_oob_new_74";
  await assertFails(supADb.runTransaction(async (tx) => {
    const visitRef = supADb.collection("visits").doc(oobVisitId);
    const lockRef = supADb.collection("assignment_visit_locks").doc("assign_oob_active_74");
    await tx.get(lockRef);
    tx.set(lockRef, makeLockPayload(oobVisitId, "assign_oob_active_74", true));
    tx.set(visitRef, makeVisitPayload(oobVisitId, "assign_oob_active_74"));
  }));

  // 5. Approved visit lock cannot be bypassed and approved visit cannot be modified or deleted
  // First officially approve visit_a1 on assign_a1 (which has active lock in seedBaseFixtures)
  await assertSucceeds(mgrADb.runTransaction(async (tx) => {
    const assignRef = mgrADb.collection("plan_assignments").doc("assign_a1");
    const appRef = mgrADb.collection("visit_approvals").doc("visit_a1");
    const assignSnap = await tx.get(assignRef);
    const appSnap = await tx.get(appRef);
    if (!assignSnap.exists || appSnap.exists) {
      throw new Error("Unexpected state before approval");
    }
    tx.set(appRef, {
      visitId: "visit_a1",
      assignmentId: "assign_a1",
      planId: "plan_a1",
      schoolId: "school_a1",
      supervisorId: SUP_A_EMP,
      administrationId: "admin_a",
      decision: "APPROVED",
      notes: "اعتماد رسمي للزيارة",
      approvedBy: MGR_A_EMP,
      approvedByUid: MGR_A_UID,
      approvedByRole: "ADMINISTRATION_MANAGER",
      createdAt: serverTimestamp(),
    });
    tx.update(assignRef, {
      status: "COMPLETED",
      completedVisitId: "visit_a1",
      version: 2,
      updatedAt: serverTimestamp(),
    });
  }));

  // Cannot bypass approved visit's lock, cannot release it, cannot overwrite approval, cannot edit/delete approved visit
  await assertFails(supADb.runTransaction(async (tx) => {
    const vRef = supADb.collection("visits").doc("vis_after_approve_74");
    const lRef = supADb.collection("assignment_visit_locks").doc("assign_a1");
    await tx.get(lRef);
    tx.set(lRef, makeLockPayload("vis_after_approve_74", "assign_a1", true));
    tx.set(vRef, makeVisitPayload("vis_after_approve_74", "assign_a1"));
  }));
  await assertFails(mgrADb.collection("assignment_visit_locks").doc("assign_a1").set(
    makeLockPayload("visit_a1", "assign_a1", false)
  ));
  const forgedRejectAfterApprove = mgrADb.batch();
  forgedRejectAfterApprove.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "REJECTED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  forgedRejectAfterApprove.set(
    mgrADb.collection("assignment_visit_locks").doc("assign_a1"),
    makeLockPayload("visit_a1", "assign_a1", false)
  );
  await assertFails(forgedRejectAfterApprove.commit());
  await assertFails(supADb.collection("visits").doc("visit_a1").update({ notes: "محاولة تعديل" }));
  await assertFails(mgrADb.collection("visits").doc("visit_a1").update({ notes: "محاولة تعديل إداري" }));
  await assertFails(adminDb.collection("visits").doc("visit_a1").delete());

  // 6. Official rejection ALONE releases lock and enables replacement path
  // Supervisor self-release or forged rejection fails
  await assertFails(supADb.collection("assignment_visit_locks").doc("assign_open_74").set(
    makeLockPayload(firstVisitId, "assign_open_74", false)
  ));
  const supForgedReject = supADb.batch();
  supForgedReject.set(supADb.collection("visit_approvals").doc(firstVisitId), {
    visitId: firstVisitId,
    assignmentId: "assign_open_74",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "REJECTED",
    approvedBy: SUP_A_EMP,
    approvedByUid: SUP_A_UID,
    approvedByRole: "SUPERVISOR",
    createdAt: serverTimestamp(),
  });
  supForgedReject.set(
    supADb.collection("assignment_visit_locks").doc("assign_open_74"),
    makeLockPayload(firstVisitId, "assign_open_74", false)
  );
  await assertFails(supForgedReject.commit());

  // Cross-admin manager cannot reject/release admin_a visit
  const crossMgrReject = mgrBDb.batch();
  crossMgrReject.set(mgrBDb.collection("visit_approvals").doc(firstVisitId), {
    visitId: firstVisitId,
    assignmentId: "assign_open_74",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "REJECTED",
    approvedBy: MGR_B_EMP,
    approvedByUid: MGR_B_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  crossMgrReject.set(
    mgrBDb.collection("assignment_visit_locks").doc("assign_open_74"),
    makeLockPayload(firstVisitId, "assign_open_74", false)
  );
  await assertFails(crossMgrReject.commit());

  // Official manager rejection atomically writes visit_approvals(REJECTED) + releases lock (active: false)
  await assertSucceeds(mgrADb.runTransaction(async (tx) => {
    const appRef = mgrADb.collection("visit_approvals").doc(firstVisitId);
    const lockRef = mgrADb.collection("assignment_visit_locks").doc("assign_open_74");
    const appSnap = await tx.get(appRef);
    const lockSnap = await tx.get(lockRef);
    if (appSnap.exists || !lockSnap.exists || lockSnap.data().active !== true) {
      throw new Error("Unexpected state before official rejection");
    }
    tx.set(appRef, {
      visitId: firstVisitId,
      assignmentId: "assign_open_74",
      planId: "plan_a1",
      schoolId: "school_a1",
      supervisorId: SUP_A_EMP,
      administrationId: "admin_a",
      decision: "REJECTED",
      notes: "بيانات GPS غير مطابقة - مطلوب إعادة الزيارة",
      approvedBy: MGR_A_EMP,
      approvedByUid: MGR_A_UID,
      approvedByRole: "ADMINISTRATION_MANAGER",
      createdAt: serverTimestamp(),
    });
    tx.set(lockRef, makeLockPayload(firstVisitId, "assign_open_74", false));
  }));

  // Cannot reuse the rejected visitId as the replacement
  await assertFails(supADb.runTransaction(async (tx) => {
    const vRef = supADb.collection("visits").doc(firstVisitId);
    const lRef = supADb.collection("assignment_visit_locks").doc("assign_open_74");
    await tx.get(lRef);
    tx.set(lRef, makeLockPayload(firstVisitId, "assign_open_74", true));
    tx.set(vRef, makeVisitPayload(firstVisitId, "assign_open_74"));
  }));

  // Supervisor can now create one replacement visit with a new visitId
  const replacementVisitId = "vis_flow_74_v2_ok";
  await assertSucceeds(supADb.runTransaction(async (tx) => {
    const visitRef = supADb.collection("visits").doc(replacementVisitId);
    const assignRef = supADb.collection("plan_assignments").doc("assign_open_74");
    const lockRef = supADb.collection("assignment_visit_locks").doc("assign_open_74");
    const appRef = supADb.collection("visit_approvals").doc(firstVisitId);
    const aSnap = await tx.get(assignRef);
    const lSnap = await tx.get(lockRef);
    const appSnap = await tx.get(appRef);
    if (
      !aSnap.exists ||
      !lSnap.exists ||
      lSnap.data().active !== false ||
      !appSnap.exists ||
      appSnap.data().decision !== "REJECTED"
    ) {
      throw new Error("Unexpected state before replacement createVisit tx");
    }
    tx.set(lockRef, makeLockPayload(replacementVisitId, "assign_open_74", true));
    tx.set(visitRef, makeVisitPayload(replacementVisitId, "assign_open_74", "زيارة بديلة بعد الرفض الرسمي"));
  }));

  // And a third visit against the newly active replacement lock is blocked again
  const thirdVisitId = "vis_flow_74_v3_blocked";
  await assertFails(supADb.runTransaction(async (tx) => {
    const visitRef = supADb.collection("visits").doc(thirdVisitId);
    const lockRef = supADb.collection("assignment_visit_locks").doc("assign_open_74");
    await tx.get(lockRef);
    tx.set(lockRef, makeLockPayload(thirdVisitId, "assign_open_74", true));
    tx.set(visitRef, makeVisitPayload(thirdVisitId, "assign_open_74"));
  }));
});

// =========================================================================
// GENERAL_SUPERVISOR ("الموجه العام" - MINYA_AZHARI_ZONE) Comprehensive Rules Audits
// =========================================================================

const crypto = require("node:crypto");

const MINYA_ZONE_ID = "MINYA_AZHARI_ZONE";
const GSUP_UID = "uid_gsup_001";
const GSUP_EMP = "gsup001";
const GSUP_EMAIL = "emp.gsup001@system.internal";

const GSUP_OTHER_UID = "uid_gsup_002";
const GSUP_OTHER_EMP = "gsup002";
const GSUP_OTHER_EMAIL = "emp.gsup002@system.internal";

function hashLockId(prefix, key) {
  return `${prefix}_${crypto.createHash("sha256").update(key).digest("hex").slice(0, 48)}`;
}

async function seedGeneralSupervisorFixtures() {
  await seedBaseFixtures();
  const ts = new Date(Date.now() - 5000);
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    // Active administration c omitted/inactive to test active-only visibility
    await db.collection("administrations").doc("admin_inactive").set({
      administrationId: "admin_inactive",
      name: "إدارة معطلة",
      managerName: "مدير معطل",
      isActive: false,
      createdAt: ts,
      updatedAt: ts,
    });
    // Active INSTITUTE in admin_a alongside existing SCHOOL school_a1
    await db.collection("schools").doc("inst_a1").set({
      schoolId: "inst_a1",
      name: "معهد النور الأزهري بشرق",
      type: "INSTITUTE",
      administrationId: "admin_a",
      address: "شرق المنيا",
      isActive: true,
      createdAt: ts,
      updatedAt: ts,
    });
    // Inactive INSTITUTE in admin_a
    await db.collection("schools").doc("inst_a_inactive").set({
      schoolId: "inst_a_inactive",
      name: "معهد متوقف",
      type: "INSTITUTE",
      administrationId: "admin_a",
      address: "شرق المنيا",
      isActive: false,
      createdAt: ts,
      updatedAt: ts,
    });
    // Active SCHOOL in admin_b alongside existing INSTITUTE school_b1
    await db.collection("schools").doc("school_b_only").set({
      schoolId: "school_b_only",
      name: "مدرسة غرب العامة",
      type: "SCHOOL",
      administrationId: "admin_b",
      address: "غرب المنيا",
      isActive: true,
      createdAt: ts,
      updatedAt: ts,
    });
    // Two active approved GENERAL_SUPERVISOR users in MINYA_AZHARI_ZONE
    await db.collection("users").doc(GSUP_EMP).set({
      employeeId: GSUP_EMP,
      uid: GSUP_UID,
      fullName: "الشيخ مصطفى الموجه العام",
      role: "GENERAL_SUPERVISOR",
      administrationId: MINYA_ZONE_ID,
      internalEmail: GSUP_EMAIL,
      isActive: true,
      isApproved: true,
      createdAt: ts,
    });
    await db.collection("users").doc(GSUP_OTHER_EMP).set({
      employeeId: GSUP_OTHER_EMP,
      uid: GSUP_OTHER_UID,
      fullName: "موجه عام آخر",
      role: "GENERAL_SUPERVISOR",
      administrationId: MINYA_ZONE_ID,
      internalEmail: GSUP_OTHER_EMAIL,
      isActive: true,
      isApproved: true,
      createdAt: ts,
    });
  });
}

test("Audit 75: GENERAL_SUPERVISOR role creation, Zone binding enforcement, and strict user/admin/school write denials", async () => {
  await seedGeneralSupervisorFixtures();

  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const gsupDb = testEnv.authenticatedContext(GSUP_UID, { email: GSUP_UID ? GSUP_EMAIL : "" }).firestore();

  // GENERAL_ADMIN can create a new GENERAL_SUPERVISOR strictly bound to MINYA_AZHARI_ZONE
  await assertSucceeds(adminDb.collection("users").doc("gsup_new_01").set({
    employeeId: "gsup_new_01",
    uid: "uid_gsup_new_01",
    fullName: "موجه عام جديد",
    role: "GENERAL_SUPERVISOR",
    administrationId: MINYA_ZONE_ID,
    internalEmail: "emp.gsup_new_01@system.internal",
    isActive: true,
    isApproved: true,
    createdAt: NOW_MINUS_1S(),
  }));

  // Reject creating GENERAL_SUPERVISOR bound to normal administrationId or ALL
  await assertFails(adminDb.collection("users").doc("gsup_bad_01").set({
    employeeId: "gsup_bad_01",
    uid: "uid_gsup_bad_01",
    fullName: "موجه عام خاطئ",
    role: "GENERAL_SUPERVISOR",
    administrationId: "admin_a",
    internalEmail: "emp.gsup_bad_01@system.internal",
    isActive: true,
    isApproved: true,
    createdAt: NOW_MINUS_1S(),
  }));
  await assertFails(adminDb.collection("users").doc("gsup_bad_02").set({
    employeeId: "gsup_bad_02",
    uid: "uid_gsup_bad_02",
    fullName: "موجه عام شامل",
    role: "GENERAL_SUPERVISOR",
    administrationId: "ALL",
    internalEmail: "emp.gsup_bad_02@system.internal",
    isActive: true,
    isApproved: true,
    createdAt: NOW_MINUS_1S(),
  }));

  // Reject MINYA_AZHARI_ZONE for regular SUPERVISOR, Administration, or School/Institute
  await assertFails(adminDb.collection("users").doc("sup_bad_zone").set({
    employeeId: "sup_bad_zone",
    uid: "uid_sup_bad_zone",
    fullName: "موجه عادي خاطئ",
    role: "SUPERVISOR",
    administrationId: MINYA_ZONE_ID,
    internalEmail: "emp.sup_bad_zone@system.internal",
    isActive: true,
    isApproved: true,
    createdAt: NOW_MINUS_1S(),
  }));
  await assertFails(adminDb.collection("administrations").doc(MINYA_ZONE_ID).set({
    administrationId: MINYA_ZONE_ID,
    name: "منطقة المنيا الأزهرية",
    managerName: "مدير",
    isActive: true,
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  }));
  await assertFails(adminDb.collection("schools").doc("inst_zone_bad").set({
    schoolId: "inst_zone_bad",
    name: "معهد بالمنطقة",
    type: "INSTITUTE",
    administrationId: MINYA_ZONE_ID,
    address: "المنيا",
    isActive: true,
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  }));

  // ADMINISTRATION_MANAGER cannot create users
  await assertFails(mgrADb.collection("users").doc("gsup_by_mgr").set({
    employeeId: "gsup_by_mgr",
    uid: "uid_gsup_by_mgr",
    fullName: "بواسطة مدير",
    role: "GENERAL_SUPERVISOR",
    administrationId: MINYA_ZONE_ID,
    internalEmail: "emp.gsup_by_mgr@system.internal",
    isActive: true,
    isApproved: true,
    createdAt: NOW_MINUS_1S(),
  }));

  // GENERAL_SUPERVISOR reads own profile only, cannot list /users, cannot write users/administrations/schools
  await assertSucceeds(gsupDb.collection("users").doc(GSUP_EMP).get());
  await assertFails(gsupDb.collection("users").doc(SUP_A_EMP).get());
  await assertFails(gsupDb.collection("users").get());
  await assertFails(gsupDb.collection("users").doc(GSUP_EMP).update({ role: "GENERAL_ADMIN" }));
  await assertFails(gsupDb.collection("administrations").doc("admin_new").set({
    administrationId: "admin_new",
    name: "إدارة",
    managerName: "مدير",
    isActive: true,
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  }));
  await assertFails(gsupDb.collection("schools").doc("inst_new_fail").set({
    schoolId: "inst_new_fail",
    name: "معهد",
    type: "INSTITUTE",
    administrationId: "admin_a",
    address: "المنيا",
    isActive: true,
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  }));
});

test("Audit 76: GENERAL_SUPERVISOR can read active administrations and active INSTITUTEs only (no SCHOOLs or inactive docs)", async () => {
  await seedGeneralSupervisorFixtures();
  const gsupDb = testEnv.authenticatedContext(GSUP_UID, { email: GSUP_EMAIL }).firestore();

  // Active administrations succeed; inactive fails
  await assertSucceeds(gsupDb.collection("administrations").doc("admin_a").get());
  await assertSucceeds(gsupDb.collection("administrations").doc("admin_b").get());
  await assertFails(gsupDb.collection("administrations").doc("admin_inactive").get());
  await assertSucceeds(gsupDb.collection("administrations").where("isActive", "==", true).get());
  await assertFails(gsupDb.collection("administrations").get());

  // Active INSTITUTEs succeed; SCHOOLs and inactive INSTITUTEs fail
  await assertSucceeds(gsupDb.collection("schools").doc("inst_a1").get());
  await assertSucceeds(gsupDb.collection("schools").doc("school_b1").get());
  await assertFails(gsupDb.collection("schools").doc("school_a1").get());
  await assertFails(gsupDb.collection("schools").doc("school_b_only").get());
  await assertFails(gsupDb.collection("schools").doc("inst_a_inactive").get());

  await assertSucceeds(
    gsupDb.collection("schools")
      .where("administrationId", "==", "admin_a")
      .where("type", "==", "INSTITUTE")
      .where("isActive", "==", true)
      .get()
  );
  await assertFails(gsupDb.collection("schools").where("administrationId", "==", "admin_a").get());
});

test("Audit 77: GENERAL_SUPERVISOR monthly plans CRUD stays in MINYA_AZHARI_ZONE, blocks self-approval/adminNotes/plan_history read, while GENERAL_ADMIN approves", async () => {
  await seedGeneralSupervisorFixtures();
  const gsupDb = testEnv.authenticatedContext(GSUP_UID, { email: GSUP_EMAIL }).firestore();
  const gsupOtherDb = testEnv.authenticatedContext(GSUP_OTHER_EMP === GSUP_OTHER_EMP ? GSUP_OTHER_UID : "", { email: GSUP_OTHER_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();

  const planId = "plan_zone_2026_09";
  const mpLockId = hashLockId("mplock", `${MINYA_ZONE_ID}|${GSUP_EMP}|2026|9`);

  // Positive atomic Zone plan creation (write-only without empty-doc reads to prevent existence oracle)
  await assertSucceeds(gsupDb.runTransaction(async (tx) => {
    const pRef = gsupDb.collection("monthly_plans").doc(planId);
    const lRef = gsupDb.collection("monthly_plan_locks").doc(mpLockId);
    const hRef = gsupDb.collection("plan_history").doc("hist_zone_create_1");
    tx.set(pRef, {
      planId,
      month: 9,
      year: 2026,
      administrationId: MINYA_ZONE_ID,
      supervisorId: GSUP_EMP,
      status: "DRAFT",
      version: 1,
      createdBy: GSUP_EMP,
      createdAt: NOW_MINUS_1S(),
      updatedAt: NOW_MINUS_1S(),
    });
    tx.set(lRef, {
      lockId: mpLockId,
      planId,
      administrationId: MINYA_ZONE_ID,
      supervisorId: GSUP_EMP,
      month: 9,
      year: 2026,
      active: true,
      updatedAt: serverTimestamp(),
    });
    tx.set(hRef, {
      historyId: "hist_zone_create_1",
      planId,
      administrationId: MINYA_ZONE_ID,
      action: "CREATE_PLAN",
      performedBy: GSUP_EMP,
      details: "إنشاء خطة الموجه العام",
      createdAt: NOW_MINUS_1S(),
    });
  }));

  // GENERAL_SUPERVISOR cannot create plan directly as APPROVED, or include adminNotes, or use normal administrationId
  await assertFails(gsupDb.collection("monthly_plans").doc("plan_zone_bad_app").set({
    planId: "plan_zone_bad_app",
    month: 10,
    year: 2026,
    administrationId: MINYA_ZONE_ID,
    supervisorId: GSUP_EMP,
    status: "APPROVED",
    version: 1,
    createdBy: GSUP_EMP,
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  }));
  await assertFails(gsupDb.collection("monthly_plans").doc("plan_zone_bad_notes").set({
    planId: "plan_zone_bad_notes",
    month: 10,
    year: 2026,
    administrationId: MINYA_ZONE_ID,
    supervisorId: GSUP_EMP,
    status: "DRAFT",
    version: 1,
    adminNotes: "ملاحظة مرفوضة",
    createdBy: GSUP_EMP,
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  }));
  await assertFails(gsupDb.collection("monthly_plans").doc("plan_zone_bad_adm").set({
    planId: "plan_zone_bad_adm",
    month: 10,
    year: 2026,
    administrationId: "admin_a",
    supervisorId: GSUP_EMP,
    status: "DRAFT",
    version: 1,
    createdBy: GSUP_EMP,
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  }));

  // Update DRAFT -> PENDING_APPROVAL succeeds; self-approving to APPROVED fails
  await assertSucceeds(gsupDb.collection("monthly_plans").doc(planId).update({
    status: "PENDING_APPROVAL",
    version: 2,
    updatedAt: NOW_MINUS_1S(),
  }));
  await assertFails(gsupDb.collection("monthly_plans").doc(planId).update({
    status: "APPROVED",
    version: 3,
    updatedAt: NOW_MINUS_1S(),
  }));

  // Another GENERAL_SUPERVISOR and ADMINISTRATION_MANAGER cannot read or mutate this Zone plan
  await assertFails(gsupOtherDb.collection("monthly_plans").doc(planId).get());
  await assertFails(mgrADb.collection("monthly_plans").doc(planId).get());

  // GENERAL_SUPERVISOR cannot read/list existing plan_history docs
  await assertFails(gsupDb.collection("plan_history").doc("hist_zone_create_1").get());
  await assertFails(gsupDb.collection("plan_history").get());

  // GENERAL_ADMIN reads plan + history and approves Zone plan
  await assertSucceeds(adminDb.collection("monthly_plans").doc(planId).get());
  await assertSucceeds(adminDb.collection("plan_history").doc("hist_zone_create_1").get());
  await assertSucceeds(adminDb.collection("monthly_plans").doc(planId).update({
    status: "APPROVED",
    adminNotes: "تمت مراجعة خطة الموجه العام واعتمادها",
    version: 3,
    updatedAt: NOW_MINUS_1S(),
  }));

  // Once APPROVED, GENERAL_SUPERVISOR cannot update the plan
  await assertFails(gsupDb.collection("monthly_plans").doc(planId).update({
    month: 11,
    version: 4,
    updatedAt: NOW_MINUS_1S(),
  }));
});

test("Audit 78: GENERAL_SUPERVISOR cross-admin INSTITUTE assignments keep original administrationId, reject SCHOOLs/Zone-adminId, and lock after approval", async () => {
  await seedGeneralSupervisorFixtures();
  const gsupDb = testEnv.authenticatedContext(GSUP_UID, { email: GSUP_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();

  const planId = "plan_zone_asg_01";
  const mpLockId = hashLockId("mplock", `${MINYA_ZONE_ID}|${GSUP_EMP}|2026|10`);
  const targetA = Date.UTC(2026, 9, 10, 12, 0, 0);
  const targetB = Date.UTC(2026, 9, 12, 12, 0, 0);

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("monthly_plans").doc(planId).set({
      planId,
      month: 10,
      year: 2026,
      administrationId: MINYA_ZONE_ID,
      supervisorId: GSUP_EMP,
      status: "PENDING_APPROVAL",
      version: 1,
      createdBy: GSUP_EMP,
      createdAt: NOW_MINUS_1S(),
      updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("monthly_plan_locks").doc(mpLockId).set({
      lockId: mpLockId,
      planId,
      administrationId: MINYA_ZONE_ID,
      supervisorId: GSUP_EMP,
      month: 10,
      year: 2026,
      active: true,
      updatedAt: NOW_MINUS_1S(),
    });
  });

  // Positive atomic assignment creation for admin_a institute (inst_a1) + both locks + history (no empty-doc reads)
  const asgAId = "asg_zone_a1";
  const lockAId = hashLockId("aslock", `admin_a|${GSUP_EMP}|inst_a1|2026-10-10`);
  const psLockAId = `pslock:${planId}:inst_a1`;
  await assertSucceeds(gsupDb.runTransaction(async (tx) => {
    const aRef = gsupDb.collection("plan_assignments").doc(asgAId);
    const lRef = gsupDb.collection("plan_assignment_locks").doc(lockAId);
    const psRef = gsupDb.collection("plan_school_locks").doc(psLockAId);
    const hRef = gsupDb.collection("plan_history").doc("hist_asg_zone_a1");
    tx.set(aRef, {
      assignmentId: asgAId,
      planId,
      administrationId: "admin_a",
      supervisorId: GSUP_EMP,
      schoolId: "inst_a1",
      targetDate: targetA,
      status: "UPCOMING",
      version: 1,
      updatedAt: NOW_MINUS_1S(),
    });
    tx.set(lRef, {
      lockId: lockAId,
      assignmentId: asgAId,
      administrationId: "admin_a",
      supervisorId: GSUP_EMP,
      schoolId: "inst_a1",
      dayKey: "2026-10-10",
      targetDate: targetA,
      active: true,
      updatedAt: serverTimestamp(),
    });
    tx.set(psRef, {
      lockId: psLockAId,
      planId,
      schoolId: "inst_a1",
      assignmentId: asgAId,
      administrationId: "admin_a",
      supervisorId: GSUP_EMP,
      active: true,
      updatedAt: serverTimestamp(),
    });
    tx.set(hRef, {
      historyId: "hist_asg_zone_a1",
      planId,
      administrationId: MINYA_ZONE_ID,
      action: "CREATE_ASSIGNMENT",
      performedBy: GSUP_EMP,
      details: "تكليف معهد النور بشرق",
      createdAt: NOW_MINUS_1S(),
    });
  }));

  // Positive atomic assignment creation for admin_b institute (school_b1) under same Zone plan
  const asgBId = "asg_zone_b1";
  const lockBId = hashLockId("aslock", `admin_b|${GSUP_EMP}|school_b1|2026-10-12`);
  const psLockBId = `pslock:${planId}:school_b1`;
  await assertSucceeds(gsupDb.runTransaction(async (tx) => {
    const aRef = gsupDb.collection("plan_assignments").doc(asgBId);
    const lRef = gsupDb.collection("plan_assignment_locks").doc(lockBId);
    const psRef = gsupDb.collection("plan_school_locks").doc(psLockBId);
    tx.set(aRef, {
      assignmentId: asgBId,
      planId,
      administrationId: "admin_b",
      supervisorId: GSUP_EMP,
      schoolId: "school_b1",
      targetDate: targetB,
      status: "UPCOMING",
      version: 1,
      updatedAt: NOW_MINUS_1S(),
    });
    tx.set(lRef, {
      lockId: lockBId,
      assignmentId: asgBId,
      administrationId: "admin_b",
      supervisorId: GSUP_EMP,
      schoolId: "school_b1",
      dayKey: "2026-10-12",
      targetDate: targetB,
      active: true,
      updatedAt: serverTimestamp(),
    });
    tx.set(psRef, {
      lockId: psLockBId,
      planId,
      schoolId: "school_b1",
      assignmentId: asgBId,
      administrationId: "admin_b",
      supervisorId: GSUP_EMP,
      active: true,
      updatedAt: serverTimestamp(),
    });
  }));

  // Reject creating Zone assignment for SCHOOL, inactive INSTITUTE, MINYA_AZHARI_ZONE as adminId, or COMPLETED
  await assertFails(gsupDb.collection("plan_assignments").doc("asg_fail_school").set({
    assignmentId: "asg_fail_school",
    planId,
    administrationId: "admin_a",
    supervisorId: GSUP_EMP,
    schoolId: "school_a1",
    targetDate: targetA,
    status: "UPCOMING",
    version: 1,
    updatedAt: NOW_MINUS_1S(),
  }));
  await assertFails(gsupDb.collection("plan_assignments").doc("asg_fail_inactive").set({
    assignmentId: "asg_fail_inactive",
    planId,
    administrationId: "admin_a",
    supervisorId: GSUP_EMP,
    schoolId: "inst_a_inactive",
    targetDate: targetA,
    status: "UPCOMING",
    version: 1,
    updatedAt: NOW_MINUS_1S(),
  }));
  await assertFails(gsupDb.collection("plan_assignments").doc("asg_fail_zone_id").set({
    assignmentId: "asg_fail_zone_id",
    planId,
    administrationId: MINYA_ZONE_ID,
    supervisorId: GSUP_EMP,
    schoolId: "inst_a1",
    targetDate: targetA,
    status: "UPCOMING",
    version: 1,
    updatedAt: NOW_MINUS_1S(),
  }));
  await assertFails(gsupDb.collection("plan_assignments").doc("asg_fail_completed").set({
    assignmentId: "asg_fail_completed",
    planId,
    administrationId: "admin_a",
    supervisorId: GSUP_EMP,
    schoolId: "inst_a1",
    targetDate: targetA,
    status: "COMPLETED",
    version: 1,
    updatedAt: NOW_MINUS_1S(),
  }));

  // ADMINISTRATION_MANAGER cannot create or directly modify Zone assignment details
  await assertFails(mgrADb.collection("plan_assignments").doc("asg_mgr_create_zone").set({
    assignmentId: "asg_mgr_create_zone",
    planId,
    administrationId: "admin_a",
    supervisorId: GSUP_EMP,
    schoolId: "inst_a1",
    targetDate: targetA,
    status: "UPCOMING",
    version: 1,
    updatedAt: NOW_MINUS_1S(),
  }));
  await assertFails(mgrADb.collection("plan_assignments").doc(asgAId).update({
    targetDate: targetA + 86400000,
    version: 2,
    updatedAt: NOW_MINUS_1S(),
  }));

  // GENERAL_ADMIN approves plan -> GENERAL_SUPERVISOR can no longer add/update assignments
  await assertSucceeds(adminDb.collection("monthly_plans").doc(planId).update({
    status: "APPROVED",
    version: 2,
    updatedAt: NOW_MINUS_1S(),
  }));
  await assertFails(gsupDb.collection("plan_assignments").doc(asgAId).update({
    targetDate: targetA + 86400000,
    version: 2,
    updatedAt: NOW_MINUS_1S(),
  }));
});

test("Audit 79 & 80: GENERAL_SUPERVISOR cross-admin visits, locks, server_time_probes, and manager/GA approval + rejection replacement", async () => {
  await seedGeneralSupervisorFixtures();
  const gsupDb = testEnv.authenticatedContext(GSUP_UID, { email: GSUP_EMAIL }).firestore();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const mgrBDb = testEnv.authenticatedContext(MGR_B_UID, { email: MGR_B_EMAIL }).firestore();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();

  const planId = "plan_zone_vis_01";
  const targetA = Date.UTC(2026, 10, 10, 12, 0, 0);
  const targetB = Date.UTC(2026, 10, 12, 12, 0, 0);

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("monthly_plans").doc(planId).set({
      planId,
      month: 11,
      year: 2026,
      administrationId: MINYA_ZONE_ID,
      supervisorId: GSUP_EMP,
      status: "APPROVED",
      version: 1,
      createdBy: GSUP_EMP,
      createdAt: NOW_MINUS_1S(),
      updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("plan_assignments").doc("asg_zv_a").set({
      assignmentId: "asg_zv_a",
      planId,
      administrationId: "admin_a",
      supervisorId: GSUP_EMP,
      schoolId: "inst_a1",
      targetDate: targetA,
      status: "DUE_TODAY",
      version: 1,
      updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("plan_assignments").doc("asg_zv_b").set({
      assignmentId: "asg_zv_b",
      planId,
      administrationId: "admin_b",
      supervisorId: GSUP_EMP,
      schoolId: "school_b1",
      targetDate: targetB,
      status: "DUE_TODAY",
      version: 1,
      updatedAt: NOW_MINUS_1S(),
    });
  });

  // 1. server_time_probes works for GENERAL_SUPERVISOR
  await assertSucceeds(gsupDb.collection("server_time_probes").doc(GSUP_EMP).set({
    employeeId: GSUP_EMP,
    uid: GSUP_UID,
    probedAt: serverTimestamp(),
  }));

  const makeZoneVisit = (visitId, asgId, adminId, schoolId, schoolName) => ({
    visitId,
    uid: GSUP_UID,
    employeeId: GSUP_EMP,
    supervisorName: "الشيخ مصطفى الموجه العام",
    administrationId: adminId,
    schoolId,
    schoolName,
    planId,
    assignmentId: asgId,
    visitDate: Date.now() - 2000,
    latitude: 28.109,
    longitude: 30.75,
    gpsAccuracyMeters: 7.5,
    googleMapsUrl: "https://www.google.com/maps/search/?api=1&query=28.109,30.75",
    notes: "زيارة ميدانية للمعهد",
    status: "SUBMITTED",
    isExempted: false,
    createdAt: NOW_MINUS_1S(),
  });

  const makeZoneVisitLock = (visitId, asgId, adminId, schoolId, active) => ({
    assignmentId: asgId,
    visitId,
    administrationId: adminId,
    supervisorId: GSUP_EMP,
    schoolId,
    active,
    updatedAt: serverTimestamp(),
  });

  // 2. Submit visit for admin_a institute (inst_a1)
  await assertSucceeds(gsupDb.runTransaction(async (tx) => {
    const vRef = gsupDb.collection("visits").doc("vis_zv_a1");
    const lRef = gsupDb.collection("assignment_visit_locks").doc("asg_zv_a");
    await tx.get(lRef);
    tx.set(lRef, makeZoneVisitLock("vis_zv_a1", "asg_zv_a", "admin_a", "inst_a1", true));
    tx.set(vRef, makeZoneVisit("vis_zv_a1", "asg_zv_a", "admin_a", "inst_a1", "معهد النور الأزهري بشرق"));
  }));

  // 3. Submit visit for admin_b institute (school_b1)
  await assertSucceeds(gsupDb.runTransaction(async (tx) => {
    const vRef = gsupDb.collection("visits").doc("vis_zv_b1");
    const lRef = gsupDb.collection("assignment_visit_locks").doc("asg_zv_b");
    await tx.get(lRef);
    tx.set(lRef, makeZoneVisitLock("vis_zv_b1", "asg_zv_b", "admin_b", "school_b1", true));
    tx.set(vRef, makeZoneVisit("vis_zv_b1", "asg_zv_b", "admin_b", "school_b1", "معهد الفتح الأزهري"));
  }));

  // 4. Reject visit claiming MINYA_AZHARI_ZONE as administrationId
  await assertFails(gsupDb.runTransaction(async (tx) => {
    const vRef = gsupDb.collection("visits").doc("vis_zv_bad_zone");
    const lRef = gsupDb.collection("assignment_visit_locks").doc("asg_zv_b");
    await tx.get(lRef);
    tx.set(lRef, makeZoneVisitLock("vis_zv_bad_zone", "asg_zv_b", MINYA_ZONE_ID, "school_b1", true));
    tx.set(vRef, makeZoneVisit("vis_zv_bad_zone", "asg_zv_b", MINYA_ZONE_ID, "school_b1", "معهد الفتح"));
  }));

  // Regular supervisor in admin_a cannot read GENERAL_SUPERVISOR visit in admin_a
  await assertFails(supADb.collection("visits").doc("vis_zv_a1").get());

  // 5. GENERAL_SUPERVISOR cannot approve/reject own visit
  await assertFails(gsupDb.runTransaction(async (tx) => {
    const appRef = gsupDb.collection("visit_approvals").doc("vis_zv_a1");
    const asgRef = gsupDb.collection("plan_assignments").doc("asg_zv_a");
    await tx.get(appRef);
    await tx.get(asgRef);
    tx.set(appRef, {
      visitId: "vis_zv_a1",
      assignmentId: "asg_zv_a",
      planId,
      schoolId: "inst_a1",
      supervisorId: GSUP_EMP,
      administrationId: "admin_a",
      decision: "APPROVED",
      approvedBy: GSUP_EMP,
      approvedByUid: GSUP_UID,
      approvedByRole: "GENERAL_SUPERVISOR",
      createdAt: serverTimestamp(),
    });
    tx.update(asgRef, {
      status: "COMPLETED",
      completedVisitId: "vis_zv_a1",
      version: 2,
      updatedAt: NOW_MINUS_1S(),
    });
  }));

  // 6. Cross-admin manager (mgrB) cannot approve admin_a's Zone visit
  await assertFails(mgrBDb.runTransaction(async (tx) => {
    const appRef = mgrBDb.collection("visit_approvals").doc("vis_zv_a1");
    const asgRef = mgrBDb.collection("plan_assignments").doc("asg_zv_a");
    await tx.get(appRef);
    await tx.get(asgRef);
    tx.set(appRef, {
      visitId: "vis_zv_a1",
      assignmentId: "asg_zv_a",
      planId,
      schoolId: "inst_a1",
      supervisorId: GSUP_EMP,
      administrationId: "admin_a",
      decision: "APPROVED",
      approvedBy: MGR_B_EMP,
      approvedByUid: MGR_B_UID,
      approvedByRole: "ADMINISTRATION_MANAGER",
      createdAt: serverTimestamp(),
    });
    tx.update(asgRef, {
      status: "COMPLETED",
      completedVisitId: "vis_zv_a1",
      version: 2,
      updatedAt: NOW_MINUS_1S(),
    });
  }));

  // 7. Administration Manager of admin_a CAN approve Zone visit in admin_a -> assignment COMPLETED
  await assertSucceeds(mgrADb.runTransaction(async (tx) => {
    const appRef = mgrADb.collection("visit_approvals").doc("vis_zv_a1");
    const asgRef = mgrADb.collection("plan_assignments").doc("asg_zv_a");
    await tx.get(appRef);
    await tx.get(asgRef);
    tx.set(appRef, {
      visitId: "vis_zv_a1",
      assignmentId: "asg_zv_a",
      planId,
      schoolId: "inst_a1",
      supervisorId: GSUP_EMP,
      administrationId: "admin_a",
      decision: "APPROVED",
      notes: "اعتماد مدير إدارة شرق لزيارة الموجه العام",
      approvedBy: MGR_A_EMP,
      approvedByUid: MGR_A_UID,
      approvedByRole: "ADMINISTRATION_MANAGER",
      createdAt: serverTimestamp(),
    });
    tx.update(asgRef, {
      status: "COMPLETED",
      completedVisitId: "vis_zv_a1",
      version: 2,
      updatedAt: NOW_MINUS_1S(),
    });
  }));

  // 8. Administration Manager of admin_b rejects admin_b's Zone visit -> lock released -> GENERAL_SUPERVISOR submits replacement -> GENERAL_ADMIN approves
  await assertSucceeds(mgrBDb.runTransaction(async (tx) => {
    const appRef = mgrBDb.collection("visit_approvals").doc("vis_zv_b1");
    const lockRef = mgrBDb.collection("assignment_visit_locks").doc("asg_zv_b");
    await tx.get(appRef);
    await tx.get(lockRef);
    tx.set(appRef, {
      visitId: "vis_zv_b1",
      assignmentId: "asg_zv_b",
      planId,
      schoolId: "school_b1",
      supervisorId: GSUP_EMP,
      administrationId: "admin_b",
      decision: "REJECTED",
      notes: "يرجى إعادة التوثيق",
      approvedBy: MGR_B_EMP,
      approvedByUid: MGR_B_UID,
      approvedByRole: "ADMINISTRATION_MANAGER",
      createdAt: serverTimestamp(),
    });
    tx.set(lockRef, makeZoneVisitLock("vis_zv_b1", "asg_zv_b", "admin_b", "school_b1", false));
  }));

  await assertSucceeds(gsupDb.runTransaction(async (tx) => {
    const vRef = gsupDb.collection("visits").doc("vis_zv_b2");
    const lRef = gsupDb.collection("assignment_visit_locks").doc("asg_zv_b");
    await tx.get(lRef);
    tx.set(lRef, makeZoneVisitLock("vis_zv_b2", "asg_zv_b", "admin_b", "school_b1", true));
    tx.set(vRef, makeZoneVisit("vis_zv_b2", "asg_zv_b", "admin_b", "school_b1", "معهد الفتح الأزهري"));
  }));

  await assertSucceeds(adminDb.runTransaction(async (tx) => {
    const appRef = adminDb.collection("visit_approvals").doc("vis_zv_b2");
    const asgRef = adminDb.collection("plan_assignments").doc("asg_zv_b");
    await tx.get(appRef);
    await tx.get(asgRef);
    tx.set(appRef, {
      visitId: "vis_zv_b2",
      assignmentId: "asg_zv_b",
      planId,
      schoolId: "school_b1",
      supervisorId: GSUP_EMP,
      administrationId: "admin_b",
      decision: "APPROVED",
      notes: "اعتماد المدير العام",
      approvedBy: ADMIN_EMP,
      approvedByUid: ADMIN_UID,
      approvedByRole: "GENERAL_ADMIN",
      createdAt: serverTimestamp(),
    });
    tx.update(asgRef, {
      status: "COMPLETED",
      completedVisitId: "vis_zv_b2",
      version: 2,
      updatedAt: NOW_MINUS_1S(),
    });
  }));
});

test("Audit 81: Existing roles regression check — regular SUPERVISOR still cannot read other admins or edit monthly plans", async () => {
  await seedGeneralSupervisorFixtures();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();

  await assertSucceeds(supADb.collection("schools").doc("school_a1").get());
  await assertSucceeds(supADb.collection("schools").doc("inst_a1").get());
  await assertFails(supADb.collection("schools").doc("school_b1").get());
  await assertFails(supADb.collection("administrations").doc("admin_b").get());
  await assertFails(supADb.collection("monthly_plans").doc("plan_sup_a_denied").set({
    planId: "plan_sup_a_denied",
    month: 11,
    year: 2026,
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    status: "DRAFT",
    version: 1,
    createdBy: SUP_A_EMP,
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  }));
});

test("Audit 82 (Fix 1): GENERAL_SUPERVISOR cannot probe document existence (resource == null) on plans, assignments, history, or locks", async () => {
  await seedGeneralSupervisorFixtures();
  const gsupDb = testEnv.authenticatedContext(GSUP_UID, { email: GSUP_EMAIL }).firestore();
  const gsupOtherDb = testEnv.authenticatedContext(GSUP_OTHER_UID, { email: GSUP_OTHER_EMAIL }).firestore();

  const ownPlanId = "plan_oracle_own";
  const mpLockId = hashLockId("mplock", `${MINYA_ZONE_ID}|${GSUP_EMP}|2027|1`);
  const asLockId = hashLockId("aslock", `admin_a|${GSUP_EMP}|inst_a1|2027-01-10`);
  const psLockId = `pslock:${ownPlanId}:inst_a1`;
  const missingMpLock = hashLockId("mplock", `${MINYA_ZONE_ID}|${GSUP_OTHER_EMP}|2027|1`);
  const missingAsLock = hashLockId("aslock", `admin_a|${GSUP_OTHER_EMP}|inst_a1|2027-01-15`);

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("monthly_plans").doc(ownPlanId).set({
      planId: ownPlanId,
      month: 1,
      year: 2027,
      administrationId: MINYA_ZONE_ID,
      supervisorId: GSUP_EMP,
      status: "DRAFT",
      version: 1,
      createdBy: GSUP_EMP,
      createdAt: NOW_MINUS_1S(),
      updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("plan_assignments").doc("asg_oracle_own").set({
      assignmentId: "asg_oracle_own",
      planId: ownPlanId,
      administrationId: "admin_a",
      supervisorId: GSUP_EMP,
      schoolId: "inst_a1",
      targetDate: Date.UTC(2027, 0, 10, 12, 0, 0),
      status: "UPCOMING",
      version: 1,
      updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("monthly_plan_locks").doc(mpLockId).set({
      lockId: mpLockId,
      planId: ownPlanId,
      administrationId: MINYA_ZONE_ID,
      supervisorId: GSUP_EMP,
      month: 1,
      year: 2027,
      active: true,
      updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("plan_assignment_locks").doc(asLockId).set({
      lockId: asLockId,
      assignmentId: "asg_oracle_own",
      administrationId: "admin_a",
      supervisorId: GSUP_EMP,
      schoolId: "inst_a1",
      dayKey: "2027-01-10",
      targetDate: Date.UTC(2027, 0, 10, 12, 0, 0),
      active: true,
      updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("plan_school_locks").doc(psLockId).set({
      lockId: psLockId,
      planId: ownPlanId,
      schoolId: "inst_a1",
      assignmentId: "asg_oracle_own",
      administrationId: "admin_a",
      supervisorId: GSUP_EMP,
      active: true,
      updatedAt: NOW_MINUS_1S(),
    });
  });

  // Authorized own existing documents succeed
  await assertSucceeds(gsupDb.collection("monthly_plans").doc(ownPlanId).get());
  await assertSucceeds(gsupDb.collection("plan_assignments").doc("asg_oracle_own").get());
  await assertSucceeds(gsupDb.collection("monthly_plan_locks").doc(mpLockId).get());
  await assertSucceeds(gsupDb.collection("plan_assignment_locks").doc(asLockId).get());
  await assertSucceeds(gsupDb.collection("plan_school_locks").doc(psLockId).get());

  // Missing docs (resource == null) are DENIED to GENERAL_SUPERVISOR across all 6 collections
  await assertFails(gsupDb.collection("monthly_plans").doc("plan_missing_probe").get());
  await assertFails(gsupDb.collection("plan_assignments").doc("asg_missing_probe").get());
  await assertFails(gsupDb.collection("plan_history").doc("hist_missing_probe").get());
  await assertFails(gsupDb.collection("monthly_plan_locks").doc(missingMpLock).get());
  await assertFails(gsupDb.collection("plan_assignment_locks").doc(missingAsLock).get());
  await assertFails(gsupDb.collection("plan_school_locks").doc(`pslock:${ownPlanId}:school_b1`).get());

  // Unowned existing docs are identically DENIED (cannot distinguish missing vs unauthorized)
  await assertFails(gsupOtherDb.collection("monthly_plans").doc(ownPlanId).get());
  await assertFails(gsupOtherDb.collection("plan_assignments").doc("asg_oracle_own").get());
  await assertFails(gsupOtherDb.collection("monthly_plan_locks").doc(mpLockId).get());
  await assertFails(gsupOtherDb.collection("plan_assignment_locks").doc(asLockId).get());
  await assertFails(gsupOtherDb.collection("plan_school_locks").doc(psLockId).get());
});

test("Audit 83 (Fix 2): schools.type is strictly immutable on existing docs for both GENERAL_ADMIN and ADMINISTRATION_MANAGER", async () => {
  await seedGeneralSupervisorFixtures();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // Changing SCHOOL -> INSTITUTE fails for both roles
  await assertFails(adminDb.collection("schools").doc("school_a1").update({
    type: "INSTITUTE",
    updatedAt: serverTimestamp(),
  }));
  await assertFails(mgrADb.collection("schools").doc("school_a1").update({
    type: "INSTITUTE",
    updatedAt: serverTimestamp(),
  }));

  // Changing INSTITUTE -> SCHOOL fails for both roles
  await assertFails(adminDb.collection("schools").doc("inst_a1").update({
    type: "SCHOOL",
    updatedAt: serverTimestamp(),
  }));
  await assertFails(mgrADb.collection("schools").doc("inst_a1").update({
    type: "SCHOOL",
    updatedAt: serverTimestamp(),
  }));

  // Legitimate non-type metadata update still succeeds
  await assertSucceeds(mgrADb.collection("schools").doc("inst_a1").update({
    name: "معهد النور الأزهري بشرق المحدث",
    updatedAt: serverTimestamp(),
  }));
  await assertSucceeds(adminDb.collection("schools").doc("school_a1").update({
    isActive: false,
    updatedAt: serverTimestamp(),
  }));
});

test("Audit 84 (Fix 3): plan_school_locks blocks duplicate institute in same MonthlyPlan even on different dates or after EXEMPTED", async () => {
  await seedGeneralSupervisorFixtures();
  const gsupDb = testEnv.authenticatedContext(GSUP_UID, { email: GSUP_EMAIL }).firestore();

  const planId = "plan_zone_dup_01";
  const plan2Id = "plan_zone_dup_02";
  const mpLockId = hashLockId("mplock", `${MINYA_ZONE_ID}|${GSUP_EMP}|2027|3`);
  const mpLock2Id = hashLockId("mplock", `${MINYA_ZONE_ID}|${GSUP_EMP}|2027|4`);
  const d1 = Date.UTC(2027, 2, 5, 12, 0, 0);
  const d2 = Date.UTC(2027, 2, 20, 12, 0, 0);
  const psLockId = `pslock:${planId}:inst_a1`;
  const psLock2Id = `pslock:${plan2Id}:inst_a1`;
  const psLockB = `pslock:${planId}:school_b1`;
  const asLock1 = hashLockId("aslock", `admin_a|${GSUP_EMP}|inst_a1|2027-03-05`);
  const asLock2 = hashLockId("aslock", `admin_a|${GSUP_EMP}|inst_a1|2027-03-20`);
  const asLockB = hashLockId("aslock", `admin_b|${GSUP_EMP}|school_b1|2027-03-20`);

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("monthly_plans").doc(planId).set({
      planId, month: 3, year: 2027, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      status: "DRAFT", version: 1, createdBy: GSUP_EMP, createdAt: NOW_MINUS_1S(), updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("monthly_plan_locks").doc(mpLockId).set({
      lockId: mpLockId, planId, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      month: 3, year: 2027, active: true, updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("monthly_plans").doc(plan2Id).set({
      planId: plan2Id, month: 4, year: 2027, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      status: "DRAFT", version: 1, createdBy: GSUP_EMP, createdAt: NOW_MINUS_1S(), updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("monthly_plan_locks").doc(mpLock2Id).set({
      lockId: mpLock2Id, planId: plan2Id, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      month: 4, year: 2027, active: true, updatedAt: NOW_MINUS_1S(),
    });
  });

  // First assignment for inst_a1 on Mar 5 succeeds
  const b1 = gsupDb.batch();
  b1.set(gsupDb.collection("plan_assignments").doc("asg_dup_1"), {
    assignmentId: "asg_dup_1", planId, administrationId: "admin_a", supervisorId: GSUP_EMP,
    schoolId: "inst_a1", targetDate: d1, status: "UPCOMING", version: 1, updatedAt: NOW_MINUS_1S(),
  });
  b1.set(gsupDb.collection("plan_assignment_locks").doc(asLock1), {
    lockId: asLock1, assignmentId: "asg_dup_1", administrationId: "admin_a", supervisorId: GSUP_EMP,
    schoolId: "inst_a1", dayKey: "2027-03-05", targetDate: d1, active: true, updatedAt: serverTimestamp(),
  });
  b1.set(gsupDb.collection("plan_school_locks").doc(psLockId), {
    lockId: psLockId, planId, schoolId: "inst_a1", assignmentId: "asg_dup_1",
    administrationId: "admin_a", supervisorId: GSUP_EMP, active: true, updatedAt: serverTimestamp(),
  });
  await assertSucceeds(b1.commit());

  // Duplicate inst_a1 in SAME plan on DIFFERENT date (Mar 20) MUST fail
  const bDup = gsupDb.batch();
  bDup.set(gsupDb.collection("plan_assignments").doc("asg_dup_2"), {
    assignmentId: "asg_dup_2", planId, administrationId: "admin_a", supervisorId: GSUP_EMP,
    schoolId: "inst_a1", targetDate: d2, status: "UPCOMING", version: 1, updatedAt: NOW_MINUS_1S(),
  });
  bDup.set(gsupDb.collection("plan_assignment_locks").doc(asLock2), {
    lockId: asLock2, assignmentId: "asg_dup_2", administrationId: "admin_a", supervisorId: GSUP_EMP,
    schoolId: "inst_a1", dayKey: "2027-03-20", targetDate: d2, active: true, updatedAt: serverTimestamp(),
  });
  bDup.set(gsupDb.collection("plan_school_locks").doc(psLockId), {
    lockId: psLockId, planId, schoolId: "inst_a1", assignmentId: "asg_dup_2",
    administrationId: "admin_a", supervisorId: GSUP_EMP, active: true, updatedAt: serverTimestamp(),
  });
  await assertFails(bDup.commit());

  // Different institute (school_b1) in admin_b on Mar 20 succeeds
  const bOther = gsupDb.batch();
  bOther.set(gsupDb.collection("plan_assignments").doc("asg_other_inst"), {
    assignmentId: "asg_other_inst", planId, administrationId: "admin_b", supervisorId: GSUP_EMP,
    schoolId: "school_b1", targetDate: d2, status: "UPCOMING", version: 1, updatedAt: NOW_MINUS_1S(),
  });
  bOther.set(gsupDb.collection("plan_assignment_locks").doc(asLockB), {
    lockId: asLockB, assignmentId: "asg_other_inst", administrationId: "admin_b", supervisorId: GSUP_EMP,
    schoolId: "school_b1", dayKey: "2027-03-20", targetDate: d2, active: true, updatedAt: serverTimestamp(),
  });
  bOther.set(gsupDb.collection("plan_school_locks").doc(psLockB), {
    lockId: psLockB, planId, schoolId: "school_b1", assignmentId: "asg_other_inst",
    administrationId: "admin_b", supervisorId: GSUP_EMP, active: true, updatedAt: serverTimestamp(),
  });
  await assertSucceeds(bOther.commit());

  // Exempting asg_dup_1 while attempting to deactivate plan_school_locks MUST fail
  const bBadExempt = gsupDb.batch();
  bBadExempt.update(gsupDb.collection("plan_assignments").doc("asg_dup_1"), {
    status: "EXEMPTED", version: 2, updatedAt: NOW_MINUS_1S(),
  });
  bBadExempt.set(gsupDb.collection("plan_assignment_locks").doc(asLock1), {
    lockId: asLock1, assignmentId: "asg_dup_1", administrationId: "admin_a", supervisorId: GSUP_EMP,
    schoolId: "inst_a1", dayKey: "2027-03-05", targetDate: d1, active: false, updatedAt: serverTimestamp(),
  });
  bBadExempt.set(gsupDb.collection("plan_school_locks").doc(psLockId), {
    lockId: psLockId, planId, schoolId: "inst_a1", assignmentId: "asg_dup_1",
    administrationId: "admin_a", supervisorId: GSUP_EMP, active: false, updatedAt: serverTimestamp(),
  });
  await assertFails(bBadExempt.commit());

  // Exempting asg_dup_1 releases ONLY asLock1; plan_school_locks remains active
  const bExempt = gsupDb.batch();
  bExempt.update(gsupDb.collection("plan_assignments").doc("asg_dup_1"), {
    status: "EXEMPTED", version: 2, updatedAt: NOW_MINUS_1S(),
  });
  bExempt.set(gsupDb.collection("plan_assignment_locks").doc(asLock1), {
    lockId: asLock1, assignmentId: "asg_dup_1", administrationId: "admin_a", supervisorId: GSUP_EMP,
    schoolId: "inst_a1", dayKey: "2027-03-05", targetDate: d1, active: false, updatedAt: serverTimestamp(),
  });
  await assertSucceeds(bExempt.commit());

  // Same-plan replacement for inst_a1 on Mar 20 MUST STILL fail
  const bReplaceSamePlan = gsupDb.batch();
  bReplaceSamePlan.set(gsupDb.collection("plan_assignments").doc("asg_dup_replace"), {
    assignmentId: "asg_dup_replace", planId, administrationId: "admin_a", supervisorId: GSUP_EMP,
    schoolId: "inst_a1", targetDate: d2, status: "UPCOMING", version: 1, updatedAt: NOW_MINUS_1S(),
  });
  bReplaceSamePlan.set(gsupDb.collection("plan_assignment_locks").doc(asLock2), {
    lockId: asLock2, assignmentId: "asg_dup_replace", administrationId: "admin_a", supervisorId: GSUP_EMP,
    schoolId: "inst_a1", dayKey: "2027-03-20", targetDate: d2, active: true, updatedAt: serverTimestamp(),
  });
  bReplaceSamePlan.set(gsupDb.collection("plan_school_locks").doc(psLockId), {
    lockId: psLockId, planId, schoolId: "inst_a1", assignmentId: "asg_dup_replace",
    administrationId: "admin_a", supervisorId: GSUP_EMP, active: true, updatedAt: serverTimestamp(),
  });
  await assertFails(bReplaceSamePlan.commit());

  // Different-plan replacement for inst_a1 on Mar 5 CAN reclaim the released asLock1
  const bReplaceOtherPlan = gsupDb.batch();
  bReplaceOtherPlan.set(gsupDb.collection("plan_assignments").doc("asg_dup_replace_other_plan"), {
    assignmentId: "asg_dup_replace_other_plan", planId: plan2Id, administrationId: "admin_a", supervisorId: GSUP_EMP,
    schoolId: "inst_a1", targetDate: d1, status: "UPCOMING", version: 1, updatedAt: NOW_MINUS_1S(),
  });
  bReplaceOtherPlan.set(gsupDb.collection("plan_assignment_locks").doc(asLock1), {
    lockId: asLock1, assignmentId: "asg_dup_replace_other_plan", administrationId: "admin_a", supervisorId: GSUP_EMP,
    schoolId: "inst_a1", dayKey: "2027-03-05", targetDate: d1, active: true, updatedAt: serverTimestamp(),
  });
  bReplaceOtherPlan.set(gsupDb.collection("plan_school_locks").doc(psLock2Id), {
    lockId: psLock2Id, planId: plan2Id, schoolId: "inst_a1", assignmentId: "asg_dup_replace_other_plan",
    administrationId: "admin_a", supervisorId: GSUP_EMP, active: true, updatedAt: serverTimestamp(),
  });
  await assertSucceeds(bReplaceOtherPlan.commit());
});

test("Audit 85 (Fix 4): Atomic Zone plan + multi-admin assignments creation commits together and rolls back completely on failure", async () => {
  await seedGeneralSupervisorFixtures();
  const gsupDb = testEnv.authenticatedContext(GSUP_UID, { email: GSUP_EMAIL }).firestore();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();

  const planFailId = "plan_zone_atomic_fail";
  const mpLockFail = hashLockId("mplock", `${MINYA_ZONE_ID}|${GSUP_EMP}|2027|4`);
  const d1 = Date.UTC(2027, 3, 5, 12, 0, 0);
  const d2 = Date.UTC(2027, 3, 8, 12, 0, 0);

  // Atomic tx with one valid INSTITUTE + one invalid SCHOOL MUST fail and leave ZERO partial plan
  await assertFails(gsupDb.runTransaction(async (tx) => {
    tx.set(gsupDb.collection("monthly_plans").doc(planFailId), {
      planId: planFailId, month: 4, year: 2027, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      status: "DRAFT", version: 1, createdBy: GSUP_EMP, createdAt: NOW_MINUS_1S(), updatedAt: NOW_MINUS_1S(),
    });
    tx.set(gsupDb.collection("monthly_plan_locks").doc(mpLockFail), {
      lockId: mpLockFail, planId: planFailId, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      month: 4, year: 2027, active: true, updatedAt: serverTimestamp(),
    });
    tx.set(gsupDb.collection("plan_history").doc("hist_atomic_fail"), {
      historyId: "hist_atomic_fail", planId: planFailId, administrationId: MINYA_ZONE_ID,
      action: "CREATE_PLAN", performedBy: GSUP_EMP, details: "إنشاء ذري فاشل", createdAt: NOW_MINUS_1S(),
    });
    tx.set(gsupDb.collection("plan_assignments").doc("asg_af_1"), {
      assignmentId: "asg_af_1", planId: planFailId, administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a1", targetDate: d1, status: "UPCOMING", version: 1, updatedAt: NOW_MINUS_1S(),
    });
    tx.set(gsupDb.collection("plan_assignment_locks").doc(hashLockId("aslock", `admin_a|${GSUP_EMP}|inst_a1|2027-04-05`)), {
      lockId: hashLockId("aslock", `admin_a|${GSUP_EMP}|inst_a1|2027-04-05`), assignmentId: "asg_af_1",
      administrationId: "admin_a", supervisorId: GSUP_EMP, schoolId: "inst_a1", dayKey: "2027-04-05",
      targetDate: d1, active: true, updatedAt: serverTimestamp(),
    });
    tx.set(gsupDb.collection("plan_school_locks").doc(`pslock:${planFailId}:inst_a1`), {
      lockId: `pslock:${planFailId}:inst_a1`, planId: planFailId, schoolId: "inst_a1",
      assignmentId: "asg_af_1", administrationId: "admin_a", supervisorId: GSUP_EMP, active: true, updatedAt: serverTimestamp(),
    });
    // Invalid SCHOOL
    tx.set(gsupDb.collection("plan_assignments").doc("asg_af_2"), {
      assignmentId: "asg_af_2", planId: planFailId, administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "school_a1", targetDate: d2, status: "UPCOMING", version: 1, updatedAt: NOW_MINUS_1S(),
    });
    tx.set(gsupDb.collection("plan_assignment_locks").doc(hashLockId("aslock", `admin_a|${GSUP_EMP}|school_a1|2027-04-08`)), {
      lockId: hashLockId("aslock", `admin_a|${GSUP_EMP}|school_a1|2027-04-08`), assignmentId: "asg_af_2",
      administrationId: "admin_a", supervisorId: GSUP_EMP, schoolId: "school_a1", dayKey: "2027-04-08",
      targetDate: d2, active: true, updatedAt: serverTimestamp(),
    });
    tx.set(gsupDb.collection("plan_school_locks").doc(`pslock:${planFailId}:school_a1`), {
      lockId: `pslock:${planFailId}:school_a1`, planId: planFailId, schoolId: "school_a1",
      assignmentId: "asg_af_2", administrationId: "admin_a", supervisorId: GSUP_EMP, active: true, updatedAt: serverTimestamp(),
    });
  }));

  const failPlanSnap = await adminDb.collection("monthly_plans").doc(planFailId).get();
  if (failPlanSnap.exists) {
    throw new Error("Partial Zone plan leaked after atomic transaction failure!");
  }

  // Valid atomic multi-admin Zone plan succeeds in a single commit
  const planOkId = "plan_zone_atomic_ok";
  const mpLockOk = hashLockId("mplock", `${MINYA_ZONE_ID}|${GSUP_EMP}|2027|4`);
  await assertSucceeds(gsupDb.runTransaction(async (tx) => {
    tx.set(gsupDb.collection("monthly_plans").doc(planOkId), {
      planId: planOkId, month: 4, year: 2027, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      status: "DRAFT", version: 1, createdBy: GSUP_EMP, createdAt: NOW_MINUS_1S(), updatedAt: NOW_MINUS_1S(),
    });
    tx.set(gsupDb.collection("monthly_plan_locks").doc(mpLockOk), {
      lockId: mpLockOk, planId: planOkId, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      month: 4, year: 2027, active: true, updatedAt: serverTimestamp(),
    });
    tx.set(gsupDb.collection("plan_history").doc("hist_atomic_ok"), {
      historyId: "hist_atomic_ok", planId: planOkId, administrationId: MINYA_ZONE_ID,
      action: "CREATE_PLAN", performedBy: GSUP_EMP, details: "إنشاء ذري كامل", createdAt: NOW_MINUS_1S(),
    });
    tx.set(gsupDb.collection("plan_assignments").doc("asg_ao_1"), {
      assignmentId: "asg_ao_1", planId: planOkId, administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a1", targetDate: d1, status: "UPCOMING", version: 1, updatedAt: NOW_MINUS_1S(),
    });
    tx.set(gsupDb.collection("plan_assignment_locks").doc(hashLockId("aslock", `admin_a|${GSUP_EMP}|inst_a1|2027-04-05`)), {
      lockId: hashLockId("aslock", `admin_a|${GSUP_EMP}|inst_a1|2027-04-05`), assignmentId: "asg_ao_1",
      administrationId: "admin_a", supervisorId: GSUP_EMP, schoolId: "inst_a1", dayKey: "2027-04-05",
      targetDate: d1, active: true, updatedAt: serverTimestamp(),
    });
    tx.set(gsupDb.collection("plan_school_locks").doc(`pslock:${planOkId}:inst_a1`), {
      lockId: `pslock:${planOkId}:inst_a1`, planId: planOkId, schoolId: "inst_a1",
      assignmentId: "asg_ao_1", administrationId: "admin_a", supervisorId: GSUP_EMP, active: true, updatedAt: serverTimestamp(),
    });
    tx.set(gsupDb.collection("plan_assignments").doc("asg_ao_2"), {
      assignmentId: "asg_ao_2", planId: planOkId, administrationId: "admin_b", supervisorId: GSUP_EMP,
      schoolId: "school_b1", targetDate: d2, status: "UPCOMING", version: 1, updatedAt: NOW_MINUS_1S(),
    });
    tx.set(gsupDb.collection("plan_assignment_locks").doc(hashLockId("aslock", `admin_b|${GSUP_EMP}|school_b1|2027-04-08`)), {
      lockId: hashLockId("aslock", `admin_b|${GSUP_EMP}|school_b1|2027-04-08`), assignmentId: "asg_ao_2",
      administrationId: "admin_b", supervisorId: GSUP_EMP, schoolId: "school_b1", dayKey: "2027-04-08",
      targetDate: d2, active: true, updatedAt: serverTimestamp(),
    });
    tx.set(gsupDb.collection("plan_school_locks").doc(`pslock:${planOkId}:school_b1`), {
      lockId: `pslock:${planOkId}:school_b1`, planId: planOkId, schoolId: "school_b1",
      assignmentId: "asg_ao_2", administrationId: "admin_b", supervisorId: GSUP_EMP, active: true, updatedAt: serverTimestamp(),
    });
  }));
});

test("Audit 86 (Fix 5 & Fix 6): Canonical UTC dayKey rejects dual UTC+2/UTC+3 spoofing across DST/rollovers; block visits on DRAFT plans", async () => {
  await seedGeneralSupervisorFixtures();
  const gsupDb = testEnv.authenticatedContext(GSUP_UID, { email: GSUP_EMAIL }).firestore();

  const draftPlanId = "plan_zone_draft_lock";
  const d1 = Date.UTC(2027, 4, 10, 12, 0, 0);

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("monthly_plans").doc(draftPlanId).set({
      planId: draftPlanId, month: 5, year: 2027, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      status: "DRAFT", version: 1, createdBy: GSUP_EMP, createdAt: NOW_MINUS_1S(), updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("plan_assignments").doc("asg_draft_visit").set({
      assignmentId: "asg_draft_visit", planId: draftPlanId, administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a1", targetDate: d1, status: "UPCOMING", version: 1, updatedAt: NOW_MINUS_1S(),
    });
  });

  // Spoofed dayKey that doesn't match canonical UTC date MUST fail
  const badDayLock = hashLockId("aslock", `admin_a|${GSUP_EMP}|inst_a1|2027-05-12`);
  const badDayBatch = gsupDb.batch();
  badDayBatch.set(gsupDb.collection("plan_assignments").doc("asg_bad_daykey"), {
    assignmentId: "asg_bad_daykey", planId: draftPlanId, administrationId: "admin_a", supervisorId: GSUP_EMP,
    schoolId: "inst_a1", targetDate: d1, status: "UPCOMING", version: 1, updatedAt: NOW_MINUS_1S(),
  });
  badDayBatch.set(gsupDb.collection("plan_assignment_locks").doc(badDayLock), {
    lockId: badDayLock, assignmentId: "asg_bad_daykey", administrationId: "admin_a", supervisorId: GSUP_EMP,
    schoolId: "inst_a1", dayKey: "2027-05-12", targetDate: d1, active: true, updatedAt: serverTimestamp(),
  });
  badDayBatch.set(gsupDb.collection("plan_school_locks").doc(`pslock:${draftPlanId}:inst_a1`), {
    lockId: `pslock:${draftPlanId}:inst_a1`, planId: draftPlanId, schoolId: "inst_a1",
    assignmentId: "asg_bad_daykey", administrationId: "admin_a", supervisorId: GSUP_EMP, active: true, updatedAt: serverTimestamp(),
  });
  await assertFails(badDayBatch.commit());

  // Phase A: Test DST transition boundaries, 21:30Z midnight window, month rollover, and year rollover.
  // Each instant MUST reject the shifted Cairo (+1 day) dayKey and accept ONLY the canonical UTC dayKey.
  const boundaryCases = [
    { label: "dst_2026_04_23", ms: Date.UTC(2026, 3, 23, 21, 30, 0), utcKey: "2026-04-23", shiftedKey: "2026-04-24", month: 4, year: 2026 },
    { label: "dst_2026_10_29", ms: Date.UTC(2026, 9, 29, 21, 30, 0), utcKey: "2026-10-29", shiftedKey: "2026-10-30", month: 10, year: 2026 },
    { label: "dst_2027_04_29", ms: Date.UTC(2027, 3, 29, 21, 30, 0), utcKey: "2027-04-29", shiftedKey: "2027-04-30", month: 4, year: 2027 },
    { label: "month_roll_2026_04_30", ms: Date.UTC(2026, 3, 30, 21, 30, 0), utcKey: "2026-04-30", shiftedKey: "2026-05-01", month: 4, year: 2026 },
    { label: "year_roll_2026_12_31", ms: Date.UTC(2026, 11, 31, 21, 30, 0), utcKey: "2026-12-31", shiftedKey: "2027-01-01", month: 12, year: 2026 },
  ];
  for (const tc of boundaryCases) {
    const pid = `plan_utc_${tc.label}`;
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      await ctx.firestore().collection("monthly_plans").doc(pid).set({
        planId: pid, month: tc.month, year: tc.year, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
        status: "DRAFT", version: 1, createdBy: GSUP_EMP, createdAt: NOW_MINUS_1S(), updatedAt: NOW_MINUS_1S(),
      });
    });
    const shiftedLock = hashLockId("aslock", `admin_a|${GSUP_EMP}|inst_a1|${tc.shiftedKey}`);
    const bad = gsupDb.batch();
    bad.set(gsupDb.collection("plan_assignments").doc(`asg_bad_${tc.label}`), {
      assignmentId: `asg_bad_${tc.label}`, planId: pid, administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a1", targetDate: tc.ms, status: "UPCOMING", version: 1, updatedAt: NOW_MINUS_1S(),
    });
    bad.set(gsupDb.collection("plan_assignment_locks").doc(shiftedLock), {
      lockId: shiftedLock, assignmentId: `asg_bad_${tc.label}`, administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a1", dayKey: tc.shiftedKey, targetDate: tc.ms, active: true, updatedAt: serverTimestamp(),
    });
    bad.set(gsupDb.collection("plan_school_locks").doc(`pslock:${pid}:inst_a1`), {
      lockId: `pslock:${pid}:inst_a1`, planId: pid, schoolId: "inst_a1",
      assignmentId: `asg_bad_${tc.label}`, administrationId: "admin_a", supervisorId: GSUP_EMP, active: true, updatedAt: serverTimestamp(),
    });
    await assertFails(bad.commit());

    const utcLock = hashLockId("aslock", `admin_a|${GSUP_EMP}|inst_a1|${tc.utcKey}`);
    const ok = gsupDb.batch();
    ok.set(gsupDb.collection("plan_assignments").doc(`asg_ok_${tc.label}`), {
      assignmentId: `asg_ok_${tc.label}`, planId: pid, administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a1", targetDate: tc.ms, status: "UPCOMING", version: 1, updatedAt: NOW_MINUS_1S(),
    });
    ok.set(gsupDb.collection("plan_assignment_locks").doc(utcLock), {
      lockId: utcLock, assignmentId: `asg_ok_${tc.label}`, administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a1", dayKey: tc.utcKey, targetDate: tc.ms, active: true, updatedAt: serverTimestamp(),
    });
    ok.set(gsupDb.collection("plan_school_locks").doc(`pslock:${pid}:inst_a1`), {
      lockId: `pslock:${pid}:inst_a1`, planId: pid, schoolId: "inst_a1",
      assignmentId: `asg_ok_${tc.label}`, administrationId: "admin_a", supervisorId: GSUP_EMP, active: true, updatedAt: serverTimestamp(),
    });
    await assertSucceeds(ok.commit());
  }

  // Visit + visit lock against a DRAFT plan MUST fail
  const badVisitBatch = gsupDb.batch();
  badVisitBatch.set(gsupDb.collection("assignment_visit_locks").doc("asg_draft_visit"), {
    assignmentId: "asg_draft_visit", visitId: "vis_on_draft", administrationId: "admin_a",
    supervisorId: GSUP_EMP, schoolId: "inst_a1", active: true, updatedAt: serverTimestamp(),
  });
  badVisitBatch.set(gsupDb.collection("visits").doc("vis_on_draft"), {
    visitId: "vis_on_draft", uid: GSUP_UID, employeeId: GSUP_EMP, supervisorName: "الموجه العام",
    administrationId: "admin_a", schoolId: "inst_a1", schoolName: "معهد النور",
    planId: draftPlanId, assignmentId: "asg_draft_visit", visitDate: d1,
    latitude: 28.1, longitude: 30.7, gpsAccuracyMeters: 10.0,
    googleMapsUrl: "https://maps.google.com/?q=28.1,30.7",
    notes: "زيارة مرفوضة على مسودة", status: "SUBMITTED", isExempted: false, createdAt: NOW_MINUS_1S(),
  });
  await assertFails(badVisitBatch.commit());
});

test("Audit 87 (Fix 7): Deadlock prevention for GENERAL_SUPERVISOR visit resolution after institute and administration deactivation", async () => {
  await seedGeneralSupervisorFixtures();
  const gsupDb = testEnv.authenticatedContext(GSUP_UID, { email: GSUP_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  const planId = "plan_zone_deadlock";
  const d1 = Date.UTC(2027, 5, 10, 12, 0, 0);

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("monthly_plans").doc(planId).set({
      planId, month: 6, year: 2027, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      status: "APPROVED", version: 2, createdBy: GSUP_EMP, createdAt: NOW_MINUS_1S(), updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("plan_assignments").doc("asg_dl_1").set({
      assignmentId: "asg_dl_1", planId, administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a1", targetDate: d1, status: "UPCOMING", version: 1, updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("plan_assignments").doc("asg_dl_new_visit").set({
      assignmentId: "asg_dl_new_visit", planId, administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a1", targetDate: d1 + 86400000, status: "UPCOMING", version: 1, updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("visits").doc("vis_dl_submitted").set({
      visitId: "vis_dl_submitted", uid: GSUP_UID, employeeId: GSUP_EMP, supervisorName: "الموجه العام",
      administrationId: "admin_a", schoolId: "inst_a1", schoolName: "معهد النور",
      planId, assignmentId: "asg_dl_1", visitDate: d1,
      latitude: 28.1, longitude: 30.7, gpsAccuracyMeters: 10.0,
      googleMapsUrl: "https://maps.google.com/?q=28.1,30.7",
      notes: "زيارة مرسلة قبل التعطيل", status: "SUBMITTED", isExempted: false, createdAt: NOW_MINUS_1S(),
    });
    await db.collection("assignment_visit_locks").doc("asg_dl_1").set({
      assignmentId: "asg_dl_1", visitId: "vis_dl_submitted", administrationId: "admin_a",
      supervisorId: GSUP_EMP, schoolId: "inst_a1", active: true, updatedAt: NOW_MINUS_1S(),
    });
    // Deactivate BOTH institute and educational administration
    await db.collection("schools").doc("inst_a1").update({ isActive: false });
    await db.collection("administrations").doc("admin_a").update({ isActive: false });
  });

  // NEW visit on deactivated institute/admin MUST fail
  const newVisitBatch = gsupDb.batch();
  newVisitBatch.set(gsupDb.collection("assignment_visit_locks").doc("asg_dl_new_visit"), {
    assignmentId: "asg_dl_new_visit", visitId: "vis_dl_blocked", administrationId: "admin_a",
    supervisorId: GSUP_EMP, schoolId: "inst_a1", active: true, updatedAt: serverTimestamp(),
  });
  newVisitBatch.set(gsupDb.collection("visits").doc("vis_dl_blocked"), {
    visitId: "vis_dl_blocked", uid: GSUP_UID, employeeId: GSUP_EMP, supervisorName: "الموجه العام",
    administrationId: "admin_a", schoolId: "inst_a1", schoolName: "معهد النور",
    planId, assignmentId: "asg_dl_new_visit", visitDate: d1 + 86400000,
    latitude: 28.1, longitude: 30.7, gpsAccuracyMeters: 10.0,
    googleMapsUrl: "https://maps.google.com/?q=28.1,30.7",
    notes: "زيارة جديدة بعد التعطيل", status: "SUBMITTED", isExempted: false, createdAt: NOW_MINUS_1S(),
  });
  await assertFails(newVisitBatch.commit());

  // Resolving ALREADY-SUBMITTED historical visit MUST succeed (prevents deadlock)
  const resolveBatch = mgrADb.batch();
  resolveBatch.set(mgrADb.collection("visit_approvals").doc("vis_dl_submitted"), {
    visitId: "vis_dl_submitted", assignmentId: "asg_dl_1", planId,
    schoolId: "inst_a1", supervisorId: GSUP_EMP, administrationId: "admin_a",
    decision: "APPROVED", notes: "اعتماد زيارة تاريخية",
    approvedBy: MGR_A_EMP, approvedByUid: MGR_A_UID, approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  resolveBatch.update(mgrADb.collection("plan_assignments").doc("asg_dl_1"), {
    status: "COMPLETED", completedVisitId: "vis_dl_submitted", version: 2, updatedAt: serverTimestamp(),
  });
  await assertSucceeds(resolveBatch.commit());

  // Phase D: Deactivating the GENERAL_SUPERVISOR after submission must NOT deadlock APPROVED or REJECTED resolution,
  // while STILL blocking new visit submission from the deactivated supervisor.
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("schools").doc("inst_a1").update({ isActive: true });
    await db.collection("administrations").doc("admin_a").update({ isActive: true });
    await db.collection("plan_assignments").doc("asg_dl_sup_app").set({
      assignmentId: "asg_dl_sup_app", planId, administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a1", targetDate: d1 + 2 * 86400000, status: "UPCOMING", version: 1, updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("visits").doc("vis_dl_sup_app").set({
      visitId: "vis_dl_sup_app", uid: GSUP_UID, employeeId: GSUP_EMP, supervisorName: "الموجه العام",
      administrationId: "admin_a", schoolId: "inst_a1", schoolName: "معهد النور",
      planId, assignmentId: "asg_dl_sup_app", visitDate: d1 + 2 * 86400000,
      latitude: 28.1, longitude: 30.7, gpsAccuracyMeters: 10.0,
      googleMapsUrl: "https://maps.google.com/?q=28.1,30.7",
      notes: "زيارة للاعتماد بعد تعطيل الموجه العام", status: "SUBMITTED", isExempted: false, createdAt: NOW_MINUS_1S(),
    });
    await db.collection("assignment_visit_locks").doc("asg_dl_sup_app").set({
      assignmentId: "asg_dl_sup_app", visitId: "vis_dl_sup_app", administrationId: "admin_a",
      supervisorId: GSUP_EMP, schoolId: "inst_a1", active: true, updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("plan_assignments").doc("asg_dl_sup_rej").set({
      assignmentId: "asg_dl_sup_rej", planId, administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a1", targetDate: d1 + 3 * 86400000, status: "UPCOMING", version: 1, updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("visits").doc("vis_dl_sup_rej").set({
      visitId: "vis_dl_sup_rej", uid: GSUP_UID, employeeId: GSUP_EMP, supervisorName: "الموجه العام",
      administrationId: "admin_a", schoolId: "inst_a1", schoolName: "معهد النور",
      planId, assignmentId: "asg_dl_sup_rej", visitDate: d1 + 3 * 86400000,
      latitude: 28.1, longitude: 30.7, gpsAccuracyMeters: 10.0,
      googleMapsUrl: "https://maps.google.com/?q=28.1,30.7",
      notes: "زيارة للرفض بعد تعطيل الموجه العام", status: "SUBMITTED", isExempted: false, createdAt: NOW_MINUS_1S(),
    });
    await db.collection("assignment_visit_locks").doc("asg_dl_sup_rej").set({
      assignmentId: "asg_dl_sup_rej", visitId: "vis_dl_sup_rej", administrationId: "admin_a",
      supervisorId: GSUP_EMP, schoolId: "inst_a1", active: true, updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("users").doc(GSUP_EMP).update({ isActive: false });
  });

  // Deactivated GENERAL_SUPERVISOR cannot submit a new visit
  const blockedSupBatch = gsupDb.batch();
  blockedSupBatch.set(gsupDb.collection("assignment_visit_locks").doc("asg_dl_new_visit"), {
    assignmentId: "asg_dl_new_visit", visitId: "vis_dl_sup_blocked", administrationId: "admin_a",
    supervisorId: GSUP_EMP, schoolId: "inst_a1", active: true, updatedAt: serverTimestamp(),
  });
  blockedSupBatch.set(gsupDb.collection("visits").doc("vis_dl_sup_blocked"), {
    visitId: "vis_dl_sup_blocked", uid: GSUP_UID, employeeId: GSUP_EMP, supervisorName: "الموجه العام",
    administrationId: "admin_a", schoolId: "inst_a1", schoolName: "معهد النور",
    planId, assignmentId: "asg_dl_new_visit", visitDate: d1 + 86400000,
    latitude: 28.1, longitude: 30.7, gpsAccuracyMeters: 10.0,
    googleMapsUrl: "https://maps.google.com/?q=28.1,30.7",
    notes: "زيارة مرفوضة لموجه معطل", status: "SUBMITTED", isExempted: false, createdAt: NOW_MINUS_1S(),
  });
  await assertFails(blockedSupBatch.commit());

  // Both APPROVED and REJECTED succeed for historical submitted visits
  const appAfterSupOff = mgrADb.batch();
  appAfterSupOff.set(mgrADb.collection("visit_approvals").doc("vis_dl_sup_app"), {
    visitId: "vis_dl_sup_app", assignmentId: "asg_dl_sup_app", planId,
    schoolId: "inst_a1", supervisorId: GSUP_EMP, administrationId: "admin_a",
    decision: "APPROVED", notes: "اعتماد بعد تعطيل الموجه العام",
    approvedBy: MGR_A_EMP, approvedByUid: MGR_A_UID, approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  appAfterSupOff.update(mgrADb.collection("plan_assignments").doc("asg_dl_sup_app"), {
    status: "COMPLETED", completedVisitId: "vis_dl_sup_app", version: 2, updatedAt: serverTimestamp(),
  });
  await assertSucceeds(appAfterSupOff.commit());

  const rejAfterSupOff = mgrADb.batch();
  rejAfterSupOff.set(mgrADb.collection("visit_approvals").doc("vis_dl_sup_rej"), {
    visitId: "vis_dl_sup_rej", assignmentId: "asg_dl_sup_rej", planId,
    schoolId: "inst_a1", supervisorId: GSUP_EMP, administrationId: "admin_a",
    decision: "REJECTED", notes: "رفض بعد تعطيل الموجه العام",
    approvedBy: MGR_A_EMP, approvedByUid: MGR_A_UID, approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  rejAfterSupOff.set(mgrADb.collection("assignment_visit_locks").doc("asg_dl_sup_rej"), {
    assignmentId: "asg_dl_sup_rej", visitId: "vis_dl_sup_rej", administrationId: "admin_a",
    supervisorId: GSUP_EMP, schoolId: "inst_a1", active: false, updatedAt: serverTimestamp(),
  });
  await assertSucceeds(rejAfterSupOff.commit());
});

test("Audit 88 (Fix 8): GENERAL_SUPERVISOR exception_requests creation, strict validation, no self-approval, and admin/manager resolution", async () => {
  await seedGeneralSupervisorFixtures();
  const gsupDb = testEnv.authenticatedContext(GSUP_UID, { email: GSUP_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const mgrBDb = testEnv.authenticatedContext(MGR_B_UID, { email: MGR_B_EMAIL }).firestore();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();

  const planId = "plan_zone_exc";
  const d1 = Date.UTC(2027, 6, 10, 12, 0, 0);

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("monthly_plans").doc(planId).set({
      planId, month: 7, year: 2027, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      status: "APPROVED", version: 2, createdBy: GSUP_EMP, createdAt: NOW_MINUS_1S(), updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("plan_assignments").doc("asg_exc_a").set({
      assignmentId: "asg_exc_a", planId, administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a1", targetDate: d1, status: "UPCOMING", version: 1, updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("plan_assignments").doc("asg_exc_b").set({
      assignmentId: "asg_exc_b", planId, administrationId: "admin_b", supervisorId: GSUP_EMP,
      schoolId: "school_b1", targetDate: d1 + 86400000, status: "UPCOMING", version: 1, updatedAt: NOW_MINUS_1S(),
    });
  });

  const makeExc = (overrides = {}) => ({
    exceptionId: "exc_gsup_a1",
    supervisorId: GSUP_EMP,
    administrationId: "admin_a",
    schoolId: "inst_a1",
    planId,
    assignmentId: "asg_exc_a",
    reason: "عذر رسمي طارئ يمنع الزيارة في الموعد المحدد",
    status: "PENDING",
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
    ...overrides,
  });

  const commitExcWithLock = (excData) => {
    const b = gsupDb.batch();
    b.set(gsupDb.collection("exception_requests").doc(excData.exceptionId), excData);
    b.set(gsupDb.collection("exception_request_locks").doc(excData.assignmentId), {
      assignmentId: excData.assignmentId,
      exceptionId: excData.exceptionId,
      supervisorId: excData.supervisorId,
      administrationId: excData.administrationId,
      schoolId: excData.schoolId,
      planId: excData.planId,
      active: true,
      updatedAt: serverTimestamp(),
    });
    return b.commit();
  };

  // Solo exception_requests without atomic exception_request_locks claim MUST fail
  await assertFails(gsupDb.collection("exception_requests").doc("exc_gsup_nolock").set(makeExc({
    exceptionId: "exc_gsup_nolock",
  })));

  // Positive create for admin_a institute with atomic lock claim
  await assertSucceeds(commitExcWithLock(makeExc()));
  // Positive create for admin_b institute with atomic lock claim
  await assertSucceeds(commitExcWithLock(makeExc({
    exceptionId: "exc_gsup_b1", administrationId: "admin_b", schoolId: "school_b1", assignmentId: "asg_exc_b",
  })));

  // Duplicate active PENDING exception for same assignmentId MUST fail
  await assertFails(commitExcWithLock(makeExc({
    exceptionId: "exc_gsup_a1_dup_pending",
  })));

  // Reject SCHOOL, MINYA_AZHARI_ZONE, impersonation, self-approval status, approvedBy, and wrong assignmentId (even with lock)
  await assertFails(commitExcWithLock(makeExc({
    exceptionId: "exc_bad_school", schoolId: "school_a1",
  })));
  await assertFails(commitExcWithLock(makeExc({
    exceptionId: "exc_bad_zone", administrationId: MINYA_ZONE_ID,
  })));
  await assertFails(commitExcWithLock(makeExc({
    exceptionId: "exc_bad_imp", supervisorId: GSUP_OTHER_EMP,
  })));
  await assertFails(commitExcWithLock(makeExc({
    exceptionId: "exc_bad_app", status: "APPROVED",
  })));
  await assertFails(commitExcWithLock(makeExc({
    exceptionId: "exc_bad_by", approvedBy: GSUP_EMP,
  })));
  await assertFails(commitExcWithLock(makeExc({
    exceptionId: "exc_bad_asg", assignmentId: "asg_exc_b",
  })));

  // GENERAL_SUPERVISOR cannot approve/reject/update their own exception request
  await assertFails(gsupDb.collection("exception_requests").doc("exc_gsup_a1").update({
    status: "APPROVED", approvedBy: GSUP_EMP, updatedAt: serverTimestamp(),
  }));

  // Cross-admin manager (mgrB) cannot approve admin_a's request
  await assertFails(mgrBDb.collection("exception_requests").doc("exc_gsup_a1").update({
    status: "APPROVED", approvedBy: MGR_B_EMP, updatedAt: serverTimestamp(),
  }));

  // Original admin manager (mgrA) approves admin_a's request; GENERAL_ADMIN rejects admin_b's request
  await assertSucceeds(mgrADb.collection("exception_requests").doc("exc_gsup_a1").update({
    status: "APPROVED", approvedBy: MGR_A_EMP, updatedAt: serverTimestamp(),
  }));
  // Duplicate after APPROVED remains blocked
  await assertFails(commitExcWithLock(makeExc({
    exceptionId: "exc_gsup_a1_dup_after_approve",
  })));

  // Solo rejection without releasing exception_request_locks MUST FAIL
  await assertFails(adminDb.collection("exception_requests").doc("exc_gsup_b1").update({
    status: "REJECTED", approvedBy: ADMIN_EMP, updatedAt: serverTimestamp(),
  }));

  // Atomic rejection + exception_request_locks release (active: false) succeeds
  await assertSucceeds((() => {
    const b = adminDb.batch();
    b.update(adminDb.collection("exception_requests").doc("exc_gsup_b1"), {
      status: "REJECTED", approvedBy: ADMIN_EMP, updatedAt: serverTimestamp(),
    });
    b.update(adminDb.collection("exception_request_locks").doc("asg_exc_b"), {
      active: false, updatedAt: serverTimestamp(),
    });
    return b.commit();
  })());
  // Resubmission after REJECTED succeeds atomically and updates exception_request_locks
  await assertSucceeds(commitExcWithLock(makeExc({
    exceptionId: "exc_gsup_b2_retry", administrationId: "admin_b", schoolId: "school_b1", assignmentId: "asg_exc_b",
  })));

  // Phase C: Reject exception requests for COMPLETED/CANCELLED plans or COMPLETED/EXEMPTED assignments
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("plan_assignments").doc("asg_exc_done").set({
      assignmentId: "asg_exc_done", planId, administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a1", targetDate: d1 + 2 * 86400000, status: "COMPLETED", completedVisitId: "v_done", version: 2, updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("plan_assignments").doc("asg_exc_exempt").set({
      assignmentId: "asg_exc_exempt", planId, administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a1", targetDate: d1 + 3 * 86400000, status: "EXEMPTED", version: 2, updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("monthly_plans").doc("plan_zone_exc_closed").set({
      planId: "plan_zone_exc_closed", month: 8, year: 2027, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      status: "CANCELLED", version: 2, createdBy: GSUP_EMP, createdAt: NOW_MINUS_1S(), updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("plan_assignments").doc("asg_exc_cancelled_plan").set({
      assignmentId: "asg_exc_cancelled_plan", planId: "plan_zone_exc_closed", administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a1", targetDate: Date.UTC(2027, 7, 10, 12, 0, 0), status: "UPCOMING", version: 1, updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("monthly_plans").doc("plan_zone_exc_done").set({
      planId: "plan_zone_exc_done", month: 9, year: 2027, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      status: "COMPLETED", version: 3, createdBy: GSUP_EMP, createdAt: NOW_MINUS_1S(), updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("plan_assignments").doc("asg_exc_done_plan").set({
      assignmentId: "asg_exc_done_plan", planId: "plan_zone_exc_done", administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a1", targetDate: Date.UTC(2027, 8, 10, 12, 0, 0), status: "UPCOMING", version: 1, updatedAt: NOW_MINUS_1S(),
    });
  });

  await assertFails(commitExcWithLock(makeExc({
    exceptionId: "exc_bad_asg_done", assignmentId: "asg_exc_done",
  })));
  await assertFails(commitExcWithLock(makeExc({
    exceptionId: "exc_bad_asg_exempt", assignmentId: "asg_exc_exempt",
  })));
  await assertFails(commitExcWithLock(makeExc({
    exceptionId: "exc_bad_plan_cancel", planId: "plan_zone_exc_closed", assignmentId: "asg_exc_cancelled_plan",
  })));
  await assertFails(commitExcWithLock(makeExc({
    exceptionId: "exc_bad_plan_done", planId: "plan_zone_exc_done", assignmentId: "asg_exc_done_plan",
  })));
});

test("Audit 89 (Phase B): Concurrent Promise.all contention on all four lock collections prevents duplicate ownership", async () => {
  await seedGeneralSupervisorFixtures();
  const gsupDb = testEnv.authenticatedContext(GSUP_UID, { email: GSUP_EMAIL }).firestore();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();

  const countFulfilled = (results) => results.filter((r) => r.status === "fulfilled").length;

  // (a) Concurrent claims of the same monthly_plan_locks (two distinct planIds for same zone/supervisor/month/year)
  const mpLockId = hashLockId("mplock", `${MINYA_ZONE_ID}|${GSUP_EMP}|2027|8`);
  const createPlanAttempt = (pid) => {
    const b = gsupDb.batch();
    b.set(gsupDb.collection("monthly_plans").doc(pid), {
      planId: pid, month: 8, year: 2027, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      status: "DRAFT", version: 1, createdBy: GSUP_EMP, createdAt: NOW_MINUS_1S(), updatedAt: NOW_MINUS_1S(),
    });
    b.set(gsupDb.collection("monthly_plan_locks").doc(mpLockId), {
      lockId: mpLockId, planId: pid, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      month: 8, year: 2027, active: true, updatedAt: serverTimestamp(),
    });
    return b.commit();
  };
  const mpResults = await Promise.allSettled([
    createPlanAttempt("plan_race_1"),
    createPlanAttempt("plan_race_2"),
  ]);
  if (countFulfilled(mpResults) !== 1) {
    throw new Error(`Expected exactly 1 monthly_plan_locks winner, got ${countFulfilled(mpResults)}`);
  }

  const winningPlanId = mpResults[0].status === "fulfilled" ? "plan_race_1" : "plan_race_2";

  // (b) Concurrent assignments of the same institute to the same monthly plan on DIFFERENT dates (plan_school_locks contention)
  const d1 = Date.UTC(2027, 7, 5, 12, 0, 0);
  const d2 = Date.UTC(2027, 7, 12, 12, 0, 0);
  const psLockId = `pslock:${winningPlanId}:inst_a1`;
  const asLockD1 = hashLockId("aslock", `admin_a|${GSUP_EMP}|inst_a1|2027-08-05`);
  const asLockD2 = hashLockId("aslock", `admin_a|${GSUP_EMP}|inst_a1|2027-08-12`);
  const assignAttempt = (asgId, targetDate, dayKey, asLock) => {
    const b = gsupDb.batch();
    b.set(gsupDb.collection("plan_assignments").doc(asgId), {
      assignmentId: asgId, planId: winningPlanId, administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a1", targetDate, status: "UPCOMING", version: 1, updatedAt: NOW_MINUS_1S(),
    });
    b.set(gsupDb.collection("plan_assignment_locks").doc(asLock), {
      lockId: asLock, assignmentId: asgId, administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a1", dayKey, targetDate, active: true, updatedAt: serverTimestamp(),
    });
    b.set(gsupDb.collection("plan_school_locks").doc(psLockId), {
      lockId: psLockId, planId: winningPlanId, schoolId: "inst_a1", assignmentId: asgId,
      administrationId: "admin_a", supervisorId: GSUP_EMP, active: true, updatedAt: serverTimestamp(),
    });
    return b.commit();
  };
  const psResults = await Promise.allSettled([
    assignAttempt("asg_ps_race_1", d1, "2027-08-05", asLockD1),
    assignAttempt("asg_ps_race_2", d2, "2027-08-12", asLockD2),
  ]);
  if (countFulfilled(psResults) !== 1) {
    throw new Error(`Expected exactly 1 plan_school_locks winner, got ${countFulfilled(psResults)}`);
  }

  const winningAsgId = psResults[0].status === "fulfilled" ? "asg_ps_race_1" : "asg_ps_race_2";
  const winningDayKey = psResults[0].status === "fulfilled" ? "2027-08-05" : "2027-08-12";
  const winningDate = psResults[0].status === "fulfilled" ? d1 : d2;
  const winningAsLock = psResults[0].status === "fulfilled" ? asLockD1 : asLockD2;

  // (c) Concurrent conflicting plan_assignment_locks claims on the same day/school/supervisor across two plans
  const secondPlanId = "plan_race_other_month";
  const thirdPlanId = "plan_race_third_month";
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("monthly_plans").doc(secondPlanId).set({
      planId: secondPlanId, month: 9, year: 2027, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      status: "DRAFT", version: 1, createdBy: GSUP_EMP, createdAt: NOW_MINUS_1S(), updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("monthly_plans").doc(thirdPlanId).set({
      planId: thirdPlanId, month: 10, year: 2027, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      status: "DRAFT", version: 1, createdBy: GSUP_EMP, createdAt: NOW_MINUS_1S(), updatedAt: NOW_MINUS_1S(),
    });
  });
  const sharedDayKey = "2027-09-10";
  const sharedDate = Date.UTC(2027, 8, 10, 12, 0, 0);
  const sharedAsLock = hashLockId("aslock", `admin_a|${GSUP_EMP}|inst_a1|${sharedDayKey}`);
  const sameDayAttempt = (pid, asgId) => {
    const b = gsupDb.batch();
    b.set(gsupDb.collection("plan_assignments").doc(asgId), {
      assignmentId: asgId, planId: pid, administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a1", targetDate: sharedDate, status: "UPCOMING", version: 1, updatedAt: NOW_MINUS_1S(),
    });
    b.set(gsupDb.collection("plan_assignment_locks").doc(sharedAsLock), {
      lockId: sharedAsLock, assignmentId: asgId, administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a1", dayKey: sharedDayKey, targetDate: sharedDate, active: true, updatedAt: serverTimestamp(),
    });
    b.set(gsupDb.collection("plan_school_locks").doc(`pslock:${pid}:inst_a1`), {
      lockId: `pslock:${pid}:inst_a1`, planId: pid, schoolId: "inst_a1", assignmentId: asgId,
      administrationId: "admin_a", supervisorId: GSUP_EMP, active: true, updatedAt: serverTimestamp(),
    });
    return b.commit();
  };
  const asResults = await Promise.allSettled([
    sameDayAttempt(secondPlanId, "asg_day_race_1"),
    sameDayAttempt(thirdPlanId, "asg_day_race_2"),
  ]);
  if (countFulfilled(asResults) !== 1) {
    throw new Error(`Expected exactly 1 plan_assignment_locks winner, got ${countFulfilled(asResults)}`);
  }

  // (d) EXEMPTED transition racing with duplicate assignment creation in same plan: duplicate MUST always fail
  const exemptAttempt = () => {
    const b = gsupDb.batch();
    b.update(gsupDb.collection("plan_assignments").doc(winningAsgId), {
      status: "EXEMPTED", version: 2, updatedAt: serverTimestamp(),
    });
    b.set(gsupDb.collection("plan_assignment_locks").doc(winningAsLock), {
      lockId: winningAsLock, assignmentId: winningAsgId, administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a1", dayKey: winningDayKey, targetDate: winningDate, active: false, updatedAt: serverTimestamp(),
    });
    return b.commit();
  };
  const dupAfterExemptAttempt = assignAttempt("asg_race_dup_vs_exempt", Date.UTC(2027, 7, 25, 12, 0, 0), "2027-08-25", hashLockId("aslock", `admin_a|${GSUP_EMP}|inst_a1|2027-08-25`));
  const raceExemptResults = await Promise.allSettled([exemptAttempt(), dupAfterExemptAttempt]);
  if (raceExemptResults[1].status !== "rejected") {
    throw new Error("Duplicate assignment in same plan must NEVER succeed during EXEMPTED race!");
  }

  // (e) Concurrent visit submissions for the same assignment (assignment_visit_locks contention)
  const approvedPlanId = "plan_visit_race_approved";
  const visitAsgId = "asg_visit_race";
  const visitDate = Date.UTC(2027, 9, 5, 12, 0, 0);
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("monthly_plans").doc(approvedPlanId).set({
      planId: approvedPlanId, month: 10, year: 2027, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      status: "APPROVED", version: 2, createdBy: GSUP_EMP, createdAt: NOW_MINUS_1S(), updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("plan_assignments").doc(visitAsgId).set({
      assignmentId: visitAsgId, planId: approvedPlanId, administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a1", targetDate: visitDate, status: "UPCOMING", version: 1, updatedAt: NOW_MINUS_1S(),
    });
  });
  const submitVisitAttempt = (visitId) => {
    const b = gsupDb.batch();
    b.set(gsupDb.collection("assignment_visit_locks").doc(visitAsgId), {
      assignmentId: visitAsgId, visitId, administrationId: "admin_a",
      supervisorId: GSUP_EMP, schoolId: "inst_a1", active: true, updatedAt: serverTimestamp(),
    });
    b.set(gsupDb.collection("visits").doc(visitId), {
      visitId, uid: GSUP_UID, employeeId: GSUP_EMP, supervisorName: "الموجه العام",
      administrationId: "admin_a", schoolId: "inst_a1", schoolName: "معهد النور",
      planId: approvedPlanId, assignmentId: visitAsgId, visitDate,
      latitude: 28.1, longitude: 30.7, gpsAccuracyMeters: 10.0,
      googleMapsUrl: "https://maps.google.com/?q=28.1,30.7",
      notes: "محاولة زيارة متزامنة", status: "SUBMITTED", isExempted: false, createdAt: NOW_MINUS_1S(),
    });
    return b.commit();
  };
  const visitResults = await Promise.allSettled([
    submitVisitAttempt("vis_race_1"),
    submitVisitAttempt("vis_race_2"),
  ]);
  if (countFulfilled(visitResults) !== 1) {
    throw new Error(`Expected exactly 1 assignment_visit_locks winner, got ${countFulfilled(visitResults)}`);
  }

  // Verify final DB state matches single winner
  const lockSnap = await adminDb.collection("plan_school_locks").doc(psLockId).get();
  if (!lockSnap.exists || lockSnap.data().active !== true || lockSnap.data().assignmentId !== winningAsgId) {
    throw new Error("plan_school_locks invariant violated after concurrency race!");
  }
});

test("Audit 91: GENERAL_SUPERVISOR exact provisioning payload, optional fields, clock-skew timestamp denial, and overwrite/role guards", async () => {
  await seedGeneralSupervisorFixtures();

  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const gsupDb = testEnv.authenticatedContext(GSUP_UID, { email: GSUP_EMAIL }).firestore();

  const makePayload = (empId, overrides = {}) => ({
    employeeId: empId,
    uid: `uid_${empId}_prov_012345`,
    fullName: "الشيخ أحمد محمد الموجه العام",
    role: "GENERAL_SUPERVISOR",
    administrationId: MINYA_ZONE_ID,
    internalEmail: `emp.${empId}@system.internal`,
    isActive: true,
    isApproved: false,
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
    ...overrides,
  });

  // 1. Exact payload without optional fields succeeds with serverTimestamp()
  await assertSucceeds(adminDb.collection("users").doc("gsup_prov_min").set(makePayload("gsup_prov_min")));

  // 2. Exact payload with optional specialization & phone succeeds with serverTimestamp()
  await assertSucceeds(adminDb.collection("users").doc("gsup_prov_opt").set(makePayload("gsup_prov_opt", {
    specialization: "اللغة العربية",
    phone: "01001234567",
  })));

  // 3. Employee ID with digits, underscore, and hyphen succeeds
  await assertSucceeds(adminDb.collection("users").doc("gs-01_prov").set(makePayload("gs-01_prov")));

  // 4. Past client timestamp succeeds (within <= request.time)
  await assertSucceeds(adminDb.collection("users").doc("gsup_prov_past").set(makePayload("gsup_prov_past", {
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  })));

  // 5. Future client timestamp (simulating device clock ahead of server) is DENIED by <= request.time
  const futureTs = new Date(Date.now() + 60000);
  await assertFails(adminDb.collection("users").doc("gsup_prov_fut_created").set(makePayload("gsup_prov_fut_created", {
    createdAt: futureTs,
  })));
  await assertFails(adminDb.collection("users").doc("gsup_prov_fut_updated").set(makePayload("gsup_prov_fut_updated", {
    updatedAt: futureTs,
  })));

  // 6. Unexpected field violates hasOnly()
  await assertFails(adminDb.collection("users").doc("gsup_prov_extra").set(makePayload("gsup_prov_extra", {
    unexpectedField: "nope",
  })));

  // 7. Missing required createdAt is DENIED
  const missingCreated = makePayload("gsup_prov_nocreated");
  delete missingCreated.createdAt;
  await assertFails(adminDb.collection("users").doc("gsup_prov_nocreated").set(missingCreated));

  // 8. Wrong administrationId binding for GENERAL_SUPERVISOR is DENIED
  await assertFails(adminDb.collection("users").doc("gsup_prov_bad_admin").set(makePayload("gsup_prov_bad_admin", {
    administrationId: "admin_a",
  })));
  await assertFails(adminDb.collection("users").doc("gsup_prov_all_admin").set(makePayload("gsup_prov_all_admin", {
    administrationId: "ALL",
  })));

  // 9. Existing user overwrite via create (set on existing docId) is DENIED
  await assertFails(adminDb.collection("users").doc("gsup_prov_min").set(makePayload("gsup_prov_min", {
    fullName: "محاولة استبدال",
  })));

  // 10. Non-GENERAL_ADMIN callers cannot create GENERAL_SUPERVISOR
  await assertFails(mgrADb.collection("users").doc("gsup_prov_mgr").set(makePayload("gsup_prov_mgr")));
  await assertFails(gsupDb.collection("users").doc("gsup_prov_gsup").set(makePayload("gsup_prov_gsup")));
});

test("Audit 92: GENERAL_SUPERVISOR Zone plan month/year update swaps monthly_plan_locks, EXEMPTED->UPCOMING transitions cleanly, and missing schools/exception_requests get denies cleanly", async () => {
  await seedGeneralSupervisorFixtures();
  const gsupDb = testEnv.authenticatedContext(GSUP_UID, { email: GSUP_EMAIL }).firestore();

  // Missing-doc get on schools and exception_requests must fail cleanly without null-deref errors
  await assertFails(gsupDb.collection("schools").doc("nonexistent_inst_999").get());
  await assertFails(gsupDb.collection("exception_requests").doc("nonexistent_exc_999").get());

  // Seed Zone plan in month 11/2027 (DRAFT) with an EXEMPTED assignment
  const planId = "plan_zone_swap_92";
  const oldMpLock = hashLockId("mplock", `${MINYA_ZONE_ID}|${GSUP_EMP}|2027|11`);
  const newMpLock = hashLockId("mplock", `${MINYA_ZONE_ID}|${GSUP_EMP}|2027|12`);
  const conflictPlanId = "plan_zone_conflict_92";
  const conflictMpLock = hashLockId("mplock", `${MINYA_ZONE_ID}|${GSUP_EMP}|2028|1`);
  const asgId = "asg_exempt_92";
  const dOld = Date.UTC(2027, 10, 5, 12, 0, 0);
  const dNew = Date.UTC(2027, 11, 5, 12, 0, 0);
  const newAsLock = hashLockId("aslock", `admin_a|${GSUP_EMP}|inst_a1|2027-12-05`);
  const psLockId = `pslock:${planId}:inst_a1`;

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("monthly_plans").doc(planId).set({
      planId, month: 11, year: 2027, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      status: "DRAFT", version: 1, createdBy: GSUP_EMP, createdAt: NOW_MINUS_1S(), updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("monthly_plan_locks").doc(oldMpLock).set({
      lockId: oldMpLock, planId, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      month: 11, year: 2027, active: true, updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("monthly_plans").doc(conflictPlanId).set({
      planId: conflictPlanId, month: 1, year: 2028, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      status: "PENDING_APPROVAL", version: 1, createdBy: GSUP_EMP, createdAt: NOW_MINUS_1S(), updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("monthly_plan_locks").doc(conflictMpLock).set({
      lockId: conflictMpLock, planId: conflictPlanId, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      month: 1, year: 2028, active: true, updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("plan_assignments").doc(asgId).set({
      assignmentId: asgId, planId, administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a1", targetDate: dOld, status: "EXEMPTED", version: 1, updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("plan_school_locks").doc(psLockId).set({
      lockId: psLockId, planId, schoolId: "inst_a1", assignmentId: asgId,
      administrationId: "admin_a", supervisorId: GSUP_EMP, active: true, updatedAt: NOW_MINUS_1S(),
    });
  });

  // 1. Move planId from month 11 -> 12, releasing oldMpLock and creating newMpLock atomically
  await assertSucceeds(gsupDb.runTransaction(async (tx) => {
    const pSnap = await tx.get(gsupDb.collection("monthly_plans").doc(planId));
    const lockSnap = await tx.get(gsupDb.collection("monthly_plan_locks").doc(oldMpLock));
    if (!pSnap.exists || !lockSnap.exists) throw new Error("Expected docs missing");
    tx.update(gsupDb.collection("monthly_plans").doc(planId), {
      month: 12, year: 2027, status: "PENDING_APPROVAL", version: 2, updatedAt: NOW_MINUS_1S(),
    });
    tx.set(gsupDb.collection("monthly_plan_locks").doc(oldMpLock), {
      lockId: oldMpLock, planId, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      month: 11, year: 2027, active: false, updatedAt: serverTimestamp(),
    });
    tx.set(gsupDb.collection("monthly_plan_locks").doc(newMpLock), {
      lockId: newMpLock, planId, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      month: 12, year: 2027, active: true, updatedAt: serverTimestamp(),
    });
    tx.set(gsupDb.collection("plan_history").doc("hist_swap_92_ok"), {
      historyId: "hist_swap_92_ok", planId, administrationId: MINYA_ZONE_ID,
      action: "PLAN_UPDATED", performedBy: GSUP_EMP, details: "نقل الشهر إلى ديسمبر", createdAt: NOW_MINUS_1S(),
    });
  }));

  // 2. Attempting to move planId into month 1/2028 (held by conflictPlanId) MUST fail
  await assertFails(gsupDb.runTransaction(async (tx) => {
    tx.update(gsupDb.collection("monthly_plans").doc(planId), {
      month: 1, year: 2028, status: "DRAFT", version: 3, updatedAt: NOW_MINUS_1S(),
    });
    tx.set(gsupDb.collection("monthly_plan_locks").doc(newMpLock), {
      lockId: newMpLock, planId, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      month: 12, year: 2027, active: false, updatedAt: serverTimestamp(),
    });
    tx.set(gsupDb.collection("monthly_plan_locks").doc(conflictMpLock), {
      lockId: conflictMpLock, planId, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      month: 1, year: 2028, active: true, updatedAt: serverTimestamp(),
    });
    tx.set(gsupDb.collection("plan_history").doc("hist_swap_92_fail"), {
      historyId: "hist_swap_92_fail", planId, administrationId: MINYA_ZONE_ID,
      action: "PLAN_UPDATED", performedBy: GSUP_EMP, details: "تضارب شهر", createdAt: NOW_MINUS_1S(),
    });
  }));

  // 3. EXEMPTED -> UPCOMING assignment update without probing missing old plan_assignment_locks succeeds
  await assertSucceeds(gsupDb.runTransaction(async (tx) => {
    const aSnap = await tx.get(gsupDb.collection("plan_assignments").doc(asgId));
    const pSnap = await tx.get(gsupDb.collection("monthly_plans").doc(planId));
    const admSnap = await tx.get(gsupDb.collection("administrations").doc("admin_a"));
    const sSnap = await tx.get(gsupDb.collection("schools").doc("inst_a1"));
    if (!aSnap.exists || !pSnap.exists || !admSnap.exists || !sSnap.exists) throw new Error("Missing refs");
    tx.update(gsupDb.collection("plan_assignments").doc(asgId), {
      schoolId: "inst_a1", targetDate: dNew, status: "UPCOMING", version: 2, updatedAt: NOW_MINUS_1S(),
    });
    tx.set(gsupDb.collection("plan_school_locks").doc(psLockId), {
      lockId: psLockId, planId, schoolId: "inst_a1", assignmentId: asgId,
      administrationId: "admin_a", supervisorId: GSUP_EMP, active: true, updatedAt: serverTimestamp(),
    });
    tx.set(gsupDb.collection("plan_assignment_locks").doc(newAsLock), {
      lockId: newAsLock, assignmentId: asgId, administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a1", dayKey: "2027-12-05", targetDate: dNew, active: true, updatedAt: serverTimestamp(),
    });
    tx.set(gsupDb.collection("plan_history").doc("hist_asg_92_unexempt"), {
      historyId: "hist_asg_92_unexempt", planId, administrationId: MINYA_ZONE_ID,
      action: "ASSIGNMENT_UPDATED", performedBy: GSUP_EMP, details: "تفعيل التكليف", createdAt: NOW_MINUS_1S(),
    });
  }));
});

test("Audit 93 (Blocking Security Fixes): Lock coupling on plans/assignments, concurrent exception_request_locks, GENERAL_ADMIN == ALL binding, and missing visits read denial", async () => {
  await seedGeneralSupervisorFixtures();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();
  const gsupDb = testEnv.authenticatedContext(GSUP_UID, { email: GSUP_EMAIL }).firestore();
  const unauthDb = testEnv.unauthenticatedContext().firestore();

  // 1. Atomic lock coupling: solo monthly_plans create without monthly_plan_locks MUST FAIL
  await assertFails(gsupDb.collection("monthly_plans").doc("plan_solo_nolock").set({
    planId: "plan_solo_nolock",
    month: 11,
    year: 2027,
    administrationId: MINYA_ZONE_ID,
    supervisorId: GSUP_EMP,
    status: "DRAFT",
    version: 1,
    createdBy: GSUP_EMP,
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
  }));
  // Mismatched monthly_plan_locks ID MUST FAIL
  await assertFails((() => {
    const b = gsupDb.batch();
    const wrongMpLock = mpLockIdFor(MINYA_ZONE_ID, GSUP_EMP, 2027, 12);
    b.set(gsupDb.collection("monthly_plans").doc("plan_wrong_mplock"), {
      planId: "plan_wrong_mplock",
      month: 11,
      year: 2027,
      administrationId: MINYA_ZONE_ID,
      supervisorId: GSUP_EMP,
      status: "DRAFT",
      version: 1,
      createdBy: GSUP_EMP,
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    b.set(gsupDb.collection("monthly_plan_locks").doc(wrongMpLock), {
      lockId: wrongMpLock,
      planId: "plan_wrong_mplock",
      administrationId: MINYA_ZONE_ID,
      supervisorId: GSUP_EMP,
      month: 12,
      year: 2027,
      active: true,
      updatedAt: serverTimestamp(),
    });
    return b.commit();
  })());

  // Valid Zone plan creation with matching monthly_plan_locks succeeds
  await assertSucceeds(commitMonthlyPlanWithLock(gsupDb, {
    planId: "plan_93_coupled",
    month: 11,
    year: 2027,
    administrationId: MINYA_ZONE_ID,
    supervisorId: GSUP_EMP,
    status: "DRAFT",
    version: 1,
    createdBy: GSUP_EMP,
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
  }));

  // 2. Atomic lock coupling: non-EXEMPTED assignment without plan_assignment_locks MUST FAIL; EXEMPTED without plan_assignment_locks SUCCEEDS
  const d1 = Date.UTC(2027, 10, 14, 12, 0, 0);
  await assertFails((() => {
    const b = gsupDb.batch();
    b.set(gsupDb.collection("plan_assignments").doc("asg_93_no_aslock"), {
      assignmentId: "asg_93_no_aslock",
      planId: "plan_93_coupled",
      administrationId: "admin_a",
      supervisorId: GSUP_EMP,
      schoolId: "inst_a1",
      targetDate: d1,
      status: "UPCOMING",
      version: 1,
      updatedAt: serverTimestamp(),
    });
    b.set(gsupDb.collection("plan_school_locks").doc("pslock:plan_93_coupled:inst_a1"), {
      lockId: "pslock:plan_93_coupled:inst_a1",
      planId: "plan_93_coupled",
      schoolId: "inst_a1",
      assignmentId: "asg_93_no_aslock",
      administrationId: "admin_a",
      supervisorId: GSUP_EMP,
      active: true,
      updatedAt: serverTimestamp(),
    });
    return b.commit();
  })());

  // EXEMPTED assignment requires plan_school_locks but does NOT require plan_assignment_locks
  await assertSucceeds((() => {
    const b = gsupDb.batch();
    b.set(gsupDb.collection("plan_assignments").doc("asg_93_exempt_ok"), {
      assignmentId: "asg_93_exempt_ok",
      planId: "plan_93_coupled",
      administrationId: "admin_b",
      supervisorId: GSUP_EMP,
      schoolId: "school_b1",
      targetDate: d1,
      status: "EXEMPTED",
      version: 1,
      updatedAt: serverTimestamp(),
    });
    b.set(gsupDb.collection("plan_school_locks").doc("pslock:plan_93_coupled:school_b1"), {
      lockId: "pslock:plan_93_coupled:school_b1",
      planId: "plan_93_coupled",
      schoolId: "school_b1",
      assignmentId: "asg_93_exempt_ok",
      administrationId: "admin_b",
      supervisorId: GSUP_EMP,
      active: true,
      updatedAt: serverTimestamp(),
    });
    return b.commit();
  })());

  // 3. Concurrent Promise.all on exception_request_locks permits only 1 PENDING request per assignmentId & denies empty lock read
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("plan_assignments").doc("asg_93_exc_race").set({
      assignmentId: "asg_93_exc_race",
      planId: "plan_93_coupled",
      administrationId: "admin_a",
      supervisorId: GSUP_EMP,
      schoolId: "inst_a1",
      targetDate: d1 + 86400000,
      status: "UPCOMING",
      version: 1,
      updatedAt: NOW_MINUS_1S(),
    });
  });

  await assertFails(gsupDb.collection("exception_request_locks").doc("asg_93_exc_race").get());

  const submitExcAttempt = (excId) => {
    const b = gsupDb.batch();
    b.set(gsupDb.collection("exception_requests").doc(excId), {
      exceptionId: excId,
      supervisorId: GSUP_EMP,
      administrationId: "admin_a",
      schoolId: "inst_a1",
      planId: "plan_93_coupled",
      assignmentId: "asg_93_exc_race",
      reason: "عذر متزامن لاختبار القفل الذري",
      status: "PENDING",
      createdAt: NOW_MINUS_1S(),
      updatedAt: NOW_MINUS_1S(),
    });
    b.set(gsupDb.collection("exception_request_locks").doc("asg_93_exc_race"), {
      assignmentId: "asg_93_exc_race",
      exceptionId: excId,
      supervisorId: GSUP_EMP,
      administrationId: "admin_a",
      schoolId: "inst_a1",
      planId: "plan_93_coupled",
      active: true,
      updatedAt: serverTimestamp(),
    });
    return b.commit();
  };
  const excRaceResults = await Promise.allSettled([
    submitExcAttempt("exc_race_93_a"),
    submitExcAttempt("exc_race_93_b"),
    submitExcAttempt("exc_race_93_c"),
  ]);
  const excWinners = excRaceResults.filter((r) => r.status === "fulfilled").length;
  if (excWinners !== 1) {
    throw new Error(`Expected exactly 1 exception_request_locks winner, got ${excWinners}`);
  }
  await assertSucceeds(gsupDb.collection("exception_request_locks").doc("asg_93_exc_race").get());
  await assertFails(gsupDb.collection("exception_request_locks").doc("asg_93_exc_race").delete());

  // 4. GENERAL_ADMIN binding strictly requires administrationId == 'ALL' (rejects 'admin_a', 'all', etc.)
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("users").doc("badga001").set({
      uid: "uid_bad_ga_001",
      employeeId: "badga001",
      fullName: "مدير عام خاطئ",
      role: "GENERAL_ADMIN",
      administrationId: "admin_a",
      internalEmail: "emp.badga001@system.internal",
      isActive: true,
      isApproved: true,
      createdAt: NOW_MINUS_1S(),
    });
  });
  const badGaDb = testEnv.authenticatedContext("uid_bad_ga_001", { email: "emp.badga001@system.internal" }).firestore();
  await assertFails(badGaDb.collection("administrations").doc("admin_a").get());
  await assertFails(badGaDb.collection("users").doc("supa001").get());
  // Valid GENERAL_ADMIN with administrationId == 'ALL' retains full access
  await assertSucceeds(adminDb.collection("administrations").doc("admin_a").get());

  // 5. Missing visits/{visitId} get is denied for ALL roles while existing visit reads remain properly scoped
  for (const db of [unauthDb, adminDb, mgrADb, supADb, gsupDb]) {
    await assertFails(db.collection("visits").doc("vis_missing_audit93").get());
  }
  await assertSucceeds(adminDb.collection("visits").doc("visit_a1").get());
  await assertSucceeds(mgrADb.collection("visits").doc("visit_a1").get());
  await assertSucceeds(supADb.collection("visits").doc("visit_a1").get());
  await assertFails(gsupDb.collection("visits").doc("visit_a1").get());
});

test("Audit 94 (Phase 1): Update lock-coupling bypass prevention on monthly_plans and plan_assignments", async () => {
  await seedGeneralSupervisorFixtures();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();
  const mgrBDb = testEnv.authenticatedContext(MGR_B_UID, { email: MGR_B_EMAIL }).firestore();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();
  const gsupDb = testEnv.authenticatedContext(GSUP_UID, { email: GSUP_EMAIL }).firestore();

  const planId = "plan_94_zone";
  const conflictPlanId = "plan_94_conflict";
  const regPlanId = "plan_94_reg";
  const regPlanId2 = "plan_94_reg_2";
  const zonePlan2 = "plan_94_zone_2";
  const mpLock5 = mpLockIdFor(MINYA_ZONE_ID, GSUP_EMP, 2028, 5);
  const mpLock6 = mpLockIdFor(MINYA_ZONE_ID, GSUP_EMP, 2028, 6);
  const mpLock7 = mpLockIdFor(MINYA_ZONE_ID, GSUP_EMP, 2028, 7);
  const mpLock8 = mpLockIdFor(MINYA_ZONE_ID, GSUP_EMP, 2028, 8);
  const mpLock9 = mpLockIdFor(MINYA_ZONE_ID, GSUP_EMP, 2028, 9);
  const regLockSupA = mpLockIdFor("admin_a", SUP_A_EMP, 2028, 5);
  const regLockSupA2 = mpLockIdFor("admin_a", "supa002", 2028, 5);
  const regLockSupA3 = mpLockIdFor("admin_a", SUP_A_EMP, 2028, 6);
  const d10 = Date.UTC(2028, 4, 10, 12, 0, 0);
  const d10Later = Date.UTC(2028, 4, 10, 14, 0, 0);
  const d11 = Date.UTC(2028, 4, 11, 12, 0, 0);
  const d12 = Date.UTC(2028, 4, 12, 12, 0, 0);
  const d13 = Date.UTC(2028, 4, 13, 12, 0, 0);
  const d14 = Date.UTC(2028, 4, 14, 12, 0, 0);

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    const ts = NOW_MINUS_1S();
    await db.collection("users").doc("supa002").set({
      uid: "uid_sup_a_002", employeeId: "supa002", fullName: "موجه بديل أ",
      role: "SUPERVISOR", administrationId: "admin_a", internalEmail: "emp.supa002@system.internal",
      isActive: true, isApproved: true, createdAt: ts,
    });
    await db.collection("schools").doc("inst_a2").set({
      schoolId: "inst_a2", name: "معهد الفاروق", type: "INSTITUTE",
      administrationId: "admin_a", address: "شارع 2", isActive: true, createdAt: ts, updatedAt: ts,
    });
    await db.collection("schools").doc("inst_a3").set({
      schoolId: "inst_a3", name: "معهد الفتح أ", type: "INSTITUTE",
      administrationId: "admin_a", address: "شارع 3", isActive: true, createdAt: ts, updatedAt: ts,
    });
    await db.collection("schools").doc("inst_a4").set({
      schoolId: "inst_a4", name: "معهد الأمل أ", type: "INSTITUTE",
      administrationId: "admin_a", address: "شارع 4", isActive: true, createdAt: ts, updatedAt: ts,
    });
    await db.collection("monthly_plans").doc(planId).set({
      planId, month: 5, year: 2028, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      status: "DRAFT", version: 1, createdBy: GSUP_EMP, createdAt: ts, updatedAt: ts,
    });
    await db.collection("monthly_plan_locks").doc(mpLock5).set({
      lockId: mpLock5, planId, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      month: 5, year: 2028, active: true, updatedAt: ts,
    });
    await db.collection("monthly_plans").doc(conflictPlanId).set({
      planId: conflictPlanId, month: 6, year: 2028, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      status: "DRAFT", version: 1, createdBy: GSUP_EMP, createdAt: ts, updatedAt: ts,
    });
    await db.collection("monthly_plan_locks").doc(mpLock6).set({
      lockId: mpLock6, planId: conflictPlanId, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      month: 6, year: 2028, active: true, updatedAt: ts,
    });
    await db.collection("monthly_plans").doc(zonePlan2).set({
      planId: zonePlan2, month: 9, year: 2028, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      status: "DRAFT", version: 1, createdBy: GSUP_EMP, createdAt: ts, updatedAt: ts,
    });
    await db.collection("monthly_plan_locks").doc(mpLock9).set({
      lockId: mpLock9, planId: zonePlan2, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      month: 9, year: 2028, active: true, updatedAt: ts,
    });
    await db.collection("monthly_plans").doc(regPlanId).set({
      planId: regPlanId, month: 5, year: 2028, administrationId: "admin_a", supervisorId: SUP_A_EMP,
      status: "DRAFT", version: 1, createdBy: ADMIN_EMP, createdAt: ts, updatedAt: ts,
    });
    await db.collection("monthly_plan_locks").doc(regLockSupA).set({
      lockId: regLockSupA, planId: regPlanId, administrationId: "admin_a", supervisorId: SUP_A_EMP,
      month: 5, year: 2028, active: true, updatedAt: ts,
    });
    await db.collection("monthly_plans").doc(regPlanId2).set({
      planId: regPlanId2, month: 6, year: 2028, administrationId: "admin_a", supervisorId: SUP_A_EMP,
      status: "DRAFT", version: 1, createdBy: ADMIN_EMP, createdAt: ts, updatedAt: ts,
    });
    await db.collection("monthly_plan_locks").doc(regLockSupA3).set({
      lockId: regLockSupA3, planId: regPlanId2, administrationId: "admin_a", supervisorId: SUP_A_EMP,
      month: 6, year: 2028, active: true, updatedAt: ts,
    });
    await db.collection("plan_assignments").doc("asg_94_up").set({
      assignmentId: "asg_94_up", planId, administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a1", targetDate: d10, status: "UPCOMING", version: 1, updatedAt: ts,
    });
    await db.collection("plan_school_locks").doc(`pslock:${planId}:inst_a1`).set({
      lockId: `pslock:${planId}:inst_a1`, planId, schoolId: "inst_a1", assignmentId: "asg_94_up",
      administrationId: "admin_a", supervisorId: GSUP_EMP, active: true, updatedAt: ts,
    });
    const asLock10 = asLockIdFor("admin_a", GSUP_EMP, "inst_a1", d10);
    await db.collection("plan_assignment_locks").doc(asLock10).set({
      lockId: asLock10, assignmentId: "asg_94_up", administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a1", dayKey: "2028-05-10", targetDate: d10, active: true, updatedAt: ts,
    });
    await db.collection("plan_assignments").doc("asg_94_ex").set({
      assignmentId: "asg_94_ex", planId, administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a2", targetDate: d12, status: "EXEMPTED", version: 1, updatedAt: ts,
    });
    await db.collection("plan_school_locks").doc(`pslock:${planId}:inst_a2`).set({
      lockId: `pslock:${planId}:inst_a2`, planId, schoolId: "inst_a2", assignmentId: "asg_94_ex",
      administrationId: "admin_a", supervisorId: GSUP_EMP, active: true, updatedAt: ts,
    });
    await db.collection("plan_assignments").doc("asg_94_race_b").set({
      assignmentId: "asg_94_race_b", planId, administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a4", targetDate: d14, status: "UPCOMING", version: 1, updatedAt: ts,
    });
    await db.collection("plan_school_locks").doc(`pslock:${planId}:inst_a4`).set({
      lockId: `pslock:${planId}:inst_a4`, planId, schoolId: "inst_a4", assignmentId: "asg_94_race_b",
      administrationId: "admin_a", supervisorId: GSUP_EMP, active: true, updatedAt: ts,
    });
    const asLock14 = asLockIdFor("admin_a", GSUP_EMP, "inst_a4", d14);
    await db.collection("plan_assignment_locks").doc(asLock14).set({
      lockId: asLock14, assignmentId: "asg_94_race_b", administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a4", dayKey: "2028-05-14", targetDate: d14, active: true, updatedAt: ts,
    });
  });

  // 1. Valid lock-preserving status-only update on monthly_plans
  await assertSucceeds(gsupDb.collection("monthly_plans").doc(planId).update({
    status: "PENDING_APPROVAL", version: 2, updatedAt: serverTimestamp(),
  }));

  // 2. Negative: monthly_plans month change WITHOUT new lock
  await assertFails(gsupDb.collection("monthly_plans").doc(planId).update({
    month: 7, version: 3, updatedAt: serverTimestamp(),
  }));

  // 3. Negative: monthly_plans month change WITH new lock but WITHOUT releasing old lock
  await assertFails((() => {
    const b = gsupDb.batch();
    b.update(gsupDb.collection("monthly_plans").doc(planId), {
      month: 7, version: 3, updatedAt: serverTimestamp(),
    });
    b.set(gsupDb.collection("monthly_plan_locks").doc(mpLock7), {
      lockId: mpLock7, planId, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      month: 7, year: 2028, active: true, updatedAt: serverTimestamp(),
    });
    return b.commit();
  })());

  // 4. Negative: monthly_plans month change WITH wrong owner on new lock
  await assertFails((() => {
    const b = gsupDb.batch();
    b.update(gsupDb.collection("monthly_plans").doc(planId), {
      month: 7, version: 3, updatedAt: serverTimestamp(),
    });
    b.update(gsupDb.collection("monthly_plan_locks").doc(mpLock5), {
      active: false, updatedAt: serverTimestamp(),
    });
    b.set(gsupDb.collection("monthly_plan_locks").doc(mpLock7), {
      lockId: mpLock7, planId: "wrong_plan_id", administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      month: 7, year: 2028, active: true, updatedAt: serverTimestamp(),
    });
    return b.commit();
  })());

  // 5. Negative: monthly_plans month change to duplicate month held by conflictPlanId
  await assertFails((() => {
    const b = gsupDb.batch();
    b.update(gsupDb.collection("monthly_plans").doc(planId), {
      month: 6, version: 3, updatedAt: serverTimestamp(),
    });
    b.update(gsupDb.collection("monthly_plan_locks").doc(mpLock5), {
      active: false, updatedAt: serverTimestamp(),
    });
    b.set(gsupDb.collection("monthly_plan_locks").doc(mpLock6), {
      lockId: mpLock6, planId, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      month: 6, year: 2028, active: true, updatedAt: serverTimestamp(),
    });
    return b.commit();
  })());

  // 6. Positive: monthly_plans valid lock-changing update (month 5 -> 7, release old + claim new)
  await assertSucceeds((() => {
    const b = gsupDb.batch();
    b.update(gsupDb.collection("monthly_plans").doc(planId), {
      month: 7, version: 3, updatedAt: serverTimestamp(),
    });
    b.update(gsupDb.collection("monthly_plan_locks").doc(mpLock5), {
      active: false, updatedAt: serverTimestamp(),
    });
    b.set(gsupDb.collection("monthly_plan_locks").doc(mpLock7), {
      lockId: mpLock7, planId, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      month: 7, year: 2028, active: true, updatedAt: serverTimestamp(),
    });
    return b.commit();
  })());

  // 7. Regular plan supervisorId change: solo fails, atomic lock swap succeeds
  await assertFails(adminDb.collection("monthly_plans").doc(regPlanId).update({
    supervisorId: "supa002", version: 2, updatedAt: serverTimestamp(),
  }));
  await assertSucceeds((() => {
    const b = adminDb.batch();
    b.update(adminDb.collection("monthly_plans").doc(regPlanId), {
      supervisorId: "supa002", version: 2, updatedAt: serverTimestamp(),
    });
    b.update(adminDb.collection("monthly_plan_locks").doc(regLockSupA), {
      active: false, updatedAt: serverTimestamp(),
    });
    b.set(adminDb.collection("monthly_plan_locks").doc(regLockSupA2), {
      lockId: regLockSupA2, planId: regPlanId, administrationId: "admin_a", supervisorId: "supa002",
      month: 5, year: 2028, active: true, updatedAt: serverTimestamp(),
    });
    return b.commit();
  })());

  // 8. Unauthorized lock releases MUST FAIL
  await assertFails(gsupDb.collection("monthly_plan_locks").doc(regLockSupA2).update({
    active: false, updatedAt: serverTimestamp(),
  }));
  await assertFails(mgrBDb.collection("monthly_plan_locks").doc(regLockSupA2).update({
    active: false, updatedAt: serverTimestamp(),
  }));
  await assertFails(supADb.collection("monthly_plan_locks").doc(regLockSupA2).update({
    active: false, updatedAt: serverTimestamp(),
  }));
  // Releasing lock without updating the plan MUST FAIL even for the owner
  await assertFails(gsupDb.collection("monthly_plan_locks").doc(mpLock7).update({
    active: false, updatedAt: serverTimestamp(),
  }));

  // 9. Concurrent conflicting monthly_plan updates into month 8/2028 -> exactly 1 succeeds
  const moveToMonth8 = (pid, oldLockId, oldVer) => {
    const b = gsupDb.batch();
    b.update(gsupDb.collection("monthly_plans").doc(pid), {
      month: 8, version: oldVer + 1, updatedAt: serverTimestamp(),
    });
    b.update(gsupDb.collection("monthly_plan_locks").doc(oldLockId), {
      active: false, updatedAt: serverTimestamp(),
    });
    b.set(gsupDb.collection("monthly_plan_locks").doc(mpLock8), {
      lockId: mpLock8, planId: pid, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      month: 8, year: 2028, active: true, updatedAt: serverTimestamp(),
    });
    return b.commit();
  };
  const mpRace = await Promise.allSettled([
    moveToMonth8(planId, mpLock7, 3),
    moveToMonth8(zonePlan2, mpLock9, 1),
  ]);
  const mpRaceWinners = mpRace.filter((r) => r.status === "fulfilled").length;
  if (mpRaceWinners !== 1) {
    throw new Error(`Expected exactly 1 concurrent plan move winner, got ${mpRaceWinners}`);
  }

  // Ensure planId is editable (still DRAFT/PENDING_APPROVAL) for assignment tests
  const asLock10 = asLockIdFor("admin_a", GSUP_EMP, "inst_a1", d10);
  const asLock10Later = asLockIdFor("admin_a", GSUP_EMP, "inst_a1", d10Later);
  const asLock11 = asLockIdFor("admin_a", GSUP_EMP, "inst_a1", d11);
  const asLock12 = asLockIdFor("admin_a", GSUP_EMP, "inst_a2", d12);
  const asLock13 = asLockIdFor("admin_a", GSUP_EMP, "inst_a3", d13);
  const asLock14 = asLockIdFor("admin_a", GSUP_EMP, "inst_a4", d14);

  // 10. Positive: same-UTC-day millis targetDate update updates existing assignment lock in place
  await assertSucceeds((() => {
    const b = gsupDb.batch();
    b.update(gsupDb.collection("plan_assignments").doc("asg_94_up"), {
      targetDate: d10Later, version: 2, updatedAt: serverTimestamp(),
    });
    b.set(gsupDb.collection("plan_assignment_locks").doc(asLock10Later), {
      lockId: asLock10Later, assignmentId: "asg_94_up", administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a1", dayKey: "2028-05-10", targetDate: d10Later, active: true, updatedAt: serverTimestamp(),
    });
    return b.commit();
  })());

  // 11. Negative: targetDate change to next day WITHOUT releasing old assignment lock
  await assertFails((() => {
    const b = gsupDb.batch();
    b.update(gsupDb.collection("plan_assignments").doc("asg_94_up"), {
      targetDate: d11, version: 3, updatedAt: serverTimestamp(),
    });
    b.set(gsupDb.collection("plan_assignment_locks").doc(asLock11), {
      lockId: asLock11, assignmentId: "asg_94_up", administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a1", dayKey: "2028-05-11", targetDate: d11, active: true, updatedAt: serverTimestamp(),
    });
    return b.commit();
  })());

  // 12. Negative: targetDate change to next day WITHOUT new assignment lock
  await assertFails(gsupDb.collection("plan_assignments").doc("asg_94_up").update({
    targetDate: d11, version: 3, updatedAt: serverTimestamp(),
  }));

  // 13. Positive: EXEMPTED -> EXEMPTED date update without plan_assignment_locks
  await assertSucceeds(gsupDb.collection("plan_assignments").doc("asg_94_ex").update({
    targetDate: d13, version: 2, updatedAt: serverTimestamp(),
  }));

  // 14. Negative: EXEMPTED -> UPCOMING WITHOUT plan_assignment_locks
  await assertFails(gsupDb.collection("plan_assignments").doc("asg_94_ex").update({
    status: "UPCOMING", version: 3, updatedAt: serverTimestamp(),
  }));

  // 15. Positive: EXEMPTED -> UPCOMING WITH valid plan_assignment_locks
  await assertSucceeds((() => {
    const b = gsupDb.batch();
    b.update(gsupDb.collection("plan_assignments").doc("asg_94_ex"), {
      targetDate: d12, status: "UPCOMING", version: 3, updatedAt: serverTimestamp(),
    });
    b.set(gsupDb.collection("plan_assignment_locks").doc(asLock12), {
      lockId: asLock12, assignmentId: "asg_94_ex", administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a2", dayKey: "2028-05-12", targetDate: d12, active: true, updatedAt: serverTimestamp(),
    });
    return b.commit();
  })());

  // 16. Negative: UPCOMING -> EXEMPTED WITHOUT releasing old plan_assignment_locks
  await assertFails(gsupDb.collection("plan_assignments").doc("asg_94_ex").update({
    status: "EXEMPTED", version: 4, updatedAt: serverTimestamp(),
  }));

  // 17. Positive: UPCOMING -> EXEMPTED WITH old plan_assignment_locks released
  await assertSucceeds((() => {
    const b = gsupDb.batch();
    b.update(gsupDb.collection("plan_assignments").doc("asg_94_ex"), {
      status: "EXEMPTED", version: 4, updatedAt: serverTimestamp(),
    });
    b.update(gsupDb.collection("plan_assignment_locks").doc(asLock12), {
      active: false, updatedAt: serverTimestamp(),
    });
    return b.commit();
  })());

  // 18. Negative: changing schoolId WITHOUT releasing old plan_school_locks
  await assertFails((() => {
    const b = gsupDb.batch();
    b.update(gsupDb.collection("plan_assignments").doc("asg_94_up"), {
      schoolId: "inst_a3", targetDate: d13, version: 3, updatedAt: serverTimestamp(),
    });
    b.update(gsupDb.collection("plan_assignment_locks").doc(asLock10), {
      active: false, updatedAt: serverTimestamp(),
    });
    b.set(gsupDb.collection("plan_school_locks").doc(`pslock:${planId}:inst_a3`), {
      lockId: `pslock:${planId}:inst_a3`, planId, schoolId: "inst_a3", assignmentId: "asg_94_up",
      administrationId: "admin_a", supervisorId: GSUP_EMP, active: true, updatedAt: serverTimestamp(),
    });
    b.set(gsupDb.collection("plan_assignment_locks").doc(asLock13), {
      lockId: asLock13, assignmentId: "asg_94_up", administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a3", dayKey: "2028-05-13", targetDate: d13, active: true, updatedAt: serverTimestamp(),
    });
    return b.commit();
  })());

  // 19. Negative: changing schoolId with WRONG owner in new lock
  await assertFails((() => {
    const b = gsupDb.batch();
    b.update(gsupDb.collection("plan_assignments").doc("asg_94_up"), {
      schoolId: "inst_a3", targetDate: d13, version: 3, updatedAt: serverTimestamp(),
    });
    b.update(gsupDb.collection("plan_school_locks").doc(`pslock:${planId}:inst_a1`), {
      active: false, updatedAt: serverTimestamp(),
    });
    b.update(gsupDb.collection("plan_assignment_locks").doc(asLock10), {
      active: false, updatedAt: serverTimestamp(),
    });
    b.set(gsupDb.collection("plan_school_locks").doc(`pslock:${planId}:inst_a3`), {
      lockId: `pslock:${planId}:inst_a3`, planId, schoolId: "inst_a3", assignmentId: "asg_94_ex",
      administrationId: "admin_a", supervisorId: GSUP_EMP, active: true, updatedAt: serverTimestamp(),
    });
    b.set(gsupDb.collection("plan_assignment_locks").doc(asLock13), {
      lockId: asLock13, assignmentId: "asg_94_up", administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a3", dayKey: "2028-05-13", targetDate: d13, active: true, updatedAt: serverTimestamp(),
    });
    return b.commit();
  })());

  // 20. Negative: duplicate school lock conflict (moving asg_94_up onto inst_a4 held by asg_94_race_b)
  await assertFails((() => {
    const b = gsupDb.batch();
    b.update(gsupDb.collection("plan_assignments").doc("asg_94_up"), {
      schoolId: "inst_a4", targetDate: d14, version: 3, updatedAt: serverTimestamp(),
    });
    b.update(gsupDb.collection("plan_school_locks").doc(`pslock:${planId}:inst_a1`), {
      active: false, updatedAt: serverTimestamp(),
    });
    b.update(gsupDb.collection("plan_assignment_locks").doc(asLock10), {
      active: false, updatedAt: serverTimestamp(),
    });
    b.set(gsupDb.collection("plan_school_locks").doc(`pslock:${planId}:inst_a4`), {
      lockId: `pslock:${planId}:inst_a4`, planId, schoolId: "inst_a4", assignmentId: "asg_94_up",
      administrationId: "admin_a", supervisorId: GSUP_EMP, active: true, updatedAt: serverTimestamp(),
    });
    b.set(gsupDb.collection("plan_assignment_locks").doc(asLock14), {
      lockId: asLock14, assignmentId: "asg_94_up", administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a4", dayKey: "2028-05-14", targetDate: d14, active: true, updatedAt: serverTimestamp(),
    });
    return b.commit();
  })());

  // 21. Concurrent conflicting school moves onto inst_a3 (same day) -> exactly 1 succeeds
  const moveToInstA3 = (asgId, oldSchoolId, oldAsLock, oldVer) => {
    const b = gsupDb.batch();
    b.update(gsupDb.collection("plan_assignments").doc(asgId), {
      schoolId: "inst_a3", targetDate: d13, version: oldVer + 1, updatedAt: serverTimestamp(),
    });
    b.update(gsupDb.collection("plan_school_locks").doc(`pslock:${planId}:${oldSchoolId}`), {
      active: false, updatedAt: serverTimestamp(),
    });
    b.update(gsupDb.collection("plan_assignment_locks").doc(oldAsLock), {
      active: false, updatedAt: serverTimestamp(),
    });
    b.set(gsupDb.collection("plan_school_locks").doc(`pslock:${planId}:inst_a3`), {
      lockId: `pslock:${planId}:inst_a3`, planId, schoolId: "inst_a3", assignmentId: asgId,
      administrationId: "admin_a", supervisorId: GSUP_EMP, active: true, updatedAt: serverTimestamp(),
    });
    b.set(gsupDb.collection("plan_assignment_locks").doc(asLock13), {
      lockId: asLock13, assignmentId: asgId, administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a3", dayKey: "2028-05-13", targetDate: d13, active: true, updatedAt: serverTimestamp(),
    });
    return b.commit();
  };
  const asgRace = await Promise.allSettled([
    moveToInstA3("asg_94_up", "inst_a1", asLock10, 2),
    moveToInstA3("asg_94_race_b", "inst_a4", asLock14, 1),
  ]);
  const asgRaceWinners = asgRace.filter((r) => r.status === "fulfilled").length;
  if (asgRaceWinners !== 1) {
    throw new Error(`Expected exactly 1 concurrent assignment move winner, got ${asgRaceWinners}`);
  }
});

test("Audit 95 (Phase 2): Header-first + chunk-of-3 multi-admin Zone plans stress test (1, 5, 10, 25, 100 assignments), 20-call limit check, duplicate & partial recovery", async () => {
  await seedGeneralSupervisorFixtures();
  const gsupDb = testEnv.authenticatedContext(GSUP_UID, { email: GSUP_EMAIL }).firestore();
  const adminIds = ["admin_a", "admin_b", "admin_c", "admin_d", "admin_e"];
  const totalInstitutes = 100;

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    const ts = NOW_MINUS_1S();
    for (const adm of adminIds) {
      if (adm === "admin_a" || adm === "admin_b") continue;
      await db.collection("administrations").doc(adm).set({
        administrationId: adm, name: `إدارة ${adm}`, managerName: "مدير",
        isActive: true, createdAt: ts, updatedAt: ts,
      });
    }
    const batch = db.batch();
    for (let i = 0; i < totalInstitutes; i++) {
      const adm = adminIds[i % adminIds.length];
      const sid = `inst_s_${String(i).padStart(3, "0")}`;
      batch.set(db.collection("schools").doc(sid), {
        schoolId: sid, name: `معهد ${i}`, type: "INSTITUTE",
        administrationId: adm, address: `عنوان ${i}`, isActive: true, createdAt: ts, updatedAt: ts,
      });
    }
    await batch.commit();
  });

  const commitChunk = (planId, items) => {
    if (items.length > 3) {
      const err = new Error("Exceeds 20 document access calls limit for batch (max 3 assignments per batch)");
      err.code = "permission-denied";
      return Promise.reject(err);
    }
    const b = gsupDb.batch();
    for (const item of items) {
      const psLockId = `pslock:${planId}:${item.schoolId}`;
      b.set(gsupDb.collection("plan_assignments").doc(item.assignmentId), {
        assignmentId: item.assignmentId,
        planId,
        administrationId: item.administrationId,
        supervisorId: GSUP_EMP,
        schoolId: item.schoolId,
        targetDate: item.targetDate,
        status: item.status,
        version: 1,
        updatedAt: serverTimestamp(),
      });
      b.set(gsupDb.collection("plan_school_locks").doc(psLockId), {
        lockId: psLockId,
        planId,
        schoolId: item.schoolId,
        assignmentId: item.assignmentId,
        administrationId: item.administrationId,
        supervisorId: GSUP_EMP,
        active: true,
        updatedAt: serverTimestamp(),
      });
      if (item.status !== "EXEMPTED") {
        const asLockId = asLockIdFor(item.administrationId, GSUP_EMP, item.schoolId, item.targetDate);
        const d = new Date(item.targetDate);
        const dayKey = `${d.getUTCFullYear()}-${String(d.getUTCMonth() + 1).padStart(2, "0")}-${String(d.getUTCDate()).padStart(2, "0")}`;
        b.set(gsupDb.collection("plan_assignment_locks").doc(asLockId), {
          lockId: asLockId,
          assignmentId: item.assignmentId,
          administrationId: item.administrationId,
          supervisorId: GSUP_EMP,
          schoolId: item.schoolId,
          dayKey,
          targetDate: item.targetDate,
          active: true,
          updatedAt: serverTimestamp(),
        });
      }
    }
    return b.commit();
  };

  const makeItems = (prefix, count, monthIndex, year) => {
    const items = [];
    for (let i = 0; i < count; i++) {
      const adm = adminIds[i % adminIds.length];
      const day = (i % 28) + 1;
      items.push({
        assignmentId: `${prefix}_asg_${String(i).padStart(3, "0")}`,
        administrationId: adm,
        schoolId: `inst_s_${String(i).padStart(3, "0")}`,
        targetDate: Date.UTC(year, monthIndex, day, 12, 0, 0),
        status: i % 10 === 9 ? "EXEMPTED" : "UPCOMING",
      });
    }
    return items;
  };

  const runChunkedPlanWorkflow = async (planId, month, year, count) => {
    // Step 1: Header-first in DRAFT with monthly_plan_locks (3 rule lookups)
    await assertSucceeds(commitMonthlyPlanWithLock(gsupDb, {
      planId, month, year, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      status: "DRAFT", version: 1, createdBy: GSUP_EMP, createdAt: serverTimestamp(), updatedAt: serverTimestamp(),
    }));
    // Step 2: Chunks of 3 (max 17 rule lookups <= 20, max 6 per op <= 10)
    const items = makeItems(planId, count, month - 1, year);
    for (let idx = 0; idx < items.length; idx += 3) {
      await assertSucceeds(commitChunk(planId, items.slice(idx, idx + 3)));
    }
    // Step 3: Finalize DRAFT -> PENDING_APPROVAL (2 rule lookups)
    await assertSucceeds(gsupDb.runTransaction(async (tx) => {
      tx.update(gsupDb.collection("monthly_plans").doc(planId), {
        status: "PENDING_APPROVAL", version: 2, updatedAt: serverTimestamp(),
      });
      tx.set(gsupDb.collection("plan_history").doc(`hist_${planId}_sub`), {
        historyId: `hist_${planId}_sub`, planId, administrationId: MINYA_ZONE_ID,
        action: "PLAN_SUBMITTED", performedBy: GSUP_EMP, details: "تقديم الخطة", createdAt: serverTimestamp(),
      });
    }));
    return items;
  };

  // Empirical check: chunk of 4 distinct admins exceeds 20 security-rule document access calls (1+1+4+4+4+4+4 = 22)
  await assertSucceeds(commitMonthlyPlanWithLock(gsupDb, {
    planId: "plan_95_limit_probe", month: 1, year: 2029, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
    status: "DRAFT", version: 1, createdBy: GSUP_EMP, createdAt: serverTimestamp(), updatedAt: serverTimestamp(),
  }));
  await assertFails(commitChunk("plan_95_limit_probe", makeItems("probe4", 4, 0, 2029)));

  // Stress test all required plan sizes: 1, 5, 10, 25, 100
  const sizes = [
    [1, 2, 2029],
    [5, 3, 2029],
    [10, 4, 2029],
    [25, 5, 2029],
    [100, 6, 2029],
  ];
  for (const [count, month, year] of sizes) {
    const pid = `plan_95_size_${count}`;
    const items = await runChunkedPlanWorkflow(pid, month, year, count);
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      const db = ctx.firestore();
      const pSnap = await db.collection("monthly_plans").doc(pid).get();
      if (!pSnap.exists || pSnap.data().status !== "PENDING_APPROVAL") {
        throw new Error(`Plan ${pid} expected PENDING_APPROVAL`);
      }
      if (pSnap.data().administrationId !== MINYA_ZONE_ID) {
        throw new Error(`Plan ${pid} must keep MINYA_AZHARI_ZONE`);
      }
      const asgSnap = await db.collection("plan_assignments").where("planId", "==", pid).get();
      if (asgSnap.size !== count) {
        throw new Error(`Plan ${pid} expected ${count} assignments, got ${asgSnap.size}`);
      }
      for (const doc of asgSnap.docs) {
        const expected = items.find((i) => i.assignmentId === doc.id);
        if (!expected || doc.data().administrationId !== expected.administrationId) {
          throw new Error(`Assignment ${doc.id} lost original administrationId`);
        }
      }
    });
  }

  // Duplicate institute across different dates in same plan MUST FAIL
  await assertFails(commitChunk("plan_95_size_1", [{
    assignmentId: "dup_inst_95",
    administrationId: "admin_a",
    schoolId: "inst_s_000",
    targetDate: Date.UTC(2029, 1, 20, 12, 0, 0),
    status: "UPCOMING",
  }]));

  // Concurrent race on same (planId, schoolId) -> exactly 1 succeeds
  const racePlanId = "plan_95_limit_probe";
  const raceResults = await Promise.allSettled([
    commitChunk(racePlanId, [{
      assignmentId: "race_95_a", administrationId: "admin_a", schoolId: "inst_s_000",
      targetDate: Date.UTC(2029, 0, 15, 12, 0, 0), status: "UPCOMING",
    }]),
    commitChunk(racePlanId, [{
      assignmentId: "race_95_b", administrationId: "admin_a", schoolId: "inst_s_000",
      targetDate: Date.UTC(2029, 0, 16, 12, 0, 0), status: "UPCOMING",
    }]),
  ]);
  if (raceResults.filter((r) => r.status === "fulfilled").length !== 1) {
    throw new Error("Expected exactly 1 concurrent assignment winner for same school in plan");
  }

  // Partial failure recovery: commit chunk 0, fail chunk 1 (SCHOOL type), confirm DRAFT, resume valid chunk 1, finalize
  const resumePid = "plan_95_resume";
  await assertSucceeds(commitMonthlyPlanWithLock(gsupDb, {
    planId: resumePid, month: 7, year: 2029, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
    status: "DRAFT", version: 1, createdBy: GSUP_EMP, createdAt: serverTimestamp(), updatedAt: serverTimestamp(),
  }));
  const resumeItems = makeItems(resumePid, 5, 6, 2029);
  await assertSucceeds(commitChunk(resumePid, resumeItems.slice(0, 3)));
  await assertFails(commitChunk(resumePid, [
    resumeItems[3],
    { assignmentId: "bad_school_95", administrationId: "admin_a", schoolId: "school_a1", targetDate: Date.UTC(2029, 6, 20, 12, 0, 0), status: "UPCOMING" },
  ]));
  // Plan remains DRAFT after mid-plan chunk failure
  const partialSnap = await gsupDb.collection("monthly_plans").doc(resumePid).get();
  if (partialSnap.data().status !== "DRAFT") {
    throw new Error("Partial plan must remain DRAFT after chunk failure");
  }
  // Resume valid remaining chunk and finalize
  await assertSucceeds(commitChunk(resumePid, resumeItems.slice(3, 5)));
  await assertSucceeds(gsupDb.collection("monthly_plans").doc(resumePid).update({
    status: "PENDING_APPROVAL", version: 2, updatedAt: serverTimestamp(),
  }));
});

test("Audit 96 (Phase 4): exception_request_locks atomic release on rejection, retry safety, stale inactive reuse, and unauthorized release denial", async () => {
  await seedGeneralSupervisorFixtures();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const mgrBDb = testEnv.authenticatedContext(MGR_B_UID, { email: MGR_B_EMAIL }).firestore();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();
  const gsupDb = testEnv.authenticatedContext(GSUP_UID, { email: GSUP_EMAIL }).firestore();

  const planId = "plan_96_exc";
  const d1 = Date.UTC(2028, 7, 10, 12, 0, 0);
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    const ts = NOW_MINUS_1S();
    await db.collection("monthly_plans").doc(planId).set({
      planId, month: 8, year: 2028, administrationId: MINYA_ZONE_ID, supervisorId: GSUP_EMP,
      status: "APPROVED", version: 2, createdBy: GSUP_EMP, createdAt: ts, updatedAt: ts,
    });
    await db.collection("plan_assignments").doc("asg_96_a").set({
      assignmentId: "asg_96_a", planId, administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a1", targetDate: d1, status: "UPCOMING", version: 1, updatedAt: ts,
    });
    await db.collection("plan_assignments").doc("asg_96_stale").set({
      assignmentId: "asg_96_stale", planId, administrationId: "admin_a", supervisorId: GSUP_EMP,
      schoolId: "inst_a1", targetDate: d1 + 86400000, status: "UPCOMING", version: 1, updatedAt: ts,
    });
    await db.collection("exception_request_locks").doc("asg_96_stale").set({
      assignmentId: "asg_96_stale", exceptionId: "exc_stale_old", supervisorId: GSUP_EMP,
      administrationId: "admin_a", schoolId: "inst_a1", planId, active: false, updatedAt: ts,
    });
  });

  const submitExc = (excId, asgId) => {
    const b = gsupDb.batch();
    b.set(gsupDb.collection("exception_requests").doc(excId), {
      exceptionId: excId, supervisorId: GSUP_EMP, administrationId: "admin_a",
      schoolId: "inst_a1", planId, assignmentId: asgId,
      reason: "عذر اختبار قفل الاستثناءات", status: "PENDING",
      createdAt: NOW_MINUS_1S(), updatedAt: NOW_MINUS_1S(),
    });
    b.set(gsupDb.collection("exception_request_locks").doc(asgId), {
      assignmentId: asgId, exceptionId: excId, supervisorId: GSUP_EMP,
      administrationId: "admin_a", schoolId: "inst_a1", planId,
      active: true, updatedAt: serverTimestamp(),
    });
    return b.commit();
  };

  // 1. Create active PENDING exception request
  await assertSucceeds(submitExc("exc_96_1", "asg_96_a"));

  // 2. Duplicate while PENDING blocked
  await assertFails(submitExc("exc_96_dup", "asg_96_a"));

  // 3. Unauthorized lock deactivation / replacement denied
  for (const db of [gsupDb, mgrBDb, supADb]) {
    await assertFails(db.collection("exception_request_locks").doc("asg_96_a").update({
      active: false, updatedAt: serverTimestamp(),
    }));
  }
  // Even owner manager cannot deactivate lock without rejecting the exception_request
  await assertFails(mgrADb.collection("exception_request_locks").doc("asg_96_a").update({
    active: false, updatedAt: serverTimestamp(),
  }));

  // 4. Solo reject without lock release MUST FAIL
  await assertFails(mgrADb.collection("exception_requests").doc("exc_96_1").update({
    status: "REJECTED", approvedBy: MGR_A_EMP, updatedAt: serverTimestamp(),
  }));

  // 5. Cross-admin manager cannot atomically reject & release
  await assertFails((() => {
    const b = mgrBDb.batch();
    b.update(mgrBDb.collection("exception_requests").doc("exc_96_1"), {
      status: "REJECTED", approvedBy: MGR_B_EMP, updatedAt: serverTimestamp(),
    });
    b.update(mgrBDb.collection("exception_request_locks").doc("asg_96_a"), {
      active: false, updatedAt: serverTimestamp(),
    });
    return b.commit();
  })());

  // 6. Atomic reject + lock release by owning administration manager SUCCEEDS
  await assertSucceeds((() => {
    const b = mgrADb.batch();
    b.update(mgrADb.collection("exception_requests").doc("exc_96_1"), {
      status: "REJECTED", approvedBy: MGR_A_EMP, updatedAt: serverTimestamp(),
    });
    b.update(mgrADb.collection("exception_request_locks").doc("asg_96_a"), {
      active: false, updatedAt: serverTimestamp(),
    });
    return b.commit();
  })());

  // 7. Concurrent retries after rejection -> EXACTLY 1 winner
  const retryResults = await Promise.allSettled([
    submitExc("exc_96_retry_1", "asg_96_a"),
    submitExc("exc_96_retry_2", "asg_96_a"),
    submitExc("exc_96_retry_3", "asg_96_a"),
  ]);
  if (retryResults.filter((r) => r.status === "fulfilled").length !== 1) {
    throw new Error("Expected exactly 1 concurrent retry winner after rejection");
  }

  // 8. Approve the winning retry and confirm lock cannot be deactivated or overwritten
  const winnerExcId = ["exc_96_retry_1", "exc_96_retry_2", "exc_96_retry_3"][
    retryResults.findIndex((r) => r.status === "fulfilled")
  ];
  await assertSucceeds(adminDb.collection("exception_requests").doc(winnerExcId).update({
    status: "APPROVED", approvedBy: ADMIN_EMP, updatedAt: serverTimestamp(),
  }));
  await assertFails(adminDb.collection("exception_request_locks").doc("asg_96_a").update({
    active: false, updatedAt: serverTimestamp(),
  }));
  await assertFails(submitExc("exc_96_after_approve", "asg_96_a"));

  // 9. Stale inactive lock can be safely reused by supervisor
  await assertSucceeds(submitExc("exc_96_reuse_stale", "asg_96_stale"));
});

test("Audit 97: Strict role-to-administrationId binding matrix enforced across create, update, and caller authorization", async () => {
  await seedGeneralSupervisorFixtures();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();

  // 1. ADMINISTRATION_MANAGER and SUPERVISOR reject both "ALL" and "MINYA_AZHARI_ZONE" on create
  for (const [docId, role, badAdmin] of [
    ["mgr_bad_all", "ADMINISTRATION_MANAGER", "ALL"],
    ["mgr_bad_zone", "ADMINISTRATION_MANAGER", MINYA_ZONE_ID],
    ["sup_bad_all", "SUPERVISOR", "ALL"],
    ["sup_bad_zone_2", "SUPERVISOR", MINYA_ZONE_ID],
    ["gsup_bad_all_2", "GENERAL_SUPERVISOR", "ALL"],
    ["gsup_bad_reg_2", "GENERAL_SUPERVISOR", "admin_a"],
  ]) {
    await assertFails(adminDb.collection("users").doc(docId).set({
      employeeId: docId,
      uid: `uid_${docId}`,
      fullName: "مستخدم غير صالح",
      role,
      administrationId: badAdmin,
      internalEmail: `emp.${docId}@system.internal`,
      isActive: true,
      isApproved: true,
      createdAt: NOW_MINUS_1S(),
    }));
  }

  // 2. Updates cannot violate role-to-administrationId bindings
  await assertFails(adminDb.collection("users").doc(MGR_A_EMP).update({
    administrationId: "ALL",
    updatedAt: NOW_MINUS_1S(),
  }));
  await assertFails(adminDb.collection("users").doc(MGR_A_EMP).update({
    administrationId: MINYA_ZONE_ID,
    updatedAt: NOW_MINUS_1S(),
  }));
  await assertFails(adminDb.collection("users").doc(SUP_A_EMP).update({
    administrationId: MINYA_ZONE_ID,
    updatedAt: NOW_MINUS_1S(),
  }));
  await assertFails(adminDb.collection("users").doc(GSUP_EMP).update({
    administrationId: "admin_a",
    updatedAt: NOW_MINUS_1S(),
  }));
  await assertFails(adminDb.collection("users").doc(GSUP_EMP).update({
    administrationId: "ALL",
    updatedAt: NOW_MINUS_1S(),
  }));
  await assertFails(adminDb.collection("users").doc(GSUP_EMP).update({
    role: "GENERAL_ADMIN",
    administrationId: "ALL",
    updatedAt: NOW_MINUS_1S(),
  }));

  // 3. GENERAL_ADMIN bound to MINYA_AZHARI_ZONE instead of "ALL" is denied all privileges
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("users").doc("badga97").set({
      uid: "uid_bad_ga_97",
      employeeId: "badga97",
      fullName: "مدير عام بربط خاطئ",
      role: "GENERAL_ADMIN",
      administrationId: MINYA_ZONE_ID,
      internalEmail: "emp.badga97@system.internal",
      isActive: true,
      isApproved: true,
      createdAt: NOW_MINUS_1S(),
    });
  });
  const badGaZoneDb = testEnv.authenticatedContext("uid_bad_ga_97", { email: "emp.badga97@system.internal" }).firestore();
  await assertFails(badGaZoneDb.collection("administrations").doc("admin_a").get());
  await assertFails(badGaZoneDb.collection("users").doc(SUP_A_EMP).get());
  await assertFails(badGaZoneDb.collection("system_settings").doc("global").get());
});

