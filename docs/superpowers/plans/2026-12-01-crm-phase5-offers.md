# CRM Phase 5 — Offers Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Record each deal's single current offer (buyer's amount, seller's counter, conditions, notary date) and its status pipeline from Submitted to Completed. The offer's status automatically drives the deal's stage.

**Architecture:**
- **Backend:** a new `offer` package (entity, repository, DTOs, controller) nested under deals at `/api/deals/{dealId}/offer`, the same nesting Phase 4 used for activities.
  - A small `OfferStageSync` component owns the offer-status → deal-stage table, and writes the deal's stage change and its audit row in the same transaction as the offer save.
  - A single `Clock` bean pinned to `Europe/Andorra` supplies every "today" default.
  - `DealResponse` gains a two-field offer summary for the Deals list.
- **Frontend:** a new `OfferSection` component embedded in the existing deal detail view, backed by a new `lib/offers.ts`, plus one extra column on `/deals`.

**Tech Stack:**
- Backend: Spring Boot 3.3 / Spring Data JPA / Flyway, Java 21.
- Frontend: Next.js 16 / TypeScript / Jest + RTL.
- No new libraries.

**Spec:** `docs/superpowers/specs/2026-12-01-crm-phase5-offers-design.md`

## Global Constraints

- **One offer per deal.** `offer.deal_id` is `UNIQUE`. The offer is updated in place, never re-inserted. History lives only in the audit log (design §2, §4).
- **No role restriction.** Any authenticated user may create and update offers (design §2).
- **Only one ordering rule.** `REJECTED`/`WITHDRAWN` are refused with **409** while the current status is `ACCEPTED`, `UNDER_CONDITIONS`, `NOTARY_SCHEDULED` or `COMPLETED`. Every other status change is free. Do **not** add a rule closing the ACCEPTED → SUBMITTED → REJECTED path (design §5, user ruling).
- **Required fields on update:** `REJECTED`/`WITHDRAWN` require a non-blank `statusReason`, `NOTARY_SCHEDULED` requires a notary date, and `COUNTERED` requires a counter amount. The last two are satisfied either by the request or by a value already on the offer. A missing field gets **400** (design §5).
- **Creating an offer:**
  - The offer always starts as `SUBMITTED`. `currency` is always `"EUR"`.
  - The deal must have a property: otherwise 400 with "Link a property to this deal before logging an offer."
  - A second offer on the same deal gets 409, including a lost race on the unique constraint (design §5).
- **Resubmission** (out of `REJECTED`/`WITHDRAWN` into any other status) clears `statusReason` and `counterAmount`. It resets `submittedDate` to today unless the request supplies one (design §5).
- **Offer status → deal stage:**

  | Offer status | Deal stage |
  |---|---|
  | `SUBMITTED` | `OFFER_MADE` |
  | `COUNTERED` | `NEGOTIATION` |
  | `ACCEPTED`, `UNDER_CONDITIONS`, `NOTARY_SCHEDULED` | `UNDER_CONTRACT` |
  | `COMPLETED` | `CLOSED_WON` |
  | `REJECTED`, `WITHDRAWN` | unchanged |

  - The sync applies from any current stage, including `COLD`/`CLOSED_LOST`. It leaves `coldReason`/`coldMarked*`/`lostReason` untouched.
  - It runs only on create or on an actual status change, and never when the mapped stage already equals the current stage.
  - It is one-way: manual deal-stage changes never touch the offer (design §5).
- **How "today" is computed:**
  - Every backend "today" is `LocalDate.now(clock)`, where `clock` is the single bean `Clock.system(ZoneId.of("Europe/Andorra"))` from `config/ClockConfig.java`.
  - Never use `ZoneId.systemDefault()`, the no-arg `LocalDate.now()`, request headers, or the SQL `DEFAULT current_date`.
  - The app always writes `submitted_date` explicitly. A client-supplied `submittedDate` is a plain date, used as-is (design §5).
- **Audit:**
  - Offer create/update write `entityType = "OFFER"` audit rows.
  - An automatic stage change writes a separate `"DEAL"` `UPDATE` row whose JSON is exactly `{"stage":{"from":<old>,"to":<new>},"triggeredBy":"OFFER"}` (design §6).
- **Error messages reach the browser.** `server.error.include-message: always` is already set, so the frontend shows the backend's `message` for 400/409 responses (design §7).
- **Out of scope** (design §9):
  - documents/uploads
  - offer delete
  - multiple offers per deal
  - clearing fields to null via PATCH
  - non-EUR currencies
  - role gating
  - multi-agency RLS
- **Test markers** are synthetic: contact last names `Offer-*` and property codes `OFFER-P-*`. Cleanup deletes only rows carrying those markers, never `deleteAll()`.

