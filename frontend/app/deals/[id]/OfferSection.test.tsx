import { render, screen, waitFor, fireEvent, within } from "@testing-library/react";
import OfferSection from "./OfferSection";
import { createOffer, fetchOffer, Offer } from "../../../lib/offers";
import { DealDetail } from "../../../lib/deals";

jest.mock("../../../lib/offers", () => ({
  ...jest.requireActual("../../../lib/offers"),
  fetchOffer: jest.fn(),
  createOffer: jest.fn(),
  updateOffer: jest.fn(),
}));

const DEAL: DealDetail = {
  id: "d1",
  contactId: "c1",
  contactName: "Test Buyer",
  propertyId: "p1",
  propertyReferenceCode: "P-001",
  assignedUserId: "u1",
  assignedUserFullName: "Alex Agent",
  stage: "LEAD",
  lostReason: null,
  coldReason: null,
  coldMarkedByUserId: null,
  coldMarkedAt: null,
  expectedCloseDate: null,
  createdAt: "2026-12-01T10:00:00Z",
  updatedAt: "2026-12-01T10:00:00Z",
  offerStatus: null,
  offerAmount: null,
};

const BASE_OFFER: Offer = {
  id: "o1",
  dealId: "d1",
  amount: 320000,
  counterAmount: null,
  currency: "EUR",
  status: "SUBMITTED",
  statusReason: null,
  submittedDate: "2026-12-01",
  notaryDate: null,
  conditions: "Subject to mortgage approval",
  notes: null,
  createdByUserId: "u1",
  createdByUserFullName: "Eva Agent",
  propertyAskingPrice: 350000,
  createdAt: "2026-12-01T10:00:00Z",
  updatedAt: "2026-12-01T10:00:00Z",
};

// The <dd> right after the <dt> with this exact label, or null.
function summaryValue(label: string): string | null {
  const term = screen.queryAllByRole("term").find((node) => node.textContent === label);
  return term?.nextElementSibling?.textContent ?? null;
}

