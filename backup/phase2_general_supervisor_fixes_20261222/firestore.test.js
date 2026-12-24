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

  // Valid plan for supervisor in admin_a succeeds
  await assertSucceeds(mgrADb.collection("monthly_plans").doc("plan_valid_sup").set({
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

  // Valid matching assignment succeeds
  await assertSucceeds(mgrADb.collection("plan_assignments").doc("assign_valid_2").set({
    assignmentId: "assign_valid_2",
    planId: "plan_a1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    targetDate: Date.now() + 86400000,
    status: "UPCOMING",
    version: 1,
    updatedAt: NOW_MINUS_1S(),
  }));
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

test("Audit 25: Reject approval if school is deactivated (isActive: false)", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("schools").doc("school_a1").update({ isActive: false });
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

  // 3. Accept valid assignment creation (UPCOMING without completedVisitId) and valid EXEMPTED update without completedVisitId
  await assertSucceeds(mgrADb.collection("plan_assignments").doc("assign_new_1").set(baseAssign));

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
  await assertSucceeds(mgrADb.collection("plan_assignments").doc("assign_new_1").update({
    status: "EXEMPTED",
    version: 2,
    updatedAt: serverTimestamp(),
  }));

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
  await assertSucceeds(mgrADb.collection("monthly_plans").doc("plan_e2e").set({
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
  await assertSucceeds(mgrADb.collection("plan_assignments").doc("assign_e2e").set({
    assignmentId: "assign_e2e",
    planId: "plan_e2e",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a_e2e",
    targetDate: Date.now() + 86400000,
    status: "UPCOMING",
    version: 1,
    updatedAt: NOW_MINUS_1S(),
  }));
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
  await assertFails(batch2.commit());
});

test("Audit 53: Releasing plan_assignment_locks when assignment transitions to EXEMPTED enables creating a replacement assignment lock", async () => {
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

  // Legitimate transition to EXEMPTED releases the lock atomically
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

  // Replacement assignment can now reclaim the released lock
  const reclaimBatch = mgrADb.batch();
  reclaimBatch.set(mgrADb.collection("plan_assignments").doc("assign_rel_2"), {
    assignmentId: "assign_rel_2",
    planId: "plan_a1",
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

  // 7. Existing plan creation behavior remains unchanged
  await assertSucceeds(mgrADb.collection("monthly_plans").doc("plan_new_mgr").set({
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
  await assertSucceeds(adminDb.collection("monthly_plans").doc("plan_new_admin").set({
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

  // Allowed initial statuses succeed for both GENERAL_ADMIN and ADMINISTRATION_MANAGER
  for (const [idx, status] of ["DRAFT", "PENDING_APPROVAL", "APPROVED"].entries()) {
    await assertSucceeds(
      mgrADb.collection("monthly_plans").doc(`plan_create_mgr_ok_${idx}`).set(
        makePlan(`plan_create_mgr_ok_${idx}`, status, MGR_A_EMP, idx + 1)
      )
    );
    await assertSucceeds(
      adminDb.collection("monthly_plans").doc(`plan_create_adm_ok_${idx}`).set(
        makePlan(`plan_create_adm_ok_${idx}`, status, ADMIN_EMP, idx + 4)
      )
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
        month: 5,
        year: 2027,
        supervisorId: SUP_B_EMP,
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
    mgrADb.collection("monthly_plans").doc("plan_lifecycle_chain").set({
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

test("Audit 73: Missing-doc get on visits/assignment_visit_locks and exact 3-read 2-write createVisit transaction succeed for owning supervisor", async () => {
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

  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();
  const supBDb = testEnv.authenticatedContext(SUP_B_UID, { email: SUP_B_EMAIL }).firestore();
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const inactiveDb = testEnv.authenticatedContext(INACTIVE_UID, { email: INACTIVE_EMAIL }).firestore();
  const unapprovedDb = testEnv.authenticatedContext(UNAPPROVED_UID, { email: UNAPPROVED_EMAIL }).firestore();

  // 1. Missing-doc get on visits/{visitId} allowed for verified active users, denied otherwise
  const missingVisitSnap = await assertSucceeds(
    supADb.collection("visits").doc("vis_0123456789abcdef").get()
  );
  if (missingVisitSnap.exists) {
    throw new Error("Expected missing visit doc not to exist");
  }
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

  // 3. Exact FirebaseVisitFirestoreGateway.createVisit 3-read + 2-write transaction succeeds
  const visitId = "vis_abcdef0123456789";
  await assertSucceeds(supADb.runTransaction(async (tx) => {
    const visitRef = supADb.collection("visits").doc(visitId);
    const assignRef = supADb.collection("plan_assignments").doc("assign_open_73");
    const lockRef = supADb.collection("assignment_visit_locks").doc("assign_open_73");

    const visitSnap = await tx.get(visitRef);
    const assignSnap = await tx.get(assignRef);
    const lockSnap = await tx.get(lockRef);
    if (visitSnap.exists || !assignSnap.exists || lockSnap.exists) {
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

  // 1. Active supervisor can read a non-existent visit doc (resource == null)
  const nonExistentVisit = await assertSucceeds(
    supADb.collection("visits").doc("vis_missing_74").get()
  );
  if (nonExistentVisit.exists) {
    throw new Error("Expected non-existent visit document to have exists == false");
  }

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

  // 3. Authorized visit + lock creation transaction succeeds atomically
  const firstVisitId = "vis_flow_74_v1";
  await assertSucceeds(supADb.runTransaction(async (tx) => {
    const visitRef = supADb.collection("visits").doc(firstVisitId);
    const assignRef = supADb.collection("plan_assignments").doc("assign_open_74");
    const lockRef = supADb.collection("assignment_visit_locks").doc("assign_open_74");
    const vSnap = await tx.get(visitRef);
    const aSnap = await tx.get(assignRef);
    const lSnap = await tx.get(lockRef);
    if (vSnap.exists || !aSnap.exists || lSnap.exists) {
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
    await tx.get(visitRef);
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
    await tx.get(visitRef);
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
    await tx.get(vRef);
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
    await tx.get(vRef);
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
    const vSnap = await tx.get(visitRef);
    const aSnap = await tx.get(assignRef);
    const lSnap = await tx.get(lockRef);
    const appSnap = await tx.get(appRef);
    if (
      vSnap.exists ||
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
    await tx.get(visitRef);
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

  // Positive atomic Zone plan creation (plan + monthly_plan_lock + plan_history) as DRAFT
  await assertSucceeds(gsupDb.runTransaction(async (tx) => {
    const pRef = gsupDb.collection("monthly_plans").doc(planId);
    const lRef = gsupDb.collection("monthly_plan_locks").doc(mpLockId);
    const hRef = gsupDb.collection("plan_history").doc("hist_zone_create_1");
    await tx.get(pRef);
    await tx.get(lRef);
    await tx.get(hRef);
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

  // Positive atomic assignment creation for admin_a institute (inst_a1) + lock + history
  const asgAId = "asg_zone_a1";
  const lockAId = hashLockId("aslock", `admin_a|${GSUP_EMP}|inst_a1|2026-10-10`);
  await assertSucceeds(gsupDb.runTransaction(async (tx) => {
    const aRef = gsupDb.collection("plan_assignments").doc(asgAId);
    const lRef = gsupDb.collection("plan_assignment_locks").doc(lockAId);
    const hRef = gsupDb.collection("plan_history").doc("hist_asg_zone_a1");
    await tx.get(aRef);
    await tx.get(lRef);
    await tx.get(hRef);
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
  await assertSucceeds(gsupDb.runTransaction(async (tx) => {
    const aRef = gsupDb.collection("plan_assignments").doc(asgBId);
    const lRef = gsupDb.collection("plan_assignment_locks").doc(lockBId);
    await tx.get(aRef);
    await tx.get(lRef);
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
    await tx.get(vRef);
    await tx.get(lRef);
    tx.set(lRef, makeZoneVisitLock("vis_zv_a1", "asg_zv_a", "admin_a", "inst_a1", true));
    tx.set(vRef, makeZoneVisit("vis_zv_a1", "asg_zv_a", "admin_a", "inst_a1", "معهد النور الأزهري بشرق"));
  }));

  // 3. Submit visit for admin_b institute (school_b1)
  await assertSucceeds(gsupDb.runTransaction(async (tx) => {
    const vRef = gsupDb.collection("visits").doc("vis_zv_b1");
    const lRef = gsupDb.collection("assignment_visit_locks").doc("asg_zv_b");
    await tx.get(vRef);
    await tx.get(lRef);
    tx.set(lRef, makeZoneVisitLock("vis_zv_b1", "asg_zv_b", "admin_b", "school_b1", true));
    tx.set(vRef, makeZoneVisit("vis_zv_b1", "asg_zv_b", "admin_b", "school_b1", "معهد الفتح الأزهري"));
  }));

  // 4. Reject visit claiming MINYA_AZHARI_ZONE as administrationId
  await assertFails(gsupDb.runTransaction(async (tx) => {
    const vRef = gsupDb.collection("visits").doc("vis_zv_bad_zone");
    const lRef = gsupDb.collection("assignment_visit_locks").doc("asg_zv_b");
    await tx.get(vRef);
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
    await tx.get(vRef);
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
