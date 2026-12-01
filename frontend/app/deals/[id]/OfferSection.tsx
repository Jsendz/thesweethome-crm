"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { DealDetail } from "../../../lib/deals";
import {
  ACCEPTED_OR_LATER,
  createOffer,
  EXIT_STATUSES,
  fetchOffer,
  formatEuro,
  Offer,
  OFFER_STATUSES,
  OfferStatus,
  todayForDateInput,
  updateOffer,
  UpdateOfferInput,
} from "../../../lib/offers";

type Props = {
  deal: DealDetail;
  // Called after every successful create/update, so the deal page can
  // refetch the deal and show the stage the offer just moved it to.
  onOfferSaved: () => void;
};

export default function OfferSection({ deal, onOfferSaved }: Props) {
  // undefined = still loading, null = this deal has no offer yet.
  const [offer, setOffer] = useState<Offer | null | undefined>(undefined);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    fetchOffer(deal.id)
      .then(setOffer)
      .catch((err) => setError(err instanceof Error ? err.message : "Could not load the offer."));
  }, [deal.id]);

  function handleSaved(saved: Offer) {
    setOffer(saved);
    setError(null);
    onOfferSaved();
  }

  return (
    <section>
      <h2>Offer</h2>
      {offer === null && !deal.propertyId && (
        <p>
          <Link href={`/deals/${deal.id}/edit`}>Link a property to this deal before logging an offer</Link>
        </p>
      )}
      {offer === null && deal.propertyId && (
        <LogOfferForm dealId={deal.id} onSaved={handleSaved} onError={setError} />
      )}
      {offer && <OfferSummary offer={offer} />}
      {offer && (
        // Keyed on updatedAt so the form re-initialises from each saved offer.
        <UpdateOfferForm key={offer.updatedAt} dealId={deal.id} offer={offer} onSaved={handleSaved} onError={setError} />
      )}
      {error && <p>{error}</p>}
    </section>
  );
}

function LogOfferForm({
  dealId,
  onSaved,
  onError,
}: {
  dealId: string;
  onSaved: (offer: Offer) => void;
  onError: (message: string) => void;
}) {
  const [amount, setAmount] = useState("");
  const [submittedDate, setSubmittedDate] = useState(todayForDateInput());
  const [conditions, setConditions] = useState("");
  const [notes, setNotes] = useState("");

  async function handleSubmit(event: React.FormEvent) {
    event.preventDefault();
    try {
      const created = await createOffer(dealId, {
        amount: Number(amount),
        submittedDate: submittedDate || undefined,
        conditions: conditions || undefined,
        notes: notes || undefined,
      });
      onSaved(created);
    } catch (err) {
      onError(err instanceof Error ? err.message : "Could not save the offer.");
    }
  }

  return (
    <>
      <p>No offer yet.</p>
      <form onSubmit={handleSubmit}>
        <label htmlFor="offerAmount">Offer amount (€)</label>
        <input
          id="offerAmount"
          type="number"
          min="1"
          required
          value={amount}
          onChange={(event) => setAmount(event.target.value)}
        />

        <label htmlFor="submittedDate">Submitted date</label>
        <input
          id="submittedDate"
          type="date"
          value={submittedDate}
          onChange={(event) => setSubmittedDate(event.target.value)}
        />

        <label htmlFor="conditions">Conditions</label>
        <textarea id="conditions" value={conditions} onChange={(event) => setConditions(event.target.value)} />

        <label htmlFor="offerNotes">Offer notes</label>
        <textarea id="offerNotes" value={notes} onChange={(event) => setNotes(event.target.value)} />

        <button type="submit">Log offer</button>
      </form>
    </>
  );
}

