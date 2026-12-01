# CRM Phase 5 — Offers (design)

## 1. Purpose and context

Phase 4 gave the CRM contacts, deals with a stage pipeline, and activity
logging. A deal could be moved to `OFFER_MADE` or `NEGOTIATION`, but the
offer itself (how much, what the seller countered with, under what
conditions, when the notary signing is) lived outside the CRM. This phase
records the offer process the agency already follows, so each deal's offer
and its progress to the notary sit on the deal alongside its activity log.

The offer also drives the deal's stage: logging or progressing an offer
moves the deal through `OFFER_MADE` → `NEGOTIATION` → `UNDER_CONTRACT` →
`CLOSED_WON` automatically, so agents don't keep two pipelines in step by
hand.

Source material: `docs/data-model.md` (v2, field table and pipeline for
`offer`), `docs/superpowers/specs/2026-11-06-crm-foundation-design.md`
(feature scope in section 6, build phase ordering in section 7), and the
Phase 4 design (`2026-11-26-crm-phase4-leads-contacts-design.md`), whose
deal-stage conventions this phase builds on.

### Goals

- An agent can log a deal's offer, see the buyer's offer and the seller's
  counter side by side during negotiation, and move the offer through its
  pipeline up to completion at the notary.
- The deal's stage follows the offer automatically.
- Rejected and withdrawn offers carry a reason, and either can be
  resubmitted on the same record.
- The Deals list shows where each deal's offer stands without opening it.

### Non-goals

- Offer paperwork (reserva, compromís, escriptura uploads and their
  signature status): deferred to a later phase (section 9).
- A full history of every offer as separate rows: the data model's "one
  current offer per deal, updated in place" stands; history lives in the
  audit log.
- A formal state machine beyond the rules in section 4.

### Anti-goals

- The deal stage and the offer status drifting apart through normal use.
  The automatic sync exists so agents never have to update both by hand.
- An old rejection/withdrawal reason or a stale counter showing next to a
  live, resubmitted offer.

## 2. Decisions made during brainstorming

- **The offer drives the deal stage automatically** (section 5). The
  manual stage dropdown on the deal page keeps working for corrections and
  never changes the offer.
- **The offer lives in an "Offer" section on the deal detail page**, not a
  page of its own. A deal has at most one offer, so a separate page would
  only ever hold one record.
- **No role restriction**, same as every Phase 3/4 feature: any logged-in
  user can log and edit offers.
- **Only one ordering rule is enforced:** once an offer has reached
  `ACCEPTED` or later (`ACCEPTED`, `UNDER_CONDITIONS`, `NOTARY_SCHEDULED`,
  `COMPLETED`), it can't be moved to `REJECTED` or `WITHDRAWN`. That's the
  data model's "exits at any point before Accepted". Every other status
  change is free, matching Phase 4's deal stages.