describe("OfferSection", () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (fetchOffer as jest.Mock).mockResolvedValue(null);
  });

  it("with no offer, shows 'No offer yet.' and a Log offer form", async () => {
    render(<OfferSection deal={DEAL} onOfferSaved={jest.fn()} />);

    expect(await screen.findByText("No offer yet.")).toBeInTheDocument();
    expect(fetchOffer).toHaveBeenCalledWith("d1");
    expect(screen.getByLabelText(/offer amount/i)).toHaveAttribute("id", "offerAmount");
    expect(screen.getByLabelText(/submitted date/i)).toHaveAttribute("id", "submittedDate");
    expect(screen.getByLabelText(/conditions/i)).toHaveAttribute("id", "conditions");
    expect(screen.getByLabelText(/offer notes/i)).toHaveAttribute("id", "offerNotes");
    expect(screen.getByRole("button", { name: "Log offer" })).toBeInTheDocument();
  });

  it("defaults the submitted date to the local calendar date, not the UTC one", async () => {
    // 00:30 local on 2 December. On the dev machine (Andorra, UTC+1) a
    // toISOString()-based default reads 2026-12-01 - the Phase 4 bug.
    jest.useFakeTimers({
      now: new Date(2026, 11, 2, 0, 30),
      doNotFake: ["setTimeout", "setInterval", "setImmediate", "nextTick", "queueMicrotask"],
    });
    try {
      render(<OfferSection deal={DEAL} onOfferSaved={jest.fn()} />);
      await screen.findByText("No offer yet.");

      expect(screen.getByLabelText(/submitted date/i)).toHaveValue("2026-12-02");
    } finally {
      jest.useRealTimers();
    }
  });

  it("submitting the form calls createOffer with the amount, date, conditions and notes, then onOfferSaved", async () => {
    (createOffer as jest.Mock).mockResolvedValue(BASE_OFFER);
    const onOfferSaved = jest.fn();
    render(<OfferSection deal={DEAL} onOfferSaved={onOfferSaved} />);
    await screen.findByText("No offer yet.");

    fireEvent.change(screen.getByLabelText(/offer amount/i), { target: { value: "320000" } });
    fireEvent.change(screen.getByLabelText(/submitted date/i), { target: { value: "2026-11-30" } });
    fireEvent.change(screen.getByLabelText(/conditions/i), { target: { value: "Subject to mortgage approval" } });
    fireEvent.change(screen.getByLabelText(/offer notes/i), { target: { value: "Buyer is pre-approved" } });
    fireEvent.click(screen.getByRole("button", { name: "Log offer" }));

    await waitFor(() => expect(createOffer).toHaveBeenCalledWith("d1", {
      amount: 320000,
      submittedDate: "2026-11-30",
      conditions: "Subject to mortgage approval",
      notes: "Buyer is pre-approved",
    }));
    await waitFor(() => expect(onOfferSaved).toHaveBeenCalledTimes(1));
    expect(await screen.findByText("Eva Agent")).toBeInTheDocument();
    expect(screen.queryByText("No offer yet.")).not.toBeInTheDocument();
  });

  it("shows the backend's error message when createOffer rejects", async () => {
    (createOffer as jest.Mock).mockRejectedValue(new Error("This deal already has an offer"));
    const onOfferSaved = jest.fn();
    render(<OfferSection deal={DEAL} onOfferSaved={onOfferSaved} />);
    await screen.findByText("No offer yet.");

    fireEvent.change(screen.getByLabelText(/offer amount/i), { target: { value: "320000" } });
    fireEvent.click(screen.getByRole("button", { name: "Log offer" }));

    expect(await screen.findByText("This deal already has an offer")).toBeInTheDocument();
    expect(onOfferSaved).not.toHaveBeenCalled();
  });

  it("with a deal that has no property, shows the link-a-property message linking to /deals/{id}/edit instead of the form", async () => {
    render(<OfferSection deal={{ ...DEAL, propertyId: null, propertyReferenceCode: null }} onOfferSaved={jest.fn()} />);

    const link = await screen.findByRole("link", { name: /link a property to this deal before logging an offer/i });
    expect(link).toHaveAttribute("href", "/deals/d1/edit");
    expect(screen.queryByRole("button", { name: "Log offer" })).not.toBeInTheDocument();
  });

  it("with an offer, shows asking price, offer amount, counter amount, status and who logged it", async () => {
    (fetchOffer as jest.Mock).mockResolvedValue({ ...BASE_OFFER, status: "COUNTERED", counterAmount: 340000 });
    render(<OfferSection deal={DEAL} onOfferSaved={jest.fn()} />);

    await screen.findByText("Eva Agent");
    expect(summaryValue("Asking price")).toContain("350");
    expect(summaryValue("Offer")).toContain("320");
    expect(summaryValue("Counter")).toContain("340");
    expect(summaryValue("Status")).toBe("COUNTERED");
    expect(summaryValue("Submitted")).toBe("2026-12-01");
    expect(summaryValue("Conditions")).toBe("Subject to mortgage approval");
    expect(summaryValue("Logged by")).toBe("Eva Agent");
    expect(screen.queryByText("No offer yet.")).not.toBeInTheDocument();
  });

  it("formats amounts as euros", async () => {
    (fetchOffer as jest.Mock).mockResolvedValue(BASE_OFFER);
    render(<OfferSection deal={DEAL} onOfferSaved={jest.fn()} />);
    await screen.findByText("Eva Agent");

    const offerValue = summaryValue("Offer") ?? "";
    expect(offerValue).toContain("€");
    expect(offerValue).not.toContain("320000");
    expect(offerValue.replace(/\D/g, "")).toBe("320000");
    // No counter set: no Counter row at all.
    expect(summaryValue("Counter")).toBeNull();
  });

  it("shows the reason only when the status is REJECTED or WITHDRAWN", async () => {
    (fetchOffer as jest.Mock).mockResolvedValue({
      ...BASE_OFFER,
      status: "REJECTED",
      statusReason: "Financing fell through",
    });
    const { unmount } = render(<OfferSection deal={DEAL} onOfferSaved={jest.fn()} />);
    await screen.findByText("Eva Agent");
    expect(summaryValue("Reason")).toBe("Financing fell through");
    unmount();

    // A live status never shows a reason row, even if one were left over.
    (fetchOffer as jest.Mock).mockResolvedValue({ ...BASE_OFFER, statusReason: "stale" });
    render(<OfferSection deal={DEAL} onOfferSaved={jest.fn()} />);
    await screen.findByText("Eva Agent");
    expect(summaryValue("Reason")).toBeNull();
    expect(within(document.body).queryByText("stale")).not.toBeInTheDocument();
  });
});
