// Số liệu của báo cáo unit test v1.1 (bảng 79, bảng 80). build-docx.cjs và build-tables.cjs đọc từ đây.
const t79 = [
  ['No', 'Subsystem / Repository', 'Technology Stack', 'Test Runner', 'Test Suites', 'Total Tests', 'Passed', 'Failed', 'Status'],
  [1, 'LoadMaster_BE (Backend Services)', 'Spring Boot 4.1.1, Java 21', 'JUnit Jupiter 6.0.3 + Mockito 5.23 (Maven Surefire)', '305 unit test classes', '3,090', '3,090', '0', 'Passed – 0 failures (full run 05/12/2026)'],
  [2, 'OptimizeService (3D Solver Engine)', 'FastAPI 0.162, Python 3.12 (Dockerfile)', 'Pytest 9.2.0', '92 test files', '1,165', '1,165', '0', 'Passed – 0 failures (full run 05/12/2026)'],
  [3, 'LoadMaster_FE (Web Portal)', 'React 19.2, TypeScript 6.0, Vite 8', 'Vitest 5 + React Testing Library 16', '636 test files', '5,556', '5,556', '0', 'Passed – 0 failures (full run 05/12/2026)'],
  [4, 'LoadMaster_Mobile (Mobile App)', 'React Native 0.86.3, Expo SDK 57', 'Jest 29.7 (jest-expo) + RNTL 14', '241 suites', '1,840', '1,840', '0', 'Passed – 0 failures (full run 05/12/2026)'],
  ['Total', 'Total Full-Stack Solution', 'Multi-Stack Unified Platform', 'All Test Frameworks', '1,274 test files', '11,651 unit tests', '11,651', '0', 'All unit tests passed'],
];

// ---- Bảng 80: 48 dòng của v1.0 (số giữ nguyên, mã UC đổi theo SRS cuối) + dòng mới của v1.1
const OLD = [
  ['SignIn', 'UC-95', 57, 28, 28, 1], ['ForgotPass', 'UC-96', 23, 2, 15, 6], ['ResetPass', 'UC-97, UC-98', 13, 2, 5, 6],
  ['GuestInquiry', 'UC-91', 12, 8, 4, 0], ['TrialRequest', 'UC-94', 15, 7, 7, 1], ['TrialApprove', 'UC-79, UC-83', 15, 3, 10, 2],
  ['SignAgreement', 'UC-56', 13, 9, 3, 1], ['SelfRegister', 'UC-92', 35, 16, 17, 2], ['CreateUserAccount', 'UC-58', 17, 5, 9, 3],
  ['UpdateUserStatus', 'UC-59', 3, 2, 1, 0], ['ResetUserPassword', 'UC-59', 2, 1, 1, 0], ['UpdateCompanyProfile', 'UC-55', 7, 3, 3, 1],
  ['CreateWarehouse (no automated unit test)', 'UC-70', 0, 0, 0, 0], ['ManageWarehouseCustomers', 'UC-40', 1, 0, 1, 0],
  ['SubscribePlanVNPay', 'UC-61', 40, 31, 8, 1], ['PaymentWebhook', 'UC-63', 24, 16, 8, 0], ['DeductRefundCredits', 'UC-60, UC-62', 27, 17, 7, 3],
  ['CreateVehicleType3D', 'UC-9', 26, 11, 7, 8], ['RegisterVehicle', 'UC-10', 6, 2, 4, 0], ['UpdateVehicleStatus', 'UC-10', 10, 6, 4, 0],
  ['CreateCustomer', 'UC-8', 7, 6, 1, 0], ['DeliveryRequirements', 'UC-11', 22, 11, 10, 1], ['PackageStackingRule', 'UC-36', 25, 14, 11, 0],
  ['CreateCargoPackage', 'UC-37', 18, 5, 10, 3], ['BulkImportCSV', 'UC-38', 17, 6, 5, 6], ['CreateTrip', 'UC-14', 7, 5, 0, 2],
  ['AssignPackagesToTrip (only Docker integration tests; no unit test)', 'UC-12', 0, 0, 0, 0], ['OptimizeRouteGoongMaps', 'UC-15', 17, 13, 4, 0],
  ['TripPreValidation', 'UC-19', 24, 11, 11, 2], ['Solve3DLoadOptimization', 'UC-18', 23, 16, 7, 0], ['ManualNudge3DPlan', 'UC-24', 13, 12, 1, 0],
  ['Approve3DLoadPlan', 'UC-25', 34, 11, 23, 0], ['WarehouseBayScanStaging', 'UC-42', 18, 10, 8, 0], ['PlacementGuided3D', 'UC-43', 26, 4, 13, 9],
  ['DeviationShortage', 'UC-44', 15, 8, 6, 1], ['CompleteLoadingAndSeal', 'UC-45', 8, 6, 2, 0], ['StreamRealtimeGPS', 'UC-49', 5, 2, 3, 0],
  ['ConfirmUnloadPOD', 'UC-48', 31, 18, 12, 1], ['ReportRoadException', 'UC-52', 5, 2, 3, 0], ['RerouteTripDynamic', 'UC-27', 9, 6, 3, 0],
  ['CreateSupportTicket', 'UC-7', 30, 14, 15, 1], ['ResolveSupportTicket', 'UC-85', 5, 2, 3, 0],
  ['ExecutiveAnalyticsKPI (+1 in v1.1)', 'UC-67', 14, 8, 3, 3],
  ['OnRoadPickupSubmit (feature removed from product; no test)', '–', 0, 0, 0, 0], ['Evaluate10PickupRules (feature removed from product; no test)', '–', 0, 0, 0, 0],
  ['ConfigurePayrollRates', 'UC-72', 56, 8, 22, 26], ['LockMonthlyPayroll', 'UC-74', 59, 28, 26, 5], ['InAppNotifications', 'UC-6', 31, 19, 11, 1],
];
const NEW = [
  ['RerunOptimization (1 credit, new seed)', 'UC-23', 31, 15, 10, 6],
  ['CompareDistinctPlansABC', 'UC-22', 10, 6, 0, 4],
  ['SolverObstaclesUltimateTier', 'UC-18', 57, 32, 6, 19],
  ['ParallelCandidateSolving', 'UC-18', 81, 71, 4, 6],
  ['FastUnloadFeasibilityCheck', 'UC-25', 9, 3, 4, 2],
  ['ManageWarehousePayroll (penalty, KPI)', 'UC-106, UC-107', 19, 8, 7, 4],
  ['ManageDispatcherPayroll (penalty)', 'UC-104, UC-105', 14, 5, 6, 3],
  ['PlannerAutoReplay3D', 'UC-33', 7, 3, 0, 4],
  ['VanTruck3DModel', 'UC-32', 427, 249, 1, 177],
  ['PublicPricingPage', 'UC-90', 27, 12, 1, 14],
  ['ConfirmVehiclePresence', 'UC-111', 8, 4, 3, 1],
  ['ViewManageProfile (email change)', 'UC-2, UC-3', 10, 5, 3, 2],
  ['MobileReadableText (fonts, amounts)', 'NFR Usability', 17, 8, 1, 8],
  ['LoadEnvironmentConfig', 'NFR Deployment', 11, 5, 0, 6],
];

module.exports = { t79, OLD, NEW };