## Review Focus

1. **Frontend "today" must be the local calendar date.** The Log offer form's default submitted date is built from local date parts, never `toISOString().slice(0, 10)`. The UTC version shows yesterday between midnight and 01:00/02:00 in Andorra, which is the Phase 4 activity bug again (Task 4: `defaults the submitted date to the local calendar date, not the UTC one`).
2. **A lost race on the second create** must surface as 409, not 500. `save()` alone defers the INSERT past the `try`, so use `saveAndFlush` inside the `try`, the same pattern as `PropertyController.create` (Task 1: `creatingASecondOfferWhenTheUniqueConstraintFiresReturns409`; the repository-level check covers the common case, and this test pins the flush).
3. **A reason resent on an already-REJECTED offer.** The agent re-saves `REJECTED` with corrected reason text. This must save the new reason, not trigger the "resubmission" clearing, and not move the deal (Task 2: `resendingRejectedWithANewReasonUpdatesTheReasonOnly`).
4. **The deal page shows a stale stage after an offer save.** The stage `<select>` must show the synced stage without a reload (Task 4: `refetches the deal after logging an offer so the stage select shows OFFER_MADE`).
5. **Amounts compared as strings.** `numeric(14,2)` reads back as `320000.00`, while the request sent `320000`. Backend tests compare with `isEqualByComparingTo`, never by string-matching the JSON (Tasks 1–2). The frontend formats with `formatEuro`, never raw (Task 4: `formats amounts as euros`).

---

### Task 1: Offer table, entity, clock, and the create/get endpoints with stage sync

**Files:**
- Create: `backend/src/main/resources/db/migration/V5__create_offer_table.sql`. The SQL is copied verbatim from design §4.
- Create: `backend/src/main/java/com/sweethomecompany/crm/config/ClockConfig.java`
- Create, all in `backend/src/main/java/com/sweethomecompany/crm/offer/`:
  - `Offer.java`
  - `OfferStatus.java`
  - `OfferRepository.java`
  - `CreateOfferRequest.java`
  - `OfferResponse.java`
  - `OfferStageSync.java`
  - `OfferController.java`
- Modify: `docs/data-model.md`. In the `offer` field table, add `counter_amount | numeric, nullable | seller's counter, set when COUNTERED` and `status_reason | text, nullable | required for REJECTED/WITHDRAWN; cleared on resubmission`.
- Test, all in `backend/src/test/java/com/sweethomecompany/crm/offer/`:
  - `OfferControllerTest.java`
  - `OfferStageSyncTest.java`, a plain unit test with no Spring context.
  - `OfferClockTest.java`

**Interfaces:**
- Consumes:
  - `DealRepository`, `Deal`, `DealStage`, `PropertyRepository`/`Property.getPrice(): BigDecimal`, `AppUserRepository`.
  - `AuditLogService.log(UUID agencyId, UUID actorId, AuditAction, String entityType, UUID entityId, String detailsJson)`.
  - `AppUserPrincipal`.
- Produces:
  - `enum OfferStatus { SUBMITTED, COUNTERED, ACCEPTED, UNDER_CONDITIONS, NOTARY_SCHEDULED, COMPLETED, REJECTED, WITHDRAWN }`, with:
    - `boolean isExit()`, true for REJECTED and WITHDRAWN;
    - `boolean isAcceptedOrLater()`, true for ACCEPTED, UNDER_CONDITIONS, NOTARY_SCHEDULED and COMPLETED.
  - `interface OfferRepository extends JpaRepository<Offer, UUID>` with `Optional<Offer> findByDealId(UUID dealId)`.
  - `record CreateOfferRequest(BigDecimal amount, LocalDate submittedDate, String conditions, String notes)`.
  - `record OfferResponse(UUID id, UUID dealId, BigDecimal amount, BigDecimal counterAmount, String currency, OfferStatus status, String statusReason, LocalDate submittedDate, LocalDate notaryDate, String conditions, String notes, UUID createdByUserId, String createdByUserFullName, BigDecimal propertyAskingPrice, Instant createdAt, Instant updatedAt)`, with `static OfferResponse from(Offer, AppUser createdBy, Property propertyOrNull)`.
  - `@Component OfferStageSync`:
    - `static Optional<DealStage> stageFor(OfferStatus status)`;
    - `void apply(Deal deal, OfferStatus newStatus, UUID actorId)`. It sets the stage, bumps `updatedAt`, saves the deal and writes the `triggeredBy: OFFER` audit row, doing nothing when `stageFor` is empty or equals `deal.getStage()`.
  - `@Bean Clock clock()` in `ClockConfig`.
  - `OfferController` at `@RequestMapping("/api/deals/{dealId}/offer")`, with `GET` and `POST`, plus package-private `Offer insertOrConflict(Offer)`. Task 2 adds `PATCH` to the same class.

