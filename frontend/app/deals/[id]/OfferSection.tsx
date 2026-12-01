"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { DealDetail } from "../../../lib/deals";
import {
  createOffer,
  EXIT_STATUSES,
  fetchOffer,
  formatEuro,
  Offer,
  todayForDateInput,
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