function UpdateOfferForm({
  dealId,
  offer,
  onSaved,
  onError,
}: {
  dealId: string;
  offer: Offer;
  onSaved: (offer: Offer) => void;
  onError: (message: string) => void;
}) {
  // A REJECTED/WITHDRAWN offer's counter is dead: the backend clears it on
  // resubmission, so it is never offered back as an editable value.
  const offerIsExit = EXIT_STATUSES.includes(offer.status);
  const liveCounter = offerIsExit ? null : offer.counterAmount;

  const [status, setStatus] = useState<OfferStatus>(offer.status);
  const [amount, setAmount] = useState(String(offer.amount));
  const [submittedDate, setSubmittedDate] = useState(offer.submittedDate);
  const [counterAmount, setCounterAmount] = useState(liveCounter != null ? String(liveCounter) : "");
  const [notaryDate, setNotaryDate] = useState(offer.notaryDate ?? "");
  const [statusReason, setStatusReason] = useState(offer.statusReason ?? "");
  const [conditions, setConditions] = useState(offer.conditions ?? "");
  const [notes, setNotes] = useState(offer.notes ?? "");

  const exitSelected = EXIT_STATUSES.includes(status);
  // The backend refuses REJECTED/WITHDRAWN once the offer is ACCEPTED or later.
  const exitsLocked = ACCEPTED_OR_LATER.includes(offer.status);
  const showCounter = status === "COUNTERED" || liveCounter != null;
  const showNotaryDate = status === "NOTARY_SCHEDULED" || offer.notaryDate != null;

  async function handleSubmit(event: React.FormEvent) {
    event.preventDefault();
    // Only what differs from the loaded offer: omitted = unchanged.
    const input: UpdateOfferInput = {};
    if (status !== offer.status) input.status = status;
    if (amount !== "" && Number(amount) !== offer.amount) input.amount = Number(amount);
    if (counterAmount !== "" && Number(counterAmount) !== liveCounter) {
      input.counterAmount = Number(counterAmount);
    }
    if (submittedDate !== "" && submittedDate !== offer.submittedDate) input.submittedDate = submittedDate;
    if (notaryDate !== "" && notaryDate !== offer.notaryDate) input.notaryDate = notaryDate;
    if (exitSelected && (status !== offer.status || statusReason !== (offer.statusReason ?? ""))) {
      // The backend only reads a reason alongside an exit status, so a
      // corrected reason on an already-REJECTED offer resends the status.
      input.status = status;
      input.statusReason = statusReason;
    }
    if (conditions !== (offer.conditions ?? "")) input.conditions = conditions;
    if (notes !== (offer.notes ?? "")) input.notes = notes;
    if (Object.keys(input).length === 0) return;

    try {
      onSaved(await updateOffer(dealId, input));
    } catch (err) {
      onError(err instanceof Error ? err.message : "Could not save the offer.");
    }
  }

  return (
    <form onSubmit={handleSubmit}>
      <h3>Update offer</h3>

      <label htmlFor="offerStatus">Offer status</label>
      <select id="offerStatus" value={status} onChange={(event) => setStatus(event.target.value as OfferStatus)}>
        {OFFER_STATUSES.map((candidate) => (
          <option
            key={candidate}
            value={candidate}
            disabled={exitsLocked && EXIT_STATUSES.includes(candidate)}
          >
            {candidate}
          </option>
        ))}
      </select>

      <label htmlFor="updateAmount">Buyer&apos;s offer (€)</label>
      <input
        id="updateAmount"
        type="number"
        min="1"
        required
        value={amount}
        onChange={(event) => setAmount(event.target.value)}
      />

      <label htmlFor="updateSubmittedDate">Submitted date</label>
      <input
        id="updateSubmittedDate"
        type="date"
        value={submittedDate}
        onChange={(event) => setSubmittedDate(event.target.value)}
      />

      {showCounter && (
        <>
          <label htmlFor="counterAmount">Seller&apos;s counter (€)</label>
          <input
            id="counterAmount"
            type="number"
            min="1"
            required={status === "COUNTERED"}
            value={counterAmount}
            onChange={(event) => setCounterAmount(event.target.value)}
          />
        </>
      )}

      {showNotaryDate && (
        <>
          <label htmlFor="notaryDate">Notary date</label>
          <input
            id="notaryDate"
            type="date"
            required={status === "NOTARY_SCHEDULED"}
            value={notaryDate}
            onChange={(event) => setNotaryDate(event.target.value)}
          />
        </>
      )}

      {exitSelected && (
        <>
          <label htmlFor="statusReason">Reason</label>
          <input
            id="statusReason"
            type="text"
            required
            value={statusReason}
            onChange={(event) => setStatusReason(event.target.value)}
          />
        </>
      )}

      <label htmlFor="updateConditions">Conditions</label>
      <textarea id="updateConditions" value={conditions} onChange={(event) => setConditions(event.target.value)} />

      <label htmlFor="updateNotes">Offer notes</label>
      <textarea id="updateNotes" value={notes} onChange={(event) => setNotes(event.target.value)} />

      <button type="submit">Save</button>
    </form>
  );
}

function OfferSummary({ offer }: { offer: Offer }) {
  return (
    <dl>
      <dt>Asking price</dt>
      <dd>{offer.propertyAskingPrice != null ? formatEuro(offer.propertyAskingPrice) : "—"}</dd>
      <dt>Offer</dt>
      <dd>{formatEuro(offer.amount)}</dd>
      {offer.counterAmount != null && (
        <>
          <dt>Counter</dt>
          <dd>{formatEuro(offer.counterAmount)}</dd>
        </>
      )}
      <dt>Status</dt>
      <dd>{offer.status}</dd>
      {EXIT_STATUSES.includes(offer.status) && offer.statusReason && (
        <>
          <dt>Reason</dt>
          <dd>{offer.statusReason}</dd>
        </>
      )}
      <dt>Submitted</dt>
      <dd>{offer.submittedDate}</dd>
      {offer.notaryDate && (
        <>
          <dt>Notary date</dt>
          <dd>{offer.notaryDate}</dd>
        </>
      )}
      <dt>Conditions</dt>
      <dd>{offer.conditions}</dd>
      <dt>Notes</dt>
      <dd>{offer.notes}</dd>
      <dt>Logged by</dt>
      <dd>{offer.createdByUserFullName}</dd>
    </dl>
  );
}