- [ ] **Step 1: Write the failing tests**

`OfferStageSyncTest` has one test per row of the Global Constraints table:

```java
@Test void submittedMapsToOfferMade()            { assertThat(OfferStageSync.stageFor(SUBMITTED)).contains(DealStage.OFFER_MADE); }
@Test void counteredMapsToNegotiation()          { assertThat(OfferStageSync.stageFor(COUNTERED)).contains(DealStage.NEGOTIATION); }
@Test void acceptedThroughNotaryMapToUnderContract() {
    for (OfferStatus s : List.of(ACCEPTED, UNDER_CONDITIONS, NOTARY_SCHEDULED))
        assertThat(OfferStageSync.stageFor(s)).contains(DealStage.UNDER_CONTRACT);
}
@Test void completedMapsToClosedWon()            { assertThat(OfferStageSync.stageFor(COMPLETED)).contains(DealStage.CLOSED_WON); }
@Test void exitsLeaveTheStageAlone()             { assertThat(OfferStageSync.stageFor(REJECTED)).isEmpty(); assertThat(OfferStageSync.stageFor(WITHDRAWN)).isEmpty(); }
```

`OfferControllerTest` is `@SpringBootTest(webEnvironment = RANDOM_PORT)`. It copies `DealControllerTest`'s `loginAsAdmin`/`authedHeaders`/`createContact`/`createProperty` helpers and adds `String createDeal(Session, String contactId, String propertyIdOrNull)`.
- **Cleanup:** `@BeforeEach`/`@AfterEach`, for every contact whose last name is in `TEST_CONTACT_LAST_NAMES` (all `Offer-*`):
  1. delete each of its deals' offer via `offerRepository.findByDealId`;
  2. delete the deals;
  3. delete the contact.

  Then delete `OFFER-P-*` properties and their translations, exactly as `DealControllerTest` does.
- **Assertions:** amounts use `isEqualByComparingTo(new BigDecimal("320000"))` on the repository entity, per Review Focus 5.

```java
@Test void creatingAnOfferDefaultsToSubmittedAndTodayAndMovesTheDealToOfferMade()
// POST {"amount":320000} on a LEAD deal with a property → 201
// body: "status":"SUBMITTED", "currency":"EUR", "propertyAskingPrice" present
// repo: amount == 320000, submittedDate == LocalDate.now(ZoneId.of("Europe/Andorra")), createdByUserId == admin id
// deal stage == OFFER_MADE
// audit: an OFFER CREATE row for the offer id, and a DEAL UPDATE row for the deal
//   whose details contain "\"triggeredBy\":\"OFFER\"" and "\"to\":\"OFFER_MADE\""

@Test void creatingAnOfferWithAnExplicitSubmittedDateUsesIt()           // "submittedDate":"2026-11-20" → saved as 2026-11-20
@Test void creatingASecondOfferOnTheSameDealReturns409()
@Test void creatingASecondOfferWhenTheUniqueConstraintFiresReturns409()
// @Autowired OfferController; create one offer via POST; then build a second Offer entity for the same deal
// (new random id, all NOT NULL fields set) and call offerController.insertOrConflict(second) directly:
// assertThatThrownBy(...).isInstanceOf(ResponseStatusException.class)
//   .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
@Test void creatingAnOfferOnADealWithNoPropertyReturns400()             // body contains "Link a property to this deal before logging an offer."
@Test void creatingAnOfferOnANonexistentDealReturns404()
@Test void creatingAnOfferWithMissingOrNonPositiveAmountReturns400()    // {} and {"amount":0} and {"amount":-5}
@Test void creatingAnOfferOnAColdDealReactivatesItAndKeepsTheColdReason()
// PATCH the deal to COLD with coldReason "Offer-test cold" first; after the offer: stage OFFER_MADE, coldReason unchanged
@Test void getReturnsTheOfferAnd404WhenThereIsNone()
@Test void aNonAdminAgentCanCreateAnOffer()
// create AGENT "offer-agent@example.com" via POST /api/users as admin, ignoring a 409 if it already exists; log in as it; POST → 201
```

`OfferClockTest` is `@SpringBootTest(webEnvironment = RANDOM_PORT)`. It contains:
- a nested `@TestConfiguration` with `@Bean @Primary Clock fixedClock() { return Clock.fixed(Instant.parse("2026-12-01T23:30:00Z"), ZoneId.of("Europe/Andorra")); }`;
- its own `Offer-Clock*` markers and cleanup.

```java
@Test void createWithoutSubmittedDateUsesTheAndorraDateNotUtc()   // saved submittedDate == 2026-12-02
```