- **`NOTARY_SCHEDULED` requires a notary date.**
- **`REJECTED` and `WITHDRAWN` each require a reason** (e.g. "financing
  fell through", "buyer backed out"), the same pattern as a deal's
  cold/lost reasons in Phase 4.
- **Rejected and withdrawn offers are both resubmittable the same way:**
  the agent edits the same offer back to `SUBMITTED` with a new amount. No
  new row is created, and the audit log keeps every earlier amount and
  status.
- **Separate offer and counter amounts.** `amount` is the buyer's offer;
  a new `counter_amount` holds the seller's counter. Both are shown side
  by side during negotiation.
- **`status_reason` is cleared on resubmission**, so an old reason never
  shows next to a live offer. The audit log keeps it.
- **Logging an offer on a `COLD` or `CLOSED_LOST` deal reactivates it**
  to `OFFER_MADE`. An offer means the deal is live again.
- **EUR only.** `currency` stays in the table (default `EUR`, per the data
  model) but there's no currency picker. Amounts display as €.
- **The linked property's asking price is shown next to the offer
  amount** in the Offer section.
- **The Deals list gets an "Offer" column** showing each deal's offer
  status and amount.
- **Documents are out of scope** for this phase (section 9).

## 3. Approaches considered

The user handed the how to the builder; the pick below is the builder's
call.

- **A. A nested offer resource under the deal (picked).** New `offer`
  package with `OfferController` at `/api/deals/{dealId}/offer` (`GET`,
  `POST`, `PATCH`), mirroring how activities are nested under deals in
  Phase 4. The offer service updates the deal's stage in the same
  transaction. `DealResponse` gains a small offer summary for the Deals
  list column. Keeps offer validation separate from `DealController`'s
  already-busy `update()`, and the URL shape says "one offer per deal".
- **B. Fold offer fields into the deal.** Offer fields on `DealResponse`
  and `PATCH /api/deals/{id}`. Fewer endpoints, but it tangles offer
  status rules with deal stage rules in one method, and the data model
  already treats `offer` as its own table. Rejected.
- **C. A top-level `/api/offers` resource** with `dealId` in the body.
  Conventional REST, but it invites "list all offers" and "many offers per
  deal" thinking that the unique `deal_id` rules out, and every caller
  already starts from a deal. Rejected.

## 4. Data model / migration

One new Flyway migration, `V5__create_offer_table.sql`, creating `offer`
per `docs/data-model.md`, plus the two columns this phase's decisions add
(`counter_amount`, `status_reason`). `document` is not created this phase.

```sql
CREATE TABLE offer (
    id uuid PRIMARY KEY,
    agency_id uuid NOT NULL REFERENCES agency(id),
    deal_id uuid NOT NULL UNIQUE REFERENCES deal(id),
    amount numeric(14,2) NOT NULL CHECK (amount > 0),
    counter_amount numeric(14,2) CHECK (counter_amount > 0),
    currency text NOT NULL DEFAULT 'EUR',
    status text NOT NULL DEFAULT 'SUBMITTED' CHECK (status IN
        ('SUBMITTED','COUNTERED','ACCEPTED','UNDER_CONDITIONS',
         'NOTARY_SCHEDULED','COMPLETED','REJECTED','WITHDRAWN')),
    status_reason text,
    submitted_date date NOT NULL DEFAULT current_date,
    notary_date date,
    conditions text,
    notes text,
    created_by_user_id uuid NOT NULL REFERENCES app_user(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX offer_agency_id_idx ON offer (agency_id);
```

The `UNIQUE` on `deal_id` already gives it an index, so no separate
`deal_id` index is created.

`docs/data-model.md`'s `offer` table is updated to list `counter_amount`
and `status_reason`, so the reference doc matches the schema.

## 5. Offer status rules and deal-stage sync

### Creating an offer

`POST /api/deals/{dealId}/offer`:

- 404 if the deal doesn't exist.
- 409 if the deal already has an offer.
- 400 if the deal has no linked property: "Link a property to this deal
  before logging an offer." (Builder's call: an offer is always on a
  specific property, and the asking-price comparison needs one.)
- `amount` is required and must be > 0 (400 otherwise).
- `submittedDate` defaults to today if omitted. `conditions` and `notes`
  are optional.