Task 2 adds the resubmission case to this class.

- [ ] **Step 2: Run the tests to verify they fail**

Run: `mvn test -Dtest='OfferControllerTest,OfferStageSyncTest,OfferClockTest'`
Expected: compilation failure, because the `offer` package doesn't exist yet.

- [ ] **Step 3: Implement**

- **`ClockConfig`:** `@Configuration` with `@Bean public Clock clock() { return Clock.system(ZoneId.of("Europe/Andorra")); }`.
- **`Offer`:** maps every column in the V5 SQL. `amount`/`counterAmount` are `BigDecimal`; `status` is `@Enumerated(EnumType.STRING)`.
- **`OfferController.create`:** `@PostMapping`, `@Transactional`, returns `ResponseEntity<OfferResponse>` with 201. It checks, in this order:
  1. the deal exists (404);
  2. `amount` is null or ≤ 0 (400 "Offer amount must be greater than zero");
  3. the deal has no property (400 with the exact copy above);
  4. `findByDealId` is present (409 "This deal already has an offer").

  It then builds the `Offer`:
  - `status` is `SUBMITTED` and `currency` is `"EUR"`;
  - `submittedDate` is the request's value, otherwise `LocalDate.now(clock)`;
  - `createdByUserId` is the actor; `createdAt`/`updatedAt` are `Instant.now()`.

  It saves through a package-private `Offer insertOrConflict(Offer offer)`, which calls `offerRepository.saveAndFlush(offer)` inside `try { … } catch (DataIntegrityViolationException e) { throw new ResponseStatusException(CONFLICT, "This deal already has an offer") }`. The test calls this method directly. `create` then writes the `OFFER` `CREATE` audit row, then calls `offerStageSync.apply(deal, SUBMITTED, actor.getId())`.
- **`OfferController.get`:** `@GetMapping`. Returns 404 if the deal is missing or has no offer.
- **`OfferStageSync.apply`:** builds the audit JSON with the injected `ObjectMapper` from a `LinkedHashMap` (`"stage"` → `Map.of("from", old, "to", new)`, then `"triggeredBy"` → `"OFFER"`). It uses `defaultAgencyId` from `@Value("${app.default-agency-id}")`.
- **`propertyAskingPrice`:** comes from `propertyRepository.findById(deal.getPropertyId())`, the deal's current property.

- [ ] **Step 4: Run the tests to verify they pass**

Run: `mvn test -Dtest='OfferControllerTest,OfferStageSyncTest,OfferClockTest'`
Expected: PASS, and the V5 migration applies cleanly on startup.

- [ ] **Step 5: Run the full backend suite**

Run: `mvn test`
Expected: PASS. All 97 Phase 4 tests are still green.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/resources/db/migration/V5__create_offer_table.sql backend/src/main/java/com/sweethomecompany/crm/config/ClockConfig.java backend/src/main/java/com/sweethomecompany/crm/offer/ backend/src/test/java/com/sweethomecompany/crm/offer/ docs/data-model.md
git commit -m "Add offer table and create/get endpoints with deal-stage sync"
```

---

### Task 2: Offer update — status rules, resubmission, and stage sync

**Files:**
- Create: `backend/src/main/java/com/sweethomecompany/crm/offer/UpdateOfferRequest.java`
- Modify: `backend/src/main/java/com/sweethomecompany/crm/offer/OfferController.java`, to add `update`.
- Test: `backend/src/test/java/com/sweethomecompany/crm/offer/OfferControllerTest.java` and `OfferClockTest.java`, adding tests to both.

**Interfaces:**
- Consumes: everything Task 1 produces.
- Produces:
  - `record UpdateOfferRequest(BigDecimal amount, BigDecimal counterAmount, OfferStatus status, String statusReason, LocalDate submittedDate, LocalDate notaryDate, String conditions, String notes)`. Every field is optional; omitting one means unchanged.
  - `@PatchMapping public OfferResponse update(@PathVariable UUID dealId, @RequestBody UpdateOfferRequest, @AuthenticationPrincipal AppUserPrincipal)`.

- [ ] **Step 1: Write the failing tests**

Each test starts from a freshly created offer. Most use `patch(dealId, json)` to reach a starting status first. `patch(dealId, json)` is a helper using `restTemplate.exchange(…, HttpMethod.PATCH, …)`.

```java
@Test void updatingOnlyTheAmountSavesItWithoutTouchingTheDealStage()
// deal is OFFER_MADE after create; PATCH {"amount":330000} → 200, amount 330000, stage still OFFER_MADE,
// exactly one DEAL UPDATE row with triggeredBy OFFER exists for this deal (the one from create)
@Test void counteredWithoutACounterAmountReturns400()
@Test void counteredWithACounterAmountSavesItAndMovesTheDealToNegotiation()   // counterAmount 340000
@Test void acceptedMovesTheDealToUnderContract()
@Test void underConditionsMovesTheDealToUnderContract()
@Test void notaryScheduledWithoutANotaryDateReturns400()
@Test void notaryScheduledWithANotaryDateSucceedsAndKeepsUnderContract()     // "notaryDate":"2027-01-15"
@Test void notaryScheduledSucceedsWhenTheOfferAlreadyHasANotaryDate()        // set notaryDate first, then status only
@Test void completedMovesTheDealToClosedWon()
@Test void rejectedWithoutAReasonReturns400()                                // also "statusReason":"   " → 400
@Test void withdrawnWithoutAReasonReturns400()
@Test void rejectedWithAReasonSavesItAndLeavesTheDealStageUnchanged()        // reason "Offer-test financing fell through"
@Test void withdrawnWithAReasonSavesItAndLeavesTheDealStageUnchanged()
@Test void rejectedOrWithdrawnFromAcceptedReturns409()
@Test void rejectedFromCompletedReturns409()
@Test void resubmittingARejectedOfferClearsReasonAndCounterAndMovesTheDealToOfferMade()
// COUNTERED(340000) → REJECTED(reason) → PATCH {"status":"SUBMITTED","amount":335000}
// → statusReason null, counterAmount null, amount 335000, submittedDate == Andorra today, stage OFFER_MADE
@Test void resubmittingAWithdrawnOfferBehavesTheSame()
@Test void resubmittingWithAnExplicitSubmittedDateUsesIt()
@Test void resendingRejectedWithANewReasonUpdatesTheReasonOnly()             // Review Focus 3
// REJECTED("first") → PATCH {"status":"REJECTED","statusReason":"second"} → reason "second", stage unchanged, no new DEAL audit row
@Test void anUpdateWritesAnOfferUpdateAuditRowWithTheChangedFields()         // details contain "\"amount\"" and "\"from\""
@Test void updatingANonexistentOfferReturns404()                             // deal with no offer
```

In `OfferClockTest`:

```java
@Test void resubmissionWithoutSubmittedDateUsesTheAndorraDateNotUtc()        // saved submittedDate == 2026-12-02
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `mvn test -Dtest='OfferControllerTest,OfferClockTest'`
Expected: FAIL. The new tests get 405 because `PATCH` isn't mapped yet.

- [ ] **Step 3: Implement `update`**

`update` is `@Transactional`. It loads the deal and offer (404 if either is missing), then validates in the following order, before mutating anything:
1. `amount`/`counterAmount` present and ≤ 0 → 400.
2. `status` is an exit and the current status `isAcceptedOrLater()` → 409, "An accepted offer can't be rejected or withdrawn".
3. `status` is an exit and `statusReason` is null or blank → 400.
4. `status == NOTARY_SCHEDULED` and both the request's and the offer's `notaryDate` are null → 400.
5. `status == COUNTERED` and both the request's and the offer's `counterAmount` are null → 400.

Then it applies the changes:
- It applies the plain fields, recording `{"from","to"}` for each changed one in a `LinkedHashMap`, exactly as `DealController.update` does.
- **Resubmission:** when the old status `isExit()`, a new status is present and that status is not an exit:
  - clear `statusReason` and `counterAmount`;
  - set `submittedDate` to the request's value, otherwise `LocalDate.now(clock)`.

  Apply this after the plain fields, so that a `counterAmount` sent in the same request is still cleared.
- **Entering an exit:** when the new status is an exit, set `statusReason` from the request.
- `statusReason` sent with a non-exit status is ignored.

Finally it saves, writes the `OFFER` `UPDATE` audit row if anything changed, and calls `offerStageSync.apply(deal, newStatus, actorId)` only if the status actually changed.

- [ ] **Step 4: Run the tests to verify they pass**