- Status is always `SUBMITTED` on create (builder's call). An agent
  entering an offer that's already further along creates it, then moves
  it on.
- `created_by_user_id` is the acting user. `currency` is always `EUR`.
- Two simultaneous creates for the same deal: the loser hits the
  `deal_id` unique constraint, which is returned as 409, not 500.
- **How "today" is computed.** Every backend "today" default in this
  phase uses Andorra's calendar date, worked out explicitly on the
  server. That covers `submittedDate` on create and `submittedDate` on
  resubmission. The rules:
  - It is computed as `LocalDate.now(clock)`, where `clock` is a single
    `java.time.Clock` bean defined as
    `Clock.system(ZoneId.of("Europe/Andorra"))`.
  - That bean goes in a new `config/ClockConfig.java` and is injected
    into `OfferController`, so tests can swap in a fixed clock.
  - The zone is never taken from `ZoneId.systemDefault()`, the JVM's or
    the OS's `TZ` setting, or a no-argument `LocalDate.now()`.
  - Nothing from the request is used to work it out, including headers
    such as `Accept-Language`, a client time-zone header, or the
    browser's offset.
  - The SQL default (`DEFAULT current_date`, which follows the Postgres
    session's time zone) is never relied on. The app always writes
    `submitted_date` explicitly.
  - When the client sends a `submittedDate`, it is taken as-is: a plain
    calendar date with no time zone conversion.

  Why: Phase 4's activity form originally built its default timestamp
  from `toISOString()` (UTC). It saved activities 1–2 hours in the past
  until the bug was fixed. The server may run in UTC on Oracle Cloud,
  where a no-argument `LocalDate.now()` would give yesterday's date
  between midnight and 01:00/02:00 Andorra time.

### Updating an offer

`PATCH /api/deals/{dealId}/offer`, with omit-means-unchanged semantics like
every other PATCH in the app. Editable: `amount`, `counterAmount`,
`status`, `statusReason`, `submittedDate`, `notaryDate`, `conditions`,
`notes`. Validation, all evaluated against the offer as it would be after
the request:

| Rule | Response |
|---|---|
| `amount` or `counterAmount` present and ≤ 0 | 400 |
| `status` → `REJECTED` or `WITHDRAWN` while the current status is `ACCEPTED`, `UNDER_CONDITIONS`, `NOTARY_SCHEDULED` or `COMPLETED` | 409 |
| `status` → `REJECTED` or `WITHDRAWN` without a non-blank `statusReason` in the same request | 400 |
| `status` → `NOTARY_SCHEDULED` with no `notaryDate` in the request and none already on the offer | 400 |
| `status` → `COUNTERED` with no `counterAmount` in the request and none already on the offer | 400 (builder's call: the side-by-side view is the point of the field) |

On a status change:

- **Into `REJECTED`/`WITHDRAWN`:** `status_reason` is set from the
  request.
- **Out of `REJECTED`/`WITHDRAWN` to any other status (resubmission):**
  `status_reason` and `counter_amount` are cleared (builder's call on the
  counter: the seller's earlier counter no longer applies to a new offer),
  and `submitted_date` resets to today (Andorra date, computed as above)
  unless the request supplies one.
  The new `amount` comes from the request if given. A new amount is
  expected but not enforced.
- Other fields (`counter_amount` after leaving `COUNTERED`, `notary_date`)
  are left as they are.

### Deal-stage sync

After a create, or an update whose `status` changed, the deal's stage is
set from the offer's new status:

| Offer status | Deal stage |
|---|---|
| `SUBMITTED` (including on create and on resubmission) | `OFFER_MADE` |
| `COUNTERED` | `NEGOTIATION` |
| `ACCEPTED`, `UNDER_CONDITIONS`, `NOTARY_SCHEDULED` | `UNDER_CONTRACT` |
| `COMPLETED` | `CLOSED_WON` |
| `REJECTED`, `WITHDRAWN` | unchanged |

- The sync applies whatever the deal's current stage is, including
  `COLD` and `CLOSED_LOST` (reactivation). Coming out of `COLD`/
  `CLOSED_LOST` leaves `cold_reason`/`cold_marked_*`/`lost_reason` in place
  as history, exactly like a manual move out of those stages in Phase 4.
- If the mapped stage equals the current stage, the deal isn't touched.
- An update that doesn't change `status` (e.g. only amount or conditions)
  never touches the deal.
- The offer save and the deal stage change happen in one transaction.
- Moving the deal's stage manually (dropdown, Mark as cold, Close as lost)
  never changes the offer.

Known and accepted: because only the `ACCEPTED`-and-later → exit rule is
enforced, an agent could move an accepted offer back to `SUBMITTED` and
then reject it. That's the "everything else moves freely" decision, not a
gap. The audit log shows each step.

## 6. Backend components

- **`offer` package**: `Offer` JPA entity, `OfferStatus` enum,
  `OfferRepository` (`findByDealId`), `CreateOfferRequest`,
  `UpdateOfferRequest`, `OfferResponse`.
- **`OfferController`** at `/api/deals/{dealId}/offer`:
  - `GET`: the deal's offer, 404 if the deal doesn't exist or has no
    offer.
  - `POST`: create, per section 5. Returns 201.
  - `PATCH`: update, per section 5.
  - `OfferResponse` carries every offer field plus `createdByUserFullName`
    and `propertyAskingPrice` (the `price` of the deal's *current*
    property, so it follows the deal if its property is changed later).
  - The deal-stage sync lives in a small `OfferStageSync` component (or a
    private method in the controller; builder's call), keeping the
    status → stage table in one place.
- **Audit:** every offer create and update writes an audit row with
  `entityType = "OFFER"`, using the same changed-fields JSON as
  `DealController.update()`. An automatic stage change writes its own
  `DEAL` `UPDATE` row with `{"stage": {"from": …, "to": …}, "triggeredBy":
  "OFFER"}`, so the deal's audit history explains why the stage moved.
- **`DealResponse`** gains `offerStatus` and `offerAmount` (both null when
  the deal has no offer), filled by `DealController.toResponse()` via
  `OfferRepository.findByDealId`. That's one more lookup per row, the same
  N+1 pattern accepted in Phase 4.

## 7. Frontend components

- **`lib/offers.ts`**: `OFFER_STATUSES`, `Offer` type mirroring
  `OfferResponse`, `fetchOffer(dealId)` (returns null on 404),
  `createOffer(dealId, input)`, `updateOffer(dealId, input)`, and a shared
  `formatEuro(amount)` helper.
- **`lib/deals.ts`**: `DealSummary` gains `offerStatus` and
  `offerAmount`.
- **`app/deals/[id]/OfferSection.tsx`**, rendered inside
  `DealDetailView` between the stage controls and the Activity section:
  - **No offer yet:** "No offer yet." plus a "Log offer" form: amount
    (required), submitted date (defaults to today), conditions, notes. If
    the deal has no property, the form is replaced by "Link a property to
    this deal before logging an offer" with a link to the deal's edit
    page.
  - **Offer exists:** a summary showing asking price, offer amount,
    counter amount (when set), status, reason (when `REJECTED`/
    `WITHDRAWN`), submitted date, notary date (when set), conditions,
    notes, and who logged it. Below it, an "Update offer" form holding
    every editable field and a status `<select>`. Choosing `COUNTERED`
    shows the counter-amount field as required, `NOTARY_SCHEDULED` the
    notary-date field, and `REJECTED`/`WITHDRAWN` a required reason field.
    `REJECTED`/`WITHDRAWN` options are disabled once the offer is
    `ACCEPTED` or later. One "Save" sends a single PATCH.
  - After any successful create or update, the section tells
    `DealDetailView` to refetch the deal, so the stage dropdown shows the
    synced stage immediately.
  - API errors (400/409 messages) show inline, the same way
    `DealDetailView` shows deal errors.

  ```
  Offer
    Asking price     €350,000
    Offer            €320,000        Counter  €340,000
    Status           COUNTERED       Submitted 2026-12-01
    Conditions       Subject to mortgage approval
    Logged by        Eva E2E-Agent
  ── Update offer ──────────────────────────────
    Status [COUNTERED ▾]  Offer [320000]  Counter [340000]
    Notary date [    ]  Conditions [...]  Notes [...]
    [Save]
  ```

- **`/deals` list:** a new "Offer" column showing e.g. "COUNTERED —
  €320,000", or blank when the deal has no offer.

## 8. Testing

Backend (run on the user's machine, same pattern as Phases 1–4; test data
uses synthetic markers so cleanup can't touch real records):

- Creating an offer succeeds with status `SUBMITTED` and today's
  submitted date by default, writes an `OFFER` `CREATE` audit row, and
  moves the deal to `OFFER_MADE` with a `DEAL` `UPDATE` audit row marked
  `triggeredBy: OFFER`.
- Creating an offer on a deal that already has one returns 409. On a deal
  with no property it returns 400. On a nonexistent deal it returns 404.
  With a missing or non-positive amount it returns 400.
- Creating an offer on a `COLD` deal moves it to `OFFER_MADE` and leaves
  `coldReason` in place.
- Each status → stage mapping in section 5: `COUNTERED` → `NEGOTIATION`,
  `ACCEPTED`/`UNDER_CONDITIONS`/`NOTARY_SCHEDULED` → `UNDER_CONTRACT`,
  `COMPLETED` → `CLOSED_WON`; `REJECTED`/`WITHDRAWN` leave the stage
  unchanged.
- An amount-only update doesn't change the deal stage or write a `DEAL`
  audit row.
- `COUNTERED` without a counter amount returns 400; with one, it's
  saved and returned.
- `NOTARY_SCHEDULED` without a notary date returns 400; with one, it
  succeeds.
- `REJECTED` and `WITHDRAWN` without a reason return 400; with one, the
  reason is saved.
- `REJECTED`/`WITHDRAWN` from `ACCEPTED` (and from `COMPLETED`) return
  409.
- Resubmitting a `REJECTED` offer (and a `WITHDRAWN` one) as `SUBMITTED`
  with a new amount clears `statusReason` and `counterAmount`, resets
  `submittedDate` to today, and moves the deal back to `OFFER_MADE`.
- "Today" defaults use the injected Andorra clock: with a fixed clock set
  to 2026-12-01T23:30:00Z (00:30 on 2026-12-02 in Andorra), a create with
  no `submittedDate` saves `2026-12-02`, and so does a resubmission.
- `GET` returns 404 for a deal with no offer.
- `GET /api/deals` and `GET /api/deals/{id}` include `offerStatus`/
  `offerAmount`, null for a deal without an offer.
- A non-ADMIN user can create and update offers.

Frontend (Jest/RTL):

- `OfferSection` with no offer renders the Log offer form and submits it.
  With a deal that has no property, it shows the link-a-property message
  instead.
- With an offer, it renders the summary including asking price and
  counter amount, and submits an update.
- Choosing `COUNTERED`/`NOTARY_SCHEDULED`/`REJECTED` shows the matching
  required field. `REJECTED`/`WITHDRAWN` are disabled for an `ACCEPTED`
  offer.
- After a save, the deal is refetched and the new stage is shown.
- The Deals list renders the Offer column.

One manual full-stack pass: log an offer on a deal and confirm the stage
moves to `OFFER_MADE`. Counter it (stage → `NEGOTIATION`), then reject
it with a reason and resubmit with a new amount (reason and counter
cleared, stage → `OFFER_MADE`). Accept it and confirm Rejected/Withdrawn
are unavailable. Schedule the notary with a date, then complete it (stage
→ `CLOSED_WON`). Confirm the Deals list's Offer column at each step.
Repeat logging an offer on a `COLD` deal, and once as a non-admin AGENT.

## 9. Explicitly out of scope for this phase

- The `document` entity and offer paperwork uploads (reserva, compromís,
  escriptura) with signature status: a later phase.
- Multiple offers per deal or a browsable offer history beyond the audit
  log.
- Deleting an offer.
- Clearing an optional field back to null via PATCH (e.g. removing a
  notary date). Omit-means-unchanged semantics carry over from Phase 4.
- Currencies other than EUR.
- Role-based restrictions on offers.
- Offer status changes driven by the deal stage (the sync is one-way:
  offer → deal).
- Multi-agency scoping enforcement (Postgres RLS), the standing deferral.

## 10. Left to the builder

- Exact component split (`OfferStageSync` vs a private method), DTO
  shapes beyond the fields named above, and error message wording.
- Euro formatting details (`Intl.NumberFormat` locale).
- Layout and styling of the Offer section (plain elements like the rest of
  the app; the Phase 7 dashboard UI restyles everything later).