Run: `mvn test -Dtest='OfferControllerTest,OfferClockTest'`
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/com/sweethomecompany/crm/offer/ backend/src/test/java/com/sweethomecompany/crm/offer/
git commit -m "Add offer update with status rules, resubmission, and stage sync"
```

---

### Task 3: Offer summary on DealResponse

**Files:**
- Modify: `backend/src/main/java/com/sweethomecompany/crm/deal/DealResponse.java`, adding `String offerStatus` and `BigDecimal offerAmount` as the last two components. `from(...)` gains an `Offer offerOrNull` parameter.
- Modify: `backend/src/main/java/com/sweethomecompany/crm/deal/DealController.java`:
  - inject `OfferRepository`;
  - `toResponse` and `create` pass `findByDealId(...).orElse(null)` (always null in `create`).
- Test: `backend/src/test/java/com/sweethomecompany/crm/offer/OfferControllerTest.java`. These tests live here, not in `DealControllerTest`, so only the class that creates offers has to clean them up.

**Interfaces:**
- Consumes: `OfferRepository.findByDealId` (Task 1).
- Produces: JSON fields `offerStatus` (string or null) and `offerAmount` (number or null) on every `DealResponse`. Tasks 4 and 6 read them.

- [ ] **Step 1: Write the failing tests**

```java
@Test void dealDetailAndListIncludeTheOfferSummary()
// after create: GET /api/deals/{id} and that deal's entry in GET /api/deals have offerStatus "SUBMITTED", offerAmount 320000
@Test void aDealWithoutAnOfferHasNullOfferFields()
```

Assert the amount by parsing the body with the autowired `ObjectMapper` (`readTree`, then `.get("offerAmount").decimalValue()`) and comparing `isEqualByComparingTo(new BigDecimal("320000"))`. For the list, find the node whose `id` matches. Don't string-match the amount, because a DB read renders it as `320000.00`. `offerStatus` can be string-matched. The null case asserts `node.get("offerStatus").isNull()` and `node.get("offerAmount").isNull()`.

- [ ] **Step 2: Run the test to verify it fails**

Run: `mvn test -Dtest=OfferControllerTest`
Expected: FAIL, because the fields are absent.

- [ ] **Step 3: Implement** as described under Files.

- [ ] **Step 4: Run the full backend suite**

Run: `mvn test`
Expected: PASS. `DealControllerTest` and `ActivityControllerTest` are unaffected apart from the extra JSON fields.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/com/sweethomecompany/crm/deal/ backend/src/test/java/com/sweethomecompany/crm/offer/
git commit -m "Include offer status and amount in deal responses"
```

---

### Task 4: Frontend — offers client and the Offer section (log + summary)

**Files:**
- Create: `frontend/lib/offers.ts`
- Create: `frontend/app/deals/[id]/OfferSection.tsx`
- Modify: `frontend/app/deals/[id]/DealDetailView.tsx`. Render `<OfferSection deal={deal} onOfferSaved={…} />` between the stage buttons/error and the Activity `<section>`. `onOfferSaved` calls `fetchDeal(id).then(setDeal)`.
- Modify: `frontend/lib/deals.ts`. `DealSummary` gains `offerStatus: OfferStatus | null` and `offerAmount: number | null`.
- Test: create `frontend/app/deals/[id]/OfferSection.test.tsx`. Modify `frontend/app/deals/[id]/page.test.tsx`:
  - add `jest.mock("../../../lib/offers", …)` with `fetchOffer` resolving `null`;
  - add `offerStatus: null, offerAmount: null` to `BASE_DEAL`.

**Interfaces:**
- Consumes: `GET`/`POST`/`PATCH /api/deals/{dealId}/offer` (Tasks 1–2), the `DealDetail` offer fields (Task 3), and `fetchDeal`.
- Produces, in `lib/offers.ts`:
  - `OFFER_STATUSES` (as const, in enum order) and `type OfferStatus`;
  - `EXIT_STATUSES: OfferStatus[]` = `["REJECTED","WITHDRAWN"]`;
  - `ACCEPTED_OR_LATER: OfferStatus[]` = `["ACCEPTED","UNDER_CONDITIONS","NOTARY_SCHEDULED","COMPLETED"]`;
  - `type Offer`, mirroring `OfferResponse` field for field, with amounts as `number`;
  - `type CreateOfferInput = { amount: number; submittedDate?: string; conditions?: string; notes?: string }`, mirroring `CreateOfferRequest`;
  - `type UpdateOfferInput`, with every `UpdateOfferRequest` field optional: amounts as `number`, dates as `yyyy-MM-dd` strings;
  - `fetchOffer(dealId: string): Promise<Offer | null>`, returning null on 404;
  - `createOffer(dealId: string, input: CreateOfferInput): Promise<Offer>`;
  - `updateOffer(dealId: string, input: UpdateOfferInput): Promise<Offer>`;
  - `formatEuro(amount: number): string`, using `Intl.NumberFormat("ca-AD", { style: "currency", currency: "EUR", maximumFractionDigits: 0 })`;
  - `todayForDateInput(): string`, returning `yyyy-MM-dd` from `getFullYear`/`getMonth`/`getDate`.

  `createOffer`/`updateOffer` throw `Error(body.message)` when the response isn't OK. They fall back to "Could not save the offer." when the body has no message, the same pattern as `uploadMedia` in `lib/properties.ts`.
- Produces `OfferSection({ deal, onOfferSaved }: { deal: DealDetail; onOfferSaved: () => void })`. Task 5 extends it.

- [ ] **Step 1: Write the failing tests**

```tsx
describe("OfferSection", () => {
  it("with no offer, shows 'No offer yet.' and a Log offer form", async () => { });
  it("defaults the submitted date to the local calendar date, not the UTC one", async () => {
    // jest.useFakeTimers({ now: new Date(2026, 11, 2, 0, 30),
    //   doNotFake: ["setTimeout", "setInterval", "setImmediate", "nextTick", "queueMicrotask"] });
    // → #submittedDate value is "2026-12-02". On the dev machine (Andorra, UTC+1) a toISOString-based
    //   default gives "2026-12-01", so this fails for the Phase 4 bug. jest.useRealTimers() afterwards.
  });
  it("submitting the form calls createOffer with the amount, date, conditions and notes, then onOfferSaved", async () => { });
  it("shows the backend's error message when createOffer rejects", async () => { });
  it("with a deal that has no property, shows the link-a-property message linking to /deals/{id}/edit instead of the form", async () => { });
  it("with an offer, shows asking price, offer amount, counter amount, status and who logged it", async () => { });
  it("formats amounts as euros", async () => { }); // 320000 renders with "€" and grouping, no raw "320000"
  it("shows the reason only when the status is REJECTED or WITHDRAWN", async () => { });
});
```

Use ids `#offerAmount`, `#submittedDate`, `#conditions`, `#offerNotes` and the button text "Log offer". `#offerNotes` stays distinct from the activity form's `#notes`.

Add this to `page.test.tsx`, since it needs the real `DealDetailView`:

```tsx
it("refetches the deal after logging an offer so the stage select shows OFFER_MADE", async () => {
  // fetchDeal resolves BASE_DEAL (LEAD) first, then { ...BASE_DEAL, stage: "OFFER_MADE" };
  // fetchOffer resolves null; createOffer resolves an Offer; submit Log offer → #stage value "OFFER_MADE"
});
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `npm test -- "deals/\[id\]"`
Expected: FAIL, because `OfferSection` and `lib/offers` don't exist yet.

- [ ] **Step 3: Implement** `lib/offers.ts`, the read/log half of `OfferSection`, and the `DealDetailView` wiring as specified under Files and Interfaces.
- The summary is a `<dl>` with "Asking price", "Offer", "Counter" (only when set), "Status", "Reason" (only for exits), "Submitted", "Notary date" (only when set), "Conditions", "Notes" and "Logged by".
- The no-property copy is "Link a property to this deal before logging an offer", with a link to `/deals/{id}/edit`.

- [ ] **Step 4: Run the tests to verify they pass**

Run: `npm test -- "deals/\[id\]"`
Expected: PASS, including the existing `DealDetailView` tests.

- [ ] **Step 5: Commit**

```bash
git add frontend/lib/offers.ts frontend/lib/deals.ts "frontend/app/deals/[id]/"
git commit -m "Add offer section to deal detail page: log an offer and show its summary"
```

---

### Task 5: Frontend — the Update offer form

**Files:**
- Modify: `frontend/app/deals/[id]/OfferSection.tsx`
- Test: `frontend/app/deals/[id]/OfferSection.test.tsx`, adding tests.

**Interfaces:**
- Consumes: `updateOffer`, `EXIT_STATUSES` and `ACCEPTED_OR_LATER` (Task 4).
- Produces: nothing new for later tasks.

- [ ] **Step 1: Write the failing tests**

```tsx
it("shows an Update offer form prefilled from the offer", async () => { });
it("choosing COUNTERED shows a required counter amount field", async () => { });       // #counterAmount has required
it("choosing NOTARY_SCHEDULED shows a required notary date field", async () => { });   // #notaryDate has required
it("choosing REJECTED or WITHDRAWN shows a required reason field", async () => { });   // #statusReason has required
it("disables REJECTED and WITHDRAWN options when the offer is ACCEPTED or later", async () => { });
it("Save sends one updateOffer call with only the changed fields, then calls onOfferSaved", async () => { });
// change status to COUNTERED and counter to 340000 → updateOffer("d1", { status: "COUNTERED", counterAmount: 340000 })
it("shows the backend's 409 message when updateOffer rejects", async () => { });
```

The form uses ids `#offerStatus`, `#updateAmount`, `#counterAmount`, `#notaryDate`, `#statusReason`, `#updateConditions` and `#updateNotes`, and a "Save" button.

- [ ] **Step 2: Run the tests to verify they fail**

Run: `npm test -- OfferSection`
Expected: FAIL

- [ ] **Step 3: Implement**
- The form keeps local state initialised from the offer.
- On submit it builds an `UpdateOfferInput` containing only the fields that differ from the loaded offer.
- On success it replaces the local offer with the response and calls `onOfferSaved()`.
- Show the conditional fields as follows, adding `required` only when the selected status needs the field:
  - `#counterAmount` when the selected status is `COUNTERED` or the offer already has a counter amount;
  - `#notaryDate` when the selected status is `NOTARY_SCHEDULED` or the offer already has a notary date;
  - `#statusReason` only when an exit status is selected.

- [ ] **Step 4: Run the tests to verify they pass**

Run: `npm test -- "deals/\[id\]"`
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add "frontend/app/deals/[id]/OfferSection.tsx" "frontend/app/deals/[id]/OfferSection.test.tsx"
git commit -m "Add the update offer form with status-dependent required fields"
```

---

### Task 6: Frontend — Offer column on the Deals list

**Files:**
- Modify: `frontend/app/deals/page.tsx`
- Test: `frontend/app/deals/page.test.tsx`. Add a test and add `offerStatus`/`offerAmount` to its fixtures.

**Interfaces:**
- Consumes: `DealSummary.offerStatus`/`offerAmount` (Task 4's type change) and `formatEuro` (Task 4).

- [ ] **Step 1: Write the failing test**

```tsx
it("shows an Offer column with status and euro amount, blank for deals without an offer", async () => {
  // deal A: offerStatus "COUNTERED", offerAmount 320000 → its row has a cell containing "COUNTERED" and "€"
  // deal B: offerStatus null → its row's Offer cell (same column index as the "Offer" header) has empty text
});
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `npm test -- "app/deals/page"`
Expected: FAIL

- [ ] **Step 3: Implement.** Add an "Offer" `<th>` after "Stage". The cell shows `` `${offerStatus} — ${formatEuro(offerAmount)}` `` when `offerStatus` is set, otherwise it's empty.

- [ ] **Step 4: Run the full frontend suite**

Run: `npm test`
Expected: PASS. All 93 Phase 4 tests are still green.

- [ ] **Step 5: Commit**

```bash
git add frontend/app/deals/page.tsx frontend/app/deals/page.test.tsx
git commit -m "Add Offer column to the deals list"
```

---

### Task 7: Manual full-stack verification

There's no new code in this task. It's the end-to-end check from design §8.

- [ ] **Step 1:** Run `docker compose up -d` and start the backend and frontend. Confirm the V5 migration applied.
- [ ] **Step 2:** On a deal with a property, log an offer. Check that:
  - the submitted date defaults to today's local date;
  - the stage moves to `OFFER_MADE`;
  - the asking price shows.
- [ ] **Step 3:** Counter it with a counter amount. Check that both amounts show side by side and the stage is `NEGOTIATION`.
- [ ] **Step 4:** Reject it with a reason, then resubmit as Submitted with a new amount. Check that the reason and counter are gone and the stage is `OFFER_MADE`.
- [ ] **Step 5:** Accept it and confirm Rejected/Withdrawn are disabled. Move it to Notary scheduled with a date, then to Completed, and confirm the stage is `CLOSED_WON`.
- [ ] **Step 6:** Confirm the Deals list's Offer column at each step above.
- [ ] **Step 7:** Mark another deal cold, log an offer on it, and confirm it reactivates to `OFFER_MADE` with the cold reason still visible.
- [ ] **Step 8:** Try to log an offer on a deal with no property. The link-a-property message should show.
- [ ] **Step 9:** Repeat Step 2 as a non-admin AGENT.
- [ ] **Step 10:** Report back with what happened at each step, and confirm both full suites are green.

---

## Self-Review Notes

**Spec coverage:**
- §4 migration and data-model doc update → Task 1.
- §5 create rules, the "today" mechanism and stage sync → Task 1.
- §5 update rules and resubmission → Task 2.
- §6 `DealResponse` summary → Task 3; the rest of §6 → Tasks 1–2.
- §7 frontend → Tasks 4–6.
- §8 testing → woven into each task, plus Task 7.
- §9 exclusions are listed in Global Constraints. That includes the user's ruling not to close the ACCEPTED → SUBMITTED → REJECTED path.

**Type consistency:**
- `OfferResponse` (Task 1) matches `Offer` in `lib/offers.ts` (Task 4) field for field.
- `DealResponse.offerStatus`/`offerAmount` (Task 3) match `DealSummary` (Task 4), and Task 6 consumes them.
- `OfferStageSync.stageFor`/`apply` (Task 1) are reused unchanged in Task 2.
- `EXIT_STATUSES`/`ACCEPTED_OR_LATER` mirror `OfferStatus.isExit()`/`isAcceptedOrLater()`.

**Review Focus:** each of the five lines names its owning task and test.
